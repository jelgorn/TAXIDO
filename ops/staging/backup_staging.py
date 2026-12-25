#!/usr/bin/python3
"""Back up the staging database together with the driver documents it refers to.

Runs as root on the staging host; the backend keeps running. The dump is one database snapshot, so it is
taken first and only the documents named in it are copied. A document replaced in between is already gone;
the whole backup is then repeated. Output names only check codes and counts, never values or file names.

  backup_staging.py --output /var/backups/taxido-staging    create TIMESTAMP/{database.dump,driver-files/,manifest.json}
  backup_staging.py --verify /var/backups/taxido-staging/TIMESTAMP

Exit 0: complete. Exit 3: kept, but some referenced documents do not exist. Exit 1: nothing was kept.
The result holds personal data: move it to the encrypted backup storage of the runbook.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import sys
import tempfile
from uuid import UUID

from deploy_backend import CONFIG, Blocked, digest, root_private_file, run
from preflight import SCHEMA_VERSION, InvalidConfig, jdbc_parts, read_pairs

ATTEMPTS = 3
TIMEOUT = 3600


def connection(env, password):
    endpoint, query = jdbc_parts(env['TAXIDO_DB_URL'])
    pg = {k: v for k, v in os.environ.items() if not k.startswith('PG')}
    pg.update(PGHOST=endpoint.hostname, PGPORT=str(endpoint.port or 5432), PGDATABASE=endpoint.path[1:],
              PGUSER='taxido_migration', PGPASSWORD=password, PGSSLMODE='verify-full',
              PGSSLROOTCERT=query['sslrootcert'][0], PGCONNECT_TIMEOUT='5')
    return pg


def referenced_files(dump):
    """The document names in the dump itself, not in the database that has moved on since."""
    lines = iter(run('DUMP_READ', 'pg_restore', '--data-only', '--schema=taxido', '--table=driver_registration_file',
                     '--file=-', str(dump), timeout=TIMEOUT).splitlines())
    for line in lines:
        if match := re.fullmatch(r'COPY taxido\.driver_registration_file \((.+)\) FROM stdin;', line):
            column = match[1].split(', ').index('file_id')
            names = set()
            for row in lines:
                if row == r'\.':
                    return names
                names.add(str(UUID(row.split('\t')[column])))
    raise Blocked('DUMP_REFERENCES')


def copy_document(source, target):
    """False when the document no longer exists. The backend account must not lead root to another file."""
    try:
        descriptor = os.open(source, os.O_RDONLY | getattr(os, 'O_NOFOLLOW', 0) | getattr(os, 'O_NONBLOCK', 0)
                             | getattr(os, 'O_BINARY', 0))
    except FileNotFoundError:
        return False
    with open(descriptor, 'rb') as reader:
        if not stat.S_ISREG(os.fstat(descriptor).st_mode):
            raise Blocked('DOCUMENT_TYPE')
        with target.open('xb') as writer:
            shutil.copyfileobj(reader, writer)
            writer.flush()
            os.fsync(writer.fileno())
    return True


def verify(folder):
    """Checks the stored bytes against the manifest and the manifest against the dump; returns completeness."""
    manifest = json.loads((folder / 'manifest.json').read_text(encoding='utf-8'))
    files, missing = manifest['driver_files'], set(manifest['missing_driver_files'])
    if digest(folder / 'database.dump') != manifest['database_sha256']:
        raise Blocked('BACKUP_DATABASE_HASH')
    if {p.name for p in (folder / 'driver-files').iterdir()} != set(files) or any(
            digest(folder / 'driver-files' / name) != sha for name, sha in files.items()):
        raise Blocked('BACKUP_DOCUMENT_HASH')
    if referenced_files(folder / 'database.dump') != set(files) | missing:
        raise Blocked('BACKUP_REFERENCES')
    return not missing


def backup(env, password, output):
    documents = Path(env['TAXIDO_DRIVER_FILES_DIR'])
    pg = connection(env, password)
    with tempfile.TemporaryDirectory(prefix='.partial-', dir=output) as scratch:
        for attempt in range(ATTEMPTS):
            work = Path(scratch) / str(attempt)
            (work / 'driver-files').mkdir(parents=True)
            started = datetime.now(timezone.utc)
            dump = work / 'database.dump'
            run('DUMP', 'pg_dump', '--no-password', '--format=custom', '--file=' + str(dump), env=pg, timeout=TIMEOUT)
            missing = [name for name in sorted(referenced_files(dump))
                       if not copy_document(documents / name, work / 'driver-files' / name)]
            if not missing:
                break
            if attempt < ATTEMPTS - 1:
                shutil.rmtree(work)
        (work / 'manifest.json').write_text(json.dumps({
            'created_at': started.isoformat(timespec='seconds'), 'schema_version': SCHEMA_VERSION,
            'database_sha256': digest(dump),
            'driver_files': {p.name: digest(p) for p in sorted((work / 'driver-files').iterdir())},
            'missing_driver_files': missing}, indent=2), encoding='utf-8')
        complete = verify(work)
        target = output / started.strftime('%Y%m%dT%H%M%SZ')
        os.rename(work, target)
    return target, complete


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    action = parser.add_mutually_exclusive_group(required=True)
    action.add_argument('--output', type=Path, help='Existing root-only directory')
    action.add_argument('--verify', type=Path, help='One finished backup')
    args = parser.parse_args()
    os.umask(0o077)
    if args.verify:
        complete, folder = verify(args.verify), args.verify
    else:
        env_file, auth_file = CONFIG / 'backend.env', CONFIG / 'migration.env'
        status = args.output.lstat()
        if (os.geteuid() != 0 or not stat.S_ISDIR(status.st_mode) or status.st_uid != 0 or status.st_mode & 0o077
                or not all(root_private_file(p) for p in (env_file, auth_file))):
            raise Blocked('HOST_PRIVATE_CONFIG')
        folder, complete = backup(read_pairs(env_file), read_pairs(auth_file)['TAXIDO_DB_MIGRATION_PASSWORD'], args.output)
    count = len(list((folder / 'driver-files').iterdir()))
    print(f"{'PASS BACKUP_COMPLETE' if complete else 'WARNING BACKUP_MISSING_DOCUMENTS'} documents={count}")
    return 0 if complete else 3


if __name__ == '__main__':
    try:
        sys.exit(main())
    except (Blocked, OSError, ValueError, KeyError, InvalidConfig) as failure:
        print('BLOCKED ' + (str(failure) if isinstance(failure, Blocked) else 'LOCAL_BACKUP_CHECK'), file=sys.stderr)
        sys.exit(1)
