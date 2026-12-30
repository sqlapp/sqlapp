from pathlib import Path
import tempfile
import unittest

from sync_claude_skills import COPY, SOURCE, synchronize


class SyncClaudeSkillsTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.put(f"{SOURCE}/one/SKILL.md", b"one\n")

    def put(self, name, data):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        return path

    def test_check_reports_without_writing(self):
        self.assertEqual(([f"missing: {COPY}/one/SKILL.md"], []), synchronize(self.root))
        self.assertFalse((self.root / COPY).exists())

    def test_write_copies_updates_and_removes_obsolete_files(self):
        self.put(f"{SOURCE}/one/references/a.md", b"new\n")
        changed = self.put(f"{COPY}/one/references/a.md", b"old\n")
        obsolete = self.put(f"{COPY}/one/references/b.md", b"b\n")
        self.assertEqual(3, len(synchronize(self.root, write=True)[0]))
        self.assertEqual(b"new\n", changed.read_bytes())
        self.assertFalse(obsolete.exists())
        self.assertEqual(([], []), synchronize(self.root))

    def test_codex_metadata_and_line_endings_are_not_differences(self):
        self.put(f"{SOURCE}/one/agents/openai.yaml", b"x\n")
        self.put(f"{COPY}/one/SKILL.md", b"one\r\n")
        self.assertEqual(([], []), synchronize(self.root))

    def test_skill_without_source_is_reported_and_kept(self):
        self.put(f"{COPY}/one/SKILL.md", b"one\n")
        other = self.put(f"{COPY}/other/SKILL.md", b"other\n")
        self.assertEqual(([], ["other"]), synchronize(self.root, write=True))
        self.assertTrue(other.exists())


if __name__ == "__main__":
    unittest.main()
