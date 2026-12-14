#!/usr/bin/python3
"""Install one schema-pinned JAR on the existing provider-OFF staging service."""
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile

from preflight import SCHEMA_VERSION, InvalidConfig, check_database, jdbc_parts, private_external_file, read_pairs, validate

ROOT = Path('/srv/taxido-staging')
CONFIG = Path('/etc/taxido-staging')
SERVICE = 'taxido-staging.service'
# Allow systemd to finish the 120 s stop from taxido-staging.service.example.
SERVICE_STOP_TIMEOUT = 130
VERSIONS = ','.join(map(str, range(1, SCHEMA_VERSION + 1)))
MIGRATION = re.compile(r'BOOT-INF/classes/db/migration/(V[1-9][0-9]*__[A-Za-z0-9_]+\.sql)')
SHA256 = re.compile(r'[a-f0-9]{64}')
HOSTED_TOOLING = {
    'backend/pom.xml': 'backend-pom.xml',
    **{f'ops/staging/{name}': name for name in (
        'deploy_backend.py', 'preflight.py', 'private_config.py', 'runtime-check.sql',
        'backend.env.example', 'application-staging.properties',
    )},
}


class Blocked(Exception):
    pass


def run(code, *command, env=None, timeout=60):
    try:
        result = subprocess.run(command, env=env, timeout=timeout, stdin=subprocess.DEVNULL,
                                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, check=True)
    except (OSError, subprocess.SubprocessError) as failure:
        raise Blocked(code) from failure
    return result.stdout.strip()


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def root_private_file(path):
    return not path.is_symlink() and private_external_file(path) and path.stat().st_uid == 0


def root_managed_file(path):
    return (path.resolve() == path and path.is_file() and all(
        item.stat().st_uid == 0 and not item.stat().st_mode & 0o022 for item in (path, *path.parents)))


def hosted_release(manifest_path, manifest_sha, expected, env, candidate_sql):
    if not root_private_file(manifest_path) or manifest_path.stat().st_size > 128 * 1024:
        raise Blocked('HOST_RELEASE_IDENTITY')
    raw = manifest_path.read_bytes()
    if hashlib.sha256(raw).hexdigest() != manifest_sha:
        raise Blocked('HOST_RELEASE_IDENTITY')
    try:
        manifest = json.loads(raw)
        backend = manifest['artifacts']['backend']
        requirements = manifest['runtime_requirements']
        configuration = requirements['configuration']
        build = manifest['build_provenance']
        source = manifest['source']
        if (manifest['schema_version'] != 2 or manifest['runner_contract'] != 'HOSTED_DEMO_PROVIDER_OFF_V2'
                or manifest['environment'] != 'HOSTED_DEMO' or backend['sha256'] != expected
                or set(manifest['artifacts']) != {'backend', 'web', 'customer', 'driver'}
                or source['repository'] != 'jelgorn/TAXIDO'
                or source['sha'] != backend['source_sha'] or source['sha'] != build['checkout_sha']
                or not all(re.fullmatch(r'[a-f0-9]{40}', source[key]) for key in ('sha', 'tree'))
                or build['event'] != 'workflow_dispatch' or build['branch'] != 'main' or build['full_ci'] is not True
                or not all(type(build[key]) is int and build[key] > 0 for key in ('run_id', 'attempt'))
                or requirements['schema_version'] != SCHEMA_VERSION or requirements['delivery'] != 'OFF'
                or {item['name']: item['sha256'] for item in backend['identity']['migration_inventory']} != candidate_sql
                or configuration['preset'] != 'STAGING_PROVIDER_OFF'
                or configuration['web_origin'] != env['TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN']):
            raise Blocked('HOST_RELEASE_IDENTITY')
        files = requirements['configuration_files']
        if not all(root_managed_file(ROOT / 'ops' / local) and digest(ROOT / 'ops' / local) == files.get(path)
                   for path, local in HOSTED_TOOLING.items()):
            raise Blocked('HOST_RELEASE_TOOLING')
        overlay = Path(env['SPRING_CONFIG_ADDITIONAL_LOCATION'].removeprefix('file:'))
        if not root_managed_file(overlay) or digest(overlay) != files['ops/staging/application-staging.properties']:
            raise Blocked('HOST_RELEASE_TOOLING')
        preset = read_pairs(ROOT / 'ops/backend.env.example')
        preset['TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN'] = configuration['web_origin']
        private_keys = {'SPRING_CONFIG_ADDITIONAL_LOCATION', 'TAXIDO_DB_URL',
                        'TAXIDO_DB_APP_PASSWORD', 'TAXIDO_VERIFICATION_HMAC_SECRET'}
        if any(env.get(key) != value for key, value in preset.items() if key not in private_keys):
            raise Blocked('HOST_PROVIDER_OFF_PREFLIGHT')
    except (ValueError, KeyError, TypeError) as error:
        raise Blocked('HOST_RELEASE_IDENTITY') from error

    recovery = CONFIG / 'recovery.approved'
    if not root_private_file(recovery) or recovery.stat().st_size > 1024:
        raise Blocked('HOST_RECOVERY_APPROVAL')
    recovery_bytes = recovery.read_bytes()
    endpoint, _ = jdbc_parts(env['TAXIDO_DB_URL'])
    try:
        proof = json.loads(recovery_bytes)
        if (set(proof) != {'manifest_sha256', 'database', 'backup_sha256', 'restore_reference'}
                or proof['manifest_sha256'] != manifest_sha
                or proof['database'] != f'{endpoint.hostname}:{endpoint.port or 5432}{endpoint.path}'
                or not SHA256.fullmatch(proof['backup_sha256'])
                or not re.fullmatch(r'[A-Za-z0-9_./:-]{8,160}', proof['restore_reference'])):
            raise Blocked('HOST_RECOVERY_APPROVAL')
    except (ValueError, KeyError, TypeError) as error:
        raise Blocked('HOST_RECOVERY_APPROVAL') from error
    return hashlib.sha256(recovery_bytes).hexdigest(), files['backend/pom.xml']


