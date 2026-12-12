import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import navigation_corpus as corpus


def row(time, text, **overrides):
    return {"caller": "com.here.app.maps", "language": "ja-JP", "time": time,
            "text": text, "cancelled": False, "hit": False, "error": "", "firstMs": 20,
            **overrides}


class CorpusTest(unittest.TestCase):
    def setUp(self):
        private = tempfile.TemporaryDirectory()
        self.addCleanup(private.cleanup)
        self.source = Path(private.name, "diagnostics.json")
        self.output = Path(private.name, "instructions.txt")

    def run_tool(self, rows, *options, status=0):
        self.source.write_text(json.dumps(rows, ensure_ascii=False), encoding="utf-8")
        stdout, stderr = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            self.assertEqual(status, corpus.main([str(self.source), str(self.output), *options]))
        for secret in ["左折", "private-phrase", str(self.output), str(self.source)]:
            self.assertNotIn(secret, stdout.getvalue() + stderr.getvalue())
        return json.loads(stdout.getvalue()) if stdout.getvalue() else None

    def test_exact_deduplication_oldest_first_and_no_request_disclosure(self):
        rows = [row(3, "左折します。", hit=True), row(2, " 左折します。 "),
                row(1, "左折します。"), row(4, "private-phrase", caller=None),
                row(5, "private-phrase", language="en-US"), row(6, None)]
        result = self.run_tool(rows)
        self.assertEqual("左折します。\n 左折します。 ".encode(), self.output.read_bytes())
        self.assertEqual(dict(matched=4, completed=4, hits=1, cancelled=0, failed=0,
                              redacted=1, unique_written=2), result)

    def test_repeated_misses_include_interrupted_requests(self):
        rows = [row(3, "左折します。", cancelled=True), row(2, "左折します。", error="private-phrase"),
                row(1, "private-phrase", hit=True), row(4, "private-phrase")]
        summary = self.run_tool(rows, "--misses-only", "--minimum", "2")
        self.assertEqual("左折します。", self.output.read_text(encoding="utf-8"))
        self.assertEqual([1, 1, 1], [summary[key] for key in ("cancelled", "failed", "hits")])

    def test_redacted_export_does_not_create_empty_file(self):
        self.run_tool([row(1, None)], status=1)
        self.assertFalse(self.output.exists())

    def test_malformed_input_and_import_overflow_never_split_instructions(self):
        for rows in ([row(1, "左折して\n右折します。")], [row(1, "😀" * 2001)],
                     [row(i, str(i)) for i in range(301)],
                     [row(i, str(i) + "字" * 3900) for i in range(9)],
                     {"private-phrase": "左折します。"}, [row(1, "private-phrase", hit="no")]):
            self.run_tool(rows, status=2)
            self.assertFalse(self.output.exists())

    def test_cannot_overwrite_or_write_public_paths(self):
        self.output.write_bytes(b"existing")
        self.run_tool([row(1, "private-phrase")], status=2)
        self.assertEqual(b"existing", self.output.read_bytes())
        for path in ["docs/private.txt", ".work/../private.txt", "README.md"]:
            with self.assertRaises(ValueError):
                corpus.private_path(corpus.ROOT / path)

    def test_require_ignored_files_and_refuse_nested_repositories(self):
        private_file = corpus.ROOT / ".work" / "test-instructions.txt"
        with patch.object(corpus.subprocess, "run") as git:
            git.return_value.returncode = 1  # Includes any already tracked path.
            with self.assertRaises(ValueError):
                corpus.private_path(private_file)
            git.return_value.returncode = 0
            self.assertEqual(private_file, corpus.private_path(private_file))
        (self.output.parent / ".git").mkdir()
        with self.assertRaises(ValueError):
            corpus.private_path(self.output)


if __name__ == "__main__":
    unittest.main()
