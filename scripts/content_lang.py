#!/usr/bin/env python3
"""功法说明的语言键：technique.<命名空间>.<路径>.description（式短名键加 .description）。

卷轴阅读页先查这个键，没有就原样显示目录 presentation.description（中文）。所以：
- zh_cn 的值必须和目录说明逐字相同（中文画面不变）；
- 键成对写：en_us 有译文才同时写 zh_cn 和 en_us，没译文两边都不写（走回落，语言文件仍然成对）；
- en_us 的值不能含汉字。

用法（<仓> 是内容仓根目录，例如 ~/Code/wt-story-en）：
    content_lang.py sync <仓> [--en 译文.json] [--dry]   按目录补齐/清理说明键；译文 JSON 是 {键: 英文}
    content_lang.py check <仓>                            校验，列出还没译的式；有错退出码 1
    content_lang.py todo <仓> --out 待译.json             导出没译的 {键: {name, zh}} 给 Gemini

英文来源按顺序：--en 给的译文；en_us 里已有且对应的中文没变的旧译文；
式卡生成的书（目录说明就是 zh_cn 的 technique.<…>.note）沿用 en_us 的 .note。
目录说明改过而译文没跟上时，两边的说明键都删掉（回落中文），check 会把它列为待译。
"""

import argparse
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from technique_catalog import one, read_catalog  # noqa: E402

CJK = re.compile(r"[㐀-䶿一-鿿豈-﫿　-〿＀-￯]")


def key(prefix, ident):
    # 与 Java 的 TechniqueScrollText.key 相同：命名空间的冒号和路径里的斜杠都换成点。
    return prefix + "." + ident.replace(":", ".").replace("/", ".")


def description_key(ident):
    return key("technique", ident) + ".description"


def entries(repo):
    """目录里每个有说明的式：{id: (名字, 说明, 目录文件)}；同一 id 多个版本取最高版本。"""
    try:
        catalog = read_catalog(Path(repo))
    except ValueError as error:
        if "没有正式功法定义" in str(error):
            return {}
        raise
    found = {}
    for (ident, version), entry in sorted(catalog.forms.items(), key=lambda item: item[0][1]):
        presentation = one(entry, "presentation", {}) or {}
        text = one(presentation, "description", "") or ""
        if text.strip():
            found[ident] = (one(presentation, "display_name", "") or "", text, version)
    files = {}
    for path in catalog.files:
        for ident in re.findall(r'(?<![a-z_])id:\s*"([^"]+)"', path.read_text(encoding="utf-8")):
            files.setdefault(ident, path)
    return {ident: (name, text, files.get(ident)) for ident, (name, text, _) in found.items()}


def lang_dir(path, ident):
    # 说明键写进式命名空间现有的正式语言文件（assets/<ns>/lang，可能在 fabric 模块而目录在 shared 模块）；
    # 哪个模块都没有时才放在目录同一个 resources 根下。
    namespace = ident.split(":", 1)[0]
    resources = next(p for p in path.parents if p.name == "resources")
    repo = next((p for p in resources.parents if (p / ".git").exists()), resources.parents[2])
    candidates = [resources] + sorted(repo.glob("*/src/main/resources")) + sorted(repo.glob("src/main/resources"))
    for root in candidates:
        if (root / "assets" / namespace / "lang" / "zh_cn.json").exists():
            return root / "assets" / namespace / "lang"
    return resources / "assets" / namespace / "lang"


def read(path):
    return json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}


def dump(data):
    return json.dumps(data, ensure_ascii=False, indent=2) + "\n"


def english_for(ident, zh_text, zh, en, drafts):
    k = description_key(ident)
    for candidate in (drafts.get(k),
                      en.get(k) if zh.get(k) == zh_text else None,
                      en.get(key("technique", ident) + ".note")
                      if zh.get(key("technique", ident) + ".note") == zh_text else None):
        if candidate and candidate.strip() and not CJK.search(candidate):
            return candidate
    return None


