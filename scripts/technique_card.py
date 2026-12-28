#!/usr/bin/env python3
"""式卡骨架生成器（规划 39 第 ③ 步，F3）：从一部书的式卡生成目录、伤害类型、标签、语言键、学卷声明、GameTest 和规格稿。

一部书一个目录 `<内容仓>/docs/cards/<书>/`：`book.toml` 写书，`<卷>.card.toml` 每卷一份。格式见
docs/form-types/card-format.md。数值从 form_type_defaults.toml（回归中心和 σ）与 pipeline.toml（规矩）换算，
时刻从 PA 剪辑索引读，所以式卡里只写式型、定位、剪辑和「偏离」。

    technique_card.py check <书目录>                     只校验式卡
    technique_card.py gen   <书目录> [--pa PA仓] [--dry]  生成（幂等；已有的语言键值不动）
    technique_card.py gen   <书目录> --check             不写文件；生成物和已提交的不逐字节一致就列出来、退出 1
                                                        （生成物只认式卡：谁手改了生成物，这一步当场红）
    technique_card.py gen   <内容仓>/docs/cards --check  同上，逐本核这个目录下的每一部书（内容仓的 check 任务用）
    technique_card.py verify <书目录> [--pa PA仓] [--human 人体仓]
                                                        结构检查：生成物和式卡一致、语言成对无占位、图标齐且不重样、
                                                        剪辑主副手齐且时刻对得上、手别前缀已登记；有错退出 1
    technique_card.py lore  <书目录> --out 稿.json        出给 Gemini 4 的事实材料并调 gemini-lore.py，
                                                        回来的 JSON 用 `lore --apply 稿.json` 写进语言键
"""

import argparse
import hashlib
import json
import math
import re
import subprocess
import sys
import tomllib
from dataclasses import dataclass, field, replace
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parent
DEFAULTS = REPO / "docs/form-types/form_type_defaults.toml"
TABLE = REPO / "docs/form-types/form_types.toml"
PIPELINE = REPO / "docs/form-types/pipeline.toml"
PA_DEFAULT = Path.home() / "Code/Kizuna-Players-Animation"
HUMAN_DEFAULT = Path.home() / "Code/Kizuna-Meridian-Human-Addon"
LORE_SCRIPT = Path.home() / "Code/Kizuna-remote-session/handoff/i5-c4-c8-work/gemini-lore.py"
PLACEHOLDER = "⟦待写⟧"
ROLES = ("入门", "常规", "功能", "群体", "终式", "长控制")
REALMS = ("凡人", "游炁", "真炁")
TIERS = ("快兵", "重兵")
STUDIED_LINES = 4
GENERATED = "由式卡生成（Kizuna-Meridian-Technique-Framework/scripts/technique_card.py gen），不要手改；改式卡后重跑"
VOLUME_KEYS = ("", ".note")
FORM_FIELDS = {"id", "type", "role", "clip", "targets", "angle", "facing", "distance", "knockback", "break_shield",
               "two_hand", "lunge", "body", "deviation", "ai", "follow_up", "note", "name_hint", "statuses", "strike_kind",
               "element", "tissue", "peaks",
               "arm", "knockback_kind", "lift_speed", "knockback_when_blocked", "penetration", "damage_type", "aim",
               "interruptible", "twist", "leg", "placement", "break_through", "shove", "timing", "exploit", "mirror", "sound"}
# 拳掌（limb_strike 分支，12-04）：书写 kind = "fist" 和书级 arm_rules，卷 family = "拳掌"；只认这些字段。
FIST = "拳掌"
FIST_FIELDS = {"id", "type", "role", "clip", "targets", "angle", "facing", "distance", "knockback", "lunge", "deviation",
               "ai", "follow_up", "note", "name_hint", "arm", "knockback_kind", "lift_speed", "knockback_when_blocked",
               "penetration", "damage_type", "aim", "interruptible", "twist", "leg", "placement", "body", "statuses",
               "shove", "timing", "exploit", "sound"}
ARMS = ("FRONT_ARM", "REAR_ARM", "BOTH_ARMS")
# 拳掌书里的腿法式（12-05）：族表 [family."拳掌".leg] 标了的式型写 leg（不写 arm），出 limb_strike 的 leg 分支，书要有 leg_rules。
LEGS = ("FRONT_LEG", "REAR_LEG", "BOTH_LEGS")
STRIKE_KINDS = ("cutting", "piercing", "blunt")
KNOCKBACK_KINDS = ("NONE", "PUSH", "SIDEWAYS", "TRIP", "DOWN", "LIFT")
AIMS = ("torso", "head_neck")
# 站位、时机结算（Framework proto Shove、Timing）：式卡 shove = { kind = "SHOVE_PUSH", distance = 1.2 } 等，timing 同理。
SHOVES = {"SHOVE_PUSH": {"distance"}, "SHOVE_PULL": {"distance"}, "SHOVE_RETREAT": {"distance"},
          "SHOVE_TRIP": {"down_millis"}, "SHOVE_SWAP": set()}
TIMINGS = {"INTERCEPT": {"stagger_millis"}, "PUNISH": {"punish_multiplier", "stagger_millis"}}
# 接续（Technique proto Exploit）：式卡 exploit = { when = ["腿伤", "硬直"], dose = 1.5 } 等。when 写目标此刻身上要有的
# （满足任一条），或 { status = "<状态 ID>", route = "<路>" }；后果至少一项。
EXPLOIT_WHEN = {"腿伤": "EXPLOIT_LEG_HURT", "臂伤": "EXPLOIT_ARM_HURT", "呼吸乱": "EXPLOIT_WINDED",
                "眩晕": "EXPLOIT_DAZED", "硬直": "EXPLOIT_STAGGERED", "倒地": "EXPLOIT_DOWNED",
                "破盾": "EXPLOIT_SHIELD_DOWN"}
EXPLOIT_BONUSES = ("placement", "dose", "statuses", "shove", "unblockable", "stagger_millis")
EXPLOIT_MAX_WHEN = 4
EXPLOIT_MAX_DOSE = 3
EXPLOIT_MAX_STAGGER = 5000
# 书级音效：book.toml 写 sound = { volume, pitch, jitter } 就每式在出手那一刻放 <ns>:technique.<式>（内功在起式）。
SOUND_FIELDS = {"volume", "pitch", "jitter"}
# 式级音效：式写 sound = { event = "命名空间:事件", lead = 毫秒 }，比出手早 lead 毫秒起放（声音里头带起势的用）；盖过书级那一声。
FORM_SOUND_FIELDS = {"event", "lead"}
FORM_SOUND_DEFAULT = {"volume": 0.7, "pitch": 1, "jitter": 0.04}
SOUND_EVENT = re.compile(r"[a-z0-9_.-]+:[a-z0-9_./-]+")
# 落点（Technique b865ba4，proto Placement）：按出手时的俯仰落到部位组；main 必填，low、high 不写等于 main。
PLACEMENT_GROUPS = ("head", "torso", "arms", "legs")
PLACEMENT_FIELDS = ("main", "low", "high")
# 伤害之外的事（用户 12-05，FORMS-GAMEPLAY-TWIST-TASK.md；总表 handoff/i5-c4-c8-work/forms-twist/TABLE.md）。
# 「落点」类已有结算（placement，Technique b865ba4），gen 照那一行写进目录；时机、站位、接续三类的结算字段还没进 Framework，
# 式卡先记总表那一行（类别、细分、效果事实稿、落点部位），check 核格式，gen 写进生成稿。书级 playstyle 写了，打人的式就每式都要有 twist。
TWIST_KINDS = {"落点": (), "时机": ("截击", "加重"), "站位": ("逼退", "拉近", "拉开", "绊倒", "换位"), "接续": ()}
TWIST_PARTS = ("头", "躯干", "臂", "腿")
TWIST_GROUPS = {"头": "head", "躯干": "torso", "臂": "arms", "腿": "legs"}
TWIST_FIELDS = {"kind", "sub", "effect", "part", "low", "high", "needs", "motion_change"}
# 内功心法（buff 分支，12-04）：只认这几样；打击那一套字段写了就报错。
INNER = "内功"
BUFF_FIELDS = {"id", "type", "role", "clip", "deviation", "note", "name_hint", "element", "tissue", "peaks"}
# 五行 → 经（左右各一条，ID <侧>_<经>_meridian）；脏不进槽，内功不收脏腑做功。
ELEMENTS = {"metal": ("lung", "large_intestine"), "wood": ("liver", "gallbladder"), "water": ("kidney", "bladder"),
            "fire": ("heart", "small_intestine"), "earth": ("spleen", "stomach")}
ELEMENT_NAMES = {"metal": "金", "wood": "木", "water": "水", "fire": "火", "earth": "土"}
TISSUES = {"arms": ("human:arm_muscle", "两臂", "Arm "), "legs": ("human:leg_muscle", "两腿", "Leg ")}
PEAKS = ("strength", "burst", "endurance", "recovery", "tempo")
PEAK_NAMES = {"strength": "力量", "burst": "爆发", "endurance": "耐力", "recovery": "恢复", "tempo": "动作速度"}
STATUS_FIELDS = {"id", "strength", "duration_ms", "chance", "spares_mortals", "route"}
# 缠身伤势分路（效果库第 1.5 项，proto TargetStatus.route = 6）。只能写在 pipeline.toml [statuses].routed 列的状态上。
INJURY_ROUTES = ("INJURY_ROUTE_CHEST_LUNG", "INJURY_ROUTE_ABDOMEN", "INJURY_ROUTE_MERIDIAN")
# 残本代价（用户 12-04 定）：书级 backlash = { route = … }，每式出招给施放者自己挂一档这条缠身伤势。
BACKLASH_STATUS = "meridian_technique:internal_injury"
BACKLASH_FIELDS = {"route"}


class CardError(Exception):
    pass


# ── 读式卡 ─────────────────────────────────────────────

@dataclass
class Form:
    id: str
    type: str
    role: str
    clip: str
    targets: int = 1
    angle: float | None = None
    facing: float = 0
    distance: float | None = None
    knockback: float = 0
    break_shield: bool = False
    two_hand: float | None = None
    lunge: dict | None = None
    body: dict | None = None
    deviation: list = field(default_factory=list)
    ai: dict = field(default_factory=dict)
    follow_up: list = field(default_factory=list)
    note: str = ""
    name_hint: str = ""
    statuses: list = field(default_factory=list)
    element: str = ""
    tissue: str = ""
    peaks: list = field(default_factory=list)
    extra: set = field(default_factory=set)
    arm: str = ""
    knockback_kind: str = ""
    lift_speed: float | None = None
    knockback_when_blocked: bool = True
    penetration: dict | None = None
    damage_type: str = ""
    aim: str = "torso"
    interruptible: bool = True
    twist: dict | None = None
    limb: bool = False  # 卷 family = 拳掌 时由 load_volume 标上
    leg: str = ""  # 拳掌书的腿法式：FRONT_LEG / REAR_LEG / BOTH_LEGS（和 arm 二选一）
    placement: dict | None = None  # 落点：{ main, low, high }
    strike_kind: str = ""  # 这一式的伤害类别，盖过书级（刀背拍、刀面砸写 blunt）
    # 破盾的破法：缺省是被盾挡住后让盾进冷却；连盾带人劈开、撞开的重手写 break_through = true，先破盾、这一下照样打到人。
    break_through: bool = False
    shove: dict | None = None  # 站位结算：写了就这一下击退出 0（拳掌击退方式出 NONE），人由 shove 推拉绊换
    timing: dict | None = None  # 时机结算：截击等
    exploit: dict | None = None  # 接续结算：目标此刻身上有 when 里任一样，这一下多一层后果
    sound: dict | None = None  # 式级音效：{ event, lead }
    mirror: bool = True  # 打身侧的式：副手剪辑是主手的镜像，副手打另一侧；两手的剪辑往同一侧打才写 false

    @property
    def moves(self):
        """这一下会由站位结算挪人（式本身的或接续里的）：击退要出 0，伤害类型进 no_knockback。"""
        return bool(self.shove or (self.exploit or {}).get("shove"))

    @property
    def side(self):
        """打身侧：扇区不在正前也不在正后，左右手打的不一定是同一侧。"""
        return abs(self.facing) not in (0, 180)

    def facing_for(self, hand):
        """惯用右手的人用这只手出这一式，扇区偏向哪边（同 TechniqueStrikeSides.resolve）。"""
        return -self.facing if self.side and self.mirror and hand == "OFF_HAND" else self.facing

    @property
    def inner(self):
        return self.type == "buff"


@dataclass
class Volume:
    id: str
    order: int
    realm: str
    tier: str
    family: str
    prerequisite: str | None
    forms: list
    sources: list
    path: Path
    draw_pool: bool = False
    sect_taught: bool = False


@dataclass
class Book:
    dir: Path
    repo: Path
    namespace: str
    id: str
    weapon_tag: str
    refusal_key: str
    catalog: str
    handed_prefix: object  # 一个前缀，或同命名空间的几个前缀（借几套剪辑时）
    gametest: dict
    humanoid: list
    volumes: list
    lore: str = ""
    weapon_items: list = None
    strike_kind: str = ""
    injury_kind: str = "CUTTING"
    kind: str = "weapon"  # weapon：兵器书；inner：内功心法；fist：拳掌（不握兵器、不分手、书级 arm_rules）
    arm_rules: dict = None
    playstyle: str = ""  # 一部书的打法特点（总表卡首那一句）
    backlash: dict = None  # 残本代价：{ route = "INJURY_ROUTE_MERIDIAN" }，每式写 caster_cost
    leg_rules: dict = None  # 有腿法式的拳掌书：{ require_grounded, base_damage, armor_damage, durability_cost }
    sound: dict = None  # 书级音效：{ volume, pitch, jitter }，见 SOUND_FIELDS
    origin: str = ""  # 功法来路 ID，如 meridian_story:escort；空串不写，来路不详

    @property
    def inner(self):
        return self.kind == "inner"

    @property
    def fist(self):
        return self.kind == "fist"

    @property
    def presentation_namespace(self):
        return self.prefixes[0].split(":", 1)[0] if self.prefixes else self.namespace

    @property
    def prefixes(self):
        if not self.handed_prefix:
            return []
        return [self.handed_prefix] if isinstance(self.handed_prefix, str) else list(self.handed_prefix)

    def full(self, path):
        return f"{self.namespace}:{path}"


def load_book(directory):
    directory = Path(directory).resolve()
    head = tomllib.loads((directory / "book.toml").read_text(encoding="utf-8"))
    repo = directory.parents[2] if directory.parent.name == "cards" else Path(head["repo"])
    kind = head.get("kind", "weapon")
    if kind not in ("weapon", "inner", "fist"):
        raise CardError("book.toml 的 kind 应为 weapon、inner 或 fist")
    if kind == "fist" and "arm_rules" not in head:
        raise CardError("拳掌书要写 arm_rules = { require_grounded = …, base_damage = … }")
    required = ("namespace", "book", "gametest") if kind in ("inner", "fist") else (
        "namespace", "book", "weapon_tag", "refusal_key", "handed_prefix", "gametest")
    for key in required:
        if key not in head:
            raise CardError(f"book.toml 缺 {key}")
    book = Book(directory, repo, head["namespace"], head["book"], head.get("weapon_tag", ""), head.get("refusal_key", ""),
                head.get("catalog", f"data/{head['namespace']}/{head['book']}.txtpb"), head.get("handed_prefix", []),
                head["gametest"], head.get("humanoid", []), [], head.get("lore", ""),
                head.get("weapon_items", []), head.get("strike_kind", ""), head.get("injury_kind", "CUTTING"), kind,
                head.get("arm_rules"), head.get("playstyle", ""), head.get("backlash"), head.get("leg_rules"),
                head.get("sound"), head.get("origin", ""))
    if book.origin and not re.fullmatch(r"[a-z0-9_.-]+:[a-z0-9_./-]+", book.origin):
        raise CardError("book.toml 的 origin 应为 命名空间:路径")
    for path in sorted(directory.glob("*.card.toml")):
        book.volumes.append(load_volume(path))
    book.volumes.sort(key=lambda v: v.order)
    if not book.volumes:
        raise CardError(f"{directory} 下没有 *.card.toml")
    return book


def load_volume(path):
    data = tomllib.loads(path.read_text(encoding="utf-8"))
    where = path.name
    for key in ("volume", "order", "realm", "tier", "family", "forms"):
        if key not in data:
            raise CardError(f"{where} 缺 {key}")
    if data["realm"] not in REALMS:
        raise CardError(f"{where} realm 应为 {REALMS}")
    if data["tier"] not in TIERS:
        raise CardError(f"{where} tier 应为 {TIERS}")
    forms = []
    for raw in data["forms"]:
        unknown = set(raw) - FORM_FIELDS
        if unknown:
            raise CardError(f"{where} 式 {raw.get('id')} 有不认得的字段 {sorted(unknown)}")
        for key in ("id", "type", "clip"):
            if key not in raw:
                raise CardError(f"{where} 有一式缺 {key}")
        role = raw.get("role", "常规")
        if role not in ROLES:
            raise CardError(f"{where} 式 {raw['id']} 的 role 应为 {ROLES}")
        forms.append(Form(raw["id"], raw["type"], role, raw["clip"], raw.get("targets", 1), raw.get("angle"),
                          raw.get("facing", 0), raw.get("distance"), raw.get("knockback", 0),
                          raw.get("break_shield", False), raw.get("two_hand"), raw.get("lunge"), raw.get("body"),
                          raw.get("deviation", []), raw.get("ai", {}), raw.get("follow_up", []), raw.get("note", ""),
                          raw.get("name_hint", ""), raw.get("statuses", []), raw.get("element", ""),
                          raw.get("tissue", ""), raw.get("peaks", []), set(raw), raw.get("arm", ""),
                          raw.get("knockback_kind", ""), raw.get("lift_speed"), raw.get("knockback_when_blocked", True),
                          raw.get("penetration"), raw.get("damage_type", ""), raw.get("aim", "torso"),
                          raw.get("interruptible", True), raw.get("twist"), data["family"] == FIST, raw.get("leg", ""),
                          raw.get("placement"), raw.get("strike_kind", ""), raw.get("break_through", False),
                          raw.get("shove"), raw.get("timing"), raw.get("exploit"), raw.get("sound"), raw.get("mirror", True)))
    sources = data.get("sources", [])
    for form in forms:
        form.family = data["family"]       # 兵器族的缺省（pipeline.toml [family.<族>]）按式取，见 family_rule
    if not isinstance(data.get("draw_pool", False), bool):
        raise CardError(f"{where} draw_pool 应为 true 或 false")
    if not isinstance(data.get("sect_taught", False), bool):
        raise CardError(f"{where} sect_taught 应为 true 或 false")
    return Volume(data["volume"], data["order"], data["realm"], data["tier"], data["family"], data.get("prerequisite"),
                  forms, sources, path, data.get("draw_pool", False), data.get("sect_taught", False))


# ── 规矩和回归表 ───────────────────────────────────────

@dataclass
class Rules:
    pipeline: dict
    defaults: dict
    table: dict

    @classmethod
    def load(cls):
        return cls(tomllib.loads(PIPELINE.read_text(encoding="utf-8")),
                   tomllib.loads(DEFAULTS.read_text(encoding="utf-8")),
                   tomllib.loads(TABLE.read_text(encoding="utf-8")))

    def band(self, tid, tier, quantity):
        bands = self.defaults["types"][tid].get("bands", {})
        for name in (tier, *[t for t in TIERS if t != tier]):
            if name in bands and quantity in bands[name]:
                return bands[name][quantity]["center"], name
        raise CardError(f"式型 {tid} 没有 {quantity} 的中心")

    def sigma(self, quantity):
        return self.defaults["sigma"][quantity]

    def hints(self, tid):
        return dict(self.defaults["types"][tid].get("ai_hints", {}))


BODY_MUSCLES = ("arm", "legs", "core")
BODY_ABILITIES = ("force", "burst", "endurance")


def family_rule(form, rules, key):
    """兵器族对某式型的覆盖（pipeline.toml [family.<族>.<key>]），没有返回 None。长兵族（12-03）用它给戳、扫、挑、回身刺
    自己的打击形状和身体加成，不改剑的式型缺省。"""
    return rules.pipeline.get("family", {}).get(getattr(form, "family", ""), {}).get(key, {}).get(form.type)


def body_of(form, rules):
    """身体加成：式卡写了用式卡，没写按兵器族、再按式型缺省；带上步的另加腿。返回 {muscles, abilities, range}。"""
    table = rules.pipeline["body"]
    base = form.body or family_rule(form, rules, "body") or table.get(form.type, table["default"])
    muscles = list(base.get("muscles", []))
    abilities = [base.get("ability")] if base.get("ability") else []
    if form.lunge and not form.body:
        for m in table["lunge"]["muscles"]:
            if m not in muscles:
                muscles.append(m)
        if table["lunge"]["ability"] not in abilities:
            abilities.append(table["lunge"]["ability"])
    return {"muscles": muscles, "abilities": abilities, "range": list(base.get("range", []))}


