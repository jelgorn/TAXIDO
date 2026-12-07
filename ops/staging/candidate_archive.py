"""Validate candidate archives without extracting member paths."""
from contextlib import contextmanager
import gzip
import io
import os
import re
import stat
import tarfile
import tempfile
import unicodedata
import zipfile
import zlib

MIB = 1024 * 1024
ZIP_INPUT = 128 * MIB
ZIP_DIRECTORY = 2 * MIB
ZIP_ENTRIES = 8192
ZIP_MEMBER = 96 * MIB
ZIP_TOTAL = 256 * MIB
WEB_INPUT = 32 * MIB
WEB_STREAM = 64 * MIB
WEB_ENTRIES = 4096
WEB_MEMBER = 16 * MIB
WEB_TOTAL = 48 * MIB
METADATA = MIB
RECEIPT = 16 * 1024
CHUNK = 64 * 1024
DOS_SPECIAL_ATTRIBUTES = 0x08 | 0x40 | 0x400  # volume label, device, reparse point

WINDOWS_DEVICE = re.compile(r"(?:CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|COM[1-9¹²³]|LPT[1-9¹²³])", re.I)
UNSAFE_CHARS = re.compile(r'[\x00-\x1f\x7f\\:<>|?*"]')


class ArchiveError(Exception):
    def __init__(self, code="ARCHIVE_INVALID"):
        self.code = code


def require(condition):
    if not condition:
        raise ArchiveError()


def limit(size, maximum):
    if size > maximum:
        raise ArchiveError("ARCHIVE_LIMIT")


def copy(source, write, maximum, expected=None):
    """Bound the bytes actually emitted by the reader, even without metadata."""
    count = 0
    while chunk := source.read(min(CHUNK, maximum - count + 1)):
        count += len(chunk)
        limit(count, maximum)
        if write is not None:
            write(chunk)
    if expected is not None:
        require(count == expected)


def read(source, expected, maximum=METADATA):
    with source, io.BytesIO() as data:
        limit(expected, maximum)
        copy(source, data.write, maximum, expected)
        return data.getvalue()


def inventory(entries, count_limit, member_limit, total_limit):
    files, paths, explicit = {}, {}, set()
    total = 0
    for count, (name, size, directory, entry) in enumerate(entries, 1):
        limit(count, count_limit)
        limit(size, member_limit)
        total += size
        limit(total, total_limit)
        require(size >= 0 and (not directory or size == 0))
        parts = name.split("/")
        require(len(parts) <= 64 and len(name) <= 1024 and all(
            part and part not in {".", ".."} and not part.endswith((".", " "))
            and not UNSAFE_CHARS.search(part)
            and not WINDOWS_DEVICE.fullmatch(part.split(".", 1)[0].rstrip(" "))
            for part in parts))
        for index in range(1, len(parts) + 1):
            spelling = "/".join(parts[:index])
            normalized = unicodedata.normalize("NFC", unicodedata.normalize("NFC", spelling).casefold())
            identity = (spelling, directory or index < len(parts))
            require(paths.setdefault(normalized, identity) == identity)
        require(normalized not in explicit)
        explicit.add(normalized)
        if not directory:
            files[name] = entry
    return files


def zip_entries(archive):
    for item in archive.infolist():
        mode = stat.S_IFMT(item.external_attr >> 16)
        directory = item.is_dir()
        require(item.orig_filename == item.filename and not item.flag_bits & 1
                and mode in (0, stat.S_IFDIR if directory else stat.S_IFREG)
                and (directory or not item.external_attr & 0x10)
                and not item.external_attr & DOS_SPECIAL_ATTRIBUTES
                and item.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED))
        yield item.filename.removesuffix("/") if directory else item.filename, item.file_size, directory, item


@contextmanager
def checked_zip(stream, count_limit=ZIP_ENTRIES):
    try:
        size = os.fstat(stream.fileno()).st_size
        limit(size, ZIP_INPUT)
        # Use the same ZIP/ZIP64 footer reader as ZipFile before it allocates the directory.
        footer = zipfile._EndRecData(stream)
        require(footer and footer[1] == footer[2] == 0
                and footer[3] == footer[4] and len(footer[8]) == footer[7])
        limit(footer[4], count_limit)
        limit(footer[5], ZIP_DIRECTORY)
        with zipfile.ZipFile(stream) as archive:
            require(len(archive.infolist()) == footer[4])
            yield archive, inventory(zip_entries(archive), count_limit, ZIP_MEMBER, ZIP_TOTAL)
    except (zipfile.BadZipFile, EOFError, NotImplementedError, RuntimeError, zlib.error):
        raise ArchiveError() from None


def check_zip_content(archive):
    for item in archive.infolist():
        with archive.open(item) as source:
            copy(source, None, item.file_size, item.file_size)


def tar_entries(archive):
    for item in archive:
        require(item.type in {tarfile.REGTYPE, tarfile.AREGTYPE, tarfile.DIRTYPE} and not item.sparse)
        yield item.name, item.size, item.isdir(), item


@contextmanager
def checked_web(path):
    try:
        with path.open("rb") as stream, tempfile.TemporaryFile() as raw:
            limit(os.fstat(stream.fileno()).st_size, WEB_INPUT)
            # Bound the decompressed TAR, including headers and PAX records, before tarfile parses it.
            with gzip.GzipFile(fileobj=stream) as compressed:
                copy(compressed, raw.write, WEB_STREAM)
            raw.seek(0)
            with tarfile.open(fileobj=raw, mode="r:") as archive:
                files = inventory(tar_entries(archive), WEB_ENTRIES, WEB_MEMBER, WEB_TOTAL)
                raw.seek(archive.offset)
                require(raw.read(1024) == bytes(1024))
                while padding := raw.read(CHUNK):
                    require(not any(padding))
                yield archive, files
    except (tarfile.TarError, gzip.BadGzipFile, EOFError, zlib.error, OverflowError, RecursionError):
        raise ArchiveError() from None
