"""Exercise the inventory with psql against the two DB gate-owned containers."""
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
from threading import Timer


INVENTORY = Path(__file__).with_name('db-inventory.sql')
ANCHOR = 'taxido_inventory_anchor'
PARENT = 'inventory_parent'
MEMBER = 'inventory_member'
GRANTOR = 'inventory_grantor'
PASSWORD = secrets.token_hex(24)
EXPECTED_EDGES = {
    (PARENT, ANCHOR, 'test_bootstrap', False, False, False),
    (ANCHOR, MEMBER, 'test_bootstrap', False, True, False),
    (PARENT, GRANTOR, 'test_bootstrap', True, False, False),
    (PARENT, MEMBER, GRANTOR, False, False, True),
}


def require_owned_pair(source, target):
    match = re.fullmatch(r'taxido-d2-([0-9a-f]{32})-source', source)
    if not match or target != f'taxido-d2-{match[1]}-inventory':
        raise ValueError('Expected the disposable DB gate container pair')
    labels = subprocess.check_output(
        ['docker', 'inspect', '--format', '{{ index .Config.Labels "taxido.db66" }}', source, target],
        text=True, timeout=15,
    )
    if labels.splitlines() != [match[1], match[1]]:
        raise ValueError('Disposable DB gate container labels do not match')


def psql(container, admin=False):
    user = 'test_bootstrap' if admin else 'taxido_migration'
    password = 'D2_TEST_BOOTSTRAP_PASSWORD' if admin else 'D2_TEST_MIGRATION_PASSWORD'
    command = [
        'docker', 'exec', '-i', '-e', 'PGPASSWORD', '-e', 'PGSSLMODE=verify-full',
        '-e', 'PGSSLROOTCERT=/tls/cert.pem', '-e', 'PGCONNECT_TIMEOUT=5',
        container, 'psql', '-XqAt', '-F', '\t', '-v', 'ON_ERROR_STOP=1', '--no-password',
        '-h', '127.0.0.1', '-d', 'taxido_d2_staging', '-U', user, '-f', '-',
    ]
    return command, dict(os.environ, PGPASSWORD=os.environ[password])


def execute(container, sql, admin=False, check=True):
    command, env = psql(container, admin)
    return subprocess.run(command, input=sql, env=env, capture_output=True, text=True,
                          encoding='utf-8', timeout=20, check=check)


def provision(container):
    execute(container, f'''
        CREATE ROLE {ANCHOR} NOLOGIN;
        CREATE ROLE {PARENT} NOLOGIN;
        CREATE ROLE {MEMBER} LOGIN NOINHERIT CONNECTION LIMIT 7 PASSWORD '{PASSWORD}';
        CREATE ROLE {GRANTOR} NOLOGIN;
        CREATE ROLE inventory_unrelated NOLOGIN;
        GRANT {PARENT} TO {ANCHOR} WITH ADMIN FALSE, INHERIT FALSE, SET FALSE;
        GRANT {ANCHOR} TO {MEMBER} WITH ADMIN FALSE, INHERIT TRUE, SET FALSE;
        GRANT {PARENT} TO {GRANTOR} WITH ADMIN TRUE, INHERIT FALSE, SET FALSE;
        GRANT {PARENT} TO {MEMBER} WITH ADMIN FALSE, INHERIT FALSE, SET TRUE GRANTED BY {GRANTOR};
    ''', admin=True)


def role_lines(output):
    return [line for line in output.splitlines() if line.startswith(('role\t', 'membership\t'))]


def role_graph(lines):
    roles, memberships = {}, []
    for line in lines:
        kind, payload = line.split('\t', 1)
        record = json.loads(payload)
        if kind == 'role':
            roles[record['name']] = record
        else:
            memberships.append(record)
    return roles, memberships


def dangling_roles(lines):
    roles, memberships = role_graph(lines)
    return {edge[field] for edge in memberships for field in ('granted_role', 'member_role', 'grantor')
            if edge[field] not in roles}


def rename_during_inventory(container, inventory, role):
    # The first \gset executes the inventory's first SELECT and pins its transaction snapshot.
    prefix, boundary, suffix = inventory.partition('\\gset\n')
    assert boundary, 'Expected inventory snapshot boundary'
    renamed = role + '_renamed'
    command, env = psql(container)
    with subprocess.Popen(command, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, text=True, encoding='utf-8') as session:
        watchdog = Timer(25, session.kill)
        watchdog.start()
        try:
            session.stdin.write(prefix + boundary + '''
                SELECT current_setting('transaction_isolation') || ':' ||
                       current_setting('transaction_read_only') || ':' || :'tls';
            ''')
            session.stdin.flush()
            assert session.stdout.readline().strip() == 'repeatable read:on:t', 'Snapshot handshake failed'
            execute(container, f'BEGIN; ALTER ROLE {role} RENAME TO {renamed}; COMMIT;', admin=True)
            try:
                # The remaining statements run only after the rename has committed on connection B.
                output, _ = session.communicate(suffix, timeout=20)
                assert session.returncode == 0, 'Concurrent inventory SQL failed'
            finally:
                execute(container, f'ALTER ROLE {renamed} RENAME TO {role};', admin=True)
        finally:
            watchdog.cancel()
            if session.poll() is None:
                session.kill()
    return role_lines(output)