def migration_hashes(jar, extract_to=None):
    hashes = {}
    with zipfile.ZipFile(jar) as archive:
        for name in archive.namelist():
            if match := MIGRATION.fullmatch(name):
                sql = archive.read(name)
                filename = match[1]
                hashes[filename] = hashlib.sha256(sql).hexdigest()
                if extract_to:
                    (extract_to / filename).write_bytes(sql)
    return hashes


def healthy():
    until = time.monotonic() + 90
    while time.monotonic() < until:
        connection = http.client.HTTPConnection('127.0.0.1', 8081, timeout=3)
        try:
            connection.request('GET', '/actuator/health')
            response = connection.getresponse()
            if response.status == 200 and json.loads(response.read(2048)).get('status') == 'UP':
                run('SERVICE_ACTIVE', 'systemctl', 'is-active', '--quiet', SERVICE)
                return True
        except (OSError, ValueError, AttributeError, http.client.HTTPException):
            pass
        finally:
            connection.close()
        time.sleep(2)
    return False


def receive(candidate, expected):
    size = 0
    with candidate.open('xb') as output:
        while chunk := sys.stdin.buffer.read(1024 * 1024):
            size += len(chunk)
            if size > 256 * 1024 * 1024:
                raise Blocked('ARTIFACT_SIZE')
            output.write(chunk)
    if digest(candidate) != expected:
        raise Blocked('ARTIFACT_HASH')


