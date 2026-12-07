"""Verify an external file on the same descriptor used to read it."""
from contextlib import contextmanager
import os
from pathlib import Path
import stat


class PrivateFileError(Exception):
    def __init__(self, status):
        self.status = status


@contextmanager
def open_private(path, repo):
    fd = None
    try:
        supplied = Path(path)
        if os.name == "nt" and (str(supplied).startswith("\\\\") or supplied.drive and not supplied.is_absolute()
                                or supplied.root and not supplied.drive or ":" in str(supplied)[len(supplied.drive):]):
            raise PrivateFileError("BLOCKED")
        file = supplied.resolve(strict=True)
        root = repo.resolve()
        if file.is_relative_to(root) or (os.name == "nt" and str(file).startswith("\\\\")):
            raise PrivateFileError("BLOCKED")
        original = file.stat()
        if not stat.S_ISREG(original.st_mode):
            raise PrivateFileError("BLOCKED")
        fd = os.open(file, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0))
        opened = os.fstat(fd)
        if not stat.S_ISREG(opened.st_mode) or opened.st_nlink != 1:
            raise PrivateFileError("BLOCKED")
        if not os.path.samestat(original, opened) or supplied.resolve(strict=True) != file:
            raise PrivateFileError("NOT_VERIFIED")
        if any(parent.samefile(root) for parent in file.parents):
            raise PrivateFileError("BLOCKED")
        if os.name == "nt":
            from windows_private_acl import verify_acl
            verify_acl(fd, file)
        elif opened.st_uid != os.geteuid() or opened.st_mode & 0o077:
            raise PrivateFileError("BLOCKED")
        stream = os.fdopen(fd, "r", encoding="utf-8-sig")
        fd = None
    except (FileNotFoundError, NotADirectoryError, ValueError):
        raise PrivateFileError("BLOCKED") from None
    except (OSError, RuntimeError, ImportError, AttributeError):
        raise PrivateFileError("NOT_VERIFIED") from None
    finally:
        if fd is not None:
            os.close(fd)
    with stream:
        yield stream
