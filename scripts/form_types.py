"""式型表：按手写的式型归类，从目录回归各式型的数值带和默认 ai_hints，出参考报告和结构检查。

数值只做参考，不拦合并：报告和结构检查都以退出码 0 结束，只有读不了输入才报错退出。
"""

import argparse
from collections import defaultdict
from math import exp, isfinite, log
from pathlib import Path
from statistics import median
import sys
import tomllib

from technique_balance import compensation, distribution, table
from technique_catalog import one, read_catalog
from technique_metrics import STRIKES, number, rows, span

REPO = Path(__file__).resolve().parents[1]
DEFAULT_TABLE = REPO / "docs/form-types/form_types.toml"
DEFAULT_OUTPUT = REPO / "docs/form-types/form_type_defaults.toml"
# 规划 39 §2.1 的六个量；卷级占用率 U 是一卷各式 B/C 之和，逐式只能给 B/C 这一份。
QUANTITIES = ("B", "C", "M", "T", "元价", "B/C")
# 补偿核对要用到的其余量，口径同 F0。
CONTEXT = ("冷却", "起手", "距离", "角度", "目标")
TIERS = ("快兵", "重兵")
OTHER_TIER = "另列"
# 一档里至少这么多式才自己估中心；少于它就借 borrow 指定的式型。
MIN_SAMPLES = 2
# 合并 σ 下，超出这么多倍又看不出补偿的式列为离群；规划 39 §2.2「看三层」的单式一层。
OUTLIER_SIGMA = 2
INSIDE_SIGMA = 1
COVERAGE = (0.60, 0.85)
# 生成文件除六个量外再给出 F3 生成器拆时序和定距离要的三项。
GENERATOR_INPUTS = ("起手", "冷却", "距离")
ROUND_DIGITS = 3
# 手写选式冻结的三部书，结构检查不要求它们带 ai_hints（规划 39 §4.2）。
HAND_WRITTEN_BOOKS = ("meridian_piglin_sword:molten_sword", "meridian_piglin:gold_eating", "meridian_witch:brew_arts")
# 有这些效果就算打击式，类人要靠 ai_hints 才会选它。
ATTACK_OPS = (*STRIKES, "throw", "grapple", "launch_projectile")
FAMILIES = ("单手快兵", "重兵", "拳掌", "腿", "守", "弓弩", "内功", "暗器", "身法")
SITUATION_FLAGS = ("target_guarding", "target_shielded", "surrounded", "target_behind", "target_airborne",
                   "target_downed", "target_casting", "target_armored", "target_moving", "under_attack",
                   "self_pursued", "self_approached", "follow_up_window", "in_combat")
SITUATION_KEYS = (*SITUATION_FLAGS, "distance", "qi_ratio_min")


def base_id(ident):
    return ident.rsplit("@", 1)[0]


def load_table(path):
    # 手写表先整体校验：字段、兵器族、借用目标和情境键都要能对上，免得回归时才发现拼错。
    data = tomllib.loads(path.read_text(encoding="utf-8"))
    types = data.get("types", {})
    unclassified = data.get("unclassified", {})
    for tid, spec in types.items():
        for key in ("name", "members", "families", "situations"):
            if key not in spec:
                raise ValueError(f"式型 {tid} 缺 {key}")
        unknown = set(spec["families"]) - set(FAMILIES)
        if unknown:
            raise ValueError(f"式型 {tid} 的兵器族不在族表里：{sorted(unknown)}")
        for tier, target in spec.get("borrow", {}).items():
            if tier not in TIERS or target not in types:
                raise ValueError(f"式型 {tid} 借用写错：{tier} = {target}")
        for kind in ("select", "avoid"):
            for situation in spec["situations"].get(kind, []):
                extra = set(situation) - set(SITUATION_KEYS)
                if extra:
                    raise ValueError(f"式型 {tid} 的情境键不认识：{sorted(extra)}")
    return types, unclassified


