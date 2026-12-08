# 出一部书的操作单（流水线，12-03）

给出书线（Sonnet、Codex）照着做。一部书最小规格：1 卷 3 式，功能和已有的书明显不同（不同兵器类、式型组合或效果），每卷至少两条来源（鬼市残本例外），上卷自成一段能用的功夫（交易池会单卖上卷）。

下文 `FW=~/Code/wt-technique-<简称>`（功法框架树，脚本从这里跑），`C=~/Code/wt-<内容仓简称>-<任务>`（内容仓树），`PA=~/Code/wt-pa-<任务>`（要新剪辑时才开），`BOOK=$C/docs/cards/<书>`，`kz=~/Code/Kizuna-remote-session/scripts/kz`。

## 0. 先确认这部书能走流水线（5 分钟）

- 每式的效果都在下面这张表里：扇形打击（人数、距离、角度、朝向）、击退、破盾、上步（≤4 格）、承接。双手加力暂不行（Framework 主线不许显式伤害身份配双手），要双手的停，报 orch。要点穴、内伤、中毒、冰冻、暗器投掷、吸内力的，**停**，报 orch：等通用效果库。
- 每式都有现成剪辑，且剪辑名前缀已在人体仓 `HANDED_PRESENTATIONS` 里（现有：`meridian_story:yunxi_`、`meridian_story:taiji_`、`meridian_door_breaker:door_breaker_`、`meridian_wayfarer:wayfarer_`、`meridian_piglin_sword:piglin_sword_`）。要新剪辑的，按第 4 步先出片。
- 式型在式型表 `$FW/docs/form-types/form_types.toml` 里，且对你的兵器族有动作。没有就停，报 orch。
- 拳掌（空手打）走 limb_strike 分支：`book.toml` 写 `kind = "fist"` 和 `arm_rules`，卷 `family = "拳掌"`，式写 `arm`、`damage_type`，击退方式另写，见 card-format.md「拳掌」。拳掌剪辑现在只有袖手拳三段，新书要等长兵窗口出拳掌动作族。
- 内功心法（不握兵器、给自身加力量、爆发、耐力、恢复或动作速度）走 buff 分支：`book.toml` 写 `kind = "inner"`，卷 `family = "内功"`，式写 `element`、`tissue`、`peaks`，见 card-format.md「内功心法」。剪辑用带 `phases` 的吐纳类片段（`technique_breath`、`evoker_*` 五式）。

## 1. 填式卡（30–60 分钟，人想）

照 `$FW/docs/form-types/card-format.md` 写 `$BOOK/book.toml` 和每卷 `<卷>.card.toml`。抄太极剑：`Kizuna-Meridian-Story-Addon/docs/cards/taiji/`。

要填的：书况 `lore`、武器标签、手别前缀、学卷表、每卷境界和来源、每式式型、定位、剪辑、`note`（画面上是什么动作）、特色（人数、击退、破盾、上步、承接、偏离）。**和已有书区分靠这些特色**，不要只换名字。

```sh
python3 $FW/scripts/technique_card.py check $BOOK
```
预期 `式卡无误：N 卷 M 式`。

## 2. 生成骨架（1 分钟）

```sh
python3 $FW/scripts/technique_card.py gen $BOOK --pa $PA      # 没新剪辑时 --pa 用 PA 主目录
```
写出：目录 `data/<ns>/<书>.txtpb`、每式主副手伤害类型、伤害标签（melee、prepaid_melee、off_hand、aim/torso、kind、no_knockback）、卷轴标签、来源标签、语言键占位 `⟦待写⟧`、`fabric.mod.json` 的目录和学卷声明、`humanoid_volumes.toml`、GameTest 类和登记、`$BOOK/generated.md`。幂等，改式卡就重跑。已有文件只追加，不重排版。

**看 `generated.md`**：倍率、冷却、距离、身体加成、备注（「抬到下限」「借某档中心」）、整卷占用率 U。不合意改式卡的 `deviation` 再 gen，不要手改目录。

## 3. 文字（5–10 分钟，Gemini 4）

```sh
python3 $FW/scripts/technique_card.py lore $BOOK --pa $PA --out <日志目录>/<书>-lore.json
```
Gemini 回一个 JSON（中英两份）。**逐条看**：式名不重、不撞金庸古龙、说明没有数字和「伤害」字样、来源和事实一致。改好后：
```sh
python3 $FW/scripts/technique_card.py lore $BOOK --apply <日志目录>/<书>-lore.json
python3 $FW/scripts/technique_card.py gen $BOOK --pa $PA      # 目录里的式名、卷名跟上
```

## 4. 动作（只在要新剪辑时）

- 有现成录像素材（如太极剑）：`mocap-experiment/scripts/taiji_manual_extra.py` 的做法，换式表，一式约 20 秒，出正副手、本地两体型门禁。登记进 PA 树：`register_pa_clips.py --pa $PA --clips <clips.json>`（`anchor` 写名单里现有的最后一个主手 ID）。
- 没素材：新动作族，归 Opus/Astra，不在出书线做。
- 门禁：`$kz gradle $PA -- test build -x checkAnimationGates` 日常；完整门禁 `checkAnimationGates` 约一小时，每批由主会话跑一次，不要随手跑。
- GIF：每式三份给用户点头（规划 39 用户拍板）。

## 5. 图标（CPA）

`verify` 会列缺的图：每式 `textures/gui/technique/<式>.png`，每卷 `textures/item/<卷>_scroll.png`、`textures/gui/scroll/<卷>.png`。走 CPA 出图，像素尺寸照同仓；**不许复制别的图**（按字节查重）。

## 6. 测试（排队，20–60 分钟）

```sh
nice -n 10 $kz test $C --with $PA --part gametest -- '-PgametestFilter=*:*<类名蛇形>_*'   # TaijiCardGameTest → *:*taiji_card_game_test_*
```
筛选要匹配测试全名 `<测试 mod>:<类名蛇形>_<方法名蛇形>`；只写类名（如 `taijicardgametest`）会「found no tests」退出码 1，等于白排一次队。
预期 kz 报「过，N/N」，N = 式数 + 2（兵器、内功、拳掌都一样）。核对 N 涨了（新类没登记不会跑）。红了先看是不是式卡写错，再看生成器；**不要手改生成的测试去凑绿**。

## 7. 结构检查

```sh
python3 $FW/scripts/technique_card.py verify $BOOK --pa $PA
```
预期 `结构检查：0 error`。查：生成物和式卡一致、中英成对无占位、图齐且不重样、主副手剪辑齐、手别前缀已登记、来源够数。

`verify` 还会用 `~/Code/Kizuna-Meridian-Technique-Framework`（主线）的真 proto 把目录解析一遍（`scripts/catalog_schema.py`，要 Gradle 缓存里的 protoc）。报「按 Framework 主线 proto 解析不过」多半是开了 `pipeline.toml` 的 `[catalog] effects_fields`，而效果库还没合进主线：别开，开关归主会话管。

## 8. 交付

写在任务单末尾：书、卷、式数；`generated.md` 的要点（离群、抬到下限的式）；三条命令的输出原文（check、测试、verify）；GIF 路径；耗时（式卡、gen、文字、动作、图标、测试各几分钟）；「手册增补：N 条」。不提交。
