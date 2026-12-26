from configparser import ConfigParser
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch
from urllib.parse import urlencode
import zipfile

import deploy_backend as deploy


class DeployBackendTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.config = self.root / 'config'
        self.config.mkdir()
        self.private = self.root / 'releases'
        self.private.mkdir()
        self.work = self.private / 'work'
        self.work.mkdir()
        self.active = self.root / 'backend.jar'
        self.marker = self.private / 'deployed.sha256'
        self.candidate = self.work / 'candidate.jar'
        self.write_fixture(self.active, 'previous')
        self.write_fixture(self.candidate, 'candidate')
        self.previous_hash = deploy.digest(self.active)
        self.new_hash = deploy.digest(self.candidate)
        self.marker.write_text(self.previous_hash + '\n')
        (self.config / 'backend.env').write_text('TAXIDO_DB_APP_PASSWORD=fixture-runtime-only\n')
        (self.config / 'migration.env').write_text('TAXIDO_DB_MIGRATION_PASSWORD=' + 'synthetic-' * 3 + '\n')
        self.approval = self.config / 'deployment.approved'
        self.approval.write_text(self.new_hash + '\n')
        self.enterContext(patch.multiple(deploy, ROOT=self.root, CONFIG=self.config))
        # POSIX ownership is verified in the host entry point; emulate it for Windows checkout tests.
        self.enterContext(patch.object(deploy, 'root_private_file', return_value=True))
        self.validation = self.enterContext(patch.object(deploy, 'validate', return_value=[{'status': 'PASS'}]))
        self.calls = Mock()
        self.database = self.enterContext(patch.object(deploy, 'database',
            return_value=(self.calls.drain, self.calls.validate_database)))
        self.enterContext(patch.object(deploy, 'run', self.calls.run))
        self.enterContext(patch.object(deploy, 'healthy', self.calls.healthy))
        self.calls.healthy.return_value = True

    def write_fixture(self, path, label, last_sql='select 1;', version=deploy.SCHEMA_VERSION):
        with zipfile.ZipFile(path, 'w') as archive:
            archive.writestr('fixture-application', label)
            for n in (v for v in deploy.MIGRATIONS if v <= version):
                archive.writestr(f'BOOT-INF/classes/db/migration/V{n}__fixture.sql', last_sql if n == version else 'select 1;')
            archive.writestr('BOOT-INF/classes/db/migration/../../outside.sql', 'skip')

    def install(self):
        deploy.deploy(self.candidate, self.new_hash, self.work, self.private)

    def test_matching_approval_drains_and_validates_on_both_sides_of_stop(self):
        self.install()
        unit = ConfigParser(interpolation=None)
        unit.read(Path(__file__).with_name('taxido-staging.service.example'))
        stop = self.calls.run.call_args_list[0]
        self.assertGreater(stop.kwargs['timeout'], int(unit['Service']['TimeoutStopSec'].removesuffix('s')))
        self.assertEqual(deploy.digest(self.active), self.new_hash)
        self.assertEqual(self.marker.read_text().strip(), self.new_hash)
        self.assertFalse(self.approval.exists())
        self.assertEqual([c[0] for c in self.calls.mock_calls],
                         ['drain', 'validate_database', 'run', 'drain', 'validate_database', 'run', 'healthy'])
        self.calls.drain.assert_called_with(stopped=True)
        migrations = self.work / 'src/main/resources/db/migration'
        self.assertEqual(len(list(migrations.iterdir())), len(deploy.MIGRATIONS))
        self.assertFalse((migrations.parent.parent / 'outside.sql').exists())

    def test_bad_approval_or_preflight_leaves_service_and_jar_in_place(self):
        self.approval.write_text('f' * 64)
        with self.assertRaisesRegex(deploy.Blocked, 'HOST_MAINTENANCE_APPROVAL'):
            self.install()
        self.validation.return_value = [{'status': 'BLOCKED'}]
        with self.assertRaisesRegex(deploy.Blocked, 'HOST_PROVIDER_OFF_PREFLIGHT'):
            self.install()
        self.assertEqual(self.calls.mock_calls, [])
        self.assertEqual(deploy.digest(self.active), self.previous_hash)

    def test_pending_upgrade_keeps_jar_and_service_in_place(self):
        self.database.side_effect = deploy.Blocked('DB_MAINTENANCE_REQUIRED')
        with self.assertRaisesRegex(deploy.Blocked, 'DB_MAINTENANCE_REQUIRED'):
            self.install()
        self.calls.run.assert_not_called()
        self.assertTrue(self.approval.exists())
        self.assertEqual(deploy.digest(self.active), self.previous_hash)

    def test_failed_runtime_validation_keeps_approval_jar_and_service_in_place(self):
        self.calls.validate_database.side_effect = deploy.Blocked(f'DB_V{deploy.SCHEMA_VERSION}_RUNTIME')
        with self.assertRaisesRegex(deploy.Blocked, f'DB_V{deploy.SCHEMA_VERSION}_RUNTIME'):
            self.install()
        self.calls.validate_database.assert_called_once_with()
        self.calls.run.assert_not_called()
        self.assertTrue(self.approval.exists())
        self.assertEqual(deploy.digest(self.active), self.previous_hash)
        self.assertEqual(self.marker.read_text().strip(), self.previous_hash)

    def test_changed_candidate_never_replaces_active_jar(self):
        for phase in (0, 1):
            with self.subTest(phase=phase), tempfile.TemporaryDirectory(dir=self.private) as directory:
                work = Path(directory)
                path = work / 'candidate.jar'
                path.write_bytes(self.candidate.read_bytes())
                self.approval.write_text(self.new_hash)
                self.calls.reset_mock()

                def change_candidate():
                    path.write_bytes(b'different')

                validations = [None] * phase + [change_candidate]
                self.calls.validate_database.side_effect = ((action() if action else None) for action in validations)
                with self.assertRaisesRegex(deploy.Blocked, 'ARTIFACT_HASH'):
                    deploy.deploy(path, self.new_hash, work, self.private)
                self.assertEqual(self.calls.run.call_count, phase)
                self.assertEqual(deploy.digest(self.active), self.previous_hash)

    def test_preflight_only_needs_no_stop_approval_and_never_touches_service(self):
        self.approval.unlink()
        deploy.deploy(self.candidate, self.new_hash, self.work, self.private, preflight_only=True)
        self.assertEqual([call[0] for call in self.calls.mock_calls], ['drain', 'validate_database'])
        self.assertEqual(deploy.digest(self.active), self.previous_hash)
        self.assertEqual(self.marker.read_text().strip(), self.previous_hash)

    def test_failed_post_stop_validation_keeps_jar_and_prevents_restart(self):
        self.calls.validate_database.side_effect = [None, deploy.Blocked('DB_VALIDATE')]
        with self.assertRaisesRegex(deploy.Blocked, 'DB_VALIDATE'):
            self.install()
        self.calls.run.assert_called_once_with('SERVICE_STOP', 'systemctl', 'stop', deploy.SERVICE,
                                               timeout=deploy.SERVICE_STOP_TIMEOUT)
        self.assertEqual(deploy.digest(self.active), self.previous_hash)

    def test_failed_health_rolls_back_only_identical_schema(self):
        self.calls.healthy.side_effect = [False, True]
        with self.assertRaisesRegex(deploy.Blocked, 'SERVICE_HEALTH'):
            self.install()
        self.assertEqual(deploy.digest(self.active), self.previous_hash)
        self.assertEqual(self.marker.read_text().strip(), self.previous_hash)
        self.assertIn('ROLLBACK_START', [c.args[0] for c in self.calls.run.call_args_list])

    def test_failed_health_does_not_restore_if_database_validation_changes(self):
        self.calls.healthy.return_value = False
        self.calls.validate_database.side_effect = [None, None, deploy.Blocked('DB_VALIDATE')]
        with self.assertRaisesRegex(deploy.Blocked, 'DB_VALIDATE'):
            self.install()
        self.assertEqual([c.args[0] for c in self.calls.run.call_args_list], ['SERVICE_STOP', 'SERVICE_START', 'SERVICE_STOP'])
        self.assertEqual(deploy.digest(self.active), self.new_hash)

    def test_unmanaged_or_incompatible_candidate_has_no_auto_rollback(self):
        self.write_fixture(self.active, 'different schema', 'select 2;')
        self.marker.write_text(deploy.digest(self.active) + '\n')
        self.calls.healthy.return_value = False
        with self.assertRaisesRegex(deploy.Blocked, 'SERVICE_HEALTH'):
            self.install()
        self.assertEqual([c.args[0] for c in self.calls.run.call_args_list], ['SERVICE_STOP', 'SERVICE_START', 'SERVICE_STOP'])

    def test_schema_cutover_does_not_restart_the_previous_managed_jar_after_failed_health(self):
        self.write_fixture(self.active, 'previous application', version=deploy.SCHEMA_VERSION - 1)
        previous_hash = deploy.digest(self.active)
        self.marker.write_text(previous_hash + '\n')
        self.calls.healthy.return_value = False
        with self.assertRaisesRegex(deploy.Blocked, 'SERVICE_HEALTH'):
            self.install()
        self.assertEqual([c.args[0] for c in self.calls.run.call_args_list], ['SERVICE_STOP', 'SERVICE_START', 'SERVICE_STOP'])
        self.assertEqual(deploy.digest(self.active), self.new_hash)
        self.assertEqual(self.marker.read_text().strip(), previous_hash)

    def test_digest_mismatch_rejects_artifact(self):
        from io import BytesIO
        target = self.work / 'received.jar'
        with patch.object(deploy.sys, 'stdin', buffer=BytesIO(b'fixture')):
            with self.assertRaisesRegex(deploy.Blocked, 'ARTIFACT_HASH'):
                deploy.receive(target, hashlib.sha256(b'different').hexdigest())

    def hosted_fixture(self):
        ops = self.root / 'ops'
        ops.mkdir()
        for local in deploy.HOSTED_TOOLING.values():
            (ops / local).write_bytes(local.encode())
        (ops / 'backend.env.example').write_text('TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN=\nTAXIDO_GOPAY_ENABLED=false\n')
        overlay = self.config / 'application-staging.properties'
        overlay.write_bytes((ops / overlay.name).read_bytes())
        ca = self.config / 'ca.pem'
        ca.touch()
        tls = urlencode({'sslmode': 'verify-full', 'sslrootcert': str(ca)})
        with (self.config / 'backend.env').open('a') as env:
            env.write('TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN=https://web.hosted.demo\nTAXIDO_GOPAY_ENABLED=false\n'
                      f'SPRING_CONFIG_ADDITIONAL_LOCATION=file:{overlay}\n'
                      f'TAXIDO_DB_URL=jdbc:postgresql://db.test/demo_staging?{tls}\n')
        source = 'a' * 40
        manifest = {
            'schema_version': 2, 'runner_contract': 'HOSTED_DEMO_PROVIDER_OFF_V2', 'environment': 'HOSTED_DEMO',
            'source': {'repository': 'jelgorn/TAXIDO', 'sha': source, 'tree': 'b' * 40},
            'build_provenance': {'checkout_sha': source, 'event': 'workflow_dispatch', 'branch': 'main',
                                 'full_ci': True, 'run_id': 123, 'attempt': 1},
            'artifacts': dict.fromkeys(('web', 'customer', 'driver')) | {'backend': {
                'source_sha': source, 'sha256': self.new_hash, 'identity': {'migration_inventory': [
                    {'name': name, 'sha256': digest} for name, digest in deploy.migration_hashes(self.candidate).items()
                ]},
            }},
            'runtime_requirements': {
                'schema_version': deploy.SCHEMA_VERSION, 'delivery': 'OFF',
                'configuration': {'preset': 'STAGING_PROVIDER_OFF', 'web_origin': 'https://web.hosted.demo'},
                'configuration_files': {source: deploy.digest(ops / local) for source, local in deploy.HOSTED_TOOLING.items()},
            },
        }
        manifest_path = self.config / 'hosted-release.json'
        manifest_path.write_text(json.dumps(manifest), encoding='ascii')
        manifest_sha = deploy.digest(manifest_path)
        recovery = self.config / 'recovery.approved'
        recovery.write_text(json.dumps({'manifest_sha256': manifest_sha, 'database': 'db.test:5432/demo_staging',
                                        'backup_sha256': 'c' * 64, 'restore_reference': 'fixture-restore'}), encoding='ascii')
        self.enterContext(patch.object(deploy, 'root_managed_file', side_effect=Path.is_file))
        return manifest_sha, recovery

    def test_hosted_preflight_checks_manifest_tooling_and_target_recovery_before_stop(self):
        manifest_sha, recovery = self.hosted_fixture()
        with self.assertRaisesRegex(deploy.Blocked, 'HOST_RELEASE_IDENTITY'):
            self.install()
        deploy.deploy(self.candidate, self.new_hash, self.work, self.private, preflight_only=True, manifest_sha=manifest_sha)
        self.database.assert_called_once()
        self.assertEqual(self.database.call_args.kwargs['pom_sha'], deploy.digest(self.root / 'ops/backend-pom.xml'))
        for code, path, value in (
            ('HOST_RELEASE_IDENTITY', self.config / 'hosted-release.json', b'{}'),
            ('HOST_RELEASE_TOOLING', self.root / 'ops/backend-pom.xml', b'<other/>'),
            ('HOST_RELEASE_TOOLING', self.root / 'ops/private_config.py', b'drift'),
            ('HOST_RECOVERY_APPROVAL', recovery, b'{}'),
        ):
            with self.subTest(path=path), tempfile.TemporaryDirectory(dir=self.private) as directory:
                original = path.read_bytes()
                path.write_bytes(value)
                with self.assertRaisesRegex(deploy.Blocked, code):
                    deploy.deploy(self.candidate, self.new_hash, Path(directory), self.private, manifest_sha=manifest_sha)
                path.write_bytes(original)
        self.calls.run.assert_not_called()

    def test_hosted_stop_approval_binds_jar_manifest_and_recovery(self):
        manifest_sha, recovery = self.hosted_fixture()
        self.approval.write_text(f'{self.new_hash} {manifest_sha} {deploy.digest(recovery)}')
        deploy.deploy(self.candidate, self.new_hash, self.work, self.private, manifest_sha=manifest_sha)
        self.assertEqual(deploy.digest(self.active), self.new_hash)
        self.assertFalse(self.approval.exists())


