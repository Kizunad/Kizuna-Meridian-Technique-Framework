# 式卡格式（第 1 版，12-03 定稿）

式卡是规划 39 八步里的第 ① 步：设计一部书只填式卡。`scripts/technique_card.py` 读它，再读[式型表](form_types.toml)、回归出的[式型默认值](form_type_defaults.toml)和[流水线规矩](pipeline.toml)，生成目录、伤害类型、标签、语言键、学卷声明、GameTest 和生成稿。操作步骤见 [出一部书的操作单](../wiki/Book-Pipeline.md)。

## 放在哪

一部书一个目录：`<内容仓>/docs/cards/<书>/`，里面一份 `book.toml`，每卷一份 `<卷>.card.toml`。放 `docs/`：式卡是设计输入，不进 JAR。生成器另写一份 `generated.md`（数值、占用率、来源一览），合前看它。

## 写了就要生效

`twist` 写的「伤害之外的事」要有宿主真结算的字段，`check` 不收空话（12-16 起）：

| twist | 要写 |
|---|---|
| 站位·逼退 | `shove` SHOVE_PUSH；拳掌也认 `knockback_kind = "SIDEWAYS"` 且 `knockback > 0`（站位结算没有往侧面推的种类） |
| 站位·拉近 | `shove` SHOVE_PULL，或 `lunge` 朝前（施放者自己上步） |
| 站位·拉开 | `shove` SHOVE_RETREAT，或 `lunge` 的 `direction = "BACKWARD"` |
| 站位·绊倒 / 换位 | `shove` SHOVE_TRIP / SHOVE_SWAP |
| 时机·截击 / 加重 | `timing` INTERCEPT / PUNISH |
| 落点 | 不用另写，`gen` 照 twist 出 `placement` |
| 接续 | `exploit`（`when` 写目标此刻身上要有的、再写多一层后果）；也认 `shove` SHOVE_TRIP（绊倒本身按腿伤分倒地、踉跄） |

## 生成物只认式卡

生成的目录、标签、语言键之外的文件（目录 txtpb、伤害类型、GameTest、`generated.md`）不手改：要改什么就改式卡或流水线规矩，再重跑 `gen`。`gen <书目录> --check` 不写文件，只核对重跑出来的和仓里的是否逐字节一致，不一致就列出文件、退出 1；给 `<内容仓>/docs/cards` 就逐本核全部书。Story 的 `check` 任务（`checkCards`）每次构建都跑它，手改过生成物或改了式卡、换了剪辑没重跑 `gen`，构建当场红。

12-16 以前 Story 有三类手改：公共池音效（417974c）、几式的站位和时机结算、瞄颈式的 `aim` 标签。现在分别由书级 `sound`、式卡 `shove` 和 `timing`、式卡 `aim` 产出。

## book.toml

| 字段 | 含义 |
|---|---|
| `schema` | 现为 1 |
| `namespace`、`book` | 命名空间和书 ID 的路径部分 |
| `weapon_tag` | 持什么才能出招，如 `minecraft:swords`、`minecraft:spears` |
| `refusal_key` | 没拿兵器时的拒绝提示语言键（沿用仓里已有的） |
| `handed_prefix` | 剪辑的手别前缀，如 `meridian_story:taiji_`；必须已在人体仓 `HANDED_PRESENTATIONS` 里，否则副手出招播主手剪辑（`verify` 会查） |
| `catalog` | 目录文件，缺省 `data/<命名空间>/<书>.txtpb` |
| `origin` | 功法来路 ID，如 `meridian_story:escort`，写进目录 `TechniqueBook.origin`；缺省不写，来路不详 |
| `lore` | 给 Gemini 的书况一段话：题材、剑意、和哪部书区分、能不能用传统式名 |
| `humanoid` | 学卷表：`{ species, tier = "wandering_qi"/"true_qi", volume, chance }` 的数组；同物种同档里前置卷写在前面。加 `with_prerequisites = true` 的卷，抽中的人连前置卷一起会 |
| `sound` | 书级音效 `{ volume, pitch, jitter }`：写了就每式在出手那一刻（内功在起式）放自己的声音事件 `<命名空间>:technique.<式>`，锚在施放者。事件要在内容仓 `assets/<命名空间>/sounds.json` 登记，没登记 `check` 报错。不写不出音效 |
| `[gametest]` | `dir`、`package`、`class`：生成的 GameTest 放哪（现在只有 Story 仓的模板） |

