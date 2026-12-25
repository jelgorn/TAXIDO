import contextlib
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from uuid import uuid4

import backup_staging as b


def rows(*names):
    lines = ''.join(f'{uuid4()}\tPROFILE\t{name}\t2026-12-25 10:00:00+00\n' for name in names)
    return ('SET client_encoding = \'UTF8\';\n'
            'COPY taxido.driver_registration_file (account_id, kind, file_id, uploaded_at) FROM stdin;\n'
            + lines + '\\.\n')


class BackupStagingTest(unittest.TestCase):
    """The dump is a fake that carries its COPY text; the real tools are exercised in the runbook rehearsal."""

    def setUp(self):
        folder = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.documents, self.output, ca = folder / 'driver-files', folder / 'backups', folder / 'ca.pem'
        self.documents.mkdir()
        self.output.mkdir()
        ca.write_text('synthetic')
        self.env = {'TAXIDO_DRIVER_FILES_DIR': str(self.documents), 'TAXIDO_DB_URL':
                    'jdbc:postgresql://localhost/taxido_staging?sslmode=verify-full&sslrootcert=' + ca.as_posix()}
        self.dumps = 0
        self.references = []
        self.after_dump = lambda: None
        self.enterContext(patch.object(b, 'run', self.run_tool))

    def run_tool(self, code, *command, env=None, timeout=60):
        if command[0] == 'pg_dump':
            self.assertEqual('taxido_migration', env['PGUSER'])
            self.assertNotIn(env['PGPASSWORD'], ' '.join(command))
            target = next(part for part in command if part.startswith('--file='))[7:]
            Path(target).write_text(rows(*self.references), encoding='utf-8')
            self.dumps += 1
            self.after_dump()
            return ''
        return Path(command[-1]).read_text(encoding='utf-8').strip()

    def document(self, content='synthetic'):
        name = str(uuid4())
        (self.documents / name).write_text(content)
        return name

    def backup(self):
        return b.backup(self.env, 'synthetic-password', self.output)

    def test_only_referenced_documents_are_kept_and_later_damage_is_detected(self):
        self.references = [self.document('front'), self.document('back')]
        self.document('orphan')
        (self.documents / f'{uuid4()}.part').write_text('interrupted')
        target, complete = self.backup()
        self.assertTrue(complete)
        self.assertEqual([target], list(self.output.iterdir()))
        self.assertEqual(set(self.references), {p.name for p in (target / 'driver-files').iterdir()})
        self.assertTrue(b.verify(target))
        (target / 'driver-files' / self.references[0]).write_text('changed')
        with self.assertRaisesRegex(b.Blocked, 'BACKUP_DOCUMENT_HASH'):
            b.verify(target)
        (target / 'driver-files' / self.references[0]).write_text('front')
        (target / 'database.dump').write_text(rows(self.references[0]))
        with self.assertRaisesRegex(b.Blocked, 'BACKUP_DATABASE_HASH'):
            b.verify(target)

    def test_a_document_replaced_after_the_dump_repeats_the_whole_backup(self):
        old = self.document('old')
        self.references = [old]

        def replace():
            (self.documents / old).unlink(missing_ok=True)
            self.references = [self.document('new')]
            self.after_dump = lambda: None

        self.after_dump = replace
        target, complete = self.backup()
        self.assertTrue(complete)
        self.assertEqual(2, self.dumps)
        self.assertEqual(self.references, [p.name for p in (target / 'driver-files').iterdir()])

    def test_a_lost_document_does_not_cost_the_database_backup_but_is_reported(self):
        lost = str(uuid4())
        self.references = [self.document(), lost]
        target, complete = self.backup()
        self.assertFalse(complete)
        self.assertEqual(b.ATTEMPTS, self.dumps)
        self.assertEqual([lost], json.loads((target / 'manifest.json').read_text())['missing_driver_files'])
        output = io.StringIO()
        with patch('sys.argv', ['backup', '--verify', str(target)]), contextlib.redirect_stdout(output):
            self.assertEqual(3, b.main())
        self.assertEqual('WARNING BACKUP_MISSING_DOCUMENTS documents=1\n', output.getvalue())

    def test_a_failed_or_unreadable_dump_keeps_nothing(self):
        def fail():
            raise b.Blocked('DUMP')
        self.after_dump = fail
        with self.assertRaisesRegex(b.Blocked, 'DUMP'):
            self.backup()
        self.after_dump = lambda: None
        with patch(__name__ + '.rows', return_value='-- no table\n'), self.assertRaisesRegex(b.Blocked, 'DUMP_REFERENCES'):
            self.backup()
        self.assertEqual([], list(self.output.iterdir()))

    @unittest.skipIf(os.name == 'nt', 'POSIX links')
    def test_a_link_planted_in_the_document_directory_is_not_followed(self):
        name = str(uuid4())
        secret = self.output.parent / 'secret'
        secret.write_text('root only')
        (self.documents / name).symlink_to(secret)
        self.references = [name]
        with self.assertRaises(OSError):
            self.backup()
        self.assertEqual([], list(self.output.iterdir()))


if __name__ == '__main__':
    unittest.main()
