import unittest

from ci_scope import CHECKS, select


class ScopeTest(unittest.TestCase):
    def test_docs_keep_only_the_aggregate(self):
        self.assertEqual(select(["docs/STATUS.md", "AGENTS.md"]), set())

    def test_independent_clients(self):
        self.assertEqual(select(["web/package-lock.json"]), {"web"})
        self.assertEqual(select(["mobile/customer-android/app/src/main.kt"]), {"customer"})
        self.assertEqual(select(["mobile/driver-android/app/src/main.kt"]), {"driver"})

    def test_shared_or_unknown_changes_run_all(self):
        for path in ("backend/pom.xml", "docs/migration/rules.md", "ops/staging/preflight.py",
                     "mobile/shared/config", ".github/workflows/ci.yml", "contracts/fixtures/rest/identity.json",
                     "contracts/fixtures/realtime/booking-changed.json", "unexpected"):
            with self.subTest(path=path):
                self.assertEqual(select([path]), set(CHECKS))

    def test_union_of_changed_paths(self):
        self.assertEqual(select(["docs/STATUS.md", "web/package.json", "mobile/driver-android/app/build.gradle.kts"]),
                         {"web", "driver"})