def status_errors(form, rules, where):
    """命中挂状态：只能引用 pipeline.toml [statuses] 里登记过的状态 ID，字段和范围照 TargetStatus。"""
    known = rules.pipeline["statuses"]["known"]
    routed = set(rules.pipeline["statuses"].get("routed", []))
    lingering = set(rules.pipeline["statuses"].get("lingering", []))
    errors, seen = [], set()
    if len(form.statuses) > 4:
        errors.append(f"{where}：命中挂状态最多 4 条")
    if form.statuses and not rules.pipeline.get("catalog", {}).get("effects_fields", False):
        errors.append(f"{where}：命中挂状态要等效果库合进主线、pipeline.toml [catalog] effects_fields 打开后才能用")
    for status in form.statuses:
        unknown = set(status) - STATUS_FIELDS
        sid = status.get("id")
        if unknown:
            errors.append(f"{where}：挂状态有不认得的字段 {sorted(unknown)}")
        if sid not in known:
            errors.append(f"{where}：挂状态 {sid} 没登记（可用 {sorted(known)}；新状态先写进模组的状态文件）")
        if sid in seen:
            errors.append(f"{where}：同一状态 {sid} 写了两条")
        seen.add(sid)
        if not 0 < status.get("strength", 1) <= 4:
            errors.append(f"{where}：挂状态 {sid} 的 strength 要在 (0, 4]")
        if not 0 <= status.get("duration_ms", 0) <= 300000:
            errors.append(f"{where}：挂状态 {sid} 的 duration_ms 要在 [0, 300000]")
        if not 0 < status.get("chance", 1) <= 1:
            errors.append(f"{where}：挂状态 {sid} 的 chance 要在 (0, 1]")
        if "route" in status:
            if status["route"] not in INJURY_ROUTES:
                errors.append(f"{where}：挂状态 {sid} 的 route 应取 {list(INJURY_ROUTES)}")
            if sid not in routed:
                errors.append(f"{where}：route 只能写在分路的缠身伤势上（{sorted(routed)}），{sid} 不分路，框架启动会报错")
        if sid in lingering and "duration_ms" in status:
            errors.append(f"{where}：{sid} 是缠身伤势，不按时消失，不许写 duration_ms")
    return errors


def placement_errors(form, where):
    """落点：照 Framework TechniquePlacements.validate 先查一遍；组名只认人形的四组。"""
    if form.placement is None:
        return []
    if not isinstance(form.placement, dict) or "main" not in form.placement:
        return [f"{where}：placement 要写成 {{ main = \"torso\", low = \"legs\", high = \"head\" }}，main 必填"]
    errors = []
    unknown = set(form.placement) - set(PLACEMENT_FIELDS)
    if unknown:
        errors.append(f"{where}：placement 有不认得的字段 {sorted(unknown)}")
    for key in PLACEMENT_FIELDS:
        if key in form.placement and form.placement[key] not in PLACEMENT_GROUPS:
            errors.append(f"{where}：placement.{key} 应取 {PLACEMENT_GROUPS}")
    return errors


def placement_of(form):
    """目录里的落点：式卡写了 placement 用它；没写而 twist 是「落点」类的，照总表那一行（主、低、仰）。"""
    if form.placement or not form.twist or form.twist.get("kind") != "落点":
        return form.placement or {}
    return {key: TWIST_GROUPS[form.twist[source]] for key, source in (("main", "part"), ("low", "low"), ("high", "high"))
            if source in form.twist}


def shield_text(form, plain="是", none=""):
    """文档里写破盾：挡后让盾进冷却写 plain，连盾带人先破后打另注。"""
    if not form.break_shield:
        return none
    if form.break_through:
        return plain + "（连盾带人）"
    return plain


def weapon_shield(book):
    """书上兵器类的破盾放行：书里有破盾的式才放行，缺省破法是挡后冷却；没有就不破（Framework 加载时会拒绝写了破盾却不放行的书）。"""
    if any(f.break_shield for v in book.volumes for f in v.forms):
        return "COOLDOWN_AFTER_BLOCK"
    return "NO_SHIELD_BREAK"


def placement_lines(form):
    placement = placement_of(form)
    if not placement:
        return []
    fields = " ".join(f'{key}: "{placement[key]}"' for key in PLACEMENT_FIELDS if key in placement)
    return [f"      placement {{ {fields} }}"]


def backlash_errors(book, rules):
    """残本代价：书级 backlash 只认 route；框架要求分路伤势必写 route，不许写强度、几率、时长（固定一档）。"""
    if book.backlash is None:
        return []
    errors = []
    if not effects_fields(rules):
        errors.append("book.toml backlash（残本代价）要等效果库合进主线、pipeline.toml [catalog] effects_fields 打开后才能用")
    if not isinstance(book.backlash, dict):
        return errors + ["book.toml backlash 要写成 { route = \"INJURY_ROUTE_MERIDIAN\" }"]
    unknown = set(book.backlash) - BACKLASH_FIELDS
    if unknown:
        errors.append(f"book.toml backlash 有不认得的字段 {sorted(unknown)}（残本代价固定一档，只写 route）")
    if book.backlash.get("route") not in INJURY_ROUTES:
        errors.append(f"book.toml backlash.route 应取 {list(INJURY_ROUTES)}")
    if BACKLASH_STATUS not in rules.pipeline["statuses"].get("routed", []):
        errors.append(f"pipeline.toml [statuses].routed 里没有 {BACKLASH_STATUS}，残本代价挂不上")
    if book.inner:
        errors.append("内功书没有打击，不收残本代价（caster_cost 只在 weapon_strike、limb_strike 上）")
    return errors


def backlash_key(book):
    return f"book.{book.namespace}.{book.id}.backlash"


def caster_cost_lines(book):
    """书级 backlash → 每式 caster_cost：给施放者经脉一档内伤，框架发 <message_key>.1/.2/.3/.capped。"""
    return ["      caster_cost {",
            f'        statuses {{ status_id: "{BACKLASH_STATUS}" route: {book.backlash["route"]} }}',
            f'        message_key: "{backlash_key(book)}"', "      }"]


def check_book(book, rules):
    """式卡本身对不对：式型、兵器族、偏离量名、补偿说明、承接引用、禁用式型、ID 不重。"""
    errors = []
    forbidden = set(rules.pipeline.get("forbidden", {}).get("types", []))
    allowed = set(rules.pipeline["deviation"]["with_clip"])
    ids = [f.id for v in book.volumes for f in v.forms]
    for dup in {i for i in ids if ids.count(i) > 1}:
        errors.append(f"式 ID 重复：{dup}")
    volume_ids = {v.id for v in book.volumes}
    errors += backlash_errors(book, rules)
    errors += sound_errors(book)
    for volume in book.volumes:
        if (volume.family == INNER) != book.inner:
            errors.append(f"{volume.id}：内功卷只能放在 kind = \"inner\" 的书里，兵器卷不能放进内功书")
        if (volume.family == FIST) != book.fist:
            errors.append(f"{volume.id}：拳掌卷只能放在 kind = \"fist\" 的书里（书级 arm_rules），别的卷不能放进拳掌书")
        if volume.prerequisite and volume.prerequisite not in volume_ids:
            errors.append(f"{volume.id} 的前置卷 {volume.prerequisite} 不在本书")
        # 鬼市残本（orch 12-03）只登记「鬼市旧书摊」一条，是唯一不要两条来源的例外。
        ghost = any(s.get("kind") == "ghost_market" for s in volume.sources)
        if len(volume.sources) < (1 if ghost else 2):
            errors.append(f"{volume.id} 来源不足两条（orch 12-03：每卷至少两条）")
        for form in volume.forms:
            where = f"{volume.id}/{form.id}"
            if "mirror" in form.extra and not form.side:
                errors.append(f"{where}：只有打身侧的式（facing 不是 0、180）才写 mirror")
            spec = rules.table["types"].get(form.type)
            if spec is None:
                errors.append(f"{where}：式型 {form.type} 不在式型表")
                continue
            if form.type in forbidden:
                errors.append(f"{where}：式型 {form.type} 不进流水线（通用格挡只此一式，守式手做）")
            waiting = rules.pipeline.get("pending", {}).get(form.type)
            if waiting:
                errors.append(f"{where}：式型 {form.type} 还不能量产，{waiting}")
                continue
            family = rules.pipeline.get("family", {}).get(volume.family, {})
            if volume.family not in spec["families"] and form.type not in family.get("types", {}):
                errors.append(f"{where}：式型 {form.type} 没有 {volume.family} 族的动作，要走新族")
            if form.inner:
                errors += buff_errors(form, volume, rules, where)
                continue
            if form.limb:
                errors += limb_errors(form, where, is_leg(form, rules), book)
            errors += family_clip_errors(form, family, volume.family, where)
            for dev in form.deviation:
                if dev.get("quantity") not in allowed:
                    errors.append(f"{where}：偏离量 {dev.get('quantity')} 不认得或剪辑已定（可偏 {sorted(allowed)}）")
                if abs(dev.get("sigma", 0)) > 2 and not dev.get("pays"):
                    errors.append(f"{where}：偏离 {dev.get('quantity')} 超过 2σ 没写 pays")
                if not dev.get("reason"):
                    errors.append(f"{where}：偏离 {dev.get('quantity')} 没写 reason")
            for link in form.follow_up:
                if link.get("from") not in ids:
                    errors.append(f"{where}：承接的前式 {link.get('from')} 不在本书")
            body = body_of(form, rules)
            if not body["muscles"] or not body["abilities"] or len(body["range"]) != 2:
                errors.append(f"{where}：身体加成（body）不能空：要 muscles、ability、range 两个数")
            elif set(body["muscles"]) - set(BODY_MUSCLES) or set(body["abilities"]) - set(BODY_ABILITIES):
                errors.append(f"{where}：身体加成的部位应取 {BODY_MUSCLES}、能力取 {BODY_ABILITIES}")
            elif not 0 < body["range"][0] <= 1 <= body["range"][1]:
                errors.append(f"{where}：身体加成系数范围要包住 1")
            errors += status_errors(form, rules, where)
            errors += placement_errors(form, where)
            errors += settle_errors(form, where)
            errors += exploit_errors(form, rules, where)
            if form.strike_kind and form.strike_kind not in STRIKE_KINDS:
                errors.append(f"{where}：strike_kind 应取 {STRIKE_KINDS}")
            if form.two_hand is not None:
                # Framework 主线 TechniqueCombatEffects.validateDamageTypes：显式主副手伤害身份不能启用双手握持。
                # 流水线每式都要显式身份（aim/torso、kind、off_hand、no_knockback 标签挂在它上面），所以双手先不进流水线。
                errors.append(f"{where}：two_hand 不进流水线（Framework 主线不许显式主副手伤害身份配双手握持，开服即报错）")
            if form.lunge and not 0 < form.lunge.get("distance", 0) <= 4:
                errors.append(f"{where}：lunge.distance 要在 (0, 4] 格")
            if form.break_through and not form.break_shield:
                errors.append(f"{where}：break_through 只给破盾的式（break_shield = true）")
            if volume.realm == "凡人" and (form.break_shield or form.lunge):
                errors.append(f"{where}：凡人卷只收肌肉做功的单纯打击（规划 39 §2.2），破盾和位移放到游炁卷以上")
            errors += twist_errors(form, book, where)
    return errors

def settle_errors(form, where):
    """站位、时机结算：只认框架有的种类，每种只写它该有的数。"""
    errors = []
    for name, table, value in (("shove", SHOVES, form.shove), ("timing", TIMINGS, form.timing)):
        if value is None:
            continue
        kind = value.get("kind")
        if kind not in table:
            errors.append(f"{where}：{name}.kind 应为 {sorted(table)}")
            continue
        wrong = set(value) - {"kind"} ^ table[kind]
        if wrong:
            errors.append(f"{where}：{name} {kind} 要写且只写 {sorted(table[kind])}")
    return errors


def sound_event_ids(book):
    """内容仓 assets/<ns>/sounds.json 里登记的声音事件名。"""
    path = book.repo / "fabric/src/main/resources/assets" / book.namespace / "sounds.json"
    return set(json.loads(path.read_text(encoding="utf-8"))) if path.exists() else set()


def sound_errors(book):
    """书级音效：三个数都要写；每式的 technique.<式> 事件要在 sounds.json 里登记。"""
    errors = [f"{v.id}/{f.id}：sound 要写且只写 event（命名空间:事件）和 lead（非负、50 的倍数）" for v in book.volumes for f in v.forms
              if f.sound is not None and not form_sound_valid(f.sound)]
    if book.sound is None:
        return errors
    if set(book.sound) != SOUND_FIELDS:
        return errors + [f"book.toml 的 sound 要写且只写 {sorted(SOUND_FIELDS)}"]
    events = sound_event_ids(book)
    return errors + [f"{v.id}/{f.id}：sounds.json 没登记 technique.{f.id}" for v in book.volumes for f in v.forms
                     if f.sound is None and f"technique.{f.id}" not in events]


def form_sound_valid(sound):
    """式级音效两个字段都写对了。"""
    return (set(sound) == FORM_SOUND_FIELDS and bool(SOUND_EVENT.fullmatch(str(sound["event"])))
            and type(sound["lead"]) is int and sound["lead"] >= 0 and sound["lead"] % 50 == 0)


def sound_at(form, at):
    """声音起放的时刻：式级音效比出手早 lead 毫秒，最早从起手开始。"""
    return max(0, at - form.sound["lead"]) if form.sound else at


def sound_lines(book, form, at):
    """这一式在 at 毫秒出手时放的声音：式写了 sound 用式的，书写了 sound 用 technique.<式>。"""
    if book.sound is None and form.sound is None:
        return []
    s = FORM_SOUND_DEFAULT if book.sound is None else book.sound
    event = form.sound["event"] if form.sound else f"{book.namespace}:technique.{form.id}"
    return ["  effects {", f"    at_millis: {sound_at(form, at)}", "    sound {",
            f'      sound_id: "{event}" anchor: CASTER',
            f"      volume {{ value: {num(s['volume'])} unit: RATIO }} pitch {{ value: {num(s['pitch'])} unit: RATIO }} "
            f"pitch_jitter {{ value: {num(s['jitter'])} unit: RATIO }}", "    }", "  }"]


def settle_lines(form):
    """站位、时机结算两行（写在打击块里 dedup_group 后面）。"""
    lines = []
    if form.shove:
        lines.append(f"      shove {shove_line(form.shove)}")
    if form.timing:
        timing = form.timing
        punish = ""
        if "punish_multiplier" in timing:
            punish = f" punish_multiplier {{ value: {num(timing['punish_multiplier'])} unit: RATIO }}"
        lines.append(f"      timing {{ kind: {timing['kind']}{punish} stagger_millis: {timing['stagger_millis']} }}")
    return lines + exploit_lines(form)


def shove_line(shove):
    """一条站位结算的目录写法（不带缩进和字段名）。"""
    kind = shove["kind"]
    if "distance" in shove:
        return f"{{ kind: {kind} distance {{ value: {num(shove['distance'])} unit: METER }} }}"
    if "down_millis" in shove:
        return f"{{ kind: {kind} down_millis: {shove['down_millis']} }}"
    return f"{{ kind: {kind} }}"


def exploit_lines(form):
    """接续结算块（写在打击块里站位、时机后面）：条件、再按 proto 字段次序写后果。"""
    exploit = form.exploit
    if not exploit:
        return []
    lines = ["      exploit {"]
    for when in exploit["when"]:
        if isinstance(when, str):
            lines.append(f"        any {{ state: {EXPLOIT_WHEN[when]} }}")
            continue
        route = f" route: {when['route']}" if "route" in when else ""
        lines.append(f'        any {{ state: EXPLOIT_HAS_STATUS status_id: "{when["status"]}"{route} }}')
    if "placement" in exploit:
        placement = exploit["placement"]
        fields = " ".join(f'{key}: "{placement[key]}"' for key in PLACEMENT_FIELDS if key in placement)
        lines.append(f"        placement {{ {fields} }}")
    if "dose" in exploit:
        lines.append(f"        dose_multiplier {{ value: {num(exploit['dose'])} unit: RATIO }}")
    if exploit.get("statuses"):
        lines += ["  " + line for line in target_status_lines(with_fields(form, statuses=exploit["statuses"]))]
    if "shove" in exploit:
        lines.append(f"        shove {shove_line(exploit['shove'])}")
    if exploit.get("unblockable"):
        lines.append("        unblockable: true")
    if "stagger_millis" in exploit:
        lines.append(f"        stagger_millis: {exploit['stagger_millis']}")
    return lines + ["      }"]


def with_fields(form, **changes):
    """同一式换几个字段，借单式的校验和写法去查、写接续里的同名项。"""
    return replace(form, **changes)


def exploit_errors(form, rules, where):
    """接续：照 Technique TechniqueExploits.validate 先查一遍，各项后果借单式同名字段的规矩。"""
    exploit = form.exploit
    if exploit is None:
        return []
    if not isinstance(exploit, dict):
        return [f"{where}：exploit 要写成 {{ when = [\"腿伤\"], dose = 1.5 }} 这样的表"]
    errors = []
    unknown = set(exploit) - {"when", *EXPLOIT_BONUSES}
    if unknown:
        errors.append(f"{where}：exploit 有不认得的字段 {sorted(unknown)}")
    when = exploit.get("when")
    if not isinstance(when, list) or not 0 < len(when) <= EXPLOIT_MAX_WHEN:
        errors.append(f"{where}：exploit.when 要写 1–{EXPLOIT_MAX_WHEN} 条（满足任一条就成立）")
        when = []
    seen = []
    for item in when:
        if isinstance(item, dict):
            if set(item) - {"status", "route"} or not item.get("status"):
                errors.append(f"{where}：exploit.when 带状态的写 {{ status = \"<状态 ID>\", route = \"<路>\" }}，status 必填")
        elif item not in EXPLOIT_WHEN:
            errors.append(f"{where}：exploit.when 应取 {sorted(EXPLOIT_WHEN)}，或带状态的表")
        if item in seen:
            errors.append(f"{where}：exploit.when 同一条写了两遍：{item}")
        seen.append(item)
    if not any(key in exploit for key in EXPLOIT_BONUSES if key != "unblockable") and not exploit.get("unblockable"):
        errors.append(f"{where}：exploit 至少要有一项后果 {list(EXPLOIT_BONUSES)}")
    if "dose" in exploit and not 1 < exploit["dose"] <= EXPLOIT_MAX_DOSE:
        errors.append(f"{where}：exploit.dose 要在 (1, {EXPLOIT_MAX_DOSE}]")
    stagger = exploit.get("stagger_millis")
    if stagger is not None and not (isinstance(stagger, int) and 0 < stagger <= EXPLOIT_MAX_STAGGER):
        errors.append(f"{where}：exploit.stagger_millis 要是 (0, {EXPLOIT_MAX_STAGGER}] 的整数毫秒")
    if "unblockable" in exploit and not isinstance(exploit["unblockable"], bool):
        errors.append(f"{where}：exploit.unblockable 写 true 或 false")
    sub = with_fields(form, placement=exploit.get("placement"), statuses=exploit.get("statuses", []),
                    shove=exploit.get("shove"), timing=None)
    errors += [e.replace(f"{where}：", f"{where}：exploit.", 1) for e in placement_errors(sub, where)]
    errors += [e.replace(f"{where}：", f"{where}：exploit.", 1) for e in settle_errors(sub, where)]
    if exploit.get("statuses"):
        errors += [e.replace(f"{where}：", f"{where}：exploit.", 1) for e in status_errors(sub, rules, where)]
    return errors


def twist_errors(form, book, where):
    """伤害之外的事：书写了 playstyle 就每个打人的式都要有，格式照总表。"""
    twist = form.twist
    if twist is None:
        return [f"{where}：书写了 playstyle，打人的式要写 twist（总表 forms-twist/TABLE.md 那一行）"] if book.playstyle else []
    if not book.playstyle:
        return [f"{where}：写了 twist，book.toml 也要写 playstyle（一部书的打法特点）"]
    errors = []
    unknown = set(twist) - TWIST_FIELDS
    if unknown:
        errors.append(f"{where}：twist 有不认得的字段 {sorted(unknown)}")
    kind = twist.get("kind")
    if kind not in TWIST_KINDS:
        return errors + [f"{where}：twist.kind 应为 {sorted(TWIST_KINDS)}"]
    subs = TWIST_KINDS[kind]
    if subs and twist.get("sub") not in subs:
        errors.append(f"{where}：{kind}的 twist.sub 应为 {subs}")
    if not subs and "sub" in twist:
        errors.append(f"{where}：{kind}不分细类，别写 sub")
    if not twist.get("effect"):
        errors.append(f"{where}：twist.effect 要写效果（事实稿，待 Gemini）")
    for key in ("part", "low", "high"):
        if key in twist and twist[key] not in TWIST_PARTS:
            errors.append(f"{where}：twist.{key} 应为 {TWIST_PARTS}")
    if kind == "落点" and "part" not in twist:
        errors.append(f"{where}：落点要写主部位 twist.part")
    if kind == "接续" and not twist.get("needs"):
        errors.append(f"{where}：接续要写 twist.needs（目标身上要有的状态）")
    return errors + twist_settle_errors(form, kind, twist.get("sub"), where)