def database(env, password, work, *, pom_sha=None):
    url = env['TAXIDO_DB_URL']
    endpoint, query = jdbc_parts(url)
    pg = {k: v for k, v in os.environ.items() if not k.startswith('PG')}
    pg.update(PGHOST=endpoint.hostname, PGPORT=str(endpoint.port or 5432), PGDATABASE=endpoint.path[1:],
              PGUSER='taxido_migration', PGPASSWORD=password, PGSSLMODE='verify-full',
              PGSSLROOTCERT=query['sslrootcert'][0], PGCONNECT_TIMEOUT='5')

    def sql(statement):
        return run('DB_CHECK', 'psql', '-XqAt', '--no-password', '-v', 'ON_ERROR_STOP=1', '-c',
                   'BEGIN READ ONLY; ' + statement, env=pg, timeout=15)

    if sql("SELECT current_user='taxido_migration' AND session_user=current_user "
           "AND NOT EXISTS (SELECT FROM pg_roles WHERE rolname=current_user AND "
           "(rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)) "
           "AND EXISTS (SELECT FROM pg_stat_ssl WHERE pid=pg_backend_pid() AND ssl) "
           "AND EXISTS (SELECT FROM pg_extension WHERE extname='postgis') "
           "AND EXISTS (SELECT FROM pg_namespace WHERE nspname='taxido')") != 't':
        raise Blocked('DB_IDENTITY')

    def table_exists(name):
        return sql(f"SELECT to_regclass('taxido.{name}') IS NOT NULL") == 't'

    def versions():
        return sql("SELECT string_agg(CASE WHEN success THEN version ELSE 'failed' END, ',' ORDER BY installed_rank) "
                   "FROM taxido.flyway_schema_history WHERE version IS NOT NULL OR NOT success")

    if not table_exists('flyway_schema_history') or versions() != VERSIONS:
        raise Blocked('DB_MAINTENANCE_REQUIRED')

    shutil.copyfile(ROOT / 'ops/backend-pom.xml', work / 'pom.xml')
    if pom_sha is not None and digest(work / 'pom.xml') != pom_sha:
        raise Blocked('HOST_RELEASE_TOOLING')
    maven = ['mvn', '-B', '-o', '-q', '-f', str(work / 'pom.xml'), '-P', 'migration',
             '-Dflyway.url=' + url]
    migration_env = dict(os.environ, TAXIDO_DB_MIGRATION_PASSWORD=password)
    def drain(stopped=False):
        if stopped and sql("SELECT NOT EXISTS (SELECT FROM pg_stat_activity WHERE datname=current_database() AND usename='taxido_app')") != 't':
            raise Blocked('DB_RUNTIME_CONNECTIONS')
        for table, condition in (
            ('booking', "status IN ('WAITING_PAYMENT','SEARCHING','ASSIGNED','ARRIVED','IN_PROGRESS')"),
            ('gopay_operation', "state IN ('READY','IN_FLIGHT','UNKNOWN','REVIEW')"),
            ('gopay_payment', "disposition='REVIEW' OR provider_state IN ('CREATED','PAYMENT_METHOD_CHOSEN','AUTHORIZED')"),
            ('payment_intent', "mode='GOPAY' AND status IN ('PENDING_AUTHORIZATION','UNKNOWN','AUTHORIZED')"),
        ):
            if sql(f'SELECT NOT EXISTS (SELECT FROM taxido.{table} WHERE {condition})') != 't':
                raise Blocked('DB_UNRESOLVED_WORK')

    def validate_database():
        run('DB_VALIDATE', *maven, '-Dflyway.ignoreMigrationPatterns=', 'flyway:validate',
            env=migration_env, timeout=240)
        if versions() != VERSIONS or not check_database(env):
            raise Blocked(f'DB_V{SCHEMA_VERSION}_RUNTIME')
        print(f'PASS DB_V{SCHEMA_VERSION}_RUNTIME', flush=True)

    return drain, validate_database


