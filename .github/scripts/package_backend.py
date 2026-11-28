"""Validate the same packaged migration/provider boundary as the staging preflight."""
from pathlib import Path
import shutil
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "ops" / "staging"))
from preflight import packaged_jar_valid


if __name__ == "__main__":
    source, target = map(Path, sys.argv[1:])
    if not packaged_jar_valid(source):
        raise SystemExit("Expected a packaged runtime JAR with exactly Flyway V1–V47.")
    target.mkdir()
    shutil.copyfile(source, target / "backend.jar")