# 站位、时机、接续写了就要有宿主真结算的东西（TWIST-WIRING 12-16：写了却不生效等于说明文字在骗人）。
# 每个细类认哪些写法：站位结算 shove、时机结算 timing；拉近、拉开也认施放者自己上步/撤步（lunge 方向），
# 拳掌的逼退也认侧向击退（站位结算没有往侧面推的种类）。
TWIST_SETTLES = {
    ("站位", "逼退"): "shove SHOVE_PUSH，或拳掌 knockback_kind = \"SIDEWAYS\" 且 knockback > 0",
    ("站位", "拉近"): "shove SHOVE_PULL，或 lunge 朝前（FORWARD、TOWARD_TARGET）",
    ("站位", "拉开"): "shove SHOVE_RETREAT，或 lunge 向后（BACKWARD）",
    ("站位", "绊倒"): "shove SHOVE_TRIP",
    ("站位", "换位"): "shove SHOVE_SWAP",
    ("时机", "截击"): "timing INTERCEPT",
    ("时机", "加重"): "timing PUNISH",
    ("接续", None): "exploit（when 写目标身上要有的、再写多一层后果），或 shove SHOVE_TRIP（绊倒本身按腿伤分倒地、踉跄）",
}


def twist_settled(form, kind, sub):
    """这一式的站位、时机声称有没有对应的结算字段。"""
    shove = (form.shove or {}).get("kind")
    timing = (form.timing or {}).get("kind")
    lunge = (form.lunge or {}).get("direction", "FORWARD") if form.lunge else None
    return {
        ("站位", "逼退"): shove == "SHOVE_PUSH" or (form.knockback_kind == "SIDEWAYS" and bool(form.knockback)),
        ("站位", "拉近"): shove == "SHOVE_PULL" or lunge in ("FORWARD", "TOWARD_TARGET"),
        ("站位", "拉开"): shove == "SHOVE_RETREAT" or lunge == "BACKWARD",
        ("站位", "绊倒"): shove == "SHOVE_TRIP",
        ("站位", "换位"): shove == "SHOVE_SWAP",
        ("时机", "截击"): timing == "INTERCEPT",
        ("时机", "加重"): timing == "PUNISH",
        ("接续", None): bool(form.exploit) or shove == "SHOVE_TRIP",
    }.get((kind, sub), True)


def twist_settle_errors(form, kind, sub, where):
    """站位、时机、接续的 twist 没接结算就报错，点名该写什么。落点由 gen 照 twist 出 placement，不用另写。"""
    if twist_settled(form, kind, sub):
        return []
    name = f"{kind}·{sub}" if sub else kind
    return [f"{where}：twist 写了{name}，却没有结算它的字段（要写 {TWIST_SETTLES[(kind, sub)]}）"]


def is_leg(form, rules):
    """拳掌书里这一式出腿：族表 [family.<族>.leg] 标了它的式型（膝撞、前蹬、侧踹、扫腿）。"""
    return form.limb and form.type in rules.pipeline.get("family", {}).get(form.family, {}).get("leg", {})


def family_clip_errors(form, family, name, where):
    """兵器族登记的剪辑（pipeline.toml [family.<族>.clips]）。族里写了 clip_prefix 的（拳掌 quanjiao_），只核用了这个前缀的式：
    剪辑要是本式型那段，右手、右腿（后手、后腿）出用本名，左手、左腿（前手、前腿）出用 _off，和式卡 arm / leg 对上。
    腿法式型（[family.<族>.leg]）出 limb_strike 的 leg 分支（12-05 接上），式卡写 leg 不写 arm。"""
    errors = []
    clips = family.get("clips", {}).get(form.type)
    if not clips:
        return errors
    prefix = family.get("clip_prefix")
    if prefix and not form.clip.startswith(prefix):
        return errors   # 族里登了剪辑前缀（拳掌 quanjiao_）：只管用了本族剪辑的式；袖手拳等别的剪辑照旧能用
    if not prefix:
        # 族表列的是参照剪辑；A 批起每式出 `<参照剪辑>_<变体>`（batch-A/README 第 0 步），也认。
        if not any(form.clip == c or (form.clip.startswith(c + "_") and not form.clip.endswith("_off")) for c in clips):
            errors.append(f"{where}：{name}族的 {form.type} 剪辑是 {clips}（或其变体 <剪辑>_<变体>），式卡写的是 {form.clip}")
        return errors
    # 每部书要有自己的剪辑（用户 12-04：不许重复用动作）：本族剪辑可以是登记的那段，也可以是它按参数出的变体
    # <剪辑>_<变体>（fist_family.py --variant），右手出用本名、左手出加 _off。
    base = form.clip[:-len("_off")] if form.clip.endswith("_off") else form.clip
    leg = form.type in family.get("leg", {})
    if not any(base == c or base.startswith(c + "_") for c in clips):
        errors.append(f"{where}：{name}族的 {form.type} 剪辑是 {clips}（或其变体 <剪辑>_<变体>），式卡写的是 {form.clip}")
    elif leg and form.leg == "BOTH_LEGS":
        errors.append(f"{where}：{name}族的腿法剪辑都是单腿踢（{prefix}<式> 右腿、_off 左腿），leg 写 FRONT_LEG 或 REAR_LEG")
    elif leg and form.leg in ("FRONT_LEG", "REAR_LEG") and (form.leg == "FRONT_LEG") != form.clip.endswith("_off"):
        want = base + "_off" if form.leg == "FRONT_LEG" else base
        errors.append(f"{where}：leg = {form.leg} 要用剪辑 {want}（{prefix}<式> 右腿出，_off 左腿出），式卡写的是 {form.clip}")
    elif not leg and form.limb and (form.arm == "FRONT_ARM") != form.clip.endswith("_off"):
        want = base + "_off" if form.arm == "FRONT_ARM" else base
        errors.append(f"{where}：arm = {form.arm} 要用剪辑 {want}（{prefix}<式> 右手出，_off 左手出），式卡写的是 {form.clip}")
    return errors


def leg_rules_errors(book):
    """书级 leg_rules：照 Framework TechniqueLegRules.validate（忽略手持物固定为真，着地要显式写，基础伤害为正，靴子护甲加成、耐久消耗不为负）。"""
    rules_ = book.leg_rules
    if not rules_:
        return ["拳掌书里有腿法式，book.toml 要写 leg_rules = { require_grounded = …, base_damage = …, armor_damage = …, durability_cost = … }"]
    errors = []
    if not isinstance(rules_.get("require_grounded"), bool):
        errors.append("leg_rules.require_grounded 要显式写 true 或 false")
    if not rules_.get("base_damage", 0) > 0:
        errors.append("leg_rules.base_damage 要为正")
    if rules_.get("armor_damage", 0) < 0 or not isinstance(rules_.get("durability_cost", 0), int) or rules_.get("durability_cost", 0) < 0:
        errors.append("leg_rules.armor_damage 不为负，durability_cost 是不为负的整数")
    return errors


def limb_errors(form, where, leg=False, book=None):
    """拳掌式：照 Framework TechniqueLimbStrikes 的开服校验先查一遍（单体 60°、击退方式和大小配套、掀起才有竖直速度）。
    leg：这一式是腿法式型，写 leg 不写 arm，不能 LIFT（腿击没有竖直速度），书要有 leg_rules。"""
    errors = []
    stray = form.extra - FIST_FIELDS
    if stray:
        errors.append(f"{where}：拳掌式不收这些字段 {sorted(stray)}")
    if leg:
        if form.arm:
            errors.append(f"{where}：{form.type} 是腿法，写 leg（{LEGS}），不写 arm")
        if form.leg not in LEGS:
            errors.append(f"{where}：leg 应为 {LEGS}（前腿、后腿、双腿）")
        if book is not None:
            errors += [f"{where}：{e}" for e in leg_rules_errors(book)]
    else:
        if form.leg:
            errors.append(f"{where}：{form.type} 是拳掌式型，写 arm，不写 leg")
        if form.arm not in ARMS:
            errors.append(f"{where}：arm 应为 {ARMS}（前手、后手、双手）")
    kind = limb_knockback_kind(form)
    if kind not in KNOCKBACK_KINDS:
        errors.append(f"{where}：knockback_kind 应为 {KNOCKBACK_KINDS}")
    elif leg and kind == "LIFT":
        errors.append(f"{where}：腿击没有竖直速度，不能 LIFT（Framework：掀起改用出手的肢击）")
    if kind == "LIFT":
        if not form.lift_speed or not 0 < form.lift_speed <= 100:
            errors.append(f"{where}：LIFT 要写 lift_speed，(0, 100] m/s")
    else:
        if form.lift_speed is not None:
            errors.append(f"{where}：只有 LIFT 才写 lift_speed")
        if (kind == "NONE") != (form.knockback == 0):
            errors.append(f"{where}：knockback_kind NONE 配 knockback 0，别的方式要有正的 knockback")
    if form.targets == 1 and form.angle not in (None, 60):
        errors.append(f"{where}：单体肢击后备锥固定 60°，不写 angle")
    if form.facing not in (0, 180):
        errors.append(f"{where}：肢击只能打身前（facing 0）或身后（180）")
    if form.aim not in AIMS:
        errors.append(f"{where}：aim 应为 {AIMS}")
    pen = form.penetration or {}
    for key in pen:
        if key not in ("organ_share", "armor_multiplier") or not 0 <= pen[key] <= 1:
            errors.append(f"{where}：penetration 只认 organ_share、armor_multiplier，各在 [0, 1]")
    return errors


def limb_knockback_kind(form):
    return form.knockback_kind or ("PUSH" if form.knockback else "NONE")


def buff_errors(form, volume, rules, where):
    """内功式：本行、组织、峰值种类；只许偏峰值、时长、真元；打击字段一概不许写。"""
    errors = []
    stray = form.extra - BUFF_FIELDS
    if stray:
        errors.append(f"{where}：内功式不收打击字段 {sorted(stray)}")
    if volume.realm == "凡人":
        errors.append(f"{where}：内功要开脉运真元，凡人卷不能放")
    if form.element not in ELEMENTS:
        errors.append(f"{where}：element 应为 {sorted(ELEMENTS)}（真元属性，也定走哪两条经）")
    if form.tissue not in TISSUES:
        errors.append(f"{where}：tissue 应为 {sorted(TISSUES)}")
    if not form.peaks or set(form.peaks) - set(PEAKS) or len(set(form.peaks)) != len(form.peaks):
        errors.append(f"{where}：peaks 应为 {PEAKS} 里不重复的一项或几项")
    allowed = set(rules.pipeline["buff"]["deviation"])
    for dev in form.deviation:
        if dev.get("quantity") not in allowed:
            errors.append(f"{where}：内功式只能偏 {sorted(allowed)}，不认得 {dev.get('quantity')}")
        if abs(dev.get("sigma", 0)) > 2 and not dev.get("pays"):
            errors.append(f"{where}：偏离 {dev.get('quantity')} 超过 2σ 没写 pays")
        if not dev.get("reason"):
            errors.append(f"{where}：偏离 {dev.get('quantity')} 没写 reason")
    return errors


# ── 剪辑时刻 ───────────────────────────────────────────

def clip_index(pa):
    index = json.loads((pa / "src/main/resources/assets/kizuna_players_animation/player_anim_index.json")
                       .read_text(encoding="utf-8"))
    return {entry["id"]: entry for entry in index["animations"]}


def clip_lengths(pa, ids):
    lengths = {}
    base = pa / "src/main/resources/assets/kizuna_players_animation/animations"
    for clip in ids:
        path = base / f"{clip}.animation.json"
        if path.exists():
            data = json.loads(path.read_text(encoding="utf-8"))
            lengths[clip] = next(iter(data["animations"].values()))["animation_length"]
    return lengths


@dataclass
class Timing:
    warmup: int
    recovery: int
    strike_start: int

    @property
    def total(self):
        return self.warmup + self.recovery


def to_tick_ms(seconds):
    return int(round(seconds * 20)) * 50


def timing(clip, index, lengths):
    if clip not in index or clip not in lengths:
        raise CardError(f"PA 里没有剪辑 {clip}（先登记进 PA 树，或用 --pa 指向工作树）")
    entry = index[clip]
    window = entry.get("impact_window")
    if not window and entry.get("phases"):
        # 拳掌剪辑（袖手拳那批）多半没有 impact_window：取最后一段 phase 当发力段，末尾为到位。
        last = entry["phases"][-1]
        window = [last["start"], last["end"]] if isinstance(last, dict) else list(last)
    if not window:
        raise CardError(f"剪辑 {clip} 没有 impact_window 也没有 phases，读不出到位时刻")
    hit = to_tick_ms(window[1])
    total = to_tick_ms(lengths[clip])
    start = int(math.floor(window[0] * 20)) * 50
    return Timing(hit, max(total - hit, 50), min(start, hit))


def phase_end(entry):
    ends = []
    for phase in entry.get("phases", []):
        ends.append(phase["end"] if isinstance(phase, dict) else phase[1])
    return max(ends) if ends else None


def buff_timing(clip, index, lengths, rules):
    """内功式没有到位窗：起手 = 剪辑最后一段 phase 的末尾（唤魔者五式都是这么对的），收势 = 剪辑长 − 起手。"""
    if clip not in index or clip not in lengths:
        raise CardError(f"PA 里没有剪辑 {clip}（先登记进 PA 树，或用 --pa 指向工作树）")
    end = phase_end(index[clip])
    if end is None:
        raise CardError(f"剪辑 {clip} 没有 phases，读不出运功到位时刻")
    warmup = to_tick_ms(end)
    total = to_tick_ms(lengths[clip])
    return Timing(warmup, max(total - warmup, rules.pipeline["buff"]["recovery_min_ms"]), warmup)


# ── 数值 ───────────────────────────────────────────────

def round_to(value, step):
    return round(round(value / step) * step, 6)


@dataclass
class Numbers:
    multiplier: float
    cooldown: int
    distance: float
    angle: float
    kind: str
    work_seconds: float
    arm_watts: float
    notes: list


def numbers(form, volume, clock, rules):
    power = rules.pipeline["power"]
    deviation = {d["quantity"]: d["sigma"] for d in form.deviation}
    notes = []

    def centered(quantity):
        center, tier = rules.band(form.type, volume.tier, quantity)
        if tier != volume.tier:
            notes.append(f"{quantity} 中心借{tier}档")
        return center * math.exp(rules.sigma(quantity) * deviation.get(quantity, 0))

    multiplier = centered("M") * power["power_scale"]
    if form.targets >= 3:
        multiplier *= power["group_per_target"]["3"]
    elif form.targets == 2:
        multiplier *= power["group_per_target"]["2"]
    floor = power["floor"][form.role]
    if form.targets >= 2:
        floor *= power["group_per_target"]["3" if form.targets >= 3 else "2"] / power["group_per_target"]["2"]
    if multiplier < floor:
        notes.append(f"倍率 {multiplier:.2f} 抬到下限 {floor:.2f}")
        multiplier = floor
    multiplier = round_to(multiplier, power["round"])
    cooldown = int(round(centered("冷却") * 1000 / 250)) * 250
    distance = form.distance if form.distance is not None else round(centered("距离"), 1)
    shape = family_rule(form, rules, "shape") or rules.pipeline["shape"].get(form.type, rules.pipeline["shape"]["default"])
    angle = form.angle if form.angle is not None else shape["angle"]
    work = rules.pipeline["work"]
    seconds = max((clock.warmup - clock.strike_start) / 1000, work["min_seconds"])
    watts = rules.pipeline["fist"]["arm_watts"][form.role] if form.limb else work["arm_watts"][form.role]
    if form.limb:
        angle = 60 if form.targets == 1 else angle  # 单体肢击后备锥固定 60°
    return Numbers(multiplier, max(cooldown, 500), distance, angle, "blunt" if form.limb else shape["kind"],
                   round(seconds, 3), watts, notes)


@dataclass
class BuffNumbers:
    peaks: dict
    duration: int
    cooldown: int
    qi: float
    notes: list


def buff_numbers(form, rules):
    table = rules.pipeline["buff"]
    deviation = {d["quantity"]: d["sigma"] for d in form.deviation}
    sigma = table["sigma"]
    notes = []

    def scaled(quantity):
        return math.exp(sigma[quantity] * deviation.get(quantity, 0))

    peaks = {}
    for peak in form.peaks:
        bonus = (table["peak"][peak] - 1) * scaled("峰值")
        peaks[peak] = round_to(1 + bonus, table["peak_round"])
        if not table["peak_samples"].get(peak) and peak not in table.get("decided", []):
            notes.append(f"{PEAK_NAMES[peak]}峰值中心没有现成样本（拍的 {num(table['peak'][peak])}）")
    step = table["round_ms"]
    duration = int(round(table["duration_ms"] * scaled("时长") / step)) * step
    duration = max(duration, table["ramp_ms"] + table["fade_ms"] + step)
    cooldown = max(duration - table["cooldown_gap_ms"], step)
    qi = max(round_to(table["qi"] * scaled("真元"), table["qi_round"]), table["qi_round"])
    return BuffNumbers(peaks, duration, cooldown, qi, notes)


# ── 目录 ───────────────────────────────────────────────

ARM_SLOT = """  slots {
    id: "sword_arm"
    module: TISSUE
    tags: "human:arm_muscle"
    minimum_count: 3
    maximum_count: 3
    relative_arm {
      arm: WEAPON_ARM
      left_module_ids: "left_biceps_brachii"
      left_module_ids: "left_triceps_brachii"
      left_module_ids: "left_brachioradialis"
      right_module_ids: "right_biceps_brachii"
      right_module_ids: "right_triceps_brachii"
      right_module_ids: "right_brachioradialis"
    }
  }"""
LEG_SLOT = """  slots {
    id: "leg_muscles" module: TISSUE tags: "human:leg_muscle"
    minimum_count: 6 maximum_count: 6
  }"""


def num(value):
    text = f"{value:.3f}".rstrip("0").rstrip(".")
    return text if text else "0"


def hints_block(hints):
    """把扁平的 ai_hints 字段路径写成 txtpb；未知字段原样按路径嵌套。"""
    top, combat = [], []
    units = {"distance": "METER", "millis": None}
    defaults = {"minimum_distance": 0.0, "maximum_distance": 2.4, "maximum_hp_ratio": 1.0, "minimum_qi_ratio": 0.0,
                "category_weight": 1.0}
    merged = {**defaults, **hints}
    for key in ("minimum_distance", "maximum_distance", "maximum_hp_ratio", "minimum_qi_ratio", "category_weight"):
        unit = "METER" if key.endswith("distance") else "RATIO"
        top.append(f"    {key} {{ value: {num(merged[key])} unit: {unit} }}")
    for key, value in sorted(merged.items()):
        if not key.startswith("combat."):
            continue
        name = key.split(".", 1)[1]
        if name.endswith("_millis"):
            combat.append(f"{name}: {int(value)}")
        else:
            unit = "METER" if "distance" in name else "NEWTON" if "force" in name else "RATIO"
            combat.append(f"{name} {{ value: {num(value)} unit: {unit} }}")
    lines = ["  ai_hints {", *top]
    if combat:
        lines.append("    combat { " + " ".join(combat) + " }")
    lines.append("  }")
    return "\n".join(lines)


def form_hints(form, numbers_, rules):
    hints = rules.hints(form.type)
    hints["maximum_distance"] = min(hints.get("maximum_distance", numbers_.distance), numbers_.distance)
    if form.facing and abs(form.facing) >= 90:
        hints["combat.target_behind_weight"] = 6.0
    if form.targets >= 2:
        hints.setdefault("combat.surrounded_weight", 3.0)
    if form.break_shield:
        hints["combat.target_shielding_weight"] = 6.0
    hints.update(form.ai)
    return hints


# 只为身体加成读腿：可选槽（伤了腿照样能出招，读到几块算几块），不收腿的体力。
LEG_READ_SLOT = """  slots {
    id: "leg_muscles" module: TISSUE tags: "human:leg_muscle"
    minimum_count: 0 maximum_count: 6
  }"""
BODY_SLOTS = {"arm": "sword_arm", "legs": "leg_muscles"}
FIST_BODY_SLOTS = {"arm": "arm_muscles", "legs": "leg_muscles"}  # 拳掌式两臂、两腿各一个槽（FIST_ARM_SLOT、FIST_LEG_SLOT）
BODY_ABILITY_ENUM = {"force": "STRENGTH", "burst": "BURST", "endurance": "ENDURANCE"}


def effects_fields(rules):
    """body_scaling、target_statuses 只在效果库合进 Framework 主线后才认（orch 12-03 定：开关缺省关，书先合）。"""
    return bool(rules.pipeline.get("catalog", {}).get("effects_fields", False))


