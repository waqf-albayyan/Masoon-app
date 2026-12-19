"""Negative controls for the fixture gate. No engine toolchains required."""

import json
from pathlib import Path
import shutil
import tempfile
import unittest

from check import compare, ENGINES, fixtures, HERE


class GateTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.vectors = self.root / "vectors"
        shutil.copytree(HERE / "expected", self.vectors / "expected")
        self.events = self.vectors / "events.json"
        shutil.copyfile(HERE / "events.json", self.events)

    def test_each_case_rejects_shared_and_single_engine_errors(self):
        cases = fixtures(self.root)
        self.assertEqual(len(cases), 8)
        for name, (_, expected) in cases.items():
            with self.subTest(case=name):
                correct = dict.fromkeys(ENGINES, expected)
                self.assertEqual(compare(name, expected, correct), [])
                wrong = expected.replace(b"1:1-2", b"1:1-3", 1)
                shared = compare(name, expected, dict.fromkeys(ENGINES, wrong))
                self.assertEqual(len(shared), 3)
                self.assertTrue(all("expected !=" in message for message in shared))
                single = compare(name, expected, {**correct, "swift": wrong})
                self.assertEqual(len(single), 3)
                self.assertEqual(sum("expected !=" in message for message in single), 1)

    def test_missing_runner(self):
        with self.assertRaisesRegex(ValueError, "kotlin"):
            compare("baseline", b"", {"swift": b"", "typescript": b""})

    def test_missing_history(self):
        histories = json.loads(self.events.read_bytes())
        del histories["upgrade"]
        self.events.write_text(json.dumps(histories))
        with self.assertRaisesRegex(ValueError, "upgrade"):
            fixtures(self.root, vectors=self.vectors)

    def test_empty_history_instead_of_opaque_event(self):
        histories = json.loads(self.events.read_bytes())
        histories["opaque"] = []
        self.events.write_text(json.dumps(histories))
        with self.assertRaisesRegex(ValueError, "opaque"):
            fixtures(self.root, vectors=self.vectors)

    def test_missing_expected_stream(self):
        (self.vectors / "expected" / "paused.stream").unlink()
        with self.assertRaisesRegex(FileNotFoundError, "paused.stream"):
            fixtures(self.root, vectors=self.vectors)

    def test_empty_expected_stream(self):
        (self.vectors / "expected" / "active.stream").write_bytes(b"")
        with self.assertRaisesRegex(ValueError, "active"):
            fixtures(self.root, vectors=self.vectors)


if __name__ == "__main__":
    unittest.main()