注意 TOML 的顺序：`humanoid`、`lore` 这些顶层键要写在 `[gametest]` 表**之前**，写在后面会被当成 `gametest` 的子键。

## <卷>.card.toml

| 字段 | 含义 |
|---|---|
| `volume`、`order` | 卷 ID 路径部分、第几卷 |
| `realm` | 凡人、游炁、真炁。只定学的门槛（经脉槽 require_opened），**不收真元**：外功只耗体力（用户 12-02） |
| `tier` | 快兵或重兵 |
| `family` | 兵器族：单手快兵、重兵、拳掌、腿、守、弓弩、内功（以后加长兵）。式型在这一族没有动作就报错 |
| `prerequisite` | 本书前置卷 |
| `draw_pool` | `true` 时这一卷进抽签池（见 Contracts「抽签池」）；缺省不进，剧情独占的卷不写 |
| `sect_taught` | `true` 时这一卷只由师门亲授（见 Contracts「来路与亲授」），不能同时写 `draw_pool` |
| `sources` | 来源，**至少两条**（orch 12-03）。`{ kind = "drop", entity, chance, note }` 写进目录 `scroll_drops`；`{ kind = "tag", tag, note }` 把卷轴放进按物品标签取卷的池子（如路边伤者 `meridian_story:roadside_scrolls`）；其它 kind 只记 note，由接线步手接 |

### 每式一节 `[[forms]]`