def body_scaling(form, rules):
    """式卡 body 落进目录 body_scaling：臂读持剑臂槽、腿读双腿槽；core 人体仓还没有躯干肌肉标签，先不读。
    能力取第一项（式型缺省那项）；上步另加的爆发只多读腿，不另立系数。"""
    body = body_of(form, rules)
    table = FIST_BODY_SLOTS if form.limb else BODY_SLOTS
    slots = [table[m] for m in body["muscles"] if m in table]
    ability = BODY_ABILITY_ENUM[body["abilities"][0]]
    low, high = body["range"]
    block = ["  body_scaling {"] + [f'    slot_ids: "{slot}"' for slot in slots] + [
        f"    ability: {ability}", f"    minimum {{ value: {num(low)} unit: RATIO }}",
        f"    maximum {{ value: {num(high)} unit: RATIO }}", "  }"]
    return {"slots": slots, "block": "\n".join(block)}


def target_status_lines(form):
    """式卡 statuses 落进 weapon_strike.target_statuses；没写的字段照 proto 缺省（状态自己的时长、强度 1、必中）。"""
    lines = []
    for status in form.statuses:
        lines.append("      target_statuses {")
        lines.append(f'        status_id: "{status["id"]}"')
        if "duration_ms" in status:
            lines.append(f"        duration_millis: {status['duration_ms']}")
        if "strength" in status:
            lines.append(f"        strength {{ value: {num(status['strength'])} unit: RATIO }}")
        if "chance" in status:
            lines.append(f"        chance {{ value: {num(status['chance'])} unit: RATIO }}")
        if status.get("spares_mortals"):
            lines.append("        spares_mortals: true")
        if "route" in status:
            lines.append(f"        route: {status['route']}")
        lines.append("      }")
    return lines


def definition(book, volume, form, clock, n, rules, text):
    fid = book.full(form.id)
    realm = rules.pipeline["realm"][volume.realm]
    work = rules.pipeline["work"]
    lines = ["definitions {", f'  id: "{fid}"', "  version: 1", "  category: ATTACK",
             f"  minimum_realm: {realm['minimum_realm']}"]
    if realm["meridians"]:
        lines.append("  learn_requires_open_meridians: true")
    lines.append(hints_block(form_hints(form, n, rules)))
    for slot in realm["meridians"]:
        lines.append("  slots {")
        lines.append(f'    id: "{slot["id"]}" module: MERIDIAN tags: "{slot["tags"]}"')
        lines.append(f'    minimum_count: {slot["count"]} maximum_count: {slot["count"]} require_opened: true')
        lines.append("  }")
    lines.append(ARM_SLOT)
    effects = effects_fields(rules)
    scaling = body_scaling(form, rules)
    if form.lunge:
        lines.append(LEG_SLOT)
    elif effects and "leg_muscles" in scaling["slots"]:
        lines.append(LEG_READ_SLOT)
    if effects:
        lines.append(scaling["block"])
    lines.append("  cost {")
    lines.append("    work {")
    lines.append('      slot_id: "sword_arm"')
    lines.append("      force { value: 0 unit: NEWTON }")
    lines.append(f"      power {{ value: {num(n.arm_watts)} unit: WATT }}")
    lines.append(f"      duration {{ value: {num(n.work_seconds)} unit: SECOND }}")
    lines.append("    }")
    if form.lunge:
        lines.append('    work { slot_id: "leg_muscles" force { value: 0 unit: NEWTON }')
        lines.append(f"      power {{ value: {num(work['leg_watts'])} unit: WATT }} "
                     f"duration {{ value: {num(work['leg_seconds'])} unit: SECOND }} }}")
    lines.append("  }")
    if form.follow_up:
        lines.append("  follow_up {")
        for link in form.follow_up:
            lines.append("    transitions {")
            lines.append(f'      previous {{ id: "{book.full(link["from"])}" version: 1 }}')
            lines.append(f"      recovery_start_ratio {{ value: {num(link.get('recovery_start_ratio', 0.5))} unit: RATIO }}")
            lines.append(f"      after_recovery_millis: {link.get('after_recovery_millis', 500)}")
            lines.append(f"      start_millis: {link['start_ms']}")
            lines.append("    }")
        lines.append("  }")
    lines.append(f"  phases {{ warmup_millis: {clock.warmup} active_millis: 0 recovery_millis: {clock.recovery} "
                 "interruptible_by_damage: true }")
    lines.append(f"  cooldown_millis: {n.cooldown}")
    lines.append("  effects {")
    lines.append("    at_millis: 0")
    lines.append(f'    presentation {{ id: "{book.presentation_namespace}:{form.clip}" duration: UNTIL_RECOVERY_END start_millis: 0 }}')
    lines.append("  }")
    sound = sound_lines(book, form, clock.warmup)
    early = sound_at(form, clock.warmup) < clock.strike_start  # 时间线按时刻排，早于上步的先写
    if early:
        lines += sound
    if form.lunge:
        direction = form.lunge.get("direction", "FORWARD")
        speed = form.lunge.get("speed", 6)
        lines.append(f"  effects {{ at_millis: {clock.strike_start} impulse {{ direction: {direction} "
                     f"speed {{ value: {num(speed)} unit: METERS_PER_SECOND }} "
                     f"maximum_distance {{ value: {num(form.lunge['distance'])} unit: METER }} }} }}")
    if not early:
        lines += sound
    two_hand = form.two_hand is not None
    # 框架规矩：写了 shove 的打击击退须为 0，人由站位结算挪；no_knockback 标签收不击退的式和全部写了 shove 的式。
    knockback = 0 if form.moves else form.knockback
    lines += ["  effects {", f"    at_millis: {clock.warmup}", "    weapon_strike {", "      shape: SECTOR",
              f"      distance {{ value: {num(n.distance)} unit: METER }}",
              f"      angle {{ value: {num(n.angle)} unit: DEGREE }}",
              f"      facing_offset {{ value: {num(form.facing)} unit: DEGREE }}",
              *([f"      mirror_by_hand: {'true' if form.mirror else 'false'}"] if form.side else []),
              f"      multiplier {{ value: {n.multiplier:.2f} unit: RATIO }}",
              f"      maximum_targets: {form.targets}", f"      cast_target_limit: {form.targets}",
              f"      knockback {{ value: {num(knockback)} unit: RATIO }}",
              f"      can_two_hand: {'true' if two_hand else 'false'}",
              f"      two_hand_multiplier {{ value: {num(form.two_hand or 1)} unit: RATIO }}",
              f"      break_shield: {'true' if form.break_shield else 'false'}", "      last_strike: true",
              "      durability_base: 1", f"      shield_cooldown_millis: {2000 if form.break_shield else 0}",
              f"      shield_break_millis: {5000 if form.break_through else 0}", f'      dedup_group: "{form.id}"']
    lines += settle_lines(form)
    lines += [f'      main_hand_damage_type_id: "{fid}_main_hand"', f'      off_hand_damage_type_id: "{fid}_off_hand"']
    if form.break_through:
        # 书上的兵器类缺省挡后冷却，这一式按式改成先破盾再打（Framework WeaponStrike.shield_interaction）。
        lines.append("      shield_interaction: BREAK_BEFORE_HIT")
    lines += placement_lines(form)
    if effects:
        lines += target_status_lines(form)
        if book.backlash:
            lines += caster_cost_lines(book)
    lines += ["    }", "  }"]
    name = text.get(f"technique.{book.namespace}.{form.id}", PLACEHOLDER)
    note = text.get(f"technique.{book.namespace}.{form.id}.note", PLACEHOLDER)
    lines += ["  presentation {", f'    icon_id: "{fid}"', f"    display_name: {json.dumps(name, ensure_ascii=False)}",
              f"    description: {json.dumps(note, ensure_ascii=False)}", "  }", "}"]
    return "\n".join(lines)


def buff_curve(n, rules):
    table = rules.pipeline["buff"]
    return [(0, 0), (table["ramp_ms"], 1), (n.duration - table["fade_ms"], 1), (n.duration, 0)]


def buff_definition(book, volume, form, clock, n, rules, text):
    """内功式：本行经（开脉）付真元，给一组肌肉挂能力曲线。照唤魔者《五脏诀·养》的写法，去掉脏腑做功（内功不耗体力）。"""
    fid = book.full(form.id)
    realm = rules.pipeline["realm"][volume.realm]
    table = rules.pipeline["buff"]
    tag, _, _ = TISSUES[form.tissue]
    peaks = "\n".join(f"          {p}_peak {{ value: {num(n.peaks.get(p, 1))} unit: RATIO }}" for p in PEAKS)
    curve = "\n".join(f"          curve {{ offset_millis: {t} value: {v} }}" for t, v in buff_curve(n, rules))
    lines = ["definitions {", f'  id: "{fid}"', "  version: 1", "  category: BUFF",
             f"  minimum_realm: {realm['minimum_realm']}", "  learn_requires_open_meridians: true",
             f"  movement_speed_multiplier: {num(table['movement_speed_multiplier'])}",
             "  slots {", '    id: "channels"', "    module: MERIDIAN", f'    tags: "human:meridian_{form.element}"',
             "    minimum_count: 1", "    maximum_count: 4", "    require_opened: true", "  }",
             "  slots {", '    id: "muscles"', "    module: TISSUE", f'    tags: "{tag}"',
             "    minimum_count: 1", "    maximum_count: 16", "  }",
             "  cost {", "    qi {", '      slot_id: "channels"', f'      attribute: "meridian:{form.element}"',
             "      phase: FREE", "      matching: ATTRIBUTE_AT_LEAST_PHASE",
             f"      amount {{ value: {num(n.qi)} unit: QI }}", "      distribution: BY_BALANCE", "    }", "  }",
             f"  phases {{ warmup_millis: {clock.warmup} active_millis: 0 recovery_millis: {clock.recovery} "
             "interruptible_by_damage: true }", f"  cooldown_millis: {n.cooldown}",
             *sound_lines(book, form, 0),
             "  effects {", "    at_millis: 0",
             f'    presentation {{ id: "{book.presentation_namespace}:{form.clip}" duration: UNTIL_RECOVERY_END start_millis: 0 }}',
             "  }",
             "  effects {", f"    at_millis: {clock.warmup}", "    status_benefit {", f'      id: "{fid}"',
             f"      duration_millis: {n.duration}", f"      color_rgb: {table['colors'][form.element]}",
             "      tissue {", "        modifiers {", '          slot_id: "muscles"', curve, peaks, "        }", "      }",
             "    }", "  }",
             # 准备式：照唤魔者，目标 12 格外、不在挨打时放。
             "  ai_hints {", "    minimum_distance { value: 12 unit: METER }",
             "    maximum_distance { value: 1024 unit: METER }", "    maximum_hp_ratio { value: 1 unit: RATIO }",
             "    minimum_qi_ratio { value: 0 unit: RATIO }", "    category_weight { value: 0 unit: RATIO }",
             "    support { role: AI_ROLE_PREPARE order: 1 }", "  }"]
    name = text.get(f"technique.{book.namespace}.{form.id}", PLACEHOLDER)
    note = text.get(f"technique.{book.namespace}.{form.id}.note", PLACEHOLDER)
    lines += ["  presentation {", f'    icon_id: "{fid}"', f"    display_name: {json.dumps(name, ensure_ascii=False)}",
              f"    description: {json.dumps(note, ensure_ascii=False)}", "  }", "}"]
    return "\n".join(lines)


FIST_ARM_SLOT = '  slots { id: "arm_muscles" module: TISSUE tags: "human:arm_muscle" minimum_count: 6 maximum_count: 6 }'
FIST_LEG_SLOT = '  slots { id: "leg_muscles" module: TISSUE tags: "human:leg_muscle" minimum_count: 6 maximum_count: 6 }'


def limb_damage_type(book, form):
    return book.full(form.damage_type or form.id)


def limb_definition(book, volume, form, clock, n, rules, text):
    """拳掌式：照袖手拳的写法。两臂两腿各六块都收体力；limb_strike 只有一个伤害身份（不分手）。"""
    fid = book.full(form.id)
    realm = rules.pipeline["realm"][volume.realm]
    fist = rules.pipeline["fist"]
    lines = ["definitions {", f'  id: "{fid}"', "  version: 1", "  category: ATTACK",
             f"  minimum_realm: {realm['minimum_realm']}"]
    if realm["meridians"]:
        lines.append("  learn_requires_open_meridians: true")
    lines.append(hints_block(form_hints(form, n, rules)))
    for slot in realm["meridians"]:
        lines.append("  slots {")
        lines.append(f'    id: "{slot["id"]}" module: MERIDIAN tags: "{slot["tags"]}"')
        lines.append(f'    minimum_count: {slot["count"]} maximum_count: {slot["count"]} require_opened: true')
        lines.append("  }")
    lines += [FIST_ARM_SLOT, FIST_LEG_SLOT]
    if effects_fields(rules):
        lines.append(body_scaling(form, rules)["block"])
    lines.append("  cost {")
    # 出腿的式两腿做主功、两臂护架配重：两档功率对调（出拳时腿是辅助）。
    pair = (fist["leg_watts"][form.role], n.arm_watts) if form.leg else (n.arm_watts, fist["leg_watts"][form.role])
    for slot, watts in zip(("arm_muscles", "leg_muscles"), pair):
        lines.append(f'    work {{ slot_id: "{slot}" force {{ value: 0 unit: NEWTON }}')
        lines.append(f"      power {{ value: {num(watts)} unit: WATT }} duration {{ value: {num(n.work_seconds)} unit: SECOND }} }}")
    lines.append("  }")
    if form.follow_up:
        lines.append("  follow_up {")
        for link in form.follow_up:
            lines.append("    transitions {")
            lines.append(f'      previous {{ id: "{book.full(link["from"])}" version: 1 }}')
            lines.append(f"      recovery_start_ratio {{ value: {num(link.get('recovery_start_ratio', 0.5))} unit: RATIO }}")
            lines.append(f"      after_recovery_millis: {link.get('after_recovery_millis', 500)}")
            lines.append(f"      start_millis: {link['start_ms']}")
            lines.append("    }")
        lines.append("  }")
    lines.append(f"  phases {{ warmup_millis: {clock.warmup} active_millis: 0 recovery_millis: {clock.recovery} "
                 f"interruptible_by_damage: {'true' if form.interruptible else 'false'} }}")
    lines.append(f"  cooldown_millis: {n.cooldown}")
    lines.append("  movement_speed_multiplier: 0.4")
    lines.append(f'  effects {{ at_millis: 0 presentation {{ id: "{book.presentation_namespace}:{form.clip}" '
                 "duration: UNTIL_RECOVERY_END start_millis: 0 } }")
    sound = sound_lines(book, form, clock.warmup)
    early = sound_at(form, clock.warmup) < clock.strike_start  # 时间线按时刻排，早于上步的先写
    if early:
        lines += sound
    if form.lunge:
        direction = form.lunge.get("direction", "FORWARD")
        speed = form.lunge.get("speed", 6)
        lines.append(f"  effects {{ at_millis: {clock.strike_start} impulse {{ direction: {direction} "
                     f"speed {{ value: {num(speed)} unit: METERS_PER_SECOND }} "
                     f"maximum_distance {{ value: {num(form.lunge['distance'])} unit: METER }} }} }}")
    if not early:
        lines += sound
    # 写了 shove：击退方式 NONE、击退 0（框架规矩）；这一式也进 no_knockback 标签（见 limb_damage_files）。
    kind = "NONE" if form.moves else limb_knockback_kind(form)
    knockback = 0 if form.moves else form.knockback
    lines += ["  effects {", f"    at_millis: {clock.warmup}", "    limb_strike {",
              f"      shape: {'SINGLE_TARGET' if form.targets == 1 else 'SECTOR'}",
              f"      facing: {'STRIKE_BACKWARD' if form.facing == 180 else 'STRIKE_FORWARD'}",
              f"      distance {{ value: {num(n.distance)} unit: METER }}",
              f"      angle {{ value: {num(n.angle)} unit: DEGREE }}",
              f"      multiplier {{ value: {n.multiplier:.2f} unit: RATIO }}",
              f"      maximum_targets: {form.targets}", f"      cast_target_limit: {form.targets}",
              f"      leg: {form.leg}" if form.leg else f"      arm: {form.arm}",
              f'      damage_type_id: "{limb_damage_type(book, form)}"',
              f"      knockback_kind: {kind}", f"      knockback {{ value: {num(knockback)} unit: RATIO }}"]
    if kind == "LIFT":
        lines.append(f"      lift_speed {{ value: {num(form.lift_speed)} unit: METERS_PER_SECOND }}")
    lines += [f"      knockback_when_blocked: {'true' if form.knockback_when_blocked else 'false'}",
              "      last_strike: true", f'      dedup_group: "{form.id}"']
    lines += settle_lines(form)
    if form.penetration:
        lines.append("      penetration {")
        for key in ("organ_share", "armor_multiplier"):
            if key in form.penetration:
                lines.append(f"        {key} {{ value: {num(form.penetration[key])} unit: RATIO }}")
        lines.append("      }")
    lines += placement_lines(form)
    if effects_fields(rules):
        lines += target_status_lines(form)
        if book.backlash:
            lines += caster_cost_lines(book)
    lines += ["    }", "  }"]
    name = text.get(f"technique.{book.namespace}.{form.id}", PLACEHOLDER)
    note = text.get(f"technique.{book.namespace}.{form.id}.note", PLACEHOLDER)
    lines += ["  presentation {", f'    icon_id: "{fid}"', f"    display_name: {json.dumps(name, ensure_ascii=False)}",
              f"    description: {json.dumps(note, ensure_ascii=False)}", "  }", "}"]
    return "\n".join(lines)


def catalog(book, clocks, nums, rules, text):
    head = [f"# {GENERATED}", f"# 式卡：docs/cards/{book.id}/", "schema_version: 1", f'namespace: "{book.namespace}"',
            'binding_template_groups: "human:humanoid"', "", "books {", f'  id: "{book.full(book.id)}"',
            f"  display_name: {json.dumps(text.get(f'book.{book.namespace}.{book.id}', PLACEHOLDER), ensure_ascii=False)}",
            *([f'  origin: "{book.origin}"'] if book.origin else [])]
    if book.inner:
        head += ["}", ""]  # 内功书不握兵器：同唤魔者《五脏诀》，书上不写 held_item_rules
    elif book.fist:
        # 拳掌书：书级 arm_rules，不能再写 held_item_rules（Framework TechniqueRegistry.validateLimbBook）。
        rules_ = book.arm_rules
        head += ["  arm_rules {", "    ignore_held_items: true",
                 f"    require_grounded: {'true' if rules_.get('require_grounded', False) else 'false'}",
                 f"    base_damage {{ value: {num(rules_['base_damage'])} unit: DAMAGE_POINT }}", "  }"]
        if book.leg_rules:
            # 有腿法式的拳掌书另写书级 leg_rules（Framework TechniqueRegistry：出腿的肢击要所属书声明 leg_rules）。
            legs = book.leg_rules
            head += ["  leg_rules {", "    ignore_held_items: true",
                     f"    require_grounded: {'true' if legs.get('require_grounded') else 'false'}",
                     f"    base_damage {{ value: {num(legs['base_damage'])} unit: DAMAGE_POINT }}",
                     f"    armor_damage {{ value: {num(legs.get('armor_damage', 0))} unit: DAMAGE_POINT }}",
                     f"    durability_cost: {int(legs.get('durability_cost', 0))}", "  }"]
        head += ["}", ""]
    else:
        head += [
            "  held_item_rules {", f'    required_item_tags: "{book.weapon_tag}"',
            f'    refusals {{ reason: "你得握住兵器，才能出招。" translation_key: "{book.refusal_key}" }}',
            "    categories {", '      id: "weapon"', f'      item_tags: "{book.weapon_tag}"', "      selection_priority: 0",
            "      base_damage_source: ITEM_ATTACK_DAMAGE", "      base_damage { value: 1 unit: RATIO }",
            f"      injury_kind: {book.injury_kind}", f"      shield_interaction: {weapon_shield(book)}",
            "      can_break_doors: false", "    }", "    categories {", '      id: "other_items"', "      selection_priority: 1",
            "      base_damage_source: FIXED_DAMAGE", "      base_damage { value: 0 unit: DAMAGE_POINT }",
            "      injury_kind: BLUNT", "      shield_interaction: NO_SHIELD_BREAK", "      can_break_doors: false", "    }",
            "    durability { multiplier { value: 1 unit: RATIO } }", "    selection_order: CATEGORY_PRIORITY",
            "    selection_order: DURABILITY_MULTIPLIER", "    selection_order: PREFER_MAIN_HAND", "  }", "}", ""]
    body = []
    for volume in book.volumes:
        title = text.get(f"item.{book.namespace}.{volume.id}_scroll", PLACEHOLDER)
        body += ["volumes {", f'  id: "{book.full(volume.id)}"', *(["  draw_pool: true"] if volume.draw_pool else []),
                 *(["  sect_taught: true"] if volume.sect_taught else []),
                 f'  book_id: "{book.full(book.id)}"',
                 f"  display_name: {json.dumps(title, ensure_ascii=False)}"]
        if volume.prerequisite:
            body.append(f'  prerequisite_volume_ids: "{book.full(volume.prerequisite)}"')
        for form in volume.forms:
            body.append(f'  techniques {{ id: "{book.full(form.id)}" version: 1 }}')
        for source in volume.sources:
            if source.get("kind") == "drop":
                body.append(f'  scroll_drops {{ entity_type: "{source["entity"]}" chance: {num(source["chance"])} }}')
        body += ["}", ""]
    for volume in book.volumes:
        for form in volume.forms:
            make = buff_definition if form.inner else limb_definition if form.limb else definition
            body += [make(book, volume, form, clocks[form.id], nums[form.id], rules, text), ""]
    return "\n".join(head + body)


