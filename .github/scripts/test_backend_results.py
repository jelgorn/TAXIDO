import json
from pathlib import Path
import tempfile
import unittest

from backend_results import collect, problems


class BackendResultsTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / ".github/test-shards").mkdir(parents=True)
        (self.root / ".github/test-shards/1.txt").write_text("a/SlowTest.java\n")
        sources = self.root / "backend/src/test/java/a"
        sources.mkdir(parents=True)
        for name in ("SlowTest", "FastTest", "SomeFixture"):
            (sources / f"{name}.java").write_text("")

    def shard(self, name, *classes, sha="abc", tests=1):
        return {"shard": name, "sha": sha, "tests": tests, "skipped": 0, "classes": list(classes)}

    def test_complete_results(self):
        self.assertEqual(problems([self.shard("1", "a.SlowTest"), self.shard("rest", "a.FastTest")], self.root, "abc"), [])

    def test_incomplete_or_foreign_results_are_rejected(self):
        slow, fast = self.shard("1", "a.SlowTest"), self.shard("rest", "a.FastTest")
        for name, results in (
            ("missing shard", [slow]),
            ("no shard at all", []),
            ("duplicated shard", [slow, fast, fast]),
            ("other commit", [slow, self.shard("rest", "a.FastTest", sha="old")]),
            ("class without a result", [slow, self.shard("rest", "a.OtherTest")]),
            ("listed class moved away", [self.shard("1", "a.FastTest"), self.shard("rest", "a.SlowTest")]),
            ("empty shard", [slow, self.shard("rest", "a.FastTest", tests=0)]),
        ):
            with self.subTest(name=name):
                self.assertTrue(problems(results, self.root, "abc"))

    def test_collect_needs_coverage_data(self):
        target = self.root / "target"
        (target / "surefire-reports").mkdir(parents=True)
        (target / "surefire-reports/TEST-a.SlowTest$Nested.xml").write_text('<testsuite tests="3" skipped="1"/>')
        with self.assertRaises(SystemExit):
            collect("1", self.root / "out", target, "abc")
        (target / "jacoco.exec").write_bytes(b"data")
        collect("1", self.root / "out", target, "abc")
        self.assertEqual(json.loads((self.root / "out/shard.json").read_text()),
                         {"shard": "1", "sha": "abc", "tests": 3, "skipped": 1, "classes": ["a.SlowTest"]})


if __name__ == "__main__":
    unittest.main()