def assign(forms, types, unclassified):
    # 每式恰好归一个式型或列在归不进里；表里写了目录里没有的式也要报出来。
    known = {base_id(r.ident) for r in forms}
    owner = {}
    problems = []
    for tid, spec in types.items():
        for member in spec["members"]:
            if member in owner:
                problems.append(f"{member} 同时归在 {owner[member]} 和 {tid}")
            owner[member] = tid
    for member in unclassified:
        if member in owner:
            problems.append(f"{member} 既归在 {owner[member]} 又列在归不进")
    listed = set(owner) | set(unclassified)
    problems += [f"式型表里的 {m} 在目录里找不到" for m in sorted(listed - known)]
    missing = sorted(known - listed)
    return owner, missing, problems


def value(r, key):
    # 只收正的有限值：零元式不进元价，持守到松手的 B 不进时序。
    x = r.share[1] if key == "B/C" else r.metrics[key]
    if x is not None and x > 0 and isfinite(x):
        return x
    return None


def group_samples(forms, owner, key):
    samples = defaultdict(list)
    for r in forms:
        tid = owner.get(base_id(r.ident))
        x = value(r, key)
        if tid and x is not None:
            samples[r.tier, tid].append((r, x))
    return samples


def fit(forms, owner, types):
    # 两档里样本够的组按中位数归一后合并估一个 σ（F0 的 distribution）；样本不够的组借指定式型的中心。
    # 另列只算中心，不进 σ 也不打分。
    model = {}
    for key in QUANTITIES + CONTEXT:
        samples = group_samples(forms, owner, key)
        pooled = {g: pairs for g, pairs in samples.items() if g[0] in TIERS and len(pairs) >= MIN_SAMPLES}
        _, sigma, scores = distribution(pooled)
        centers = {group: center_of(samples, *group, types) for group in samples}
        for (tier, tid), pairs in samples.items():
            center, _, _ = centers[tier, tid]
            # 另列（弓弩、法术、修习等）只给中心不打分：合并 σ 是两档打击式估出来的，套到它们身上没有意义。
            if sigma and center and tier in TIERS and (tier, tid) not in pooled:
                for r, x in pairs:
                    scores[r.ident] = log_ratio(x, center) / sigma
        model[key] = (centers, sigma, scores)
    return model


def center_of(samples, tier, tid, types):
    # 返回（中心，来源，式数）。来源写给人看：自身几式、借谁、或样本不足只能拿自己凑。
    own = [x for _, x in samples.get((tier, tid), [])]
    if len(own) >= MIN_SAMPLES:
        return median(own), f"自身 {len(own)} 式", len(own)
    target = types[tid].get("borrow", {}).get(tier)
    lent = [x for _, x in samples.get((tier, target), [])] if target else []
    if len(lent) >= MIN_SAMPLES:
        return median(lent), f"样本不足，暂借{types[target]['name']}", len(own)
    if own:
        return median(own), "样本不足，未借", len(own)
    return None, "无样本", 0


def log_ratio(x, center):
    return log(x / center)


def coverage(model, forms):
    # 两档里有 z 的式中，落在 ±1σ 内的占比；全目录一层的检查。
    records = []
    tiered = {r.ident for r in forms if r.tier in TIERS}
    for key in QUANTITIES:
        _, sigma, scores = model[key]
        zs = [z for ident, z in scores.items() if ident in tiered]
        inside = sum(abs(z) <= INSIDE_SIGMA for z in zs)
        share = inside / len(zs) if zs else None
        note = "—"
        if share is not None:
            note = f"{share:.1%}"
            if not COVERAGE[0] <= share <= COVERAGE[1]:
                note += "（复核带宽）"
        records.append((key, len(zs), number(sigma), note))
    return records