| 字段 | 含义 | 缺省 |
|---|---|---|
| `id` | 式 ID 路径部分 | 必填 |
| `type` | 式型 ID | 必填 |
| `role` | 入门、常规、功能、群体、终式、长控制 | 常规 |
| `clip` | PA 剪辑名（主手；副手自动加 `_off`）。起手 = 剪辑 `impact_window` 末，收势 = 剪辑长 − 起手，取整到刻 | 必填 |
| `name_hint` | 给 Gemini 的式名（用传统式名时） | 空 |
| `note` | 动作在画面上是什么样，给 Gemini 写说明用 | 空 |
| `targets` | 目标上限 | 1 |
| `distance`、`angle`、`facing` | 打击扇区；`distance` 不写按式型距离中心 × 偏离，`angle` 不写按 pipeline.toml 的式型缺省；`facing` 90 打身侧、180 打身后 | 见左 |
| `mirror` | 只有打身侧的式能写，缺省 true：副手剪辑是主手的镜像，副手出招打另一侧。两只手的剪辑都往同一侧打时写 false。对着 `_off` 剪辑的骨盆转角定，别猜 | true |
| `sound` | 式级音效 `{ event, lead }`：`event` 写带命名空间的声音事件（音效库里的写 `meridian_sounds:…`），`lead` 是比出手早多少毫秒起放，50 的倍数，最早从起手开始。盖过书级的 `sound`；书级没写时音量 0.7、音高 1 ± 0.04 |
| `knockback` | 击退倍率 | 0 |
| `break_shield` | 破盾：被盾挡住后让盾冷却 2 秒。书里有一式写了，生成的兵器类就放行破盾（`COOLDOWN_AFTER_BLOCK`），否则不放行 | false |
| `break_through` | 只配 `break_shield`：连盾带人的重手，先破盾（盾停 5 秒）、这一下照样打到人，生成 `shield_interaction: BREAK_BEFORE_HIT` 写在这一下上 | false |
| `shove` | 站位结算（Framework `Shove`）：`{ kind = "SHOVE_PUSH"/"SHOVE_PULL"/"SHOVE_RETREAT", distance = 格 }`、`{ kind = "SHOVE_TRIP", down_millis }`、`{ kind = "SHOVE_SWAP" }`，写在这一下的打击块里。写了以后这一下击退出 0（拳掌击退方式出 `NONE`），人由站位结算推、拉、绊、换，伤害身份进 `minecraft:no_knockback`（原版受击击退不再叠上来）。`gen` 给每个写了 `shove` 的式在 `*CardGameTest` 里出一条 `<式>Settles<种类>` 用例，核结算真的发生。拳掌式也能写 | 无 |
| `timing` | 时机结算（Framework `Timing`）：截击 `{ kind = "INTERCEPT", stagger_millis }`，对方起手窗口内打中就打断；加重 `{ kind = "PUNISH", punish_multiplier = (1, 3], stagger_millis }`，对方收势里打中伤害乘倍率。`gen` 同样出一条用例：同书另一式当对手在起手或收势里，这一下打中后对手要进受击硬直。拳掌式也能写 | 无 |
| `exploit` | 接续结算（Technique `Exploit`，见 Contracts「接续」）：`when` 写目标此刻身上要有的，1–4 条、满足任一条就成立，取 `腿伤`、`臂伤`、`呼吸乱`、`眩晕`、`硬直`、`倒地`、`破盾`，或 `{ status = "<状态 ID>", route = "<路>" }`；后果至少一项：`dose`（(1, 3]，伤害再乘）、`placement`（同式卡 `placement`）、`statuses`（同式卡 `statuses`）、`shove`（同式卡 `shove`，顶替这一下原来的站位）、`unblockable = true`（目标举着盾也打到身上）、`stagger_millis`（(0, 5000]，受击硬直）。接续里写了 `shove`，这一下也照站位的规矩击退出 0、进 `minecraft:no_knockback`。`gen` 给每个写了 `exploit` 的式出一条 `<式>SettlesExploit` 用例：对手身上摆好 `when` 的第一条、头顶另一组不摆，核接续只在这边成立，写了 `dose`、`placement`、绊倒的再核掉血、落点组、倒地。拳掌式也能写 | 无 |
| `aim` | 伤害标签 `aim/<aim>`：`torso` 或 `head_neck`（瞄颈、点喉的式）。兵器式主副手两个身份都进这一个标签 | torso |
| `two_hand` | **暂不进流水线**，`check` 报错：Framework 主线不许显式主副手伤害身份配双手握持（`TechniqueCombatEffects.validateDamageTypes`），而流水线每式都要显式身份。12-04 太极、刀两部第一次跑 GameTest 时开服即崩，已从式卡拿掉 | 不可双手 |
| `lunge` | 上步：`{ distance = 0–4 格, direction = "FORWARD"/"BACKWARD"/"TOWARD_TARGET", speed }`，在发力段开头走，另收双腿一笔体力 | 无 |
| `body` | 身体加成：`{ muscles = ["arm","core","legs"], ability = "force"/"burst"/"endurance", range = [下, 上] }`。不写按 pipeline.toml 的式型缺省，带上步的另加腿和爆发。**必须能落到非空**（用户 12-03）。`pipeline.toml` 的 `[catalog] effects_fields` 打开时写进目录 `body_scaling`（12-10 已打开）：arm 读持剑臂槽、legs 读双腿槽（没上步的加一个可选腿槽，伤了腿照样能出招，不收腿的体力），core 人体仓还没有躯干肌肉标签、暂不读；能力取第一项。起手时冻结系数，现在缩放挂状态的强度和时长 | 按式型 |
| `statuses` | 命中挂状态：`[{ id, strength = 1, duration_ms = 0, chance = 1, spares_mortals = false }]`，最多 4 条，同一状态一条。`id` 只能取 pipeline.toml `[statuses].known` 里的（点穴、迟滞、冰封、中毒、内伤）；`duration_ms` 0 用状态自己的时长；`spares_mortals` 对凡人不挂。打中（真正打进伤害）才挂，盾挡、守式整下接住都不挂。缠身伤势（内伤、慢毒，`[statuses].lingering`）不按时消失，不许写 `duration_ms`；分路的（内伤，`[statuses].routed`）可写 `route = "INJURY_ROUTE_CHEST_LUNG" / "INJURY_ROUTE_ABDOMEN" / "INJURY_ROUTE_MERIDIAN"`，点穴类写经脉，不写就照打中部位和这一式耗不耗真元定；写在不分路的状态上 check 报错。要 `effects_fields` 打开 | 无 |
| `placement` | 落点：`{ main = "torso", low = "legs", high = "head" }`，组名取 `head`、`torso`、`arms`、`legs`，`main` 必填，`low`、`high` 不写等于 `main`。按出手那一刻的俯仰选组，门槛在 `config/meridian-technique-placement.toml`，见 Contracts「落点」。拳掌式也能写。`twist` 是「落点」类的不用另写，照 twist 的 part、low、high 生成 | 无 |
| `strike_kind` | 这一式的伤害类别 `cutting`、`piercing`、`blunt`，盖过书级 `strike_kind` 和族的打击形状。刀背拍、刀面砸这类不见血的写 `blunt`。拳掌式一律钝伤，不能写 | 书级，再没有看族 |
| `deviation` | 偏离：`{ quantity, sigma, reason, pays }`。剪辑定了时刻，所以只能偏 `M`、`冷却`、`距离`；超 ±2σ 必须写 `pays` | 空 |
| `ai` | 和式型默认 `ai_hints` 的差，字段路径同 proto，如 `"combat.surrounded_weight" = 4` | 空 |
| `follow_up` | 承接：`{ from = 前式, start_ms, recovery_start_ratio = 0.5, after_recovery_millis = 500 }` | 空 |