def deploy(candidate, expected, work, private, *, preflight_only=False, manifest_sha=None):
    if digest(candidate) != expected:
        raise Blocked('ARTIFACT_HASH')
    manifest_path = CONFIG / 'hosted-release.json'
    if manifest_sha is None and (manifest_path.exists() or manifest_path.is_symlink()):
        raise Blocked('HOST_RELEASE_IDENTITY')
    env_file, auth_file = CONFIG / 'backend.env', CONFIG / 'migration.env'
    if not all(root_private_file(p) for p in (env_file, auth_file)):
        raise Blocked('HOST_PRIVATE_CONFIG')
    env, auth = read_pairs(env_file), read_pairs(auth_file)
    password = auth.get('TAXIDO_DB_MIGRATION_PASSWORD', '')
    if (set(auth) != {'TAXIDO_DB_MIGRATION_PASSWORD'} or len(password) < 24
            or password == env.get('TAXIDO_DB_APP_PASSWORD')
            or any(item['status'] != 'PASS' for item in validate(env, jar=candidate))):
        raise Blocked('HOST_PROVIDER_OFF_PREFLIGHT')

    migrations = work / 'src/main/resources/db/migration'
    migrations.mkdir(parents=True)
    candidate_sql = migration_hashes(candidate, migrations)
    if len(candidate_sql) != SCHEMA_VERSION:
        raise Blocked('ARTIFACT_MIGRATIONS')
    pom_sha = None
    approval = expected
    if manifest_sha is not None:
        recovery_sha, pom_sha = hosted_release(manifest_path, manifest_sha, expected, env, candidate_sql)
        approval = f'{expected} {manifest_sha} {recovery_sha}'
    active, marker, previous = ROOT / 'backend.jar', private / 'deployed.sha256', work / 'previous.jar'
    prior_sha = marker.read_text().strip() if marker.is_file() else ''
    can_rollback = (SHA256.fullmatch(prior_sha) and active.is_file() and digest(active) == prior_sha
                    and migration_hashes(active) == candidate_sql)
    ready = CONFIG / 'deployment.approved'
    if not preflight_only and (not root_private_file(ready) or ready.read_text().strip() != approval):
        raise Blocked('HOST_MAINTENANCE_APPROVAL')
    # Refuse a maintenance stop until the operator has closed ingress and drained this revision.
    drain, validate_database = database(env, password, work, pom_sha=pom_sha)
    drain()
    validate_database()
    if digest(candidate) != expected:
        raise Blocked('ARTIFACT_HASH')
    if preflight_only:
        print('PASS HOST_PREFLIGHT', flush=True)
        return
    ready.unlink()
    run('SERVICE_STOP', 'systemctl', 'stop', SERVICE, timeout=SERVICE_STOP_TIMEOUT)
    drain(stopped=True)
    validate_database()
    if digest(candidate) != expected:
        raise Blocked('ARTIFACT_HASH')

    if can_rollback:
        os.link(active, previous)
    candidate.chmod(0o644)
    os.replace(candidate, active)
    try:
        run('SERVICE_START', 'systemctl', 'start', SERVICE)
        if not healthy():
            raise Blocked('SERVICE_HEALTH')
        marker_next = work / 'deployed.sha256'
        marker_next.write_text(expected + '\n', encoding='ascii')
        os.replace(marker_next, marker)
    except (Blocked, OSError):
        run('SERVICE_STOP', 'systemctl', 'stop', SERVICE, timeout=SERVICE_STOP_TIMEOUT)
        if can_rollback:
            drain(stopped=True)
            validate_database()
            if digest(previous) != prior_sha:
                raise Blocked('ROLLBACK_ARTIFACT_HASH')
            os.replace(previous, active)
            try:
                run('ROLLBACK_START', 'systemctl', 'start', SERVICE)
                if not healthy():
                    raise Blocked('ROLLBACK_HEALTH')
            except Blocked:
                run('ROLLBACK_STOP', 'systemctl', 'stop', SERVICE, timeout=SERVICE_STOP_TIMEOUT)
                raise
            print('PASS COMPATIBLE_JAR_ROLLBACK', flush=True)
        raise
    print(f'PASS STAGING_HEALTH_V{SCHEMA_VERSION}', flush=True)


def main():
    import fcntl

    args = sys.argv[1:]
    preflight_only = args[:1] == ['--preflight']
    if preflight_only:
        args.pop(0)
    manifest_sha = None
    if len(args) == 3 and args[0] == '--hosted-manifest' and SHA256.fullmatch(args[1]):
        manifest_sha = args[1]
        args = args[2:]
    if os.geteuid() != 0 or len(args) != 1 or not SHA256.fullmatch(args[0]):
        raise Blocked('HOST_INVOCATION')
    expected = args[0]
    os.umask(0o077)
    private = ROOT / 'releases'
    private.mkdir(mode=0o700, exist_ok=True)
    if private.is_symlink() or private.stat().st_uid != 0 or private.stat().st_mode & 0o077:
        raise Blocked('HOST_RELEASE_DIRECTORY')
    with (private / 'deploy.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        with tempfile.TemporaryDirectory(prefix='candidate-', dir=private) as directory:
            work = Path(directory)
            candidate = work / 'candidate.jar'
            receive(candidate, expected)
            deploy(candidate, expected, work, private, preflight_only=preflight_only, manifest_sha=manifest_sha)


if __name__ == '__main__':
    try:
        main()
    except (Blocked, OSError, ValueError, InvalidConfig, subprocess.SubprocessError, zipfile.BadZipFile) as failure:
        print('BLOCKED ' + (str(failure) if isinstance(failure, Blocked) else 'LOCAL_DEPLOY_CHECK'), file=sys.stderr)
        sys.exit(1)