def outliers(forms, owner, model, types):
    # 超出 ±2σ 的式；F0 的补偿核对能找到同向代价的记为有补偿，找不到的才是离群。
    records = []
    for key in QUANTITIES:
        centers, sigma, scores = model[key]
        for r in forms:
            z = scores.get(r.ident)
            tid = owner.get(base_id(r.ident))
            if z is None or abs(z) <= OUTLIER_SIGMA:
                continue
            payment = compensation(r, key, z, model)
            label = "有补偿" if payment else "离群"
            center = centers[r.tier, tid][0]
            band = span((center * exp(-sigma), center * exp(sigma)))
            records.append((r.name, r.ident, types[tid]["name"], r.tier, key, number(value(r, key)), band,
                            f"{z:+.2f}σ", payment or "未见可量化补偿", label))
    return records


def flatten(node, prefix=""):
    # ai_hints 摊平成「字段路径 = 值」，Quantity 只取数值。
    pairs = {}
    for key, values in node.items():
        item = values[0]
        if isinstance(item, dict) and "value" in item and set(item) <= {"value", "unit"}:
            pairs[prefix + key] = item["value"][0]
        elif isinstance(item, dict):
            pairs.update(flatten(item, f"{prefix}{key}."))
        else:
            pairs[prefix + key] = item
    return pairs


def default_hints(catalog, members):
    # 共同部分：所有带提示的成员都写了且取值一样的字段；都写了但取值不同的给出范围；没写提示的成员列出来。
    hinted = {}
    missing = []
    for (ident, _), definition in sorted(catalog.forms.items()):
        if ident not in members:
            continue
        hints = one(definition, "ai_hints")
        if hints is None:
            missing.append(ident)
        else:
            hinted[ident] = flatten(hints)
    if not hinted:
        return {}, {}, missing
    shared = set.intersection(*(set(h) for h in hinted.values()))
    common = {}
    varies = {}
    for field in sorted(shared):
        values = {h[field] for h in hinted.values()}
        if len(values) == 1:
            common[field] = values.pop()
        else:
            varies[field] = sorted(values, key=sort_key)
    return common, varies, missing


def type_hints(catalog, spec):
    # 有成员带提示就用回归出的共同部分；成员都没有时退回手写表里的建议值，来源写明。
    common, varies, missing = default_hints(catalog, set(spec["members"]))
    if len(missing) < len(spec["members"]):
        return common, varies, missing, "成员共同部分"
    proposed = dict(spec.get("proposed_ai_hints", {}))
    if proposed:
        return proposed, varies, missing, "建议（成员都没有提示）"
    return {}, varies, missing, "无"


def sort_key(text):
    try:
        return 0, float(text), ""
    except ValueError:
        return 1, 0., text


def check_structure(catalog):
    # 规划 39 L3：有打击效果、又不在手写选式书里的式必须带 ai_hints，否则类人学了不会用。
    book_of = {}
    for vid, volume in catalog.volumes.items():
        for ref in volume.get("techniques", []):
            book_of[one(ref, "id")] = one(volume, "book_id")
    found = []
    for (ident, version), definition in sorted(catalog.forms.items()):
        ops = {key for effect in definition.get("effects", []) for key in effect}
        if not ops & set(ATTACK_OPS) or "ai_hints" in definition:
            continue
        if book_of.get(ident) in HAND_WRITTEN_BOOKS:
            continue
        name = one(one(definition, "presentation", {}), "display_name", ident)
        found.append(f"{name}（{ident}@{version}，书 {book_of.get(ident, '未入卷')}）")
    return found


def tier_cell(model, tid, tier):
    # 总表里一档一格：T 中心和周期 C；借来的加星号。
    t_center, t_source, _ = model["T"][0].get((tier, tid), (None, "", 0))
    c_center, _, _ = model["C"][0].get((tier, tid), (None, "", 0))
    if t_center is None and c_center is None:
        return "—"
    mark = "*" if "借" in t_source or "不足" in t_source else ""
    t_text = number(t_center) if t_center else "另计"
    return f"T {t_text} · C {number(c_center)}s{mark}"