## 内功心法（buff 分支，12-04）

不握兵器、给自身挂增益的书。`book.toml` 写 `kind = "inner"`，可以不写 `weapon_tag`、`refusal_key`、`handed_prefix`；卷的 `family = "内功"`，式型 `type = "buff"`。一部书里兵器卷和内功卷不能混。

每式只认下面几个字段（打击那一套写了就报错）：

| 字段 | 含义 |
|---|---|
| `id`、`clip`、`note`、`name_hint`、`role` | 同兵器式。剪辑不分手，PA 里只要主手那份；起手 = 剪辑**最后一段 `phases` 的末尾**（唤魔者五式都这样对上），收势 = 剪辑长 − 起手，至少 0.5 秒 |
| `element` | 真元属性：`metal`/`wood`/`water`/`fire`/`earth`。定走哪两条经（金：肺、大肠；木：肝、胆；水：肾、膀胱；火：心、小肠；土：脾、胃），付本行真元 |
| `tissue` | `arms`（两臂，`human:arm_muscle`）或 `legs`（两腿，`human:leg_muscle`） |
| `peaks` | 加哪几样：`strength`、`burst`、`endurance`、`recovery`、`tempo`（动作速度：腿上是走路快，臂上是攻击、挖掘快、功法起手收势短） |
| `deviation` | 只能偏 `峰值`、`时长`、`真元`；峰值偏的是加成那一截（峰值 − 1） |

生成的目录照唤魔者《五脏诀·养》：`category: BUFF`，本行经槽 1–4 条要开脉，肌肉槽 1–16 块；`cost` 只有 `qi`（`ATTRIBUTE_AT_LEAST_PHASE`、`BY_BALANCE`），**不收体力**，也不收脏腑做功；起手刻挂 `status_benefit`，曲线 0 → 2 秒到顶 → 时长末 5 秒退回 0。冷却 = 时长 − 2 秒（曲线没完不能再起，真元是闸）。ai 是准备式（12 格外、不挨打时放）。不出伤害类型；语言键另加 `effect.<ns>.<式>`（状态名，Gemini 写）和 `effect.<ns>.<式>.muscles`（「两臂」「两腿」，生成器直接填）；状态归进状态栏「功法」组（`assets/meridian_basic_techniques/status_groups/technique.json`，各模组同名文件会合并）。`verify` 另查 `textures/mob_effect/<式>.png`。

中心在 `pipeline.toml` 的 `[buff]`：时长 24 秒、真元 0.3、峰值力量 1.25、爆发 1.3、耐力 1.5、恢复 3、动作速度 1.15（没有样本，orch 12-04 定的游炁卷值，真炁卷以后再加）。

GameTest：每式一个用例。试剑者开本行两经，内腔真元换成本行属性（`YunxiPracticeBody.attune`），出招后核：没有新的体力做功回执、真元正好扣掉式价、状态在身上、每块绑定肌肉恰有一条修正且峰值对上。

## 拳掌（limb_strike 分支，12-04）

空手打的书（照村民《袖手拳》）。`book.toml` 写 `kind = "fist"` 和书级 `arm_rules = { require_grounded = false, base_damage = 4 }`（`ignore_held_items` 生成器总写 true；拳掌书不能再有 `held_item_rules`，Framework 开服即报错），不写 `weapon_tag`、`refusal_key`、`handed_prefix`。卷 `family = "拳掌"`，式型要在式型表里有拳掌动作（现有：`opener` 直拳、`rising_cut` 托举、`inch_power` 寸劲）。

