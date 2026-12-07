"""Validate the packaged runtime and bind Flyway resources to the CI source tree."""
from pathlib import Path
import shutil
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "ops" / "staging"))
from candidate import CheckError, git, jar_identity, source_inventory
from candidate_archive import ArchiveError


if __name__ == "__main__":
    source, target = map(Path, sys.argv[1:])
    revision = git("rev-parse", "HEAD").decode("ascii").strip()
    try:
        packaged = jar_identity(source)["migration_inventory"]
    except (ArchiveError, CheckError) as error:
        raise SystemExit(f"Backend package validation failed: {error.code}.") from None
    if packaged != source_inventory(revision):
        raise SystemExit("Packaged Flyway inventory differs from the CI checkout.")
    target.mkdir()
    shutil.copyfile(source, target / "backend.jar")
