"""content_lang.py：说明键成对写、中文和目录一致、英文不夹汉字、目录改了旧译文作废。"""
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import content_lang  # noqa: E402

CATALOG = """schema_version: 1 namespace: "demo"
definitions { id: "demo:step" version: 1 presentation { display_name: "轻步" description: "山羊跳石。" } }
definitions { id: "demo:deep/fist" version: 1 presentation { display_name: "沉拳" description: "铁匠停锤。" } }
"""


class ContentLangTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.repo = Path(self.temp.name) / "repo"
        (self.repo / ".git").mkdir(parents=True)
        data = self.repo / "shared/src/main/resources/data/demo"
        data.mkdir(parents=True)
        (data / "catalog.txtpb").write_text(CATALOG, encoding="utf-8")
        self.lang = self.repo / "fabric/src/main/resources/assets/demo/lang"
        self.lang.mkdir(parents=True)
        self.write("zh_cn", {"technique.demo.step": "轻步", "technique.demo.step.note": "山羊跳石。"})
        self.write("en_us", {"technique.demo.step": "Light Step", "technique.demo.step.note": "The goat leaps."})

    def tearDown(self):
        self.temp.cleanup()

    def write(self, locale, data):
        (self.lang / f"{locale}.json").write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", "utf-8")

    def read(self, locale):
        return json.loads((self.lang / f"{locale}.json").read_text(encoding="utf-8"))

    def test_key_rule_matches_the_java_side(self):
        self.assertEqual("technique.demo.deep.fist.description", content_lang.description_key("demo:deep/fist"))

    def test_sync_writes_pairs_only_when_english_exists_into_the_existing_lang_files(self):
        _, todo = content_lang.sync(self.repo)
        zh, en = self.read("zh_cn"), self.read("en_us")
        # 生成的书：说明就是 .note，沿用 .note 的英文；另一式没有英文，两边都不写。
        self.assertEqual("山羊跳石。", zh["technique.demo.step.description"])
        self.assertEqual("The goat leaps.", en["technique.demo.step.description"])
        self.assertNotIn("technique.demo.deep.fist.description", zh)
        self.assertNotIn("technique.demo.deep.fist.description", en)
        self.assertEqual(["technique.demo.deep.fist.description"], list(todo))
        self.assertFalse((self.repo / "shared/src/main/resources/assets").exists())
        errors, translated, total = content_lang.check(self.repo)
        self.assertEqual(([], 1, 2), (errors, translated, total))

    def test_drafts_with_chinese_are_refused_and_stale_translations_dropped(self):
        content_lang.sync(self.repo, {"technique.demo.deep.fist.description": "铁匠 stops."})
        self.assertNotIn("technique.demo.deep.fist.description", self.read("en_us"))
        content_lang.sync(self.repo, {"technique.demo.deep.fist.description": "The smith pauses."})
        self.assertEqual("The smith pauses.", self.read("en_us")["technique.demo.deep.fist.description"])
        catalog = self.repo / "shared/src/main/resources/data/demo/catalog.txtpb"
        catalog.write_text(CATALOG.replace("铁匠停锤。", "铁匠停了半息。"), encoding="utf-8")
        _, todo = content_lang.sync(self.repo)
        self.assertNotIn("technique.demo.deep.fist.description", self.read("zh_cn"))
        self.assertIn("technique.demo.deep.fist.description", todo)

    def test_check_reports_unpaired_mismatched_and_chinese_entries(self):
        zh, en = self.read("zh_cn"), self.read("en_us")
        zh["technique.demo.step.description"] = "改过的中文"
        en["technique.demo.step.description"] = "含汉字"
        zh["technique.demo.deep.fist.description"] = "铁匠停锤。"
        self.write("zh_cn", zh)
        self.write("en_us", en)
        errors, _, _ = content_lang.check(self.repo)
        text = "\n".join(errors)
        self.assertIn("technique.demo.step.description：zh_cn 和目录说明不一致", text)
        self.assertIn("technique.demo.step.description：en_us 里有汉字", text)
        self.assertIn("technique.demo.deep.fist.description：zh_cn 和 en_us 要成对", text)


if __name__ == "__main__":
    unittest.main()