# ── 资源文件 ───────────────────────────────────────────

class Tree:
    """按仓的布局找资源目录；dry 时只记下要写什么。"""

    def __init__(self, repo, dry=False):
        self.repo = repo
        self.dry = dry
        self.written = []
        shared = repo / "shared/src/main/resources"
        self.resources = repo / "fabric/src/main/resources"
        self.catalog_root = shared if (shared / "data").exists() else self.resources

    def write(self, path, content):
        old = path.read_text(encoding="utf-8") if path.exists() else None
        if old == content:
            return
        self.written.append(path)
        if not self.dry:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")


def dump_json(data):
    return json.dumps(data, ensure_ascii=False, indent=2) + "\n"


def insert_into_array(text, key, values):
    """在 JSON 文本里给 "key": [...] 这个数组末尾追加字符串，原有的排版一字不动。数组不存在返回 None。"""
    match = re.search(r'("%s"\s*:\s*\[)(.*?)(\s*)\]' % re.escape(key), text, flags=re.S)
    if match is None:
        return None
    body = match.group(2)
    existing = re.findall(r'"((?:\\.|[^"\\])*)"', body)
    added = [v for v in values if v not in existing]
    if not added:
        return text
    line = re.search(r'\n([ \t]*)"', body)
    if line:
        indent = line.group(1)
        piece = "".join(f',\n{indent}{json.dumps(v, ensure_ascii=False)}' for v in added)
    else:
        piece = "".join((", " if existing or i else "") + json.dumps(v, ensure_ascii=False) for i, v in enumerate(added))
    return text[:match.end(2)] + piece + text[match.end(2):]


def append_object_keys(text, pairs):
    """在 JSON 对象文本最后一个右花括号前追加键值，原有的排版不动。"""
    if not pairs:
        return text
    end = text.rstrip().rfind("}")
    head = text[:end].rstrip()
    indent = re.search(r'\n([ \t]*)"', head)
    indent = indent.group(1) if indent else "  "
    piece = "".join(f',\n{indent}{json.dumps(k, ensure_ascii=False)}: {json.dumps(v, ensure_ascii=False)}' for k, v in pairs)
    return head + piece + "\n" + text[end:]


def merge_values(tree, path, values):
    if not path.exists():
        tree.write(path, dump_json({"replace": False, "values": list(dict.fromkeys(values))}))
        return
    text = path.read_text(encoding="utf-8")
    new = insert_into_array(text, "values", values)
    if new is None:
        raise CardError(f"{path} 里没有 values 数组")
    tree.write(path, new)


def limb_damage_files(book, tree, forms):
    """拳掌：一个伤害身份不分手；几式可以共用一个（damage_type 写同名，如袖手拳的 fist_rear_torso）。"""
    res = tree.resources / "data"
    tags = res / "meridian/tags/damage_type"
    ids, by_aim, still = [], {}, []
    for form in forms:
        did = limb_damage_type(book, form)
        if did in ids:
            continue
        ids.append(did)
        tree.write(res / book.namespace / "damage_type" / f"{did.split(':', 1)[1]}.json",
                   dump_json({"exhaustion": 0.1, "message_id": "mob", "scaling": "when_caused_by_living_non_player"}))
        by_aim.setdefault(form.aim, []).append(did)
        # 写了站位结算的也进 no_knockback：原版受击击退会叠在推拉上（钩拉的反被推开）。
        if limb_knockback_kind(form) == "NONE" or form.moves:
            still.append(did)
    merge_values(tree, tags / "melee.json", ids)
    merge_values(tree, tags / "prepaid_melee.json", ids)
    merge_values(tree, tags / "kind/blunt.json", ids)
    for aim, values in by_aim.items():
        merge_values(tree, tags / f"aim/{aim}.json", values)
    if still:
        merge_values(tree, res / "minecraft/tags/damage_type/no_knockback.json", still)


def damage_files(book, tree, nums, forms):
    res = tree.resources / "data"
    hands = []
    for form in forms:
        fid = book.full(form.id)
        for hand in ("main_hand", "off_hand"):
            tree.write(res / book.namespace / "damage_type" / f"{form.id}_{hand}.json",
                       dump_json({"exhaustion": 0.1, "message_id": "mob", "scaling": "when_caused_by_living_non_player"}))
        hands.append((form, f"{fid}_main_hand", f"{fid}_off_hand"))
    tags = res / "meridian/tags/damage_type"
    merge_values(tree, tags / "melee.json", [x for _, m, o in hands for x in (m, o)])
    merge_values(tree, tags / "prepaid_melee.json", [x for _, m, o in hands for x in (m, o)])
    merge_values(tree, tags / "off_hand.json", [o for _, _, o in hands])
    # 通用格挡只接头和躯干；不进 aim/torso 或 aim/head_neck 的式每击随机选点，落到四肢格挡接不住（手册「做过的人踩过的坑」）。
    for aim in AIMS:
        values = [x for f, m, o in hands if f.aim == aim for x in (m, o)]
        if values:
            merge_values(tree, tags / f"aim/{aim}.json", values)
    for kind in STRIKE_KINDS:
        values = [x for f, m, o in hands if (f.strike_kind or book.strike_kind or nums[f.id].kind) == kind for x in (m, o)]
        if values:
            merge_values(tree, tags / f"kind/{kind}.json", values)
    # 不击退的式和写了站位结算的式进 no_knockback：后者人由站位结算挪，原版受击击退不能再叠上去。
    still = [x for f, m, o in hands if f.knockback == 0 or f.moves for x in (m, o)]
    if still:
        merge_values(tree, res / "minecraft/tags/damage_type/no_knockback.json", still)


def lang_keys(book):
    ns = book.namespace
    keys = [f"book.{ns}.{book.id}", f"book.{ns}.{book.id}.note"]
    for volume in book.volumes:
        keys += [f"volume.{ns}.{volume.id}", f"volume.{ns}.{volume.id}.note", f"item.{ns}.{volume.id}_scroll",
                 f"codex.source.{ns}.{volume.id}", f"codex.power.{ns}.{volume.id}"]
        for form in volume.forms:
            keys += [f"technique.{ns}.{form.id}", f"technique.{ns}.{form.id}.note"]
            if form.inner:
                # 状态栏：状态名、挂在哪组肌肉上（照唤魔者 effect.<ns>.<式> 和 .muscles）。
                keys += [f"effect.{ns}.{form.id}", f"effect.{ns}.{form.id}.muscles"]
        keys += [f"technique.{ns}.{volume.id}.studied.{i}" for i in range(1, STUDIED_LINES + 1)]
    if book.refusal_key and f".{ns}." in book.refusal_key:
        keys.append(book.refusal_key)
    if book.backlash:
        # 框架只发这四个（内伤满 3 档）；阅读页另读 .cost。语言文件由书的内容包带。
        keys += [f"{backlash_key(book)}.{n}" for n in ("1", "2", "3", "capped")] + [f"book.{ns}.{book.id}.cost"]
    return keys


def lang_paths(book, tree):
    base = tree.resources / "assets" / book.namespace / "lang"
    return base / "zh_cn.json", base / "en_us.json"


def read_lang(path):
    return json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}


def write_lang(book, tree):
    for path in lang_paths(book, tree):
        data = read_lang(path)
        missing = [k for k in lang_keys(book) if k not in data]
        if missing:
            text = path.read_text(encoding="utf-8") if path.exists() else "{\n}\n"
            english = path.name.startswith("en")
            fixed = {}
            for form in (f for v in book.volumes for f in v.forms if f.inner):
                _, zh, en = TISSUES[form.tissue]
                fixed[f"effect.{book.namespace}.{form.id}.muscles"] = en if english else zh
            tree.write(path, append_object_keys(text, [(k, fixed.get(k, PLACEHOLDER)) for k in missing]))


def mod_json(book, tree):
    path = tree.resources / "fabric.mod.json"
    text = path.read_text(encoding="utf-8")
    data = json.loads(text)
    new = insert_into_array(text, "meridian_technique:catalogs", [book.catalog])
    if new is None:
        raise CardError("fabric.mod.json 的 custom 里没有 meridian_technique:catalogs，先手加一个空数组")
    if book.humanoid:
        target = f"data/{book.namespace}/humanoid_volumes.toml"
        current = data.get("custom", {}).get("meridian_humanoid:volumes")
        if current not in (None, target):
            raise CardError(f"fabric.mod.json 已声明别的学卷文件 {current}，把本书段落并进去")
        if current is None:
            new = re.sub(r'("meridian_technique:catalogs"\s*:\s*\[.*?\])', lambda m: m.group(1)
                         + f',\n    "meridian_humanoid:volumes": "{target}"', new, count=1, flags=re.S)
    tree.write(path, new)


def humanoid_file(book, tree):
    # 一个模组只能声明一份学卷片段，而 TOML 里同一张表不能写两次：把本仓所有式卡书的学卷表按物种、档合成一份，整份重写。
    path = tree.resources / f"data/{book.namespace}/humanoid_volumes.toml"
    books = [b for b in sibling_books(book) if b.humanoid]
    if not books:
        return
    if path.exists() and not path.read_text(encoding="utf-8").startswith(f"# {GENERATED}"):
        raise CardError(f"{path} 不是生成器写的，不能整份重写；先把手写的学卷搬进某部书的 humanoid")
    by_species = {}
    for other in books:
        for entry in other.humanoid:
            tiers = by_species.setdefault(entry["species"], {})
            tiers.setdefault(entry["tier"], []).append((other, entry))
    lines = [f"# {GENERATED}", f"# 合自 docs/cards/ 下各书 book.toml 的 humanoid：{'、'.join(b.id for b in books)}"]
    for species, tiers in by_species.items():
        lines += ["", f'[volumes."{species}"]']
        for tier, entries in tiers.items():
            # with_prerequisites 原样带过去：抽中这一卷的人连前置卷一起会。
            items = ", ".join(f'{{ volume = "{o.full(e["volume"])}", chance = {num(e["chance"])}'
                              + (", with_prerequisites = true" if e.get("with_prerequisites") else "") + " }"
                              for o, e in entries)
            lines.append(f"{tier} = [{items}]")
    tree.write(path, "\n".join(lines) + "\n")


def sibling_books(book):
    """同仓 docs/cards/ 下、同命名空间的所有书（含本书，本书用内存里这份）。"""
    found = []
    for head in sorted(book.dir.parent.glob("*/book.toml")):
        if head.parent == book.dir:
            found.append(book)
            continue
        other = load_book(head.parent)
        if other.namespace == book.namespace:
            found.append(other)
    return found


def status_group(book, tree):
    """内功式的状态归进状态栏「功法」一组（Inventory UI 按 listResourceStacks 把各模组的同名文件合起来，照唤魔者的做法）。"""
    ids = [book.full(f.id) for v in book.volumes for f in v.forms if f.inner]
    if not ids:
        return
    path = tree.resources / "assets/meridian_basic_techniques/status_groups/technique.json"
    if path.exists():
        new = insert_into_array(path.read_text(encoding="utf-8"), "effects", ids)
        if new is None:
            raise CardError(f"{path} 里没有 effects 数组")
    else:
        new = dump_json({"effects": ids, "group": {"name": "status_group.meridian_basic_techniques.technique",
                                                   "icon": "meridian_basic_techniques:status_group/technique",
                                                   "merge_order": 30, "display_order": 50}})
    tree.write(path, new)


def scrolls_tag(book, tree):
    path = tree.resources / "data/meridian_technique/tags/item/scrolls.json"
    merge_values(tree, path, [f"{book.full(v.id)}_scroll" for v in book.volumes])
    # 来源 kind = "tag"：把卷轴放进别的系统按物品标签取卷的池子（如路边伤者 meridian_story:roadside_scrolls）。
    for volume in book.volumes:
        for source in volume.sources:
            if source.get("kind") == "tag":
                namespace, path_ = source["tag"].split(":", 1)
                merge_values(tree, tree.resources / f"data/{namespace}/tags/item/{path_}.json",
                             [f"{book.full(volume.id)}_scroll"])


# ── GameTest ───────────────────────────────────────────

def camel(text):
    return "".join(part[:1].upper() + part[1:] for part in re.split(r"[_\W]+", text) if part)


STORY_FIXTURES = (("import dev.kizuna.meridian.human.fabric.YunxiPracticeBody;\n", ""),
                  ("import dev.kizuna.meridian.human.fabric.YunxiWorkReceipts;\n", ""),
                  ("StoryPlayer.join(", "{h}.join("), ("YunxiGameTest.prepare(", "{h}.prepare("),
                  ("YunxiPracticeBody.", "{h}."), ("YunxiWorkReceipts.", "{h}."))


def gametest(book, clocks, nums, rules):
    """生成卡片 GameTest。缺省用 Story 仓的测试夹具（StoryPlayer、YunxiGameTest、YunxiPracticeBody、YunxiWorkReceipts）；
    别的仓（医疗仓，orch 12-04 18:45）在 [gametest] 写 harness = "<全限定类名>"，用例改调这一个夹具类的同名静态方法和它的
    ObservedCow，夹具要提供的方法见 docs/wiki/Book-Pipeline.md「别的仓出书」。"""
    text = gametest_story(book, clocks, nums, rules)
    harness = book.gametest.get("harness")
    if not harness:
        return text
    short = harness.rsplit(".", 1)[1]
    for old, new in STORY_FIXTURES:
        text = text.replace(old, new.format(h=short))
    return text.replace("import dev.kizuna.meridian.story.fabric.YunxiGameTest.ObservedCow;",
                        f"import {harness};\nimport {harness}.ObservedCow;")


SETTLE_TICKS = 30  # 推拉以后等人滑停的刻数（同 Technique TechniqueShoveGameTest）


def timing_partner(book, form, clocks):
    """时机用例里出式挨打的对手：同书第一个打人的式（不是本式也行），加重要求它出击后还有两刻以上的收势。
    返回 (式, 时钟)；没有合适的返回 None。"""
    for volume in book.volumes:
        for other in volume.forms:
            if other.inner:
                continue
            clock = clocks[other.id]
            if clock.warmup // 50 >= 2 and clock.recovery // 50 >= 3:
                return other, clock
    return None


def settle_tests(book, form, clock, nums, hand, clocks):
    """写了站位、时机结算或落点的式，各出一个用例：真出这一式打中，核结算真的发生了（TWIST-WIRING 12-16，每式一条）。"""
    name = camel(form.id)[0].lower() + camel(form.id)[1:]
    hit = clock.warmup // 50
    armed = "false" if form.limb else "true"
    tests = []
    if form.shove:
        kind = form.shove["kind"]
        # 绊倒要打在有身体的人身上（牛没有功法身体，挂不上倒地），走 trip；其余站位打牛。
        call = (f'trip(test, PREFIX + "{form.id}", {hit}, {num(nums.distance)}, {num(form.facing_for(hand))}, {armed}, '
                f'InteractionHand.{hand})' if kind == "SHOVE_TRIP" else
                f'shove(test, PREFIX + "{form.id}", {hit}, {num(nums.distance)}, {num(form.facing_for(hand))}, {armed}, '
                f'InteractionHand.{hand}, "{kind}")')
        tests.append(f"""    @GameTest(maxTicks = TIMEOUT)
    public void {name}Settles{camel(kind.lower())}(GameTestHelper test) {{
        {call};
    }}
""")
    if form.timing:
        kind = form.timing["kind"]
        partner = timing_partner(book, form, clocks)
        if partner is None:
            raise CardError(f"{book.id}/{form.id}：书里没有能当时机对手的式（起手两刻、收势三刻以上）")
        other, other_clock = partner
        other_hit = other_clock.warmup // 50
        punish = form.timing.get("punish_multiplier", 1)
        # 截击：对手在这一下到位前一刻起手，到位时对手还在起手里。加重：对手的出击比这一下早一刻，到位时对手在收势里。
        offset = hit - 1 if kind == "INTERCEPT" else hit - other_hit - 1
        caster_start, partner_start = (0, offset) if offset >= 0 else (-offset, 0)
        tests.append(f"""    @GameTest(maxTicks = TIMEOUT)
    public void {name}Settles{camel(kind.lower())}(GameTestHelper test) {{
        timing(test, PREFIX + "{form.id}", {hit}, {num(nums.distance)}, {num(form.facing_for(hand))}, {armed}, InteractionHand.{hand},
                PREFIX + "{other.id}", {'false' if other.limb else 'true'}, {caster_start}, {partner_start},
                {'true' if kind == "INTERCEPT" else 'false'}, {num(punish)});
    }}
""")
    if form.exploit:
        # 接续：对手身上摆好 when 的第一条，对照那边不摆；核接续只在这边成立，加重、落点、绊倒再核后果。
        exploit = form.exploit
        dose = exploit.get("dose", 1)
        group = (exploit.get("placement") or {}).get("main", "")
        trip = "true" if (exploit.get("shove") or {}).get("kind") == "SHOVE_TRIP" else "false"
        tests.append(f"""    @GameTest(maxTicks = TIMEOUT)
    public void {name}SettlesExploit(GameTestHelper test) {{
        exploit(test, PREFIX + "{form.id}", {hit}, {num(nums.distance)}, {num(form.facing_for(hand))}, {armed}, InteractionHand.{hand},
                "{exploit_condition(exploit['when'][0])}", {num(dose)}, "{group}", {trip});
    }}
""")
    placement = placement_of(form)
    if placement:
        group = placement["main"]
        tests.append(f"""    @GameTest(maxTicks = TIMEOUT)
    public void {name}LandsOn{camel(group)}(GameTestHelper test) {{
        lands(test, PREFIX + "{form.id}", {hit}, {num(nums.distance)}, {num(form.facing_for(hand))}, {armed}, InteractionHand.{hand}, "{group}");
    }}
""")
    return tests


def exploit_condition(when):
    """接续用例摆条件用的一句：proto 的条件名，带状态的后面跟状态 ID 和路，空格隔开。"""
    if isinstance(when, str):
        return EXPLOIT_WHEN[when]
    return " ".join(["EXPLOIT_HAS_STATUS", when["status"], *([when["route"]] if "route" in when else [])])


def side_tests(form, clock, nums):
    """打身侧的兵器式：左右手各一条，两侧各站一个，伤到的只能是动作挥过去的那一侧。"""
    if not form.side:
        return []
    name = camel(form.id)[0].lower() + camel(form.id)[1:]
    return [f"""    @GameTest(maxTicks = TIMEOUT)
    public void {name}{label}HitsTheSideItSwingsTo(GameTestHelper test) {{
        side(test, PREFIX + "{form.id}", {clock.warmup // 50}, {num(nums.distance)}, {num(form.facing_for(hand))}, InteractionHand.{hand});
    }}
""" for label, hand in (("MainHand", "MAIN_HAND"), ("OffHand", "OFF_HAND"))]


def side_helper(book, spec):
    """打身侧用例的夹具方法；书里没有打身侧的兵器式就不出，生成结果不变。"""
    if not any(f.side for v in book.volumes for f in v.forms if not f.limb and not f.inner):
        return ""
    return f"""    private static void side(GameTestHelper test, String id, int hit, double distance, double facing, InteractionHand hand) {{
        // 兵器只在出招那只手上，两侧同样远各站一头牛：动作挥过去的那一侧挨一下，另一侧不挨。
        var actor = StoryPlayer.join(test, UUID.randomUUID());
        var player = actor.player();
        YunxiGameTest.prepare(test, player);
        YunxiPracticeBody.practitioner(player);
        for (String volume : VOLUMES) {{
            test.assertTrue(read(player, volume), "读不了 " + volume);
        }}
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
        player.setItemInHand(hand, new ItemStack(Items.{spec.get("weapon", "IRON_SWORD")}));
        double reach = Math.min(1.6, distance - 0.4);
        double radians = Math.toRadians(facing);
        var near = enemy(test, player, Math.sin(radians) * reach, Math.cos(radians) * reach);
        var other = enemy(test, player, -Math.sin(radians) * reach, Math.cos(radians) * reach);
        var result = cast(player, id);
        test.assertTrue(result.hasBinding(), "施放未受理 " + id + " " + result);
        test.startSequence().thenExecuteAfter(hit, () -> {{
            try (actor) {{
                TechniqueFabric.service().tick();
                test.assertTrue(near.hits == 1, "动作那一侧的人没挨打 " + hand + " " + id);
                test.assertTrue(other.hits == 0, "伤到了另一侧的人 " + hand + " " + id);
            }}
        }}).thenSucceed();
    }}

"""


