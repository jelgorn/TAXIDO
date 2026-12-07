"""Validate the packaged runtime and bind Flyway resources to the CI source tree."""
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "ops" / "staging"))
from candidate import CheckError, git, jar_identity, source_inventory
import candidate_archive as archives


def package(source, target):
    revision = git("rev-parse", "HEAD").decode("ascii").strip()
    flags = os.O_RDONLY | getattr(os, "O_NONBLOCK", 0) | getattr(os, "O_BINARY", 0)
    with tempfile.TemporaryDirectory(prefix=".backend-package-", dir=target.parent) as work:
        staged = Path(work) / "backend.jar"
        with os.fdopen(os.open(source, flags), "rb") as stream:
            info = os.fstat(stream.fileno())
            archives.require(stat.S_ISREG(info.st_mode))
            archives.limit(info.st_size, archives.ZIP_INPUT)
            with staged.open("xb") as output:
                archives.copy(stream, output.write, archives.ZIP_INPUT, info.st_size)
        if jar_identity(staged)["migration_inventory"] != source_inventory(revision):
            raise CheckError("PACKAGED_FLYWAY_INVENTORY")

        try:
            target.mkdir()
        except FileExistsError:
            raise CheckError("PACKAGE_TARGET_EXISTS") from None
        try:
            # The staging directory is on the same filesystem. Link without replacing an existing file.
            os.link(staged, target / "backend.jar")
        except OSError:
            target.rmdir()
            raise


if __name__ == "__main__":
    try:
        source, target = map(Path, sys.argv[1:])
        package(source, target)
    except (archives.ArchiveError, CheckError) as error:
        raise SystemExit(f"Backend package validation failed: {error.code}.") from None
    except (OSError, ValueError, subprocess.SubprocessError):
        raise SystemExit("Backend package validation failed: PACKAGE_INPUT_OR_TOOL.") from None