def verify(source, target):
    require_owned_pair(source, target)
    inventory = INVENTORY.read_text(encoding='utf-8')
    execute(target, 'CREATE ROLE inventory_oid_padding NOLOGIN;', admin=True)
    for container in (source, target):
        provision(container)

    baseline = role_lines(execute(source, inventory).stdout)
    roles, memberships = role_graph(baseline)
    assert not dangling_roles(baseline)
    assert baseline and baseline == sorted(baseline)
    assert baseline == role_lines(execute(source, inventory).stdout)
    actual_edges = {
        tuple(edge[key] for key in ('granted_role', 'member_role', 'grantor', 'admin_option',
                                    'inherit_option', 'set_option'))
        for edge in memberships if edge['granted_role'] in {PARENT, ANCHOR}
    }
    assert actual_edges == EXPECTED_EDGES
    assert {PARENT, MEMBER, GRANTOR, ANCHOR} <= roles.keys()
    assert 'inventory_unrelated' not in roles and 'inventory_oid_padding' not in roles
    assert roles[MEMBER]['login'] and not roles[MEMBER]['inherit'] and roles[MEMBER]['connection_limit'] == 7
    print('D2_INVENTORY=SNAP01,SNAP05,SNAP06,SNAP07 PASS', flush=True)

    failures = []
    for case, role in (('SNAP02', MEMBER), ('SNAP03', PARENT), ('SNAP04', GRANTOR)):
        concurrent = rename_during_inventory(source, inventory, role)
        if concurrent != baseline:
            failures.append(case)
            print(f'D2_INVENTORY={case} FAIL dangling={sorted(dangling_roles(concurrent))}', flush=True)
        else:
            print(f'D2_INVENTORY={case} PASS', flush=True)
    assert not failures, f'Concurrent inventory differs from its pinned snapshot: {", ".join(failures)}'
    print('D2_INVENTORY=SNAP11 PASS (read-only TLS snapshot)', flush=True)

    lookup = f"SELECT oid FROM pg_catalog.pg_roles WHERE rolname='{MEMBER}';"
    assert execute(source, lookup).stdout != execute(target, lookup).stdout
    assert baseline == role_lines(execute(target, inventory).stdout)
    print('D2_INVENTORY=SNAP08 PASS', flush=True)
    execute(target, f'GRANT {PARENT} TO {MEMBER} WITH SET FALSE GRANTED BY {GRANTOR};', admin=True)
    target_roles, target_memberships = role_graph(role_lines(execute(target, inventory).stdout))
    changed_edge = {key: value for key, value in zip(
        ('granted_role', 'member_role', 'grantor', 'admin_option', 'inherit_option', 'set_option'),
        (PARENT, MEMBER, GRANTOR, False, False, True),
    )}
    assert target_roles == roles and len(target_memberships) == len(memberships)
    target_memberships.remove(changed_edge | {'set_option': False})
    memberships.remove(changed_edge)
    assert target_memberships == memberships
    print('D2_INVENTORY=SNAP09 PASS', flush=True)

    # Inject a missing lookup row into the catalog projection while preserving the membership edge.
    projection = 'FROM pg_catalog.pg_roles\n), role_scope'
    assert inventory.count(projection) == 1
    broken = inventory.replace(projection, f"FROM pg_catalog.pg_roles WHERE rolname <> '{PARENT}'\n), role_scope")
    rejected = execute(source, broken, check=False)
    assert rejected.returncode and 'unresolved membership reference' in rejected.stderr
    assert not role_lines(rejected.stdout)
    print('D2_INVENTORY=SNAP10 PASS', flush=True)

    raw_hash = execute(source, f"SELECT rolpassword FROM pg_authid WHERE rolname='{MEMBER}';", admin=True).stdout.strip()
    assert raw_hash.startswith('SCRAM-SHA-256$')
    full_output = execute(source, inventory).stdout
    assert PASSWORD not in full_output and raw_hash not in full_output and 'rolpassword' not in full_output
    assert all(set(role) == {'name', 'login', 'inherit', 'superuser', 'createdb', 'createrole',
                             'replication', 'bypassrls', 'connection_limit'} for role in roles.values())
    print('D2_INVENTORY=SNAP12 PASS', flush=True)
    print('D2_STAGE=ROLE_INVENTORY_PASS', flush=True)


if __name__ == '__main__':
    verify(*sys.argv[1:])