def settle_helpers(book, spec):
    """站位、时机、落点、接续用例的夹具方法；书里没有这几类结算就不出，生成结果不变。"""
    forms = [f for v in book.volumes for f in v.forms]
    if not any(f.shove or f.timing or placement_of(f) or f.exploit for f in forms):
        return ""
    weapon = spec.get("weapon", "IRON_SWORD")
    return f"""    /** 站位、时机用例的施放者：读完各卷、按需握兵器，站在石地上。 */
    private static ServerPlayer fighter(GameTestHelper test, StoryPlayer actor, boolean armed, InteractionHand hand) {{
        var player = actor.player();
        YunxiGameTest.prepare(test, player);
        YunxiPracticeBody.practitioner(player);
        for (String volume : VOLUMES) {{
            test.assertTrue(read(player, volume), "读不了 " + volume);
        }}
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
        if (armed) {{
            player.setItemInHand(hand, new ItemStack(Items.{weapon}));
        }}
        floor(test, player);
        return player;
    }}

    private static void floor(GameTestHelper test, ServerPlayer player) {{
        // 脚下铺一片石地并算站着：测试玩家刚加入时 onGround 是假，书级规则要求着地的会回 NOT_GROUNDED。
        var below = player.blockPosition().below();
        for (int x = -{SETTLE_FLOOR}; x <= {SETTLE_FLOOR}; x++) {{
            for (int z = -{SETTLE_FLOOR}; z <= {SETTLE_FLOOR}; z++) {{
                test.getLevel().setBlockAndUpdate(below.offset(x, 0, z), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            }}
        }}
        player.setOnGround(true);
    }}

    private static void spare(ServerPlayer caster) {{
        // 时机用例里施放者不吃对手那一下：对手先出手，打到施放者会给受击硬直、打断起手，这条只测施放者打对手。
        // 带落点的一下走伤害附属的直接伤害，不经原版受伤入口，拦 ALLOW_DAMAGE 拦不住；直接伤害认无敌，所以让施放者无敌。
        caster.getAbilities().invulnerable = true;
    }}

    /** 站位用例的牛的血量：比任何一式的一下都多。 */
    private static final float SHOVE_TARGET_HP = 1000;

    /** 落点用例记下每个目标挨的那一下落在哪一组（伤害附属挑部位前问到的）；监听只登记一次。 */
    private static final java.util.Map<UUID, String> LANDINGS = new java.util.concurrent.ConcurrentHashMap<>();
    private static boolean listeningLandings;

    private static void listenLandings() {{
        // 受伤入口里落点还绑着，这时问得到组；只记，不拦伤害。
        if (listeningLandings) {{
            return;
        }}
        listeningLandings = true;
        net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {{
            dev.kizuna.meridian.technique.fabric.world.TechniquePlacementScope.aimedGroup(entity, source)
                    .ifPresent(group -> LANDINGS.put(entity.getUUID(), group));
            return true;
        }});
    }}

    private static void lands(GameTestHelper test, String id, int hit, double distance, double facing, boolean armed,
                              InteractionHand hand, String group) {{
        // 落点：施放者平视对方躯干（和 NPC 平视同一个点）出这一式，这一下要落在式卡写的主组。
        // 只借视线的俯仰，朝向不动：往身后出的式照样打身后的目标。
        listenLandings();
        var actor = StoryPlayer.join(test, UUID.randomUUID());
        var player = fighter(test, actor, armed, hand);
        double reach = Math.min(1.6, distance - 0.4);
        double radians = Math.toRadians(facing);
        var target = enemy(test, player, Math.sin(radians) * reach, Math.cos(radians) * reach);
        float yaw = player.getYRot();
        player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
                dev.kizuna.meridian.technique.fabric.world.TechniquePlacementScope.gazePoint(player, target,
                        dev.kizuna.meridian.technique.fabric.world.TechniquePlacementScope.Lean.LEVEL));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        var result = cast(player, id);
        test.assertTrue(result.hasBinding(), "施放未受理 " + id + " " + result);
        test.startSequence()
                .thenExecuteAfter(hit, () -> {{
                    try (actor) {{
                        TechniqueFabric.service().tick();
                        test.assertTrue(target.hits == 1, "到位那一刻未中 " + target.hits);
                        String landed = LANDINGS.get(target.getUUID());
                        test.assertTrue(group.equals(landed), "落点：平视这一下落在 " + landed + "，式卡写的是 " + group + " " + id);
                    }}
                }}).thenSucceed();
    }}

    private static double flat(net.minecraft.world.phys.Vec3 a, net.minecraft.world.phys.Vec3 b) {{
        // 水平距离。
        return Math.hypot(a.x - b.x, a.z - b.z);
    }}

    private static void shove(GameTestHelper test, String id, int hit, double distance, double facing, boolean armed,
                              InteractionHand hand, String kind) {{
        // 站位：真出这一式，打中石地上一头有物理、没有自主行动的牛，核这一下的站位结算真的发生了。
        // 逼退：人贴地滑开（原版受击击退会把它抛起来，站位接管位移以后不抛）；拉近：离施放者更近；
        // 拉开：施放者自己有往后退的速度；换位：两人对调。绊倒另走 trip。
        var actor = StoryPlayer.join(test, UUID.randomUUID());
        var player = fighter(test, actor, armed, hand);
        double reach = Math.min(1.6, distance - 0.4);
        double radians = Math.toRadians(facing);
        var target = enemy(test, player, Math.sin(radians) * reach, Math.cos(radians) * reach);
        target.setNoAi(false);
        target.setNoGravity(false);
        target.removeFreeWill();
        // 牛只有 10 点血，倍率高的式一下就打死，死了的不挪、不绊、不换；血给足，这条只测站位。
        target.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(SHOVE_TARGET_HP);
        target.setHealth(SHOVE_TARGET_HP);
        var casterStart = player.position();
        var targetStart = target.position();
        double[] highest = {{Double.NEGATIVE_INFINITY}};
        var result = cast(player, id);
        test.assertTrue(result.hasBinding(), "施放未受理 " + id + " " + result);
        test.startSequence()
                .thenExecuteAfter(hit, () -> {{
                    TechniqueFabric.service().tick();
                    test.assertTrue(target.hits == 1, "到位那一刻未中 " + target.hits);
                    switch (kind) {{
                        case "SHOVE_SWAP" -> {{
                            test.assertTrue(flat(player.position(), targetStart) < 0.3, "换位：施放者没到对方的位置 " + id);
                            test.assertTrue(flat(target.position(), casterStart) < 0.3, "换位：对方没到施放者的位置 " + id);
                        }}
                        case "SHOVE_RETREAT" -> {{
                            var back = casterStart.subtract(targetStart);
                            var velocity = player.getDeltaMovement();
                            test.assertTrue(velocity.x * back.x + velocity.z * back.z > 0.05,
                                    "拉开：施放者没有往后退的速度 " + velocity + " " + id);
                        }}
                        default -> {{ }}
                    }}
                }})
                .thenExecuteFor({SETTLE_TICKS}, () -> highest[0] = Math.max(highest[0], target.getY()))
                .thenExecute(() -> {{
                    try (actor) {{
                        double before = flat(targetStart, casterStart);
                        double after = flat(target.position(), player.position());
                        if (kind.equals("SHOVE_PUSH")) {{
                            test.assertTrue(after > before + 0.1, "逼退：人没被推开 " + before + " → " + after + " " + id);
                            test.assertTrue(highest[0] - targetStart.y < 0.2,
                                    "逼退：人被原版击退抛起来了（站位没接管位移）高出 " + (highest[0] - targetStart.y) + " " + id);
                        }}
                        if (kind.equals("SHOVE_PULL")) {{
                            test.assertTrue(after < before - 0.2, "拉近：人没被拉过来 " + before + " → " + after + " " + id);
                        }}
                    }}
                }}).thenSucceed();
    }}

    private static void face(ServerPlayer player, ServerPlayer partner, double distance, double facing) {{
        // 对手站在这一式打得到的方位和距离上，面朝施放者。
        double reach = Math.min(1.6, distance - 0.4);
        double radians = Math.toRadians(facing);
        var at = player.position().add(-Math.sin(radians) * reach, 0, Math.cos(radians) * reach);
        partner.teleportTo(at.x, at.y, at.z);
        partner.setYRot(player.getYRot() + 180);
        partner.setYHeadRot(player.getYRot() + 180);
    }}

    /** 绊倒用例里对手的腿：比站位设置里「站不稳」的门槛低得多（同 Technique TechniqueShoveGameTest）。 */
    private static final double LAME_LEGS = 0.3;
    /** 绊倒用例里腿伤了的人；名单外的不报，监听只登记一次。 */
    private static final java.util.Set<UUID> LAME = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static boolean listeningLame;

    private static void listenLame() {{
        // 名单里的人报腿伤，别人不报；只登记一次。
        if (!listeningLame) {{
            listeningLame = true;
            dev.kizuna.meridian.technique.fabric.world.TechniqueShoveScope.LEG_CAPABILITY.register(entity ->
                    LAME.contains(entity.getUUID()) ? java.util.OptionalDouble.of(LAME_LEGS) : java.util.OptionalDouble.empty());
        }}
    }}

    private static void trip(GameTestHelper test, String id, int hit, double distance, double facing, boolean armed,
                             InteractionHand hand) {{
        // 绊倒：真出这一式，打中一个腿伤过门槛的人，他要倒地。站得稳的只踉跄（受击硬直），可伤害附属每一下都给
        // 受击硬直，看踉跄分不出接没接；倒地只有绊倒给。牛没有功法身体，挂不上倒地，所以对手用人。
        listenLame();
        var actor = StoryPlayer.join(test, UUID.randomUUID());
        var other = StoryPlayer.join(test, UUID.randomUUID());
        var player = fighter(test, actor, armed, hand);
        var target = fighter(test, other, false, InteractionHand.MAIN_HAND);
        face(player, target, distance, facing);
        LAME.add(target.getUUID());
        float before = target.getHealth();
        var result = cast(player, id);
        test.assertTrue(result.hasBinding(), "施放未受理 " + id + " " + result);
        test.runAfterDelay(hit, () -> {{
            try (actor; other) {{
                // 到期的那一下可能正在这次 tick 里才交付，腿伤名单要留到核完再撤。
                TechniqueFabric.service().tick();
                test.assertTrue(target.getHealth() < before, "这一下没打中对手，测不出绊倒 " + id);
                var service = TechniqueFabric.service();
                test.assertTrue(service.staggerRemainingMillis(target.getUUID(),
                        dev.kizuna.meridian.technique.server.TechniqueService.StaggerKind.DOWN) > 0,
                        "绊倒：腿伤了的人挨这一下没倒地 " + id + "（" + (target.isAlive() ? "活着" : "打死了") + "，血 "
                        + before + " → " + target.getHealth() + "，受击硬直 " + service.staggerRemainingMillis(target.getUUID(),
                        dev.kizuna.meridian.technique.server.TechniqueService.StaggerKind.HIT) + " 毫秒，腿 "
                        + dev.kizuna.meridian.technique.fabric.world.TechniqueShoveScope.footing(target).legCapability() + "）");
                test.succeed();
            }} finally {{
                LAME.remove(target.getUUID());
            }}
        }});
    }}

    /** 时机用例的对照组抬高这么多格，两组的式都够不着另一组。 */
    private static final int CONTROL_RISE = 8;

    private static void timing(GameTestHelper test, String id, int hit, double distance, double facing, boolean armed,
                               InteractionHand hand, String partnerId, boolean partnerArmed, int casterStart,
                               int partnerStart, boolean intercept, double punish) {{
        // 时机：对手（另一个读了本书的人）正在出式，这一式在它的起手（截击）或收势（加重）里打中。
        // 伤害附属每一下都给受击硬直，看硬直分不出接没接；所以头顶另摆一组对照（同样两个人，对手不出式），
        // 截击看出手者收到的命中提示标了截击、对照那边不标；加重看这边掉的血比对照多出倍率的一半以上。
        var actor = StoryPlayer.join(test, UUID.randomUUID());
        var other = StoryPlayer.join(test, UUID.randomUUID());
        var watcher = StoryPlayer.join(test, UUID.randomUUID());
        var idle = StoryPlayer.join(test, UUID.randomUUID());
        var player = fighter(test, actor, armed, hand);
        var partner = fighter(test, other, partnerArmed, InteractionHand.MAIN_HAND);
        var calm = fighter(test, watcher, armed, hand);
        var still = fighter(test, idle, partnerArmed, InteractionHand.MAIN_HAND);
        calm.teleportTo(calm.getX(), calm.getY() + CONTROL_RISE, calm.getZ());
        floor(test, calm);
        face(player, partner, distance, facing);
        face(calm, still, distance, facing);
        // 加重时对手先出手，它那一下打到施放者会打断施放者的起手；这条只测施放者打对手。
        spare(player);
        float[] health = {{0, 0}};
        // 两人按各自的起手刻出式：对手先或后起手，由用例算好，到位那一刻对手正好在窗口里。对照组的对手不出式。
        Runnable partnerCast = () -> {{
            var result = cast(partner, partnerId);
            test.assertTrue(result.hasBinding(), "对手没起手 " + partnerId + " " + result);
        }};
        if (partnerStart == 0) {{
            partnerCast.run();
        }} else {{
            test.runAfterDelay(partnerStart, partnerCast);
        }}
        Runnable casterCast = () -> {{
            for (var caster : List.of(player, calm)) {{
                var result = cast(caster, id);
                test.assertTrue(result.hasBinding(), "施放未受理 " + id + " " + result);
            }}
        }};
        if (casterStart == 0) {{
            casterCast.run();
        }} else {{
            test.runAfterDelay(casterStart, casterCast);
        }}
        test.runAfterDelay(casterStart + hit - 1, () -> {{
            health[0] = partner.getHealth();
            health[1] = still.getHealth();
        }});
        test.runAfterDelay(casterStart + hit, () -> {{
            try (actor; other; watcher; idle) {{
                TechniqueFabric.service().tick();
                float timed = health[0] - partner.getHealth();
                float plain = health[1] - still.getHealth();
                test.assertTrue(timed > 0, "这一下没打中对手，测不出时机 " + id + "（施放者硬直 "
                        + TechniqueFabric.service().staggerRemainingMillis(player.getUUID()) + " 毫秒，两人相距 "
                        + flat(player.position(), partner.position()) + "）");
                test.assertTrue(plain > 0, "对照那一下没打中，比不出时机 " + id);
                if (intercept) {{
                    test.assertTrue(intercepted(actor, partner), "截击：在对手起手里打中，命中提示却没标截击 " + id);
                    test.assertTrue(!intercepted(watcher, still), "截击：对手没出式也标了截击 " + id);
                }} else {{
                    test.assertTrue(timed > plain * (1 + (punish - 1) / 2),
                            "加重：收势里打中掉了 " + timed + "，平常一下 " + plain + "，没加重 " + id);
                }}
                test.succeed();
            }}
        }});
    }}

    /** 接续用例里臂伤了的人；名单外的不报，监听只登记一次。臂的能力比同腿伤，低于站位的「站不稳」门槛。 */
    private static final java.util.Set<UUID> ARMLESS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static boolean listeningArms;
    /** 接续用例里先给对手的硬直、倒地、盾冷却：够撑到这一下打到。 */
    private static final long CONDITION_MILLIS = 4000;
    private static final int CONDITION_TICKS = 80;

    private static void listenArms() {{
        // 名单里的人报臂伤，别人不报；只登记一次。
        if (!listeningArms) {{
            listeningArms = true;
            dev.kizuna.meridian.technique.fabric.world.TechniqueExploitScope.ARM_CAPABILITY.register(entity ->
                    ARMLESS.contains(entity.getUUID()) ? java.util.OptionalDouble.of(LAME_LEGS) : java.util.OptionalDouble.empty());
        }}
    }}

    private static void condition(ServerPlayer target, String when) {{
        // 把接续要的条件摆在对手身上：腿伤、臂伤由测试监听报；硬直、倒地直接给；破盾进盾的冷却；呼吸乱、眩晕、带状态直接挂。
        var service = TechniqueFabric.service();
        String[] parts = when.split(" ");
        switch (parts[0]) {{
            case "EXPLOIT_LEG_HURT" -> LAME.add(target.getUUID());
            case "EXPLOIT_ARM_HURT" -> ARMLESS.add(target.getUUID());
            case "EXPLOIT_STAGGERED" -> service.stagger(target.getUUID(),
                    new dev.kizuna.meridian.technique.server.TechniqueService.Stagger(CONDITION_MILLIS, 0.5));
            case "EXPLOIT_DOWNED" -> service.stagger(target.getUUID(),
                    new dev.kizuna.meridian.technique.server.TechniqueService.Stagger(CONDITION_MILLIS, 0.5,
                            dev.kizuna.meridian.technique.server.TechniqueService.StaggerKind.DOWN));
            case "EXPLOIT_SHIELD_DOWN" -> target.getCooldowns().addCooldown(Items.SHIELD.getDefaultInstance(), CONDITION_TICKS);
            case "EXPLOIT_WINDED" -> afflict(target, "meridian_technique:winded", "");
            case "EXPLOIT_DAZED" -> afflict(target, "meridian_technique:dazed", "");
            case "EXPLOIT_HAS_STATUS" -> afflict(target, parts[1], parts.length > 2 ? parts[2] : "");
            default -> throw new IllegalArgumentException("不认得的接续条件 " + when);
        }}
    }}

    private static void afflict(ServerPlayer target, String status, String route) {{
        // 照命中挂状态的那条路挂上；带路的是缠身伤势，挂在那一路。
        var builder = dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus.newBuilder().setStatusId(status);
        if (!route.isEmpty()) {{
            builder.setRoute(dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryRoute.valueOf(route));
        }}
        dev.kizuna.meridian.technique.fabric.world.TechniqueAfflictions.apply(target, builder.build(), 1);
    }}

    private static void exploit(GameTestHelper test, String id, int hit, double distance, double facing, boolean armed,
                                InteractionHand hand, String when, double dose, String group, boolean trip) {{
        // 接续：两组人（对照组抬高，两组够不着），这边的对手身上先摆好 when 的条件，对照那边不摆；同一式各打一下。
        // 接续要在这边成立、对照那边不成立；写了加重的这边掉血多出倍率的一半以上，写了落点的这边落在那一组，写了绊倒的这边倒地。
        listenLame();
        listenArms();
        listenLandings();
        var actor = StoryPlayer.join(test, UUID.randomUUID());
        var other = StoryPlayer.join(test, UUID.randomUUID());
        var watcher = StoryPlayer.join(test, UUID.randomUUID());
        var idle = StoryPlayer.join(test, UUID.randomUUID());
        var player = fighter(test, actor, armed, hand);
        var target = fighter(test, other, false, InteractionHand.MAIN_HAND);
        var calm = fighter(test, watcher, armed, hand);
        var still = fighter(test, idle, false, InteractionHand.MAIN_HAND);
        calm.teleportTo(calm.getX(), calm.getY() + CONTROL_RISE, calm.getZ());
        floor(test, calm);
        face(player, target, distance, facing);
        face(calm, still, distance, facing);
        condition(target, when);
        if (trip) {{
            // 绊倒只撂倒站不稳的人，和绊倒那条用例一样先让对手腿脚不稳。
            LAME.add(target.getUUID());
        }}
        var held = java.util.concurrent.ConcurrentHashMap.<UUID>newKeySet();
        var listening = dev.kizuna.meridian.technique.fabric.world.TechniqueExploitScope.listen(
                (entity, written) -> held.add(entity.getUUID()));
        float[] health = {{target.getHealth(), still.getHealth()}};
        for (var caster : List.of(player, calm)) {{
            var result = cast(caster, id);
            test.assertTrue(result.hasBinding(), "施放未受理 " + id + " " + result);
        }}
        test.runAfterDelay(hit, () -> {{
            try (actor; other; watcher; idle; listening) {{
                TechniqueFabric.service().tick();
                float exploited = health[0] - target.getHealth();
                float plain = health[1] - still.getHealth();
                test.assertTrue(exploited > 0, "这一下没打中对手，测不出接续 " + id);
                test.assertTrue(plain > 0, "对照那一下没打中，比不出接续 " + id);
                test.assertTrue(held.contains(target.getUUID()), "接续：对手身上有 " + when + "，这一下接续却没成立 " + id);
                test.assertTrue(!held.contains(still.getUUID()), "接续：对照那边没有 " + when + " 也成立了 " + id);
                if (dose > 1) {{
                    test.assertTrue(exploited > plain * (1 + (dose - 1) / 2),
                            "接续加重：这边掉了 " + exploited + "，对照 " + plain + "，没加重 " + id);
                }}
                if (!group.isEmpty()) {{
                    String landed = LANDINGS.get(target.getUUID());
                    test.assertTrue(group.equals(landed), "接续落点：落在 " + landed + "，接续写的是 " + group + " " + id);
                }}
                if (trip) {{
                    test.assertTrue(TechniqueFabric.service().staggerRemainingMillis(target.getUUID(),
                            dev.kizuna.meridian.technique.server.TechniqueService.StaggerKind.DOWN) > 0,
                            "接续绊倒：对手没倒地 " + id);
                }}
                test.succeed();
            }} finally {{
                LAME.remove(target.getUUID());
                ARMLESS.remove(target.getUUID());
            }}
        }});
    }}

    private static boolean intercepted(StoryPlayer seat, ServerPlayer target) {{
        // 出手者收到的命中提示里，有没有打在这个人身上、标了截击的。
        return seat.packets()
                .filter(payload -> payload.type().equals(
                        dev.kizuna.meridian.technique.fabric.world.TechniqueHitFeel.CHANNEL.type()))
                .map(payload -> {{
                    try {{
                        return dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HitFeel.parseFrom(
                                ((dev.kizuna.meridian.fabric.ProtobufChannel.Payload) payload).bytes());
                    }} catch (com.google.protobuf.InvalidProtocolBufferException failure) {{
                        throw new IllegalStateException("命中提示无法解码", failure);
                    }}
                }})
                .anyMatch(feel -> feel.getTargetEntityId() == target.getId() && feel.getIntercepted());
    }}

"""