def summary(types, owner, model):
    records = []
    counts = defaultdict(int)
    for tid in owner.values():
        counts[tid] += 1
    for tid, spec in types.items():
        families = "、".join(f"{k}·{v}" for k, v in spec["families"].items()) or "无"
        records.append((spec["name"], tid, counts[tid], tier_cell(model, tid, "快兵"), tier_cell(model, tid, "重兵"),
                        families))
    return table(("式型", "ID", "成员", "快兵中心", "重兵中心", "动作族"), records)


def band_rows(types, model):
    records = []
    for tid, spec in types.items():
        for key in QUANTITIES:
            centers, sigma, _ = model[key]
            for tier in (*TIERS, OTHER_TIER):
                center, source, n = centers.get((tier, tid), (None, "", 0))
                if center is None:
                    continue
                band = span((center * exp(-sigma), center * exp(sigma)))
                records.append((spec["name"], tier, key, n, number(center), band, source))
    return table(("式型", "档", "量", "式数", "中心", "中心 ±1σ", "来源"), records)


def hint_rows(catalog, types):
    records = []
    for tid, spec in types.items():
        hints, varies, missing, source = type_hints(catalog, spec)
        shared = "；".join(f"{k}={v}" for k, v in hints.items()) or "—"
        ranges = "；".join(f"{k}={'/'.join(v)}" for k, v in varies.items()) or "—"
        records.append((spec["name"], source, shared, ranges, "、".join(m.split(":")[-1] for m in missing) or "—"))
    return table(("式型", "来源", "默认值", "成员不一", "缺 ai_hints"), records)


def report(catalog, types, unclassified):
    forms = rows(catalog)
    owner, missing, problems = assign(forms, types, unclassified)
    model = fit(forms, owner, types)
    lines = ["# 式型参考报告", "",
             f"正式目录 {len(catalog.files)} 份，{len(forms)} 式；{len(types)} 个式型收 {len(owner)} 式，"
             f"归不进 {len(unclassified)} 式，未归类 {len(missing)} 式。数值只做参考，不拦合并。", "",
             "## 式型总表", "", "每档一格写周期输出 T 和周期 C 的中心；带 * 的是样本不足、借来或只有一式。", ""]
    lines += summary(types, owner, model)
    lines += ["", "## 合并 σ 和带内占比", "",
              f"每档每式型内各式除以本组中位数后取对数，两档里至少 {MIN_SAMPLES} 式的组合并估一个 σ。"
              "带内占比是两档有 z 的式落在 ±1σ 内的比例，低于 60% 或高于 85% 提示带宽要复核。", ""]
    lines += table(("量", "有 z 的式", "合并 σ", "带内占比"), coverage(model, forms))
    lines += ["", "## 离群（超出 ±2σ）", "", "补偿栏是 F0 的补偿核对：同向代价达到 1σ 的指标。只列给人看。", ""]
    found = outliers(forms, owner, model, types)
    if found:
        lines += table(("式", "ID@版本", "式型", "档", "量", "实值", "中心带", "偏离", "补偿", "结论"), found)
    else:
        lines.append("无。")
    lines += ["", "## 各式型数值带", ""] + band_rows(types, model)
    lines += ["", "## 默认 ai_hints", "",
              "取带提示的成员都写了、取值一样的字段；取值不同的列在成员不一。成员都没有提示的式型用式型表里的建议值。", ""]
    lines += hint_rows(catalog, types)
    lines += ["", "## 归不进", ""] + [f"- {k}：{v}" for k, v in unclassified.items()]
    lines += ["", "## 未归类和表的问题", ""]
    issues = [f"- 未归类：{m}" for m in missing] + [f"- {p}" for p in problems]
    if not issues:
        issues = ["无。"]
    lines += issues
    absent = check_structure(catalog)
    lines += ["", "## 结构检查摘要", "", f"有打击效果却缺 ai_hints 的式 {len(absent)} 个，明细用 --check-structure 看。"]
    return "\n".join(lines) + "\n", owner, model