def plan(repo, drafts=None):
    """算出每个语言目录改后的 zh/en，以及没译的式。"""
    drafts = drafts or {}
    by_dir, todo = {}, {}
    for ident, (name, text, path) in entries(repo).items():
        if path is None:
            continue
        directory = lang_dir(path, ident)
        if directory not in by_dir:
            zh, en = read(directory / "zh_cn.json"), read(directory / "en_us.json")
            by_dir[directory] = (zh, en, dict(zh), dict(en))
        zh, en, new_zh, new_en = by_dir[directory]
        k = description_key(ident)
        english = english_for(ident, text, zh, en, drafts)
        if english:
            new_zh[k], new_en[k] = text, english
        else:
            new_zh.pop(k, None)
            new_en.pop(k, None)
            todo[k] = {"name": name, "zh": text}
    return by_dir, todo


def sync(repo, drafts=None, dry=False, write=None):
    by_dir, todo = plan(repo, drafts)
    changed = []
    for directory, (zh, en, new_zh, new_en) in by_dir.items():
        for name, old, new in (("zh_cn.json", zh, new_zh), ("en_us.json", en, new_en)):
            if old != new:
                path = directory / name
                changed.append(path)
                if write:
                    write(path, dump(new))
                elif not dry:
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text(dump(new), encoding="utf-8")
    return changed, todo


def check(repo):
    errors = []
    items = entries(repo)
    translated = 0
    dirs = {}
    for ident, (name, text, path) in items.items():
        if path is None:
            continue
        directory = lang_dir(path, ident)
        if directory not in dirs:
            dirs[directory] = (read(directory / "zh_cn.json"), read(directory / "en_us.json"))
        zh, en = dirs[directory]
        k = description_key(ident)
        if (k in zh) != (k in en):
            errors.append(f"{k}：zh_cn 和 en_us 要成对，现在只有{'zh_cn' if k in zh else 'en_us'}")
        if k in zh and zh[k] != text:
            errors.append(f"{k}：zh_cn 和目录说明不一致（改目录后重跑 sync）")
        if k in en and CJK.search(en[k]):
            errors.append(f"{k}：en_us 里有汉字或全角标点")
        if k in en and k in zh and zh[k] == text and not CJK.search(en[k]):
            translated += 1
    known = {description_key(i) for i in items}
    for directory, (zh, en) in dirs.items():
        for lang, data in (("zh_cn", zh), ("en_us", en)):
            for k in data:
                if k.endswith(".description") and k.startswith("technique.") and k not in known:
                    errors.append(f"{k}：{lang} 里有说明键，目录里没有这一式")
    return errors, translated, len(items)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=("sync", "check", "todo"))
    parser.add_argument("repo", type=Path)
    parser.add_argument("--en", type=Path, help="sync：译文 JSON {键: 英文}")
    parser.add_argument("--out", type=Path, help="todo：待译清单写到哪")
    parser.add_argument("--dry", action="store_true")
    args = parser.parse_args()
    if args.command == "sync":
        drafts = {}
        if args.en:
            raw = args.en.read_text(encoding="utf-8").strip()
            drafts = json.loads(re.sub(r"^```\w*\n|\n```$", "", raw))
        changed, todo = sync(args.repo, drafts, args.dry)
        for path in changed:
            print(("会写 " if args.dry else "写了 ") + str(path))
        print(f"没译的式：{len(todo)}")
        return
    if args.command == "todo":
        _, todo = plan(args.repo)
        text = json.dumps(todo, ensure_ascii=False, indent=2) + "\n"
        if args.out:
            args.out.write_text(text, encoding="utf-8")
        else:
            sys.stdout.write(text)
        print(f"没译的式：{len(todo)}", file=sys.stderr)
        return
    errors, translated, total = check(args.repo)
    print("\n".join(errors) if errors else f"说明键无误：{translated}/{total} 式有英文，其余回落中文")
    sys.exit(1 if errors else 0)


if __name__ == "__main__":
    main()
