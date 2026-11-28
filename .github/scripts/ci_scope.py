"""Select PR checks without suppressing the required workflow status."""
import os
import subprocess


CHECKS = ("backend", "web", "customer", "driver")


def select(paths):
    selected = set()
    for path in paths:
        if path.startswith(("backend/", "docs/migration/")):
            selected.update(("backend", "web", "customer", "driver"))
        elif path.startswith("web/"):
            selected.add("web")
        elif path.startswith("mobile/customer-android/"):
            selected.add("customer")
        elif path.startswith("mobile/driver-android/"):
            selected.add("driver")
        elif path.startswith("docs/") or path in {"README.md", "AGENTS.md"}:
            continue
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
