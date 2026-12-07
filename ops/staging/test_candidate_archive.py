import gzip
import io
from pathlib import Path
import tarfile
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import zipfile

import candidate_archive as archive


class ArchiveTest(unittest.TestCase):
    def rejected(self, operation, code="ARCHIVE_INVALID"):
        with self.assertRaises(archive.ArchiveError) as failure:
            operation()
        self.assertEqual(code, failure.exception.code)

    def entry(self, name, size=1, directory=False):
        return name, size, directory, None

    def inventory(self, *entries):
        return archive.inventory(entries, 2, 5, 8)

    def test_ARC02_ARC03_ambiguous_relative_and_absolute_names(self):
        for name in ("part//file", "./file", "trailing./file", "CON.txt", "/root", "C:/file"):
            with self.subTest(name=name):
                self.rejected(lambda: self.inventory(self.entry(name)))

    def test_ARC04_ARC05_duplicate_case_unicode_and_parent_collisions(self):
        for names in (("app.txt", "app.txt"), ("A/file", "a/other"), ("café", "cafe\u0301"), ("file", "file/child")):
            with self.subTest(names=names):
                self.rejected(lambda: self.inventory(*(self.entry(name) for name in names)))

    def test_ARC06_only_regular_files_and_directories_are_allowed(self):
        for kind in (tarfile.SYMTYPE, tarfile.LNKTYPE, tarfile.FIFOTYPE, tarfile.CHRTYPE):
            entry = tarfile.TarInfo("fixture")
            entry.type = kind
            with self.subTest(kind=kind):
                self.rejected(lambda: list(archive.tar_entries([entry])))
        item = zipfile.ZipInfo("fixture")
        listing = SimpleNamespace(infolist=lambda: [item])
        for attributes in (0o120777 << 16, 0x400):
            item.external_attr = attributes
            with self.subTest(attributes=attributes):
                self.rejected(lambda: list(archive.zip_entries(listing)))

    def test_ARC08_ARC09_ARC10_limits_precede_member_reads(self):
        for entries in [(self.entry("a"), self.entry("b"), self.entry("c")),
                        (self.entry("a", 6),), (self.entry("a", 4), self.entry("b", 5))]:
            with self.subTest(entries=entries):
                self.rejected(lambda: self.inventory(*entries), "ARCHIVE_LIMIT")

    def test_ARC11_metadata_is_bounded_even_when_reader_emits_more(self):
        self.rejected(lambda: archive.read(io.BytesIO(b"abcd"), 4, 3), "ARCHIVE_LIMIT")
        self.rejected(lambda: archive.read(io.BytesIO(b"abcd"), 3, 3), "ARCHIVE_LIMIT")

    def test_ARC12_ARC13_container_truncation_and_stream_limits(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "fixture.tar.gz"
            with tarfile.open(path, "w:gz") as output:
                item = tarfile.TarInfo("regular.txt")
                item.size = 3
                output.addfile(item, io.BytesIO(b"abc"))
            with archive.checked_web(path) as (_, files):
                self.assertEqual({"regular.txt"}, set(files))
            with patch.object(archive, "WEB_STREAM", 1024):
                self.rejected(lambda: self.read_web(path), "ARCHIVE_LIMIT")
            with patch.object(archive, "WEB_INPUT", 1):
                self.rejected(lambda: self.read_web(path), "ARCHIVE_LIMIT")
            data = path.read_bytes()
            path.write_bytes(data[:-2])
            self.rejected(lambda: self.read_web(path))
            path.write_bytes(gzip.compress(gzip.decompress(data)[:1024]))
            self.rejected(lambda: self.read_web(path))
            with path.open("rb") as stream:
                self.rejected(lambda: self.read_zip(stream))
            with zipfile.ZipFile(path, "w") as valid:
                valid.writestr("a", b"fixture")
                valid.writestr("b", b"fixture")
            with path.open("rb") as stream:
                self.rejected(lambda: self.read_zip(stream, count_limit=1), "ARCHIVE_LIMIT")
            with path.open("rb") as stream, patch.object(archive, "ZIP_INPUT", 1):
                self.rejected(lambda: self.read_zip(stream), "ARCHIVE_LIMIT")

    def test_ARC13_copy_limits_bytes_written_and_requires_complete_content(self):
        target = io.BytesIO()
        self.rejected(lambda: archive.copy(io.BytesIO(b"abcde"), target.write, 4), "ARCHIVE_LIMIT")
        self.assertLessEqual(len(target.getvalue()), 4)
        self.rejected(lambda: archive.copy(io.BytesIO(b"ab"), None, 4, expected=3))

    def read_web(self, path):
        with archive.checked_web(path):
            pass

    def read_zip(self, stream, **options):
        with archive.checked_zip(stream, **options):
            pass
