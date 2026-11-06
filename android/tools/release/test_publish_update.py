"""python3 -I android/tools/release/test_publish_update.py"""
import os, sys, tempfile, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import publish_update as pu  # noqa: E402

LOG = """# Polyorama changelog

    - en: an example in the header
      ro: un exemplu

## 2026-11-06
- en: Updates
  ro: Actualizări
- en: Only English

## 2026-11-05
- en: Align
  ro: Aliniere

## 2026-10-01
- en: Old
  ro: Vechi
"""


class T(unittest.TestCase):
    def setUp(self):
        f = tempfile.NamedTemporaryFile("w", suffix=".md", delete=False, encoding="utf-8")
        f.write(LOG); f.close(); self.path = f.name

    def tearDown(self):
        os.unlink(self.path)

    def test_parse(self):
        c = pu.changelog(self.path)
        self.assertEqual([d for d, _ in c], ["2026-11-06", "2026-11-05", "2026-10-01"])
        self.assertEqual(c[0][1][0], {"en": "Updates", "ro": "Actualizări"})

    def test_notes_since_previous(self):
        n = pu.notes("2026-10-01", "2026-11-06", self.path)
        self.assertEqual(n["en"], ["Updates", "Only English", "Align"])
        self.assertEqual(n["ro"], ["Actualizări", "Only English", "Aliniere"])

    def test_first_release_and_same_day(self):
        self.assertEqual(pu.notes(None, "2026-11-05", self.path)["en"], ["Align"])
        self.assertEqual(pu.notes("2026-11-06", "2026-11-06", self.path)["en"], ["Updates", "Only English"])

    def test_version_date(self):
        self.assertEqual(pu.version_date("2026.11.06-g69f521ff"), "2026-11-06")
        self.assertIsNone(pu.version_date("0.1-agent-v0.1.0-5-gabc"))


if __name__ == "__main__":
    unittest.main()