class DatabaseDrainTest(unittest.TestCase):
    def test_pending_intent_and_provider_review_each_refuse_preflight(self):
        predicates = ("mode='GOPAY' AND status IN ('PENDING_AUTHORIZATION','UNKNOWN','AUTHORIZED')",
                      "disposition='REVIEW'")
        for predicate in predicates:
            with self.subTest(predicate=predicate), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / 'ops').mkdir()
                (root / 'ops/backend-pom.xml').write_text('<project/>')
                ca = root / 'ca.pem'
                ca.write_text('fixture CA')
                statements = []

                def query(code, *command, **kwargs):
                    self.assertEqual('DB_CHECK', code)
                    statement = command[-1]
                    self.assertTrue(statement.startswith('BEGIN READ ONLY; '))
                    statements.append(statement)
                    if 'string_agg' in statement:
                        return deploy.VERSIONS
                    return 'f' if predicate in statement else 't'

                tls = urlencode({'sslmode': 'verify-full', 'sslrootcert': str(ca)})
                env = {'TAXIDO_DB_URL': f'jdbc:postgresql://db.test/taxido_staging?{tls}'}
                with patch.multiple(deploy, ROOT=root, run=query):
                    drain, _ = deploy.database(env, 'fixture-migration-password', root)
                    with self.assertRaisesRegex(deploy.Blocked, 'DB_UNRESOLVED_WORK'):
                        drain()
                self.assertIn(predicate, statements[-1])


if __name__ == '__main__':
    unittest.main()