SETTLE_FLOOR = 4  # 站位用例铺石地的半边长（格）


def gametest_story(book, clocks, nums, rules):
    spec = book.gametest
    cls = spec["class"]
    ns = book.namespace
    rows = []
    tests = []
    for volume in book.volumes:
        for form in volume.forms:
            c, n = clocks[form.id], nums[form.id]
            const = form.id.upper()
            if form.inner:
                kinds = ", ".join(f'"{side}_{k}_meridian"' for side in ("left", "right") for k in ELEMENTS[form.element])
                peaks = ", ".join(num(n.peaks.get(p, 1)) for p in ("strength", "burst", "endurance", "recovery", "tempo"))
                # 状态在起手刻挂上，曲线 ramp_ms 后到平台；取平台上一刻看峰值和状态。
                ticks = (c.warmup + rules.pipeline["buff"]["ramp_ms"]) // 50 + 2
                rows.append(f'    private static final Buff {const} = new Buff(PREFIX + "{form.id}", "{volume.id}", {ticks}, '
                            f'{num(n.qi)}, Qi.QiAttribute.{form.element.upper()}, List.of({kinds}), '
                            f"new CapabilityModifier.TissuePeaks({peaks}));")
                tests.append(f"""    @GameTest(maxTicks = TIMEOUT)
    public void {camel(form.id)[0].lower() + camel(form.id)[1:]}SpendsQiAndRaisesMuscles(GameTestHelper test) {{
        buff(test, {const});
    }}
""")
                continue
            if form.limb:
                rows.append(f'    private static final Fist {const} = new Fist(PREFIX + "{form.id}", "{volume.id}", '
                            f'{c.warmup // 50}, {n.multiplier:.2f}, {num(n.distance)}, {num(form.facing)}, '
                            f'"{limb_damage_type(book, form)}", {"LEG_BARE" if form.leg else "BARE * BOTH_ARMS" if form.arm == "BOTH_ARMS" else "BARE"});')
                tests.append(f"""    @GameTest(maxTicks = TIMEOUT)
    public void {camel(form.id)[0].lower() + camel(form.id)[1:]}LandsOnTick{c.warmup // 50}(GameTestHelper test) {{
        fist(test, {const});
    }}
""")
                tests += settle_tests(book, form, c, n, "MAIN_HAND", clocks)
                continue
            hand = "OFF_HAND" if volume.order % 2 == 0 else "MAIN_HAND"
            rows.append(f'    private static final Form {const} = new Form(PREFIX + "{form.id}", "{volume.id}", '
                        f"{c.warmup // 50}, {n.multiplier:.2f}, {n.arm_watts}, {n.work_seconds}, {num(n.distance)}, "
                        f"{num(form.facing_for(hand))}, {6 if form.lunge else 0});")
            tests.append(f"""    @GameTest(maxTicks = TIMEOUT)
    public void {camel(form.id)[0].lower() + camel(form.id)[1:]}LandsOnTick{c.warmup // 50}(GameTestHelper test) {{
        strike(test, {const}, InteractionHand.{hand});
    }}
""")
            tests += settle_tests(book, form, c, n, hand, clocks)
            tests += side_tests(form, c, n)
    volumes = ", ".join(f'"{v.id}"' for v in book.volumes)
    # 内功卷学的门槛是本行经开着：读卷的用例先把各内功式的本行两经开了（兵器书为空表）。
    element_meridians = []
    for form in (f for v in book.volumes for f in v.forms if f.inner):
        for side in ("left", "right"):
            for kind in ELEMENTS[form.element]:
                if f"{side}_{kind}_meridian" not in element_meridians:
                    element_meridians.append(f"{side}_{kind}_meridian")
    opened = ", ".join(f'"{m}"' for m in element_meridians)
    plateaus = [(clocks[f.id].warmup + rules.pipeline["buff"]["ramp_ms"]) // 50 + 2
                for v in book.volumes for f in v.forms if f.inner]
    timeout = max([90] + [t + 20 for t in plateaus])
    first = book.volumes[0]
    mortal_ok = "true" if first.realm == "凡人" else "false"
    # 残本书：每式核一次「出招后施放者经脉 +1 档」。只在 backlash 时引 TechniqueLingering（效果库 1.5 才有）。
    backlash = bool(book.backlash) and effects_fields(rules)
    lingering_import = ("import dev.kizuna.meridian.technique.fabric.world.TechniqueLingering;\n"
                        "import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryRoute;\n") if backlash else ""
    route = book.backlash["route"] if backlash else ""
    backlash_before = (f'\n        int backlash = TechniqueLingering.tier(player, "{BACKLASH_STATUS}", InjuryRoute.{route});'
                       if backlash else "")
    backlash_check = (f'\n                        test.assertTrue(TechniqueLingering.tier(player, "{BACKLASH_STATUS}", '
                      f'InjuryRoute.{route}) == backlash + 1,\n                                "残本代价：出招后施放者应 +1 档 " + form.id);'
                      if backlash else "")
    first_form = f'PREFIX + "{first.forms[0].id}"'
    # 提示键归本书命名空间时，本书的 lang 由 gen 写入，这里一并核文字已经写好；归别的模组就只核键。
    lang_check = ""
    if f".{ns}." in book.refusal_key:
        lang_check = """            for (String locale : List.of("zh_cn", "en_us")) {
                String text = lang(locale);
                test.assertTrue(!text.isBlank() && !text.contains("⟦"), locale + " 的拒绝提示没写好 「" + text + "」");
            }
"""
    # 腿法式（拳掌书写了 leg_rules）：剂量按书级 leg_rules 的基础伤害，玩家光脚不穿靴。
    # 书级 arm_rules / leg_rules 要求着地时，Framework 对没着地的施放回 NOT_GROUNDED（TechniqueCasting）；
    # 测试玩家刚加入时 onGround 是假，所以施放前显式放到地上。不要求着地的书不出这一行，生成结果不变。
    grounded = (book.arm_rules or {}).get("require_grounded") or (book.leg_rules or {}).get("require_grounded")
    ground_line = ("        player.setOnGround(true /* onGround */);  // 书要求着地\n" if grounded else "")
    leg_bare = (f"    private static final double LEG_BARE = {float(book.leg_rules['base_damage'])};"
                "  // 腿法式：书级 leg_rules，光脚（不穿靴）\n") if book.leg_rules else ""
    # 双臂式：Human 的 HumanLimbStrikes 在单手剂量上再乘 1.2，书里没有双臂式就不出这一行，生成结果不变。
    both_bare = ("    private static final double BOTH_ARMS = 1.2;  // 双臂式：HumanLimbStrikes.BOTH_ARMS_FACTOR\n"
                 if any(form.limb and not form.leg and form.arm == "BOTH_ARMS"
                        for volume in book.volumes for form in volume.forms) else "")
    # 不握兵器出招被拒：只有兵器书有（内功、拳掌书不设持物规则）。
    refusal_test = "" if book.inner or book.fist else f"""    @GameTest(maxTicks = TIMEOUT)
    public void strikeWithoutWeaponIsRefused(GameTestHelper test) {{
        // 空手（HELD_ITEM_REQUIRED）、握一根木棍（不在任何兵器标签里，HELD_ITEM_UNUSABLE）都要被拒，
        // 失败码和提示翻译键对上，提示文字已经写好。
        try (var actor = StoryPlayer.join(test, UUID.randomUUID())) {{
            var player = actor.player();
            YunxiGameTest.prepare(test, player);
            YunxiPracticeBody.practitioner(player);
            for (String volume : VOLUMES) {{
                test.assertTrue(read(player, volume), "读不了 " + volume);
            }}
            String first = {first_form};
            for (var expected : List.of(java.util.Map.entry(ItemStack.EMPTY, TechniqueFailure.HELD_ITEM_REQUIRED),
                    java.util.Map.entry(new ItemStack(Items.STICK), TechniqueFailure.HELD_ITEM_UNUSABLE))) {{
                var held = expected.getKey();
                player.setItemInHand(InteractionHand.MAIN_HAND, held.copy());
                player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
                var result = cast(player, first);
                test.assertTrue(!result.hasBinding(), "没握兵器也出了招 " + held);
                test.assertTrue(result.getFailure() == expected.getValue(), "拒绝的失败码不对，应为 " + expected.getValue() + "：" + result);
                test.assertTrue(REFUSAL_KEY.equals(result.getTranslationKey()), "拒绝的提示键不对 " + result.getTranslationKey());
            }}
{lang_check}            test.succeed();
        }}
    }}

"""
    return f"""package {spec['package']};

// {GENERATED}
// 式卡：docs/cards/{book.id}/。逐式一个用例：读卷后对试剑目标出招，核到位刻（提前一刻不中）、铁剑剂量、手别伤害类型、
// 只记体力做功不动真元；内功式核只扣本行真元、不记体力做功、状态在身、每块绑定肌肉的峰值；另有读卷门槛两个用例、
// 兵器书另有不握兵器出招被拒一个用例。数值改式卡重生成，不要手改这里。

import com.google.gson.JsonParser;
import dev.kizuna.meridian.core.CapabilityModifier;
import dev.kizuna.meridian.core.Qi;
import dev.kizuna.meridian.human.fabric.YunxiPracticeBody;
import dev.kizuna.meridian.human.fabric.YunxiWorkReceipts;
import dev.kizuna.meridian.story.fabric.YunxiGameTest.ObservedCow;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.TechniqueScrollItems;
import dev.kizuna.meridian.technique.fabric.world.TechniqueStatusBenefits;
{lingering_import}import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import static dev.kizuna.meridian.story.fabric.YunxiForms.*;

public final class {cls} {{
    private static final String PREFIX = "{ns}:";
    private static final int TIMEOUT = {timeout};
    private static final double IRON = {float(spec.get("base_damage", 6.0))};
    private static final double BARE = {float((book.arm_rules or {}).get("base_damage", 1))};
{leg_bare}{both_bare}    private static final int FIST_MUSCLES = 12;
    private static final int ARM_MUSCLES = 3;
    private static final double EPSILON = 0.0001;
    private static final double DOSE_EPSILON = 0.001;
    private static final double QI_EPSILON = 0.001;
    private static final List<String> VOLUMES = List.of({volumes});
    private static final List<String> ELEMENT_MERIDIANS = List.of({opened});
    private static final String REFUSAL_KEY = "{book.refusal_key}";

    /** 式、所在卷、到位刻、倍率、持剑臂每块功率、做功秒数、打击距离、朝向偏移、腿部肌肉块数（带位移的式为 6）。 */
    private record Form(String id, String volume, int hit, double multiplier, double watts, double seconds,
                        double distance, double facing, int legs) {{
        float dose() {{
            return (float) (IRON * multiplier);
        }}
    }}

    /** 拳掌式、所在卷、到位刻、倍率、打击距离、朝向偏移、伤害身份（不分手，几式可共用）。 */
    private record Fist(String id, String volume, int hit, double multiplier, double distance, double facing,
                        String damageType, double base) {{
        float dose() {{
            return (float) (base * multiplier);
        }}
    }}

    /** 内功式、所在卷、起手后看平台的刻数、真元价、本行、本行两经左右四条、平台峰值（力量、爆发、耐力、恢复、动作速度）。 */
    private record Buff(String id, String volume, int plateau, double qi, Qi.QiAttribute attribute,
                        List<String> meridians, CapabilityModifier.TissuePeaks peaks) {{ }}

{chr(10).join(rows)}

    @GameTest(maxTicks = TIMEOUT)
    public void firstVolumeGateMatchesRealm(GameTestHelper test) {{
        // 首卷 {first.realm}卷：凡人{'能' if mortal_ok == 'true' else '不能'}读。
        try (var actor = StoryPlayer.join(test, UUID.randomUUID())) {{
            var player = actor.player();
            YunxiGameTest.prepare(test, player);
            test.assertTrue(read(player, VOLUMES.getFirst()) == {mortal_ok}, "凡人读首卷的结果不对");
            test.succeed();
        }}
    }}

    @GameTest(maxTicks = TIMEOUT)
    public void practitionerReadsEveryVolume(GameTestHelper test) {{
        try (var actor = StoryPlayer.join(test, UUID.randomUUID())) {{
            var player = actor.player();
            YunxiGameTest.prepare(test, player);
            YunxiPracticeBody.practitioner(player);
            YunxiPracticeBody.openAll(player, ELEMENT_MERIDIANS);
            for (String volume : VOLUMES) {{
                test.assertTrue(read(player, volume), "真炁境读不了 " + volume);
            }}
            test.succeed();
        }}
    }}

{refusal_test}{chr(10).join(tests)}
    private static void strike(GameTestHelper test, Form form, InteractionHand hand) {{
        var actor = StoryPlayer.join(test, UUID.randomUUID());
        var player = actor.player();
        YunxiGameTest.prepare(test, player);
        YunxiPracticeBody.practitioner(player);
        for (String volume : VOLUMES) {{
            test.assertTrue(read(player, volume), "读不了 " + volume);
        }}
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        player.setItemInHand(hand, new ItemStack(Items.{spec.get("weapon", "IRON_SWORD")}));
        double reach = Math.min(1.6, form.distance - 0.4);
        double radians = Math.toRadians(form.facing);
        // Framework 扇区朝向 = Vec3.directionFromRotation(0, yaw + facing_offset) = (-sin, cos)；enemy 的 right 取 x 负向，所以这里传 +sin。
        var target = enemy(test, player, Math.sin(radians) * reach, Math.cos(radians) * reach);
        double qi = lumen(player);{backlash_before}
        int previous = YunxiWorkReceipts.read(player).size();
{ground_line}        var result = cast(player, form.id);
        test.assertTrue(result.hasBinding(), "施放未受理 " + form.id + " " + result);
        var receipts = YunxiWorkReceipts.read(player);
        test.assertTrue(receipts.size() - previous == 1, "一次施放应只有一笔做功 " + (receipts.size() - previous));
        var paid = receipts.getLast().getExecuteActivity();
        test.assertTrue(paid.getEffortsCount() == ARM_MUSCLES + form.legs, "做功肌肉块数 " + paid.getEffortsCount());
        String arm = player.getMainArm().getSerializedName();
        test.assertTrue(paid.getEffortsList().stream().filter(e -> e.getTissueId().startsWith(arm) && e.getWatts() == form.watts)
                .allMatch(e -> Math.abs(e.getSeconds() - form.seconds) < EPSILON), "持剑臂做功剂量错误 " + paid.getEffortsList());
        test.assertTrue(paid.getAccountsCount() == 0, "外功动用了真元");
        test.assertTrue(Math.abs(qi - lumen(player)) < EPSILON, "外功扣了真元");
        String suffix = hand == InteractionHand.MAIN_HAND ? "_main_hand" : "_off_hand";
        test.startSequence()
                .thenExecuteAfter(form.hit - 1, () -> {{
                    TechniqueFabric.service().tick();
                    test.assertTrue(target.hits == 0, "提前一刻落剑");
                }})
                .thenExecuteAfter(1, () -> {{
                    try (actor) {{
                        TechniqueFabric.service().tick();
                        test.assertTrue(target.hits == 1, "到位那一刻未中 " + target.hits);
                        test.assertTrue(Math.abs(target.damage - form.dose()) < DOSE_EPSILON,
                                "铁剑剂量 实际 " + target.damage + " 应为 " + form.dose());
                        test.assertTrue((form.id + suffix).equals(target.damageType), "伤害手别错误 " + target.damageType);{backlash_check}
                    }}
                }}).thenSucceed();
    }}

    private static void fist(GameTestHelper test, Fist form) {{
        // 拳掌：两手空着出招，两臂两腿各六块一笔做功，不动真元；到位刻打中、空手剂量、伤害身份对上。
        var actor = StoryPlayer.join(test, UUID.randomUUID());
        var player = actor.player();
        YunxiGameTest.prepare(test, player);
        YunxiPracticeBody.practitioner(player);
        for (String volume : VOLUMES) {{
            test.assertTrue(read(player, volume), "读不了 " + volume);
        }}
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
        double reach = Math.min(1.6, form.distance - 0.4);
        double radians = Math.toRadians(form.facing);
        var target = enemy(test, player, Math.sin(radians) * reach, Math.cos(radians) * reach);
        double qi = lumen(player);{backlash_before}
        int previous = YunxiWorkReceipts.read(player).size();
{ground_line}        var result = cast(player, form.id);
        test.assertTrue(result.hasBinding(), "施放未受理 " + form.id + " " + result);
        var receipts = YunxiWorkReceipts.read(player);
        test.assertTrue(receipts.size() - previous == 1, "一次施放应只有一笔做功 " + (receipts.size() - previous));
        var paid = receipts.getLast().getExecuteActivity();
        test.assertTrue(paid.getEffortsCount() == FIST_MUSCLES, "做功肌肉块数 " + paid.getEffortsCount());
        test.assertTrue(paid.getAccountsCount() == 0, "外功动用了真元");
        test.assertTrue(Math.abs(qi - lumen(player)) < EPSILON, "外功扣了真元");
        test.startSequence()
                .thenExecuteAfter(form.hit - 1, () -> {{
                    TechniqueFabric.service().tick();
                    test.assertTrue(target.hits == 0, "提前一刻落拳");
                }})
                .thenExecuteAfter(1, () -> {{
                    try (actor) {{
                        TechniqueFabric.service().tick();
                        test.assertTrue(target.hits == 1, "到位那一刻未中 " + target.hits);
                        test.assertTrue(Math.abs(target.damage - form.dose()) < DOSE_EPSILON,
                                "空手剂量 实际 " + target.damage + " 应为 " + form.dose());
                        test.assertTrue(form.damageType.endsWith(":" + target.damageType) || form.damageType.equals(target.damageType),
                                "伤害身份错误 " + target.damageType);{backlash_check}
                    }}
                }}).thenSucceed();
    }}

    private static void buff(GameTestHelper test, Buff form) {{
        var actor = StoryPlayer.join(test, UUID.randomUUID());
        var player = actor.player();
        YunxiGameTest.prepare(test, player);
        YunxiPracticeBody.practitioner(player);
        YunxiPracticeBody.openAll(player, form.meridians());
        YunxiPracticeBody.fill(player);
        YunxiPracticeBody.attune(player, form.meridians(), form.attribute());
        for (String volume : VOLUMES) {{
            test.assertTrue(read(player, volume), "读不了 " + volume);
        }}
        double qi = lumen(player);
        int previous = YunxiWorkReceipts.read(player).size();
        var result = cast(player, form.id());
        test.assertTrue(result.hasBinding(), "施放未受理 " + form.id() + " " + result);
        test.assertTrue(YunxiWorkReceipts.read(player).size() == previous, "内功记了体力做功");
        double spent = qi - lumen(player);
        test.assertTrue(Math.abs(spent - form.qi()) < QI_EPSILON, "真元扣款 实际 " + spent + " 应为 " + form.qi());
        List<String> muscles = result.getBinding().getSlotsList().stream()
                .filter(slot -> slot.getSlotId().equals("muscles")).findFirst().orElseThrow().getModuleIdsList();
        test.assertTrue(!muscles.isEmpty(), "内功没有绑定肌肉 " + result);
        test.startSequence()
                .thenExecuteAfter(form.plateau(), () -> {{
                    try (actor) {{
                        TechniqueFabric.service().tick();
                        var effect = TechniqueStatusBenefits.get(form.id()).effect();
                        test.assertTrue(player.hasEffect(effect), "状态不在身上 " + form.id());
                        var body = TechniqueFabric.service().observe(player.getUUID()).orElseThrow().body();
                        for (String muscle : muscles) {{
                            var own = body.modifiers().stream()
                                    .filter(m -> m.target().tissueId() != null && m.target().tissueId().value().equals(muscle))
                                    .toList();
                            test.assertTrue(own.size() == 1, "肌肉修正条数 " + muscle + " " + own);
                            test.assertTrue(own.getFirst().peaks().tissue().equals(form.peaks()),
                                    "峰值不符 " + muscle + " " + own.getFirst().peaks());
                        }}
                    }}
                }}).thenSucceed();
    }}

{settle_helpers(book, spec)}{side_helper(book, spec)}    private static boolean read(ServerPlayer player, String volume) {{
        var hand = InteractionHand.MAIN_HAND;
        var scroll = new ItemStack(TechniqueScrollItems.scrolls().get(Identifier.parse(PREFIX + volume + "_scroll")));
        player.setItemInHand(hand, scroll);
        player.gameMode.useItem(player, player.level(), scroll, hand);
        boolean consumed = scroll.isEmpty();
        player.setItemInHand(hand, ItemStack.EMPTY);
        return consumed;
    }}

    /** 试剑目标：right 为玩家右手一侧的格数（负数在左），forward 为身前的格数（负数在身后）。 */
    private static ObservedCow enemy(GameTestHelper test, ServerPlayer player, double right, double forward) {{
        var cow = new ObservedCow(test.getLevel());
        var position = player.position().add(-right, 0, forward);
        cow.setPos(position.x, position.y, position.z);
        test.assertTrue(test.getLevel().addFreshEntity(cow), "试剑目标未生成");
        cow.setNoAi(true);
        cow.setNoGravity(true);
        return cow;
    }}

    private static double lumen(ServerPlayer player) {{
        var body = TechniqueFabric.service().observe(player.getUUID()).orElseThrow().body();
        return body.meridianStates().stream().flatMap(m -> m.lumenQi().entries().stream()).mapToDouble(Qi::amount).sum();
    }}

    private static String lang(String locale) {{
        var path = "/assets/{ns}/lang/" + locale + ".json";
        try (var stream = {cls}.class.getResourceAsStream(path)) {{
            if (stream == null) {{
                return "";
            }}
            var json = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            return json.has(REFUSAL_KEY) ? json.get(REFUSAL_KEY).getAsString() : "";
        }} catch (java.io.IOException failure) {{
            throw new IllegalStateException(path, failure);
        }}
    }}
}}
"""


