from configparser import ConfigParser
import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch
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
            for n in range(1, version + 1):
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
        self.assertEqual(len(list(migrations.iterdir())), deploy.SCHEMA_VERSION)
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


if __name__ == '__main__':
    unittest.main()
