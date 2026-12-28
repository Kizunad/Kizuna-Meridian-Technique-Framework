"""式卡骨架生成器自测：用一部两式小书和假 PA 索引，在临时目录里跑 check、gen、verify。"""

import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import catalog_schema  # noqa: E402
import technique_card as tc  # noqa: E402
from technique_catalog import parse  # noqa: E402

BOOK = """schema = 1
namespace = "demo"
book = "demo_sword"
weapon_tag = "minecraft:swords"
refusal_key = "technique.demo.sword_required"
handed_prefix = "demo:demo_"
lore = "测试书"
humanoid = [{ species = "minecraft:vindicator", tier = "true_qi", volume = "demo_upper", chance = 0.5 }]

[gametest]
dir = "fabric/src/gametest/java"
package = "dev.kizuna.demo"
class = "DemoCardGameTest"
"""

VOLUME = """schema = 1
volume = "demo_upper"
order = 1
realm = "游炁"
tier = "快兵"
family = "单手快兵"
sources = [{ kind = "drop", entity = "minecraft:vindicator", chance = 0.2, note = "掉落" },
           { kind = "tag", tag = "demo:pool", note = "池子" }]

[[forms]]
id = "demo_thrust"
type = "thrust"
role = "入门"
clip = "demo_a"

[[forms]]
id = "demo_sweep"
type = "sweep"
role = "群体"
clip = "demo_b"
targets = 3
angle = 360
knockback = 0.5
lunge = { distance = 1.5 }
follow_up = [{ from = "demo_thrust", start_ms = 250 }]
"""


class GeneratorTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.repo = self.root / "repo"
        res = self.repo / "fabric/src/main/resources"
        (res / "assets/demo/lang").mkdir(parents=True)
        (res / "assets/demo/lang/zh_cn.json").write_text('{\n  "a": "甲"\n}\n', encoding="utf-8")
        (res / "assets/demo/lang/en_us.json").write_text('{\n  "a": "A"\n}\n', encoding="utf-8")
        (res / "fabric.mod.json").write_text(
            '{\n  "id": "demo",\n  "custom": {\n    "meridian_technique:catalogs": ["data/demo/old.txtpb"]\n  }\n}\n',
            encoding="utf-8")
        tags = res / "data/meridian/tags/damage_type"
        tags.mkdir(parents=True)
        (tags / "melee.json").write_text('{\n  "values": [\n    "demo:old_main_hand"\n  ]\n}\n', encoding="utf-8")
        gt = self.repo / "fabric/src/gametest/resources"
        gt.mkdir(parents=True)
        (gt / "fabric.mod.json").write_text('{\n  "entrypoints": {\n    "fabric-gametest": [\n      "x.Old"\n    ]\n  }\n}\n',
                                            encoding="utf-8")
        self.book = self.repo / "docs/cards/demo_sword"
        self.book.mkdir(parents=True)
        (self.book / "book.toml").write_text(BOOK, encoding="utf-8")
        (self.book / "demo_upper.card.toml").write_text(VOLUME, encoding="utf-8")
        self.pa = self.root / "pa"
        assets = self.pa / "src/main/resources/assets/kizuna_players_animation"
        (assets / "animations").mkdir(parents=True)
        index = []
        for clip, hit, length in (("demo_a", 0.6, 0.9), ("demo_b", 0.75, 1.2)):
            for suffix in ("", "_off"):
                index.append({"id": clip + suffix, "impact_window": [hit - 0.15, hit]})
                (assets / f"animations/{clip}{suffix}.animation.json").write_text(json.dumps(
                    {"animations": {f"x.{clip}{suffix}": {"animation_length": length}}}), encoding="utf-8")
        (assets / "player_anim_index.json").write_text(json.dumps({"animations": index}), encoding="utf-8")
        self.rules = tc.Rules.load()

    def tearDown(self):
        shutil.rmtree(self.root)

    def gen(self):
        book = tc.load_book(self.book)
        tree = tc.Tree(book.repo)
        clocks, nums, text = tc.compute(book, self.rules, self.pa, tree)
        tc.generate(book, self.rules, self.pa, tree, clocks, nums, text)
        return book, tree, clocks, nums

    def test_check_accepts_card_and_rejects_bad_ones(self):
        self.assertEqual(tc.check_book(tc.load_book(self.book), self.rules), [])
        bad = VOLUME.replace('type = "thrust"', 'type = "held_guard"').replace(
            '{ kind = "tag", tag = "demo:pool", note = "池子" }', "")
        (self.book / "demo_upper.card.toml").write_text(bad.replace(",\n           ]", "]"), encoding="utf-8")
        errors = "\n".join(tc.check_book(tc.load_book(self.book), self.rules))
        self.assertIn("不进流水线", errors)
        self.assertIn("来源不足两条", errors)
        two_hand = VOLUME.replace('clip = "demo_a"', 'clip = "demo_a"\ntwo_hand = 1.3')
        (self.book / "demo_upper.card.toml").write_text(two_hand, encoding="utf-8")
        # Framework 主线：显式主副手伤害身份不能启用双手握持，生成出来开服就报错。
        self.assertIn("two_hand 不进流水线", "\n".join(tc.check_book(tc.load_book(self.book), self.rules)))

    def test_pending_types_are_refused_with_what_they_wait_for(self):
        # thrown、dash 进了式型表但没有生成分支（orch 12-04 18:45）：check 拦下并写明在等什么，不当兵器式生成。
        for form_type, reason in (("thrown", "效果库第 4 项"), ("dash", "身法分支")):
            card = VOLUME.replace('type = "thrust"', f'type = "{form_type}"')
            (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
            errors = "\n".join(tc.check_book(tc.load_book(self.book), self.rules))
            self.assertIn(f"式型 {form_type} 还不能量产", errors)
            self.assertIn(reason, errors)

    def test_harness_swaps_story_fixtures_for_one_class(self):
        # 别的仓（医疗仓）出书：[gametest] harness 写夹具类，用例不再引用 Story 仓的四个夹具类。
        book, _, clocks, nums = self.gen()
        book.gametest = dict(book.gametest, harness="dev.example.medical.MedicalCardHarness")
        text = tc.gametest(book, clocks, nums, self.rules)
        for name in ("StoryPlayer", "YunxiGameTest", "YunxiPracticeBody", "YunxiWorkReceipts"):
            self.assertNotIn(name, text)
        self.assertIn("import dev.example.medical.MedicalCardHarness;", text)
        self.assertIn("MedicalCardHarness.join(", text)
        self.assertIn("MedicalCardHarness.practitioner(", text)

    def test_family_clip_table_accepts_variants_of_listed_clip(self):
        # A 批（batch-A/README 第 0 步）：变体 ID 写成 <参照剪辑>_<变体>，族表只列参照剪辑。
        (self.book / "book.toml").write_text(BOOK.replace('"minecraft:swords"', '"minecraft:spears"'), encoding="utf-8")
        spear = VOLUME.replace('family = "单手快兵"', 'family = "长兵"').replace('tier = "快兵"', 'tier = "重兵"')
        for clip, ok in (("changbing_chuo_huagan", True), ("changbing_chuoxx", False), ("changbing_chuo_off", False)):
            card = spear.replace('clip = "demo_a"', f'clip = "{clip}"').replace(
                'clip = "demo_b"', 'clip = "changbing_sao"')
            (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
            errors = "\n".join(tc.check_book(tc.load_book(self.book), self.rules))
            self.assertEqual("thrust 剪辑是" not in errors, ok, f"{clip}: {errors}")

    def test_twist_required_once_playstyle_set_and_lands_in_report_not_catalog(self):
        # 用户 12-05：每式除了伤害还做一件事；书写了 playstyle，打人的式缺 twist 就不收。
        (self.book / "book.toml").write_text(BOOK.replace('lore = "测试书"', 'lore = "测试书"\nplaystyle = "抢先手"'),
                                             encoding="utf-8")
        errors = "\n".join(tc.check_book(tc.load_book(self.book), self.rules))
        self.assertIn("demo_thrust：书写了 playstyle", errors)
        twisted = VOLUME.replace('clip = "demo_a"', 'clip = "demo_a"\n'
                                 'twist = { kind = "落点", effect = "低头落腿", part = "躯干", low = "腿", high = "头" }'
                                 ).replace('clip = "demo_b"', 'clip = "demo_b"\n'
                                           'twist = { kind = "时机", sub = "截击", effect = "起手内打断" }')
        (self.book / "demo_upper.card.toml").write_text(twisted, encoding="utf-8")
        # 写了时机却没有结算它的字段：说明文字在骗人，不收（TWIST-WIRING 12-16）。
        errors = "\n".join(tc.check_book(tc.load_book(self.book), self.rules))
        self.assertIn("demo_sweep：twist 写了时机·截击，却没有结算它的字段（要写 timing INTERCEPT）", errors)
        twisted = twisted.replace('sub = "截击", effect = "起手内打断" }',
                                  'sub = "截击", effect = "起手内打断" }\n'
                                  'timing = { kind = "INTERCEPT", stagger_millis = 600 }')
        (self.book / "demo_upper.card.toml").write_text(twisted, encoding="utf-8")
        self.assertEqual(tc.check_book(tc.load_book(self.book), self.rules), [])
        bad = twisted.replace('sub = "截击"', 'sub = "逼退"').replace('part = "躯干"', 'part = "肚子"')
        (self.book / "demo_upper.card.toml").write_text(bad, encoding="utf-8")
        errors = "\n".join(tc.check_book(tc.load_book(self.book), self.rules))
        self.assertIn("时机的 twist.sub", errors)
        self.assertIn("twist.part 应为", errors)
        (self.book / "demo_upper.card.toml").write_text(twisted, encoding="utf-8")
        book, tree, _, _ = self.gen()
        report = (self.book / "generated.md").read_text(encoding="utf-8")
        self.assertIn("打法：抢先手", report)
        self.assertIn("| demo_sweep | 时机·截击 | 起手内打断 |", report)
        self.assertIn("躯干｜低→腿 仰→头", report)
        catalog = (self.repo / "fabric/src/main/resources" / book.catalog).read_text(encoding="utf-8")
        self.assertIn("timing { kind: INTERCEPT", catalog)
        self.assertNotIn("截击", catalog)

    def test_generates_parseable_catalog_with_clip_timing_and_stamina_only_cost(self):
        book, tree, clocks, nums = self.gen()
        text = (self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb").read_text(encoding="utf-8")
        catalog = parse(text)
        self.assertEqual(len(catalog["definitions"]), 2)
        self.assertEqual(clocks["demo_thrust"].warmup, 600)
        self.assertEqual(clocks["demo_thrust"].recovery, 300)
        self.assertNotIn("qi {", text)  # 外功只耗体力
        self.assertIn('slot_id: "leg_muscles"', text)  # 上步另收腿
        self.assertIn("learn_requires_open_meridians: true", text)  # 游炁卷只当学的门槛
        self.assertIn('scroll_drops { entity_type: "minecraft:vindicator" chance: 0.2 }', text)
        self.assertGreaterEqual(nums["demo_thrust"].multiplier, self.rules.pipeline["power"]["floor"]["入门"])
        self.assertIn("ai_hints", text)
        java = next((self.repo / "fabric/src/gametest/java").rglob("DemoCardGameTest.java")).read_text(encoding="utf-8")
        # Framework 扇区朝向 (-sin, cos)，enemy 的 right 取 x 负向：打身侧（facing 90）的目标要放在 +sin 那边，12-04 放反过。
        self.assertIn("enemy(test, player, Math.sin(radians) * reach", java)

    def test_origin_and_sect_taught_are_optional_and_reach_the_catalog(self):
        book = tc.Book(Path("."), Path("."), "s", "b", "", "", "", [], {}, [], [], kind="inner", origin="s:hall")
        book.volumes = [tc.Volume("v", 1, "凡人", "快兵", "内功", None, [], [], Path("."), sect_taught=True)]
        written = tc.catalog(book, {}, {}, {}, {})
        self.assertIn('  origin: "s:hall"\n', written)
        self.assertIn("  sect_taught: true\n", written)
        book.origin, book.volumes[0].sect_taught = "", False
        plain = tc.catalog(book, {}, {}, {}, {})
        self.assertNotIn("origin", plain)
        self.assertNotIn("sect_taught", plain)

    def test_side_forms_say_which_side_the_off_hand_hits(self):
        # 打身侧的式：副手缺省打另一侧，两手同侧的写 mirror = false；左右手各出一条用例。打身前的写 mirror 报错。
        path = self.book / "demo_upper.card.toml"
        catalog = self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb"
        for line, flag, off in (("", "true", "-90"), ("\nmirror = false", "false", "90")):
            path.write_text(VOLUME.replace('clip = "demo_a"', 'clip = "demo_a"\nfacing = 90' + line), encoding="utf-8")
            self.assertEqual(tc.check_book(tc.load_book(self.book), self.rules), [])
            self.gen()
            text = catalog.read_text(encoding="utf-8")
            self.assertEqual(text.count("mirror_by_hand"), 1)  # 打身前的横扫不写
            self.assertIn(f"mirror_by_hand: {flag}", text)
            java = next((self.repo / "fabric/src/gametest/java").rglob("DemoCardGameTest.java")).read_text(encoding="utf-8")
            self.assertRegex(java, r'side\(test, PREFIX \+ "demo_thrust", 12, [\d.]+, 90, InteractionHand.MAIN_HAND\)')
            self.assertRegex(java, rf'side\(test, PREFIX \+ "demo_thrust", 12, [\d.]+, {off}, InteractionHand.OFF_HAND\)')
        path.write_text(VOLUME.replace('clip = "demo_a"', 'clip = "demo_a"\nmirror = false'), encoding="utf-8")
        self.assertIn("才写 mirror", "\n".join(tc.check_book(tc.load_book(self.book), self.rules)))

    def test_effects_fields_off_writes_neither_and_master_proto_parses(self):
        # 开关 12-10 已打开；关掉时目录里仍不出现效果库的字段，Framework 主线的 proto 能解析。
        self.assertTrue(tc.effects_fields(self.rules))
        self.rules.pipeline["catalog"]["effects_fields"] = False
        self.gen()
        text = (self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb").read_text(encoding="utf-8")
        self.assertNotIn("body_scaling", text)
        self.assertNotIn("target_statuses", text)
        card = VOLUME.replace('clip = "demo_a"', 'clip = "demo_a"\nstatuses = [{ id = "meridian_technique:poison" }]')
        (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
        self.assertIn("effects_fields", "\n".join(tc.check_book(tc.load_book(self.book), self.rules)))
        if not catalog_schema.available() or not catalog_schema.TECHNIQUE.exists():
            self.skipTest("没有 protoc 或 Framework 主线树，跳过真 proto 解析")
        cls = catalog_schema.message_class(work=self.root / "schema")
        self.assertIsNone(catalog_schema.parse_error(text, cls))
        # 12-10 效果库 1.5（Technique 32184b0）已把 body_scaling 合进主线 proto：带上它也要能解析，开关可以打开了。
        self.assertIsNone(catalog_schema.parse_error(text.replace("  category: ATTACK", "  category: ATTACK\n  body_scaling { ability: BURST }", 1), cls))

    def test_statuses_and_body_scaling_reach_the_catalog(self):
        # 效果库第 1 项：式卡 statuses 进 weapon_strike.target_statuses，body 进 body_scaling；未登记的状态 ID 报错。
        self.rules.pipeline.setdefault("catalog", {})["effects_fields"] = True
        card = VOLUME.replace('clip = "demo_a"', 'clip = "demo_a"\nstatuses = [{ id = "meridian_technique:poison", '
                              'strength = 1.5, duration_ms = 4000, chance = 0.5 }]')
        (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
        self.assertEqual(tc.check_book(tc.load_book(self.book), self.rules), [])
        self.gen()
        text = (self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb").read_text(encoding="utf-8")
        catalog = parse(text)
        thrust, sweep = catalog["definitions"]
        strike = [e for e in thrust["effects"] if "weapon_strike" in e][0]["weapon_strike"][0]
        status = strike["target_statuses"][0]
        self.assertEqual(status["status_id"], ["meridian_technique:poison"])
        self.assertEqual(status["duration_millis"], ["4000"])
        self.assertEqual(thrust["body_scaling"][0]["slot_ids"], ["sword_arm"])
        self.assertEqual(thrust["body_scaling"][0]["ability"], ["BURST"])
        self.assertEqual(sweep["body_scaling"][0]["slot_ids"], ["sword_arm", "leg_muscles"])  # 横扫 arm/core/legs，core 不读
        bad = card.replace("meridian_technique:poison", "demo:unknown")
        (self.book / "demo_upper.card.toml").write_text(bad, encoding="utf-8")
        self.assertIn("没登记", "\n".join(tc.check_book(tc.load_book(self.book), self.rules)))

    def test_placement_reaches_the_catalog_and_is_checked(self):
        # 落点（Technique b865ba4）：式卡 placement → weapon_strike.placement；组名写错、缺 main 报错。
        def errors_for(value):
            card = VOLUME.replace('clip = "demo_a"', f'clip = "demo_a"\nplacement = {value}')
            (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
            return "\n".join(tc.check_book(tc.load_book(self.book), self.rules))

        self.assertIn("main 必填", errors_for('{ low = "legs" }'))
        self.assertIn("placement.low 应取", errors_for('{ main = "torso", low = "knee" }'))
        self.assertEqual(errors_for('{ main = "torso", low = "legs" }'), "")
        self.gen()
        catalog = parse((self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb").read_text(encoding="utf-8"))
        strikes = [e["weapon_strike"][0] for d in catalog["definitions"] for e in d["effects"] if "weapon_strike" in e]
        self.assertEqual(strikes[0]["placement"], [{"main": ["torso"], "low": ["legs"]}])
        self.assertNotIn("placement", strikes[1])
        # 没写 placement、twist 是「落点」类：照总表那一行；别的类不写。
        form = tc.load_book(self.book).volumes[0].forms[0]
        form.placement, form.twist = None, {"kind": "落点", "part": "头", "low": "臂"}
        self.assertEqual(tc.placement_of(form), {"main": "head", "low": "arms"})
        form.twist = {"kind": "站位", "sub": "拉近", "part": "臂"}
        self.assertEqual(tc.placement_of(form), {})

    def test_form_strike_kind_overrides_the_book(self):
        # 刀背拍、刀面砸不见血：式卡 strike_kind 盖过书级和族的打击形状，只影响自己这一式。
        def write(value):
            card = VOLUME.replace('clip = "demo_a"', f'clip = "demo_a"\nstrike_kind = "{value}"')
            (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
            return "\n".join(tc.check_book(tc.load_book(self.book), self.rules))

        self.assertIn("strike_kind 应取", write("slap"))
        self.assertEqual(write("blunt"), "")
        self.gen()
        tags = self.repo / "fabric/src/main/resources/data/meridian/tags/damage_type/kind"
        first, second = [f.id for f in tc.load_book(self.book).volumes[0].forms][:2]
        blunt = (tags / "blunt.json").read_text(encoding="utf-8")
        self.assertIn(f"{first}_main_hand", blunt)
        self.assertNotIn(f"{second}_main_hand", blunt)
        others = "".join(p.read_text(encoding="utf-8") for p in tags.glob("*.json") if p.name != "blunt.json")
        self.assertNotIn(f"{first}_main_hand", others)
        self.assertIn(f"{second}_main_hand", others)

    def test_injury_route_and_lingering_checks(self):
        # 效果库第 1.5 项：route 只写在分路的缠身伤势上；缠身伤势不许写 duration_ms；慢毒已登记。
        self.rules.pipeline.setdefault("catalog", {})["effects_fields"] = True

        def errors_for(statuses):
            card = VOLUME.replace('clip = "demo_a"', f'clip = "demo_a"\nstatuses = [{statuses}]')
            (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
            return "\n".join(tc.check_book(tc.load_book(self.book), self.rules))

        self.assertEqual(errors_for('{ id = "meridian_technique:internal_injury", route = "INJURY_ROUTE_MERIDIAN" }, '
                                    '{ id = "meridian_technique:slow_poison" }'), "")
        self.assertIn("分路", errors_for('{ id = "meridian_technique:poison", route = "INJURY_ROUTE_MERIDIAN" }'))
        self.assertIn("route 应取", errors_for('{ id = "meridian_technique:internal_injury", route = "INJURY_ROUTE_ARM" }'))
        self.assertIn("duration_ms", errors_for('{ id = "meridian_technique:slow_poison", duration_ms = 4000 }'))
        errors_for('{ id = "meridian_technique:internal_injury", route = "INJURY_ROUTE_MERIDIAN" }')
        self.gen()
        text = (self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb").read_text(encoding="utf-8")
        self.assertIn("route: INJURY_ROUTE_MERIDIAN", text)

    def test_backlash_writes_caster_cost_lang_keys_and_gametest_check(self):
        # 残本代价（用户 12-04）：书级 backlash → 每式 caster_cost、四个提示键加 .cost、GameTest 每式核施放者 +1 档。
        (self.book / "book.toml").write_text(BOOK.replace('lore = "测试书"', 'lore = "测试书"\nbacklash = { route = "INJURY_ROUTE_MERIDIAN" }'),
                                            encoding="utf-8")
        self.rules.pipeline["catalog"]["effects_fields"] = False
        self.assertIn("effects_fields", "\n".join(tc.check_book(tc.load_book(self.book), self.rules)))
        self.rules.pipeline.setdefault("catalog", {})["effects_fields"] = True
        self.assertEqual(tc.check_book(tc.load_book(self.book), self.rules), [])
        self.gen()
        text = (self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb").read_text(encoding="utf-8")
        catalog = parse(text)
        for definition in catalog["definitions"]:
            strike = [e for e in definition["effects"] if "weapon_strike" in e][0]["weapon_strike"][0]
            cost = strike["caster_cost"][0]
            self.assertEqual(cost["message_key"], ["book.demo.demo_sword.backlash"])
            self.assertEqual(cost["statuses"][0]["status_id"], ["meridian_technique:internal_injury"])
            self.assertEqual(cost["statuses"][0]["route"], ["INJURY_ROUTE_MERIDIAN"])
            self.assertNotIn("strength", cost["statuses"][0])
        zh = json.loads((self.repo / "fabric/src/main/resources/assets/demo/lang/zh_cn.json").read_text(encoding="utf-8"))
        for key in ("backlash.1", "backlash.2", "backlash.3", "backlash.capped", "cost"):
            self.assertIn(f"book.demo.demo_sword.{key}", zh)
        java = next((self.repo / "fabric/src/gametest/java").rglob("DemoCardGameTest.java")).read_text(encoding="utf-8")
        self.assertIn("import dev.kizuna.meridian.technique.fabric.world.TechniqueLingering;", java)
        self.assertEqual(java.count("== backlash + 1"), 2)  # strike、fist 两个助手各一处
        effects = Path.home() / "Code/wt-technique-effects-injury"
        if not catalog_schema.available() or not effects.exists():
            self.skipTest("没有 protoc 或效果库 1.5 树，跳过真 proto 解析")
        # 效果库的 proto 和主线 proto 同名，进同一个描述符池会冲掉别的用例：放到子进程里解析。
        script = ("import sys; from pathlib import Path; sys.path.insert(0, sys.argv[1]); import catalog_schema as c; "
                  "cls = c.message_class(technique=Path(sys.argv[2]), work=Path(sys.argv[3])); "
                  "print(c.parse_error(Path(sys.argv[4]).read_text(encoding='utf-8'), cls) or 'OK')")
        catalog_path = self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb"
        result = subprocess.run([sys.executable, "-c", script, str(Path(__file__).resolve().parents[1]), str(effects),
                                 str(self.root / "schema"), str(catalog_path)], capture_output=True, text=True, timeout=300)
        self.assertEqual(result.stdout.strip(), "OK", result.stderr[-2000:])
        (self.book / "book.toml").write_text(BOOK.replace('lore = "测试书"', 'lore = "测试书"\nbacklash = { route = "INJURY_ROUTE_MERIDIAN", strength = 2 }'),
                                            encoding="utf-8")
        self.assertIn("只写 route", "\n".join(tc.check_book(tc.load_book(self.book), self.rules)))

    def test_plain_book_gametest_has_no_lingering_import(self):
        # 没写 backlash 的书（主线全部）生成的 GameTest 不能引效果库 1.5 才有的类。
        self.rules.pipeline.setdefault("catalog", {})["effects_fields"] = True
        self.gen()
        java = next((self.repo / "fabric/src/gametest/java").rglob("DemoCardGameTest.java")).read_text(encoding="utf-8")
        self.assertNotIn("TechniqueLingering", java)

    def test_book_sound_lands_at_strike_and_needs_registered_events(self):
        # 书级音效（Story 417974c 手接的公共池音效收进式卡）：每式出手那一刻放 technique.<式>，事件要在 sounds.json。
        (self.book / "book.toml").write_text(BOOK.replace("schema = 1\n", "schema = 1\nsound = { volume = 0.7, pitch = 1, "
                                                          "jitter = 0.05 }\n"), encoding="utf-8")
        sounds = self.repo / "fabric/src/main/resources/assets/demo/sounds.json"
        sounds.write_text('{"technique.demo_thrust": {}}', encoding="utf-8")
        errors = "\n".join(tc.check_book(tc.load_book(self.book), self.rules))
        self.assertIn("sounds.json 没登记 technique.demo_sweep", errors)
        self.assertNotIn("demo_thrust", errors)
        sounds.write_text('{"technique.demo_thrust": {}, "technique.demo_sweep": {}}', encoding="utf-8")
        self.assertEqual(tc.check_book(tc.load_book(self.book), self.rules), [])
        _, _, clocks, _ = self.gen()
        catalog = parse((self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb").read_text(encoding="utf-8"))
        for definition in catalog["definitions"]:
            form = definition["id"][0].split(":", 1)[1]
            played = [e for e in definition["effects"] if "sound" in e]
            self.assertEqual(len(played), 1)
            self.assertEqual(played[0]["at_millis"], [str(clocks[form].warmup)])
            self.assertEqual(played[0]["sound"][0]["sound_id"], [f"demo:technique.{form}"])

    def test_form_sound_starts_before_the_strike(self):
        # 式级音效：带命名空间的事件比出手早 lead 毫秒起放，最早从起手开始；没写的式照旧没有声音。
        def write(sound):
            card = VOLUME.replace('id = "demo_thrust"\n', f'id = "demo_thrust"\nsound = {sound}\n')
            self.assertNotEqual(card, VOLUME)
            (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
            return "\n".join(tc.check_book(tc.load_book(self.book), self.rules))

        self.assertIn("sound 要写且只写", write('{ event = "other:form.thrust" }'))
        self.assertIn("sound 要写且只写", write('{ event = "form.thrust", lead = 100 }'))
        self.assertIn("sound 要写且只写", write('{ event = "other:form.thrust", lead = 30 }'))
        for lead in (100, 60000):
            self.assertEqual(write(f'{{ event = "other:form.thrust", lead = {lead} }}'), "")
            _, _, clocks, _ = self.gen()
            catalog = parse((self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb").read_text(encoding="utf-8"))
            for definition in catalog["definitions"]:
                form = definition["id"][0].split(":", 1)[1]
                played = [e for e in definition["effects"] if "sound" in e]
                times = [int(e["at_millis"][0]) for e in definition["effects"]]
                self.assertEqual(times, sorted(times))
                if form != "demo_thrust":
                    self.assertEqual(played, [])
                    continue
                self.assertEqual(played[0]["at_millis"], [str(max(0, clocks[form].warmup - lead))])
                self.assertEqual(played[0]["sound"][0]["sound_id"], ["other:form.thrust"])

    def test_shove_and_timing_settle_with_zero_knockback(self):
        # 站位、时机结算（hammer_hook、kaishan_push 等原先手改的）：式卡 shove、timing 出到打击块，写了 shove 击退出 0。
        def write(extra):
            card = VOLUME.replace('knockback = 0.5', f'knockback = 0.5\n{extra}')
            (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
            return "\n".join(tc.check_book(tc.load_book(self.book), self.rules))

        self.assertIn("shove.kind 应为", write('shove = { kind = "SHOVE_FLY" }'))
        self.assertIn("要写且只写 ['distance']", write('shove = { kind = "SHOVE_PULL" }'))
        self.assertIn("要写且只写 ['stagger_millis']", write('timing = { kind = "INTERCEPT", distance = 1 }'))
        self.assertIn("要写且只写 ['punish_multiplier', 'stagger_millis']", write('timing = { kind = "PUNISH", stagger_millis = 1 }'))
        self.assertEqual(write('shove = { kind = "SHOVE_PULL", distance = 1 }\n'
                               'timing = { kind = "INTERCEPT", stagger_millis = 600 }'), "")
        self.gen()
        catalog = parse((self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb").read_text(encoding="utf-8"))
        strikes = [e["weapon_strike"][0] for d in catalog["definitions"] for e in d["effects"] if "weapon_strike" in e]
        self.assertNotIn("shove", strikes[0])
        self.assertEqual(strikes[1]["shove"][0]["kind"], ["SHOVE_PULL"])
        self.assertEqual(strikes[1]["timing"][0]["stagger_millis"], ["600"])
        self.assertEqual(strikes[1]["knockback"][0]["value"], ["0"])
        # 写了 shove 的式进 no_knockback：原版受击击退不能叠在推拉上（式卡击退是 0.5，照旧也要进）。
        still = (self.repo / "fabric/src/main/resources/data/minecraft/tags/damage_type/no_knockback.json")
        self.assertIn("demo:demo_sweep_main_hand", still.read_text(encoding="utf-8"))

    def test_exploit_is_checked_and_written_into_the_strike(self):
        # 接续：式卡 exploit 照 Technique 的规矩先查（条件、后果、各项数值），写对了出到打击块；接续里写了站位，
        # 这一下击退也出 0、进 no_knockback（和式本身写站位同一条规矩）。
        def write(extra):
            card = VOLUME.replace('knockback = 0.5', f'knockback = 0.5\n{extra}')
            (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
            return "\n".join(tc.check_book(tc.load_book(self.book), self.rules))

        self.assertIn("至少要有一项后果", write('exploit = { when = ["腿伤"] }'))
        self.assertIn("exploit.when 应取", write('exploit = { when = ["走神"], dose = 1.5 }'))
        self.assertIn("exploit.when 同一条写了两遍", write('exploit = { when = ["腿伤", "腿伤"], dose = 1.5 }'))
        self.assertIn("exploit.dose 要在 (1, 3]", write('exploit = { when = ["腿伤"], dose = 4 }'))
        self.assertIn("exploit.shove SHOVE_TRIP 要写且只写", write('exploit = { when = ["腿伤"], shove = { kind = "SHOVE_TRIP" } }'))
        self.assertIn("exploit.stagger_millis", write('exploit = { when = ["硬直"], stagger_millis = 9000 }'))
        self.assertIn("status 必填", write('exploit = { when = [{ route = "CHEST_LUNG" }], dose = 1.5 }'))
        good = ('exploit = { when = ["腿伤", "硬直"], dose = 1.5, unblockable = true, '
                'shove = { kind = "SHOVE_TRIP", down_millis = 1200 }, placement = { main = "legs" } }')
        self.assertEqual(write(good), "")
        self.gen()
        catalog = parse((self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb").read_text(encoding="utf-8"))
        strikes = [e["weapon_strike"][0] for d in catalog["definitions"] for e in d["effects"] if "weapon_strike" in e]
        self.assertNotIn("exploit", strikes[0])
        exploit = strikes[1]["exploit"][0]
        self.assertEqual([a["state"] for a in exploit["any"]], [["EXPLOIT_LEG_HURT"], ["EXPLOIT_STAGGERED"]])
        self.assertEqual(exploit["dose_multiplier"][0]["value"], ["1.5"])
        self.assertEqual(exploit["shove"][0]["kind"], ["SHOVE_TRIP"])
        self.assertEqual(exploit["placement"][0]["main"], ["legs"])
        self.assertEqual(exploit["unblockable"], ["true"])
        self.assertEqual(strikes[1]["knockback"][0]["value"], ["0"])
        still = (self.repo / "fabric/src/main/resources/data/minecraft/tags/damage_type/no_knockback.json")
        self.assertIn("demo:demo_sweep_main_hand", still.read_text(encoding="utf-8"))
        # 写了接续的式出一条用例：摆 when 的第一条，核加重、落点、绊倒；没写的式不出。
        java = next((self.repo / "fabric/src/gametest/java").rglob("DemoCardGameTest.java")).read_text(encoding="utf-8")
        self.assertIn('"EXPLOIT_LEG_HURT", 1.5, "legs", true);', java)
        self.assertEqual(java.count("SettlesExploit("), 1)
        self.assertIn("private static void exploit(GameTestHelper test", java)

    def test_shove_or_timing_twist_needs_its_settlement(self):
        # 站位、时机写了就要有结算：拉开认撤步，逼退认拳掌侧向击退，其余只认 shove/timing（TWIST-WIRING 12-16）。
        book = BOOK.replace('lore = "测试书"', 'lore = "测试书"\nplaystyle = "控距离"')
        (self.book / "book.toml").write_text(book, encoding="utf-8")

        def errors(sweep_extra):
            card = VOLUME.replace('clip = "demo_a"', 'clip = "demo_a"\n'
                                  'twist = { kind = "落点", effect = "平视落躯干", part = "躯干" }'
                                  ).replace('clip = "demo_b"', f'clip = "demo_b"\n{sweep_extra}')
            (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
            return "\n".join(tc.check_book(tc.load_book(self.book), self.rules))

        retreat = 'twist = { kind = "站位", sub = "拉开", effect = "退开" }'
        self.assertIn("twist 写了站位·拉开，却没有结算它的字段", errors(retreat))
        self.assertIn("twist 写了站位·拉开", errors(retreat + '\nshove = { kind = "SHOVE_PUSH", distance = 1 }'))
        self.assertEqual(errors(retreat + '\nshove = { kind = "SHOVE_RETREAT", distance = 1 }'), "")
        # 样例式原有朝前上步 1.5 格：朝前上步不算拉开，改成向后撤步才算。
        self.assertIn("twist 写了站位·拉开", errors(retreat))
        VOLUME_BACK = 'lunge = { distance = 1.5, direction = "BACKWARD" }'
        card = VOLUME.replace('lunge = { distance = 1.5 }', VOLUME_BACK).replace(
            'clip = "demo_a"', 'clip = "demo_a"\ntwist = { kind = "落点", effect = "平视落躯干", part = "躯干" }'
        ).replace('clip = "demo_b"', f'clip = "demo_b"\n{retreat}')
        (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
        self.assertEqual(tc.check_book(tc.load_book(self.book), self.rules), [])
        trip = 'twist = { kind = "站位", sub = "绊倒", effect = "站不稳的倒地" }'
        self.assertIn("要写 shove SHOVE_TRIP", errors(trip))
        punish = 'twist = { kind = "时机", sub = "加重", effect = "收招挨打加重" }'
        self.assertIn("要写 timing PUNISH", errors(punish + '\ntiming = { kind = "INTERCEPT", stagger_millis = 600 }'))
        # 接续：写 exploit 才算接上；绊倒本身按腿伤分倒地、踉跄，也认。
        exploit = 'twist = { kind = "接续", effect = "腿伤就加重", needs = "腿伤" }'
        self.assertIn("twist 写了接续，却没有结算它的字段", errors(exploit))
        self.assertEqual(errors(exploit + '\nexploit = { when = ["腿伤"], dose = 1.5 }'), "")
        self.assertNotIn("twist 写了接续", errors(exploit + '\nshove = { kind = "SHOVE_TRIP", down_millis = 1500 }'))

    def test_head_neck_aim_goes_to_its_own_tag_only(self):
        # 瞄颈的式进 aim/head_neck，不再一律进 aim/torso（Story 87da824 手挪过的四式）。
        card = VOLUME.replace('clip = "demo_a"', 'clip = "demo_a"\naim = "head_neck"')
        (self.book / "demo_upper.card.toml").write_text(card, encoding="utf-8")
        self.gen()
        tags = self.repo / "fabric/src/main/resources/data/meridian/tags/damage_type/aim"
        self.assertIn("demo:demo_thrust_main_hand", (tags / "head_neck.json").read_text(encoding="utf-8"))
        torso = (tags / "torso.json").read_text(encoding="utf-8")
        self.assertNotIn("demo:demo_thrust_main_hand", torso)
        self.assertIn("demo:demo_sweep_main_hand", torso)

    def test_gen_check_goes_red_on_a_hand_edited_output(self):
        # gen --check：生成物和式卡生成的逐字节一致才过；手改一处当场红，还原后又过。
        self.gen()
        script = str(Path(tc.__file__).resolve())
        def check(target):
            return subprocess.run([sys.executable, script, "gen", str(target), "--check", "--pa", str(self.pa)],
                                  capture_output=True, text=True)
        self.assertEqual(check(self.book).returncode, 0, check(self.book).stdout)
        catalog = self.repo / "fabric/src/main/resources/data/demo/demo_sword.txtpb"
        original = catalog.read_text(encoding="utf-8")
        catalog.write_text(original.replace("maximum_targets: 1", "maximum_targets: 2", 1), encoding="utf-8")
        red = check(self.book)
        self.assertEqual(red.returncode, 1)
        self.assertIn("demo_sword.txtpb 和式卡生成的不一致", red.stdout, red.stderr)
        self.assertEqual(check(self.repo / "docs/cards").returncode, 1)
        catalog.write_text(original, encoding="utf-8")
        self.assertEqual(check(self.repo / "docs/cards").returncode, 0)

    def test_whole_book_grant_is_passed_through(self):
        # 学卷表里写了 with_prerequisites 的卷原样带进片段，没写的不多出这个键。
        book = self.repo / "docs/cards/demo_sword/book.toml"
        self.gen()
        target = self.repo / "fabric/src/main/resources/data/demo/humanoid_volumes.toml"
        self.assertNotIn("with_prerequisites", target.read_text(encoding="utf-8"))
        text = book.read_text(encoding="utf-8")
        book.write_text(text.replace("chance = 0.5 }", "chance = 0.5, with_prerequisites = true }"), encoding="utf-8")
        self.gen()
        self.assertIn('{ volume = "demo:demo_upper", chance = 0.5, with_prerequisites = true }',
                      target.read_text(encoding="utf-8"))

    def test_existing_files_only_grow_and_second_run_writes_nothing(self):
        self.gen()
        res = self.repo / "fabric/src/main/resources"
        melee = (res / "data/meridian/tags/damage_type/melee.json").read_text(encoding="utf-8")
        self.assertTrue(melee.startswith('{\n  "values": [\n    "demo:old_main_hand",\n    "demo:demo_thrust_main_hand"'))
        mod = json.loads((res / "fabric.mod.json").read_text(encoding="utf-8"))
        self.assertEqual(mod["custom"]["meridian_technique:catalogs"], ["data/demo/old.txtpb", "data/demo/demo_sword.txtpb"])
        self.assertEqual(mod["custom"]["meridian_humanoid:volumes"], "data/demo/humanoid_volumes.toml")
        zh = json.loads((res / "assets/demo/lang/zh_cn.json").read_text(encoding="utf-8"))
        self.assertEqual(zh["a"], "甲")
        self.assertEqual(zh["technique.demo.demo_sweep"], tc.PLACEHOLDER)
        self.assertIn('"demo:demo_upper_scroll"', (res / "data/demo/tags/item/pool.json").read_text(encoding="utf-8"))
        _, tree, _, _ = self.gen()
        self.assertEqual(tree.written, [])

    def test_verify_reports_placeholders_and_missing_icons_then_passes(self):
        self.gen()
        errors = tc.verify(tc.load_book(self.book), self.rules, self.pa, self.root / "no-human")
        self.assertTrue(any("占位未换" in e for e in errors))
        self.assertTrue(any("缺图" in e for e in errors))
        book = tc.load_book(self.book)
        res = self.repo / "fabric/src/main/resources"
        for path in tc.lang_paths(book, tc.Tree(self.repo)):
            data = json.loads(path.read_text(encoding="utf-8"))
            for key in tc.lang_keys(book):
                data[key] = key + "-文字"
            path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        tex = res / "assets/demo/textures"
        for n, rel in enumerate(["gui/technique/demo_thrust.png", "gui/technique/demo_sweep.png",
                                 "item/demo_upper_scroll.png", "gui/scroll/demo_upper.png"]):
            (tex / rel).parent.mkdir(parents=True, exist_ok=True)
            (tex / rel).write_bytes(b"png" + bytes([n]))
        self.gen()  # 目录里的式名跟上语言键
        self.assertEqual(tc.verify(tc.load_book(self.book), self.rules, self.pa, self.root / "no-human"), [])
        (tex / "gui/technique/demo_sweep.png").write_bytes(b"png" + bytes([0]))
        errors = tc.verify(tc.load_book(self.book), self.rules, self.pa, self.root / "no-human")
        self.assertTrue(any("同一份字节" in e for e in errors))

    def test_inner_book_spends_element_qi_and_writes_status_benefit(self):
        # 内功心法（buff 分支）：不握兵器、不出伤害类型；耗本行真元、不收体力；状态挂在一组肌肉上，起手 = 剪辑最后一段 phase 末。
        inner = self.repo / "docs/cards/demo_breath"
        inner.mkdir(parents=True)
        (inner / "book.toml").write_text('schema = 1\nkind = "inner"\nnamespace = "demo"\nbook = "demo_breath"\n'
                                         'lore = "内功"\n\n[gametest]\ndir = "fabric/src/gametest/java"\n'
                                         'package = "dev.kizuna.demo"\nclass = "DemoBreathCardGameTest"\n', encoding="utf-8")
        card = """schema = 1
volume = "breath_upper"
order = 1
realm = "游炁"
tier = "快兵"
family = "内功"
sources = [{ kind = "drop", entity = "minecraft:witch", chance = 0.05, note = "掉落" },
           { kind = "tag", tag = "demo:pool", note = "池子" }]

[[forms]]
id = "breath_wind"
type = "buff"
clip = "demo_breath"
element = "wood"
tissue = "legs"
peaks = ["tempo"]
deviation = [{ quantity = "时长", sigma = -1, reason = "快而短" }]
"""
        (inner / "breath_upper.card.toml").write_text(card, encoding="utf-8")
        assets = self.pa / "src/main/resources/assets/kizuna_players_animation"
        index = json.loads((assets / "player_anim_index.json").read_text(encoding="utf-8"))
        index["animations"].append({"id": "demo_breath", "phases": [[0.0, 0.6], [1.2, 1.8]]})
        (assets / "player_anim_index.json").write_text(json.dumps(index), encoding="utf-8")
        (assets / "animations/demo_breath.animation.json").write_text(json.dumps(
            {"animations": {"x.demo_breath": {"animation_length": 2.5}}}), encoding="utf-8")
        book = tc.load_book(inner)
        self.assertEqual(tc.check_book(book, self.rules), [])
        tree = tc.Tree(book.repo)
        clocks, nums, text = tc.compute(book, self.rules, self.pa, tree)
        tc.generate(book, self.rules, self.pa, tree, clocks, nums, text)
        self.assertEqual((clocks["breath_wind"].warmup, clocks["breath_wind"].recovery), (1800, 700))
        n = nums["breath_wind"]
        self.assertEqual(n.cooldown, n.duration - 2000)
        self.assertLess(n.duration, 24000)
        res = self.repo / "fabric/src/main/resources"
        text = (res / "data/demo/demo_breath.txtpb").read_text(encoding="utf-8")
        catalog = parse(text)
        self.assertEqual(catalog["definitions"][0]["category"], ["BUFF"])
        self.assertNotIn("held_item_rules", text)
        self.assertNotIn("work {", text)  # 内功不收体力
        self.assertIn('attribute: "meridian:wood"', text)
        self.assertIn('tags: "human:meridian_wood"', text)
        self.assertIn('tags: "human:leg_muscle"', text)
        self.assertIn("tempo_peak { value: 1.15 unit: RATIO }", text)
        self.assertFalse((res / "data/demo/damage_type/breath_wind_main_hand.json").exists())
        self.assertIn('"demo:breath_wind"', (res / "assets/meridian_basic_techniques/status_groups/technique.json").read_text(encoding="utf-8"))
        zh = json.loads((res / "assets/demo/lang/zh_cn.json").read_text(encoding="utf-8"))
        self.assertEqual(zh["effect.demo.breath_wind.muscles"], "两腿")
        self.assertEqual(zh["effect.demo.breath_wind"], tc.PLACEHOLDER)
        java = next((self.repo / "fabric/src/gametest/java").rglob("DemoBreathCardGameTest.java")).read_text(encoding="utf-8")
        self.assertIn("Qi.QiAttribute.WOOD", java)
        self.assertIn('"left_liver_meridian", "left_gallbladder_meridian", "right_liver_meridian"', java)
        errors = tc.verify(book, self.rules, self.pa, self.root / "no-human")
        self.assertTrue(any("mob_effect/breath_wind.png" in e for e in errors))
        self.assertFalse(any("副手" in e or "手别" in e for e in errors))
        if catalog_schema.available() and catalog_schema.TECHNIQUE.exists():
            self.assertIsNone(catalog_schema.parse_error(text, catalog_schema.message_class(work=self.root / "schema")))
        bad = card.replace('peaks = ["tempo"]', 'peaks = ["speed"]\nknockback = 1').replace('realm = "游炁"', 'realm = "凡人"')
        (inner / "breath_upper.card.toml").write_text(bad, encoding="utf-8")
        errors = "\n".join(tc.check_book(tc.load_book(inner), self.rules))
        for expected in ("peaks 应为", "不收打击字段", "凡人卷不能放"):
            self.assertIn(expected, errors)

    def test_fist_book_writes_arm_rules_and_limb_strike(self):
        # 拳掌（limb_strike 分支）：书级 arm_rules、不写持物规则；两臂两腿各六块收体力；一个伤害身份不分手，几式可共用；
        # 剪辑没有 impact_window 时取最后一段 phase。照 Framework TechniqueLimbStrikes 的开服校验查卡。
        fist = self.repo / "docs/cards/demo_fist"
        fist.mkdir(parents=True)
        (fist / "book.toml").write_text('schema = 1\nkind = "fist"\nnamespace = "demo"\nbook = "demo_fist"\n'
                                        'arm_rules = { require_grounded = false, base_damage = 4 }\n\n[gametest]\n'
                                        'dir = "fabric/src/gametest/java"\npackage = "dev.kizuna.demo"\n'
                                        'class = "DemoFistCardGameTest"\n', encoding="utf-8")
        card = """schema = 1
volume = "fist_upper"
order = 1
realm = "凡人"
tier = "重兵"
family = "拳掌"
sources = [{ kind = "drop", entity = "minecraft:villager", chance = 0.1, note = "掉落" },
           { kind = "tag", tag = "demo:pool", note = "池子" }]

[[forms]]
id = "fist_jab"
type = "opener"
role = "入门"
clip = "demo_fist"
arm = "REAR_ARM"
damage_type = "fist_torso"
knockback = 0.6

[[forms]]
id = "fist_lift"
type = "rising_cut"
role = "群体"
clip = "demo_fist"
arm = "BOTH_ARMS"
damage_type = "fist_torso"
knockback_kind = "LIFT"
knockback = 0.3
lift_speed = 8
penetration = { organ_share = 0.6, armor_multiplier = 0.5 }
"""
        (fist / "fist_upper.card.toml").write_text(card, encoding="utf-8")
        assets = self.pa / "src/main/resources/assets/kizuna_players_animation"
        index = json.loads((assets / "player_anim_index.json").read_text(encoding="utf-8"))
        index["animations"].append({"id": "demo_fist", "phases": [[0.2, 0.5], {"id": "hit", "start": 0.7, "end": 0.9}]})
        (assets / "player_anim_index.json").write_text(json.dumps(index), encoding="utf-8")
        (assets / "animations/demo_fist.animation.json").write_text(json.dumps(
            {"animations": {"x.demo_fist": {"animation_length": 2.0}}}), encoding="utf-8")
        book = tc.load_book(fist)
        self.assertEqual(tc.check_book(book, self.rules), [])
        tree = tc.Tree(book.repo)
        clocks, nums, text = tc.compute(book, self.rules, self.pa, tree)
        tc.generate(book, self.rules, self.pa, tree, clocks, nums, text)
        self.assertEqual((clocks["fist_jab"].warmup, clocks["fist_jab"].recovery), (900, 1100))
        res = self.repo / "fabric/src/main/resources"
        text = (res / "data/demo/demo_fist.txtpb").read_text(encoding="utf-8")
        catalog = parse(text)
        self.assertNotIn("held_item_rules", text)
        self.assertIn("base_damage { value: 4 unit: DAMAGE_POINT }", text)
        self.assertEqual(text.count('slot_id: "arm_muscles"'), 2)
        self.assertEqual(text.count('slot_id: "leg_muscles"'), 2)
        self.assertIn("knockback_kind: LIFT", text)
        self.assertIn("lift_speed { value: 8 unit: METERS_PER_SECOND }", text)
        self.assertIn("organ_share { value: 0.6 unit: RATIO }", text)
        self.assertEqual(text.count('damage_type_id: "demo:fist_torso"'), 2)
        self.assertIn("angle { value: 60 unit: DEGREE }", text)  # 单体后备锥
        self.assertEqual(len(catalog["definitions"]), 2)
        damage = res / "data/demo/damage_type"
        self.assertEqual(sorted(p.name for p in damage.iterdir()), ["fist_torso.json"])
        tags = res / "data/meridian/tags/damage_type"
        self.assertIn('"demo:fist_torso"', (tags / "kind/blunt.json").read_text(encoding="utf-8"))
        self.assertFalse((tags / "off_hand.json").exists())
        java = next((self.repo / "fabric/src/gametest/java").rglob("DemoFistCardGameTest.java")).read_text(encoding="utf-8")
        self.assertIn("BARE = 4.0", java)
        # 双臂式的期望剂量要乘 Human 的 1.2，单臂式不乘；没有双臂式的书不出这个常量。
        self.assertEqual(java.count(", BARE * BOTH_ARMS);"), card.count('arm = "BOTH_ARMS"'))
        self.assertEqual("BOTH_ARMS = 1.2" in java, 'arm = "BOTH_ARMS"' in card)
        self.assertIn('"demo:fist_torso"', java)
        if catalog_schema.available() and catalog_schema.TECHNIQUE.exists():
            self.assertIsNone(catalog_schema.parse_error(text, catalog_schema.message_class(work=self.root / "schema")))
        bad = card.replace('lift_speed = 8', '').replace('knockback = 0.6', 'knockback = 0.6\nangle = 40\ntwo_hand = 1.2')
        (fist / "fist_upper.card.toml").write_text(bad, encoding="utf-8")
        errors = "\n".join(tc.check_book(tc.load_book(fist), self.rules))
        for expected in ("LIFT 要写 lift_speed", "后备锥固定 60", "不收这些字段"):
            self.assertIn(expected, errors)


    def test_fist_family_pairs_arm_with_clip_and_writes_leg_strikes(self):
        # 拳掌族（pipeline.toml [family."拳掌"]）：用 quanjiao_ 剪辑的式，剪辑要是本式型那段，arm 和 _off 对上；
        # 腿法式型（12-05 接上）写 leg，出 limb_strike 的 leg 分支，书级另写 leg_rules；body 不写时取族表缺省。
        fist = self.repo / "docs/cards/demo_quanjiao"
        fist.mkdir(parents=True)
        head = ('schema = 1\nkind = "fist"\nnamespace = "demo"\nbook = "demo_quanjiao"\n'
                'arm_rules = { require_grounded = false, base_damage = 4 }\n')
        tail = ('\n[gametest]\ndir = "fabric/src/gametest/java"\npackage = "dev.kizuna.demo"\n'
                'class = "DemoQuanjiaoCardGameTest"\n')
        legs = 'leg_rules = { require_grounded = true, base_damage = 3, armor_damage = 0.5, durability_cost = 1 }\n'
        (fist / "book.toml").write_text(head + legs + tail, encoding="utf-8")
        card = """schema = 1
volume = "quanjiao_upper"
order = 1
realm = "凡人"
tier = "重兵"
family = "拳掌"
sources = [{ kind = "drop", entity = "minecraft:villager", chance = 0.1, note = "掉落" },
           { kind = "tag", tag = "demo:pool", note = "池子" }]

[[forms]]
id = "jab"
type = "opener"
role = "入门"
clip = "quanjiao_zhiquan_off"
arm = "FRONT_ARM"
knockback = 0.4

[[forms]]
id = "push"
type = "inch_power"
role = "功能"
clip = "quanjiao_tuizhang"
arm = "REAR_ARM"
knockback = 1.0

[[forms]]
id = "kick"
type = "push_kick"
role = "常规"
clip = "quanjiao_qiandeng"
leg = "REAR_LEG"
knockback = 1.0

[[forms]]
id = "sweep_low"
type = "roundhouse"
role = "群体"
clip = "quanjiao_saotui_off"
leg = "FRONT_LEG"
targets = 3
knockback_kind = "TRIP"
knockback = 1.0
"""
        card += ('\n[[forms]]\nid = "high_jab"\ntype = "opener"\nrole = "常规"\nclip = "quanjiao_zhiquan_gao"\n'
                 'arm = "REAR_ARM"\nknockback = 0.4\n')   # 按参数出的变体
        (fist / "quanjiao_upper.card.toml").write_text(card, encoding="utf-8")
        book = tc.load_book(fist)
        self.assertEqual(tc.check_book(book, self.rules), [])
        push = book.volumes[0].forms[1]
        self.assertEqual(tc.body_of(push, self.rules)["muscles"], ["legs", "core", "arm"])
        # 生成：腿法式出 limb_strike { leg: … }，书上 arm_rules、leg_rules 都写；两腿做主功
        assets = self.pa / "src/main/resources/assets/kizuna_players_animation"
        index = json.loads((assets / "player_anim_index.json").read_text(encoding="utf-8"))
        for clip, length in (("quanjiao_zhiquan_off", 0.68), ("quanjiao_tuizhang", 0.92), ("quanjiao_qiandeng", 1.15),
                             ("quanjiao_saotui_off", 1.55), ("quanjiao_zhiquan_gao", 0.70)):
            index["animations"].append({"id": clip, "phases": [{"id": "hit", "start": length / 3, "end": length / 2}]})
            (assets / f"animations/{clip}.animation.json").write_text(json.dumps(
                {"animations": {f"x.{clip}": {"animation_length": length}}}), encoding="utf-8")
        (assets / "player_anim_index.json").write_text(json.dumps(index), encoding="utf-8")
        tree = tc.Tree(book.repo)
        clocks, nums, text = tc.compute(book, self.rules, self.pa, tree)
        tc.generate(book, self.rules, self.pa, tree, clocks, nums, text)
        res = self.repo / "fabric/src/main/resources"
        text = (res / "data/demo/demo_quanjiao.txtpb").read_text(encoding="utf-8")
        catalog = parse(text)
        self.assertIn("leg_rules {", text)
        self.assertIn("armor_damage { value: 0.5 unit: DAMAGE_POINT }", text)
        self.assertIn("durability_cost: 1", text)
        self.assertEqual(text.count("leg: REAR_LEG"), 1)
        self.assertEqual(text.count("leg: FRONT_LEG"), 1)
        self.assertEqual(text.count("arm: "), 3)
        self.assertEqual(len(catalog["definitions"]), 5)
        java = next((self.repo / "fabric/src/gametest/java").rglob("DemoQuanjiaoCardGameTest.java")).read_text(encoding="utf-8")
        self.assertIn("LEG_BARE = 3.0", java)
        self.assertEqual(java.count(", LEG_BARE);"), 2)
        if catalog_schema.available() and catalog_schema.TECHNIQUE.exists():
            self.assertIsNone(catalog_schema.parse_error(text, catalog_schema.message_class(work=self.root / "schema")))
        # 查卡：手脚对不上剪辑、腿法写了 arm、LIFT、书没写 leg_rules
        bad = (card.replace('clip = "quanjiao_zhiquan_off"', 'clip = "quanjiao_zhiquan"')
               .replace('clip = "quanjiao_tuizhang"', 'clip = "quanjiao_dian"')
               .replace('clip = "quanjiao_qiandeng"', 'clip = "quanjiao_qiandeng_off"')
               .replace('leg = "FRONT_LEG"', 'arm = "FRONT_ARM"')
               .replace('knockback_kind = "TRIP"', 'knockback_kind = "LIFT"\nlift_speed = 6'))
        (fist / "quanjiao_upper.card.toml").write_text(bad, encoding="utf-8")
        (fist / "book.toml").write_text(head + tail, encoding="utf-8")
        errors = "\n".join(tc.check_book(tc.load_book(fist), self.rules))
        for expected in ("arm = FRONT_ARM 要用剪辑 quanjiao_zhiquan_off", "inch_power 剪辑是 ['quanjiao_tuizhang']（或其变体",
                         "leg = REAR_LEG 要用剪辑 quanjiao_qiandeng", "roundhouse 是腿法，写 leg", "不能 LIFT",
                         "book.toml 要写 leg_rules"):
            self.assertIn(expected, errors)

if __name__ == "__main__":
    unittest.main()
