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
VERSIONS = ','.join(map(str, range(1, SCHEMA_VERSION + 1)))
MIGRATION = re.compile(r'BOOT-INF/classes/db/migration/(V[1-9][0-9]*__[A-Za-z0-9_]+\.sql)')
SHA256 = re.compile(r'[a-f0-9]{64}')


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


def database(env, password, work, private):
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

    has_history = table_exists('flyway_schema_history')
    if has_history:
        current = versions().split(',')
        if current != VERSIONS.split(',')[:len(current)]:
            raise Blocked('DB_HISTORY')

    shutil.copyfile(ROOT / 'ops/backend-pom.xml', work / 'pom.xml')
    maven = ['mvn', '-B', '-o', '-q', '-f', str(work / 'pom.xml'), '-P', 'migration',
             '-Dflyway.url=' + url]
    migration_env = dict(os.environ, TAXIDO_DB_MIGRATION_PASSWORD=password)
    if has_history:
        run('DB_PREVALIDATE', *maven, '-Dflyway.ignoreMigrationPatterns=versioned:pending',
            'flyway:validate', env=migration_env, timeout=240)

    def drain(stopped=False):
        if stopped and sql("SELECT NOT EXISTS (SELECT FROM pg_stat_activity WHERE datname=current_database() AND usename='taxido_app')") != 't':
            raise Blocked('DB_RUNTIME_CONNECTIONS')
        for table, condition in (
            ('booking', "status IN ('WAITING_PAYMENT','SEARCHING','ASSIGNED','ARRIVED','IN_PROGRESS')"),
            ('gopay_operation', "state IN ('READY','IN_FLIGHT','UNKNOWN','REVIEW')"),
            ('gopay_payment', "provider_state IN ('CREATED','PAYMENT_METHOD_CHOSEN','AUTHORIZED')"),
        ):
            if table_exists(table) and sql(f'SELECT NOT EXISTS (SELECT FROM taxido.{table} WHERE {condition})') != 't':
                raise Blocked('DB_UNRESOLVED_WORK')

    def migrate():
        backup = Path(tempfile.mkdtemp(prefix='backup-', dir=private)) / 'staging.dump'
        run('DB_BACKUP', 'pg_dump', '--no-password', '-Fc', '-f', str(backup), env=pg, timeout=480)
        run('DB_BACKUP_CHECK', 'pg_restore', '--list', str(backup))
        if not backup.stat().st_size:
            raise Blocked('DB_BACKUP_CHECK')
        backup.with_name(backup.name + '.sha256').write_text(digest(backup) + '\n', encoding='ascii')
        print('PASS DB_BACKUP', flush=True)
        run('DB_MIGRATE', *maven, 'flyway:migrate', 'flyway:validate', env=migration_env, timeout=600)
        if versions() != VERSIONS or not check_database(env):
            raise Blocked(f'DB_V{SCHEMA_VERSION}_RUNTIME')
        print(f'PASS DB_V{SCHEMA_VERSION}_RUNTIME', flush=True)

    return drain, migrate


def deploy(candidate, expected, work, private):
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
    active, marker, previous = ROOT / 'backend.jar', private / 'deployed.sha256', work / 'previous.jar'
    can_rollback = (marker.is_file() and active.is_file() and digest(active) == marker.read_text().strip()
                    and migration_hashes(active) == candidate_sql)
    ready = CONFIG / 'deployment.approved'
    if not root_private_file(ready) or ready.read_text().strip() != expected:
        raise Blocked('HOST_MAINTENANCE_APPROVAL')
    # Refuse a maintenance stop until the operator has closed ingress and drained this revision.
    drain, migrate = database(env, password, work, private)
    drain()
    ready.unlink()
    run('SERVICE_STOP', 'systemctl', 'stop', SERVICE)
    drain(stopped=True)
    migrate()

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
        run('SERVICE_STOP', 'systemctl', 'stop', SERVICE)
        if can_rollback:
            os.replace(previous, active)
            try:
                run('ROLLBACK_START', 'systemctl', 'start', SERVICE)
                if not healthy():
                    raise Blocked('ROLLBACK_HEALTH')
            except Blocked:
                run('ROLLBACK_STOP', 'systemctl', 'stop', SERVICE)
                raise
            print('PASS COMPATIBLE_JAR_ROLLBACK', flush=True)
        raise
    print(f'PASS STAGING_HEALTH_V{SCHEMA_VERSION}', flush=True)


def main():
    import fcntl

    if os.geteuid() != 0 or len(sys.argv) != 2 or not SHA256.fullmatch(sys.argv[1]):
        raise Blocked('HOST_INVOCATION')
    expected = sys.argv[1]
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
            deploy(candidate, expected, work, private)


if __name__ == '__main__':
    try:
        main()
    except (Blocked, OSError, ValueError, InvalidConfig, subprocess.SubprocessError, zipfile.BadZipFile) as failure:
        print('BLOCKED ' + (str(failure) if isinstance(failure, Blocked) else 'LOCAL_DEPLOY_CHECK'), file=sys.stderr)
        sys.exit(1)