**拳掌族剪辑（12-04，`pipeline.toml [family."拳掌"]`）**：PA 的 `quanjiao_*` 一族另给拳掌卷 12 个式型——`opener` 直拳、`sweep` 摆拳、`rising_cut` 上勾、`inch_power` 推掌、`diagonal_cut` 劈掌、`heavy_cleave` 肘击、`hook` 爪、`thrust` 点，各有 `quanjiao_<式>`（右手，`arm = "REAR_ARM"` 或 `"BOTH_ARMS"`）和 `quanjiao_<式>_off`（左手，`"FRONT_ARM"`），check 核剪辑和 arm 对上；腿法 `ram` 膝撞、`push_kick` 前蹬、`back_kick` 侧踹、`roundhouse` 扫腿（12-05 接上）：式卡写 `leg = "REAR_LEG"`（右腿，剪辑本名）或 `"FRONT_LEG"`（左腿，`_off`），不写 `arm`；出 `limb_strike { leg: … }`，伤害按书级 `leg_rules`（`book.toml` 写 `leg_rules = { require_grounded = true, base_damage = 3, armor_damage = 0.5, durability_cost = 1 }`：光脚基础伤害、每点靴子护甲加成、每式扣靴子耐久），不能 `LIFT`（腿击没有竖直速度），也不能 `BOTH_LEGS`（族里都是单腿踢）。出腿的式两腿做主功、两臂辅助（拳掌两档功率对调）。一部拳掌书可以同时有出拳和出腿的式，书上 `arm_rules`、`leg_rules` 都写。拳掌式不写 `body`，按族表的式型缺省出（推掌是腿、腰、臂的力量，点只是手臂的爆发，等等）。

每式除兵器式的 `targets`、`distance`、`facing`（只能 0 或 180）、`knockback`、`lunge`、`deviation`、`ai`、`follow_up` 外，另认：

| 字段 | 含义 | 缺省 |
|---|---|---|
| `arm` | `FRONT_ARM`、`REAR_ARM`、`BOTH_ARMS` | 必填 |
| `damage_type` | 伤害身份的路径部分；几式写同名就共用一个（袖手拳崩拳、背摔共用 `fist_rear_torso` 一类） | 式 ID |
| `aim` | 伤害标签 `aim/<aim>`：`torso` 或 `head_neck` | torso |
| `knockback_kind` | `NONE`、`PUSH`、`SIDEWAYS`、`TRIP`、`DOWN`、`LIFT`；`NONE` 配 `knockback = 0`，别的配正数 | 有击退 PUSH，没有 NONE |
| `lift_speed` | 只有 `LIFT` 写，(0, 100] m/s | 无 |
| `knockback_when_blocked` | 被挡时还推不推 | true |
| `penetration` | `{ organ_share, armor_multiplier }`，各 [0, 1]（寸劲：六成进脏腑、护甲算一半） | 无 |
| `interruptible` | 挨打会不会被打断 | true |

单体（`targets = 1`）后备锥固定 60°，不写 `angle`。剪辑没有 `impact_window` 的（袖手拳那批）取**最后一段 `phases`** 当发力段，末尾为到位。每式绑两臂、两腿各六块，两笔都收体力，功率按定位取 `pipeline.toml [fist]`。伤害类型只出一份，不分主副手；标签 melee、prepaid_melee（已在起手付清手臂做功，Vanilla-Damage 不再收第二笔）、kind/blunt、aim/<aim>，`NONE` 的另进 no_knockback。GameTest 两手空着出招，核到位刻、空手剂量（`base_damage` × 倍率）、伤害身份、两臂两腿 12 块一笔做功、不动真元。

**回归（12-04）**：用式卡重出袖手拳的崩拳、撩天、寸劲三式，和村民仓现有目录逐字段比，书级 `arm_rules` 一致，每式 54–59 项相同。不同的都出在流水线规矩上，不是写法：倍率（12-02「强过原版」兜底）、起手和收势（剪辑最后一段 phase 末，比手写晚 50–150 ms）、撩天距离和两式冷却（拳掌没有样本，借重劈档）、崩拳那下只给速度不限距离的冲步（式卡的 `lunge` 一定限距离）、寸劲多一条 `learn_requires_open_meridians`。背摔、缠腕（擒拿）和打木桩（练功）不进流水线。

## 双手清单（12-04 拿掉，待 Framework 放行后还原）

Framework 主线不许显式主副手伤害身份配 `can_two_hand`，所以 12-04 把下面 5 式的双手拿掉了。orch 已把「允许显式身份配双手」（比如加一对双手专用伤害身份）排成 Framework 的小活。合进主线后按这里还原：

