"""Select PR checks without suppressing the required workflow status."""
import os
import subprocess
from fnmatch import fnmatchcase


CHECKS = ("backend", "web", "customer", "driver", "infra")

# Versioned dependency manifest. First match wins. Unlisted paths require every lane.
RULES = (
    (("README.md", "AGENTS.md", "backend/README.md"), ()),
    (("docs/*.sql", "docs/*.py", "docs/*.sh", "docs/*.ps1"), CHECKS),
    (("docs/*.md",), ()),
    (("backend/src/test/java/*.java", "backend/src/test/resources/application-test.yaml",
      "backend/src/test/resources/META-INF/services/*"), ("backend",)),
    (("backend/src/main/resources/db/migration/*", "contracts/*", "backend/*"), CHECKS),
    (("web/*",), ("web",)),
    (("mobile/customer-android/*",), ("customer",)),
    (("mobile/driver-android/*",), ("driver",)),
    (("ops/staging/preflight.py",), ("backend", "infra")),  # JAR packaging imports preflight.
    (("ops/staging/nginx-*.conf*", "ops/staging/test_*.py", "ops/staging/deploy_backend.py",
      "ops/staging/candidate_osrm.py", "ops/staging/fixtures/osrm-a3.osm",
      "ops/staging/gopay05b_closed_ingress.py", "ops/staging/candidate_diagnostics.py", "ops/staging/Run-GoPaySandboxTunnel.ps1",
      ".github/workflows/staging-deploy.yml"), ("infra",)),
    ((".github/*", "ops/*"), CHECKS),
)


def select(paths):
    selected = set()
    for path in paths:
        for patterns, lanes in RULES:
            if any(fnmatchcase(path, pattern) for pattern in patterns):
                selected.update(lanes)
                break
        else:
            selected.update(CHECKS)
    return selected


if __name__ == "__main__":
    if os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch":
        chosen = set(CHECKS)
    else:
        paths = subprocess.check_output(
            ["git", "diff", "--name-only", "--no-renames", "-z",
             os.environ["PR_BASE_SHA"] + "..." + os.environ["PR_HEAD_SHA"], "--"]
        )
        chosen = select(os.fsdecode(path) for path in paths.split(b"\0") if path)
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        for check in CHECKS:
            print(f"{check}={str(check in chosen).lower()}", file=output)