def hint_value(text):
    # 目录里摊平出来的提示值都是文本：数和布尔还原成 TOML 的数和布尔，枚举名留作字符串。
    if text in ("true", "false"):
        return text == "true"
    try:
        return float(text)
    except ValueError:
        return text


def toml_value(item):
    if isinstance(item, bool):
        return str(item).lower()
    if isinstance(item, str):
        return '"' + item.replace("\\", "\\\\").replace('"', '\\"') + '"'
    if isinstance(item, list):
        return "[" + ", ".join(toml_value(i) for i in item) + "]"
    return repr(item)


def defaults_file(catalog, types, model):
    # 生成文件：每个式型各档的中心和来源、全局 σ、默认 ai_hints。手写表一改就重新生成。
    lines = ["# 由 scripts/form_types.py --write 生成，不要手改。数值是对数正态的中心，σ 见 [sigma]。", "",
             "[sigma]"]
    lines += [f'"{key}" = {toml_value(round(model[key][1], ROUND_DIGITS))}' for key in QUANTITIES + GENERATOR_INPUTS]
    for tid, spec in types.items():
        lines += ["", f"[types.{tid}]", f"name = {toml_value(spec['name'])}"]
        for tier in (*TIERS, OTHER_TIER):
            cells = []
            for key in QUANTITIES + GENERATOR_INPUTS:
                center, source, n = model[key][0].get((tier, tid), (None, "", 0))
                if center is not None:
                    cells.append(f'"{key}" = {{ center = {toml_value(round(center, ROUND_DIGITS))}, samples = {n}, '
                                 f'source = {toml_value(source)} }}')
            if cells:
                lines += [f'[types.{tid}.bands."{tier}"]', *cells]
        hints, varies, missing, source = type_hints(catalog, spec)
        lines.append(f"[types.{tid}.ai_hints]")
        lines += [f'"{k}" = {toml_value(hint_value(v) if isinstance(v, str) else v)}' for k, v in hints.items()]
        lines.append(f"[types.{tid}.ai_hints_notes]")
        lines.append(f"source = {toml_value(source)}")
        if varies or missing:
            lines += [f'"{k}" = {toml_value(v)}' for k, v in varies.items()]
            if missing:
                lines.append(f"missing = {toml_value(missing)}")
    return "\n".join(lines) + "\n"


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--root", type=Path, default=Path.home() / "Code", help="工作区、单仓或单个工作树")
    args.add_argument("--table", type=Path, default=DEFAULT_TABLE, help="手写的式型表")
    args.add_argument("--report", type=Path, help="Markdown 报告输出路径，写 - 输出到标准输出")
    args.add_argument("--write", type=Path, nargs="?", const=DEFAULT_OUTPUT, help="生成式型默认值文件")
    args.add_argument("--check-structure", action="store_true", help="列出有打击效果却缺 ai_hints 的式")
    options = args.parse_args()
    try:
        catalog = read_catalog(options.root)
        types, unclassified = load_table(options.table)
        if options.check_structure:
            found = check_structure(catalog)
            sys.stdout.write("".join(f"{line}\n" for line in found) or "没有缺 ai_hints 的打击式。\n")
        if options.report or options.write:
            content, _, model = report(catalog, types, unclassified)
            if options.report:
                write(options.report, content)
            if options.write:
                write(options.write, defaults_file(catalog, types, model))
    except (OSError, ValueError, KeyError, TypeError, tomllib.TOMLDecodeError) as error:
        args.exit(2, f"无法生成式型表：{error}\n")


def write(path, content):
    if str(path) == "-":
        sys.stdout.write(content)
        return
    if path.resolve().suffix.lower() == ".txtpb":
        raise ValueError("输出不能覆盖 txtpb 目录文件")
    path.write_text(content, encoding="utf-8")


if __name__ == "__main__":
    main()