def register_gametest(book, tree):
    spec = book.gametest
    path = tree.repo / spec.get("mod_json", "fabric/src/gametest/resources/fabric.mod.json")
    entry = f"{spec['package']}.{spec['class']}"
    new = insert_into_array(path.read_text(encoding="utf-8"), "fabric-gametest", [entry])
    if new is None:
        raise CardError(f"{path} 没有 fabric-gametest 入口数组")
    tree.write(path, new)


# ── 规格稿和派活单 ─────────────────────────────────────

def body_text(body):
    names = {"arm": "臂", "legs": "腿", "core": "腰腹", "force": "力量", "burst": "爆发", "endurance": "耐力"}
    return ("、".join(names[m] for m in body["muscles"]) + "·" + "、".join(names[a] for a in body["abilities"])
            + f" ×{num(body['range'][0])}–{num(body['range'][1])}")


def twist_report(book):
    if not book.playstyle:
        return []
    lines = ["", "## 伤害之外（总表 forms-twist；「落点」已进目录 placement，其余三类等结算字段）", "", f"打法：{book.playstyle}", "",
             "| 式 | 类别 | 效果（事实稿，待 Gemini） | 落点 | 要目标先有 | 改动作 |", "|---|---|---|---|---|---|"]
    for volume in book.volumes:
        for form in volume.forms:
            t = form.twist
            if t is None:
                continue
            spot = t.get("part", "") + (f"｜低→{t['low']}" if "low" in t else "") + (f" 仰→{t['high']}" if "high" in t else "")
            kind = t["kind"] + (f"·{t['sub']}" if "sub" in t else "")
            lines.append(f"| {form.id} | {kind} | {t.get('effect', '')} | {spot} | {t.get('needs', '')} | "
                         f"{'要' if t.get('motion_change') else '否'} |")
    return lines


def report(book, clocks, nums, rules):
    lines = [f"# {book.id} 生成稿", "", f"<!-- {GENERATED} -->", "",
             "每式的时刻取自 PA 剪辑（到位 = impact_window 末，整招 = 剪辑长），数值 = 式型回归中心 × exp(σ × 偏离) × power_scale，"
             "再按定位兜底（pipeline.toml）。「备注」列是生成器做过的取舍，合前看一眼。", "",
             "| 卷 | 式 | 式型 | 定位 | 剪辑 | 起手/收势 ms | 冷却 ms | 倍率 | 人数 | 距离/角度/朝向 | 击退 | 破盾 | 位移 | 做功（臂） | 身体加成 | 备注 |",
             "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
    inner = [(v, f) for v in book.volumes for f in v.forms if f.inner]
    if inner:
        lines = lines[:4] + ["内功式：峰值 = 1 +（中心 − 1）× exp(σ × 偏离)，时长、真元 = 中心 × exp(σ × 偏离)，冷却 = 时长 − 2 s；"
                             "中心取唤魔者《五脏诀·养》（pipeline.toml [buff]）。起手 = 剪辑最后一段 phase 末。", "",
                             "| 卷 | 式 | 本行 | 组织 | 剪辑 | 起手/收势 ms | 冷却 ms | 时长 ms | 峰值 | 真元 | 备注 |",
                             "|---|---|---|---|---|---|---|---|---|---|---|"]
        for volume, form in inner:
            c, n = clocks[form.id], nums[form.id]
            peaks = "、".join(f"{PEAK_NAMES[k]} ×{num(v)}" for k, v in n.peaks.items())
            lines.append(f"| {volume.id} | {form.id} | {ELEMENT_NAMES[form.element]} | {TISSUES[form.tissue][1]} | `{form.clip}` | "
                         f"{c.warmup}/{c.recovery} | {n.cooldown} | {n.duration} | {peaks} | {num(n.qi)} | {'；'.join(n.notes)} |")
        lines += ["", "## 来源", ""]
        for volume in book.volumes:
            lines.append(f"- {volume.id}：" + "；".join(s.get("note", s.get("kind", "")) for s in volume.sources))
        return "\n".join(lines) + "\n"
    for volume in book.volumes:
        for form in volume.forms:
            c, n = clocks[form.id], nums[form.id]
            lunge = f"{form.lunge['distance']} 格" if form.lunge else ""
            lines.append(f"| {volume.id} | {form.id} | {form.type} | {form.role} | `{form.clip}` | {c.warmup}/{c.recovery} | "
                         f"{n.cooldown} | {n.multiplier:.2f} | {form.targets} | {num(n.distance)}/{num(n.angle)}°/{num(form.facing)}° | "
                         f"{num(form.knockback)} | {shield_text(form)} | {lunge} | "
                         f"{num(n.arm_watts)} W × {n.work_seconds} s | {body_text(body_of(form, rules))} | {'；'.join(n.notes)} |")
    lines += ["", "## 整卷占用率 U（规划 39 §2.1）", "", "| 卷 | U | 节奏档目标 |", "|---|---|---|"]
    target = {"快兵": "0.4–0.7", "重兵": "0.9–1.3"}
    for volume in book.volumes:
        u = sum(clocks[f.id].total / (clocks[f.id].total + nums[f.id].cooldown) for f in volume.forms)
        lines.append(f"| {volume.id} | {u:.2f} | {target[volume.tier]} |")
    lines += twist_report(book)
    lines += ["", "## 来源", ""]
    for volume in book.volumes:
        lines.append(f"- {volume.id}：" + "；".join(s.get("note", s.get("kind", "")) for s in volume.sources))
    return "\n".join(lines) + "\n"


# ── 结构检查 ───────────────────────────────────────────

def verify(book, rules, pa, human):
    from technique_catalog import parse  # noqa: E402
    errors = check_book(book, rules)
    tree = Tree(book.repo, dry=True)
    try:
        clocks, nums, text = compute(book, rules, pa, tree)
    except CardError as error:
        return errors + [str(error)]
    generate(book, rules, pa, tree, clocks, nums, text)
    for path in tree.written:
        errors.append(f"生成物和式卡不一致（重跑 gen）：{path.relative_to(book.repo)}")
    cat = tree.catalog_root / book.catalog
    try:
        parse(cat.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        errors.append(f"目录读不了：{error}")
    else:
        # 用 Framework 主线树的真 proto 再解析一遍：目录里出现主线没有的字段（如效果库未合时的 body_scaling）就报。
        import catalog_schema
        if catalog_schema.available() and catalog_schema.TECHNIQUE.exists():
            failure = catalog_schema.parse_error(cat.read_text(encoding="utf-8"), catalog_schema.message_class())
            if failure:
                errors.append(f"目录按 Framework 主线 proto 解析不过：{failure}")
    zh, en = (read_lang(p) for p in lang_paths(book, tree))
    for key in lang_keys(book):
        for name, data in (("zh_cn", zh), ("en_us", en)):
            if key not in data:
                errors.append(f"{name} 缺 {key}")
            elif PLACEHOLDER in data[key]:
                errors.append(f"{name} 占位未换：{key}")
    textures = tree.resources / "assets" / book.namespace / "textures"
    seen = {}
    for icon in sorted(textures.rglob("*.png")):
        seen.setdefault(hashlib.sha256(icon.read_bytes()).hexdigest(), []).append(icon)
    duplicate = {p for paths in seen.values() if len(paths) > 1 for p in paths}
    wanted = [textures / "gui/technique" / f"{f.id}.png" for v in book.volumes for f in v.forms]
    wanted += [textures / "item" / f"{v.id}_scroll.png" for v in book.volumes]
    wanted += [textures / "gui/scroll" / f"{v.id}.png" for v in book.volumes]
    wanted += [textures / "mob_effect" / f"{f.id}.png" for v in book.volumes for f in v.forms if f.inner]
    for icon in wanted:
        if not icon.exists():
            errors.append(f"缺图：{icon.relative_to(book.repo)}")
        elif icon in duplicate:
            errors.append(f"图和别的图同一份字节：{icon.relative_to(book.repo)}")
    index = clip_index(pa)
    for volume in book.volumes:
        for form in volume.forms:
            if form.inner or form.limb:
                continue  # 内功、拳掌不分手，剪辑只要主手那份
            if f"{form.clip}_off" not in index:
                errors.append(f"PA 缺副手剪辑 {form.clip}_off")
            if not any(f"{book.presentation_namespace}:{form.clip}".startswith(p) for p in book.prefixes):
                errors.append(f"{form.id} 的剪辑 {form.clip} 不在本书手别前缀 {book.prefixes} 下")
    animations = human / "server/src/main/java/dev/kizuna/meridian/human/server/HumanTechniqueAnimations.java"
    for prefix in book.prefixes:
        if animations.exists() and f'"{prefix}"' not in animations.read_text(encoding="utf-8"):
            errors.append(f"人体仓 HANDED_PRESENTATIONS 没登记 {prefix}，副手出招会播主手剪辑")
    return errors


# ── 主流程 ─────────────────────────────────────────────

def compute(book, rules, pa, tree):
    index = clip_index(pa)
    clips = {f.clip for v in book.volumes for f in v.forms}
    lengths = clip_lengths(pa, clips)
    clocks, nums = {}, {}
    for volume in book.volumes:
        for form in volume.forms:
            if form.inner:
                clocks[form.id] = buff_timing(form.clip, index, lengths, rules)
                nums[form.id] = buff_numbers(form, rules)
                continue
            clocks[form.id] = timing(form.clip, index, lengths)
            nums[form.id] = numbers(form, volume, clocks[form.id], rules)
    zh, _ = lang_paths(book, tree)
    return clocks, nums, read_lang(zh)


def generate(book, rules, pa, tree, clocks, nums, text):
    forms = [f for v in book.volumes for f in v.forms if not f.inner and not f.limb]
    limbs = [f for v in book.volumes for f in v.forms if f.limb]
    tree.write(tree.catalog_root / book.catalog, catalog(book, clocks, nums, rules, text))
    if forms:
        damage_files(book, tree, nums, forms)
    if limbs:
        limb_damage_files(book, tree, limbs)
    status_group(book, tree)
    if book.weapon_items:
        tag_ns, tag_path = book.weapon_tag.split(":", 1)
        merge_values(tree, tree.resources / "data" / tag_ns / "tags/item" / f"{tag_path}.json", book.weapon_items)
    scrolls_tag(book, tree)
    write_lang(book, tree)
    # 卷轴说明键 technique.<ns>.<式>.description：zh_cn 取目录说明原文，en_us 取 .note 的英文；
    # 没英文就两边都不写，阅读页回落目录里的中文（content_lang.py）。
    import content_lang
    content_lang.sync(book.repo, write=tree.write)
    mod_json(book, tree)
    humanoid_file(book, tree)
    spec = book.gametest
    path = book.repo / spec["dir"] / spec["package"].replace(".", "/") / f"{spec['class']}.java"
    tree.write(path, gametest(book, clocks, nums, rules))
    register_gametest(book, tree)
    if spec.get("weapon_items"):
        # 兵器物品还没做时（如刀等交易池）：只在 GameTest 模组里把试验用的物品放进兵器标签，游戏里不生效。
        tag_ns, tag_path = book.weapon_tag.split(":", 1)
        root = book.repo / spec.get("resources", "fabric/src/gametest/resources")
        merge_values(tree, root / "data" / tag_ns / "tags/item" / f"{tag_path}.json", spec["weapon_items"])
    tree.write(book.dir / "generated.md", report(book, clocks, nums, rules))


LORE_STYLE = """你给一款武侠题材的 Minecraft 模组写功法文字。只输出一个 JSON 对象，不要代码块、不要解释。
键是给你的语言键，值是文字；JSON 顶层两个键："zh_cn" 和 "en_us"，各自是 {语言键: 文字}。
规矩：
- 式名四字为主，原创，不得用金庸、古龙等小说里的招式名、门派名、书名；题材给的现实武术（如太极剑）的传统式名可以沿用。
- 说明一句话，平实地说这一式做什么（打哪里、几人、有什么用），不要写倍率、数值、分数，不要「造成伤害」这类游戏腔。
- 卷名两字；卷说明一句；书说明一两句，带一点来历的气息。
- codex.source 写这卷从哪里得来（照给的来源事实写，不要编新来源）；codex.power 一句说练成后怎么用。
- studied.1–4 是合上卷轴时随机取的一句「研习有成」，沉浸文风，每句不超过 30 字，四句各不相同。
- 英文意译，简洁，式名用 Title Case。
- 不同的式之间名字不能重复，也不能和「已用名」重复。"""


def lore_facts(book, nums, clocks, used):
    ns = book.namespace
    lines = [f"# 书：{book.id}", book.lore, f"- `book.{ns}.{book.id}`、`book.{ns}.{book.id}.note`", ""]
    for volume in book.volumes:
        lines.append(f"## 卷 {volume.id}（第 {volume.order} 卷，{volume.realm}可学）")
        lines.append(f"- 来源事实：" + "；".join(s.get("note", "") for s in volume.sources))
        for key in (f"volume.{ns}.{volume.id}", f"volume.{ns}.{volume.id}.note", f"item.{ns}.{volume.id}_scroll（＝书名·卷名）",
                    f"codex.source.{ns}.{volume.id}", f"codex.power.{ns}.{volume.id}"):
            lines.append(f"- `{key}`")
        for form in volume.forms:
            n = nums[form.id]
            if form.inner:
                facts = [f"式名照用「{form.name_hint}」" if form.name_hint else "", "内功心法，运本行真元给自身挂增益，不耗体力",
                         f"走{ELEMENT_NAMES[form.element]}行（{'、'.join(ELEMENTS[form.element])} 两经）",
                         f"加在{TISSUES[form.tissue][1]}", "提升" + "、".join(PEAK_NAMES[p] for p in form.peaks),
                         f"持续约 {round(n.duration / 1000)} 秒", f"动作：{form.note}" if form.note else ""]
                lines.append(f"- `technique.{ns}.{form.id}`、`.note`、`effect.{ns}.{form.id}`（状态名，四字内）：" + "；".join(f for f in facts if f))
                continue
            facts = [f"式名照用「{form.name_hint}」" if form.name_hint else "", f"式型 {form.type}", f"动作：{form.note}" if form.note else "", f"{form.targets} 人",
                     f"够 {num(n.distance)} 格、扇面 {num(n.angle)}°", "打身后" if abs(form.facing) >= 150 else
                     ("打身侧" if form.facing else ""), "击退" if form.knockback else "", shield_text(form, "破盾", ""),
                     (f"出招时{ {'BACKWARD': '向后撤', 'TOWARD_TARGET': '朝对手扑'}.get(form.lunge.get('direction'), '向前跨')}"
                      f" {form.lunge['distance']} 格") if form.lunge else "",
                     "可双手握剑加力" if form.two_hand else "",
                     ("承接自 " + "、".join(l["from"] for l in form.follow_up)) if form.follow_up else ""]
            lines.append(f"- `technique.{ns}.{form.id}`、`.note`：" + "；".join(f for f in facts if f))
        lines.append(f"- `technique.{ns}.{volume.id}.studied.1` 到 `.4`")
        lines.append("")
    if used:
        lines.append("## 已用名（不得重复）")
        lines.append("、".join(sorted(used)))
    return "\n".join(lines) + "\n"


def used_names(repo):
    names = set()
    for path in repo.glob("**/lang/zh_cn.json"):
        if "build" in path.parts:
            continue
        for key, value in read_lang(path).items():
            if key.startswith("technique.") and key.count(".") == 2 and PLACEHOLDER not in value:
                names.add(value)
    return names


def check_all(cards, args):
    """逐本跑 gen --check（各开一个进程，一本出错不挡别的本），返回退出码。"""
    books = sorted(p.parent for p in cards.glob("*/book.toml"))
    if not books:
        print(f"{cards} 下没有书（*/book.toml）")
        return 1
    failed = []
    for book in books:
        command = [sys.executable, str(Path(__file__).resolve()), "gen", str(book), "--check", "--pa", str(args.pa)]
        if subprocess.call(command) != 0:
            failed.append(book.name)
    print(f"生成物核对：{len(books)} 部书，" + (f"不一致 {len(failed)} 部：{'、'.join(failed)}" if failed else "全部一致"))
    return 1 if failed else 0


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=("check", "gen", "verify", "lore"))
    parser.add_argument("book")
    parser.add_argument("--pa", type=Path, default=PA_DEFAULT)
    parser.add_argument("--human", type=Path, default=HUMAN_DEFAULT)
    parser.add_argument("--dry", action="store_true")
    parser.add_argument("--check", action="store_true", help="gen：只核对生成物和仓里的一致，不一致退出 1")
    parser.add_argument("--out", type=Path, help="lore：稿子写到哪")
    parser.add_argument("--apply", type=Path, help="lore：把选定的 JSON 稿写进语言键（只换占位，已有的值不动，除非 --force）")
    parser.add_argument("--force", action="store_true")
    args = parser.parse_args()
    rules = Rules.load()
    if args.command == "gen" and args.check and not (Path(args.book) / "book.toml").exists():
        sys.exit(check_all(Path(args.book), args))
    try:
        book = load_book(args.book)
        if args.command == "check":
            errors = check_book(book, rules)
            print("\n".join(errors) if errors else f"式卡无误：{len(book.volumes)} 卷 {sum(len(v.forms) for v in book.volumes)} 式")
            sys.exit(1 if errors else 0)
        if args.command == "verify":
            errors = verify(book, rules, args.pa, args.human)
            print("\n".join(errors) if errors else "结构检查：0 error")
            sys.exit(1 if errors else 0)
        errors = check_book(book, rules)
        if errors:
            sys.exit("式卡有错，先改：\n" + "\n".join(errors))
        tree = Tree(book.repo, dry=args.dry or args.check)
        if args.command == "lore" and args.apply:
            draft = json.loads(re.sub(r"^```\w*\n|\n```$", "", args.apply.read_text(encoding="utf-8").strip()))
            keys = set(lang_keys(book))
            for path, lang in zip(lang_paths(book, tree), ("zh_cn", "en_us")):
                data = read_lang(path)
                for key, value in draft[lang].items():
                    if key in keys and (args.force or data.get(key, PLACEHOLDER) == PLACEHOLDER):
                        data[key] = value
                tree.write(path, dump_json(data))
            print("写进语言键：" + "、".join(str(p.relative_to(book.repo)) for p in tree.written))
            return
        clocks, nums, text = compute(book, rules, args.pa, tree)
        if args.command == "gen" and args.check:
            generate(book, rules, args.pa, tree, clocks, nums, text)
            stale = [str(p.relative_to(book.repo)) for p in tree.written]
            for path in stale:
                print(f"{book.id}：{path} 和式卡生成的不一致（手改过生成物，或改了式卡没重跑 gen）")
            sys.exit(1 if stale else 0)
        if args.command == "gen":
            generate(book, rules, args.pa, tree, clocks, nums, text)
            for path in tree.written:
                print(("会写 " if args.dry else "写了 ") + str(path.relative_to(book.repo)))
            print(f"{len(tree.written)} 个文件{'（dry）' if args.dry else ''}")
            return
        if not args.out:
            sys.exit("lore 要 --out 或 --apply")
        facts = args.out.with_suffix(".facts.md")
        style = args.out.with_suffix(".style.md")
        facts.write_text(lore_facts(book, nums, clocks, used_names(book.repo)), encoding="utf-8")
        style.write_text(LORE_STYLE, encoding="utf-8")
        sys.exit(subprocess.call([sys.executable, str(LORE_SCRIPT), "--facts", str(facts), "--style", str(style),
                                  "--out", str(args.out)]))
    except CardError as error:
        sys.exit(str(error))


if __name__ == "__main__":
    main()