1. 生成器：把 `check_book` 里「two_hand 不进流水线」那条拒绝，改成按 Framework 版本放行。目录写法按 Framework 新字段改（比如双手身份），伤害类型文件和标签照主副手一样生成。自测 `test_check_accepts_card_and_rejects_bad_ones` 里的双手断言跟着改。
2. 式卡：`grep -rn "双手待框架" <内容仓>/docs/cards/`。
   - 「`# 双手待框架：two_hand = …`」去掉前缀，恢复成字段。
   - 「`# 双手待框架，原 note：…`」「原卷注」换回原文，再删掉这行。

   | 书 | 卷 | 式 | two_hand |
   |---|---|---|---|
   | 太极 | taiji_chuansuo | taiji_ape_fruit（白猿献果） | 1.35 |
   | 太极 | taiji_guiyuan | taiji_ivory_tablet（手捧牙笏） | 1.3 |
   | 刀 1 | saber_upper | saber_cleave | 1.3 |
   | 刀 1 | saber_lower | saber_split | 1.4 |
   | 刀 1 | saber_lower | saber_wheel | 1.2 |
3. 文字：中英各 9 个键恢复原文。原文在 `Kizuna-remote-session/handoff/i5-c4-c8-work/massprod/{taiji,saber}-lore.selected.before-twohand.json`：拷回 `*-lore.selected.json`，再 `lore --apply --force`。
   - 太极：`codex.power…taiji_chuansuo`、`taiji_ape_fruit.note`、`taiji_ivory_tablet.note`。
   - 刀：`book…saber.note`、`codex.power…saber_upper`、`saber_cleave.note`、`saber_upper.studied.3`、`saber_split.note`、`saber_wheel.note`。
4. 书注：太极 `book.toml` 第 3 行「上步、双手加力、绕身群击」；刀 `book.toml` 第 2 行「区分点：双手握刀加力（三式可双手）、劈要破盾」、第 5 行 lore「双手抱刀时力沉」。
5. `gen` 两部，`verify`，重跑 `'*:*_card_game_test_*'`。

## 数值怎么出

- 倍率 = 式型 M 中心 × exp(σ × 偏离) × `power_scale`，群体按人数打折，再按定位兜底（12-02「强过原版」：单次 ≥ 1.8 倍，收尾 ≥ 2.5 倍）。取 0.05。
- 冷却 = 冷却中心 × exp(σ × 偏离)，取 250 ms。
- 距离不写时 = 距离中心 × exp(σ × 偏离)，取 0.1 格；`ai_hints.maximum_distance` 取式型缺省和打击距离的较小者（L3）。
- 体力：持剑臂三块，每块按定位的功率 × 发力段秒数；上步另加双腿六块一笔。
- `ai_hints` 照式型默认，打身后的加 `target_behind_weight`、群体加 `surrounded_weight`、破盾加 `target_shielding_weight`，最后叠式卡的 `ai`。

## 不进流水线的

- 式型 `held_guard`（持守格）：通用格挡（规划 34）全游戏只此一式。
- 擒拿、摔（`grapple`、`throw`）和练功（`practice`）：袖手拳的背摔、缠腕、打木桩都是手写，流水线只出 `limb_strike`。
- 双手握持加力（`two_hand`）：见上表，等 Framework 允许显式身份配双手。
- 框架还没有的效果：吸内力、暗器投掷、拉拽（效果库第 2–4 项做完再登记）。点穴、内伤、慢毒、中毒、冰冻、减速已能用 `statuses` 写（要 `effects_fields` 打开）。
- 残本代价（用户 12-04）：book.toml 写 `backlash = { route = "INJURY_ROUTE_MERIDIAN" }`，每一式出招时给施放者自己挂一档经脉内伤（目录 `caster_cost`，固定一档，不随身体加成缩放）。语言键要补齐 `book.<ns>.<书>.backlash.1/.2/.3/.capped`（框架发的四条提示）和阅读页的 `book.<ns>.<书>.cost`；GameTest 每式多核一次「出招后施放者经脉 +1 档」。内功书不收。要 `effects_fields` 打开。
- 多拍式：太极剑和现有剪辑都是一拍；多拍剪辑的时刻读法等第一部多拍书再加。

## 样例

《太极剑式剑谱》：`Kizuna-Meridian-Story-Addon/docs/cards/taiji/`，五卷三十式。
