# 宿主与施放流程

## 持续施放的收势与查询

`TechniqueService.endActive(UUID, EndActiveRequest)` 接收带 `body_id/cast_id` 的正常收势；玩家松开与伤害宿主
主动撤防共用此入口，不重跑起式准入、绑定或扣费。调用一次，`CastOutcome.failure` 未设置即算接收。
同身体不同施放返回 `CAST_ID_CONFLICT`，不同身体返回 `BODY_UNAVAILABLE`，有限式返回 `INVALID_REQUEST`；
已无施放则返回幂等 IDLE。标识校验使用 `TechniqueProtocol.validateEndActive`，没有专门的 encode/decode 包装。

宿主回调中收势或提交发生瞬时冲突时，服务把首次请求和身体时刻保存在现有 Session，安全点自行提交或重试；
下游无需维护重试队列。请求被接受后 `activeGuard(UUID)` 立即为空。提交后唯一权威状态仍在 Framework 的
`addon_progress["meridian_technique:state"]`。同身份重试不延长收势，死亡、卸载和硬控优先于排队的收势。
永久提交失败进入终止清理；清理效果未确认时保留原身份重试，不丢弃解锁责任。

`activeGuard` 只在存活的持续生效段返回冻结 Guard；起手、收势、硬控和清理中均为空。
它不检查伤害类型或挡位，伤害附属自行判定并在伤害事务完成后调用 `endActive`。
`addCastStateListener/removeCastStateListener` 订阅进程内只读的
`CastStateChanged(UUID entityUuid, ActiveCast active, CastPhase phase)`：开始、阶段变更及首次确定结束边界各通知一次。
短按会收到结束边界已知的 WARMUP 更新，再进入 RECOVERING；同阶段 tick 不反复通知，零长度阶段不制造事件。
终态沿用 `CastEnded`。迟到 tick 的监听者应结合事件边界跳过过时动画，状态通知不负责权威防御或唯一解锁。

普通 HIT 仍只打断可打断起手；CHARM/HOLD/DOWN 对持续式任意阶段立即终止，有限式保持原规则。
死亡、断线、卸载、停服和 `recoverOnLoad` 均清理持续式，不恢复“还按着键”。
持续式即使移动倍率为 1 也发送 LOCK/UNLOCK，供宿主维护输入占用；禁疾跑、举盾准入和部位判断仍归宿主。
持续式停止效果的身份和载荷从起手就保持不变，`scheduled_millis` 使用起手时刻作为幂等标记，执行时刻由调度决定。

`CastStatus.end_times_unknown=true` 时结束/可接时刻都为 0，客户端不能据此过期或放行输入。
收势边界确定后状态监听立即同步，同 cast 更新不重新对表或重播起手。
`TechniqueInputBuffer.press` 对持续式永不排队；未知结束前的普通式也不排队。
`clear(UUID, String castId)` 只清理对应按键，旧松开不得清掉后来普通式的缓冲。
玩家端需保存按压到 body/cast 的可信映射，并保证松开不被按下限流吞掉。

## 附属周期效果与施放结束

`TechniqueService.setEffectHandler` 安装一个附属桥接器；Fabric 的 `EFFECT_HANDLER` 统一完成多附属分发。
处理器返回 `EffectHandling.handled()`、`rejected(reason)` 或 `notApplicable()`。
未认领才继续分发，已认领的拒绝保留原始原因。没有处理器或业务拒绝均返回
`TechniqueFailure.EFFECT_REJECTED`，不转交普通宿主 `submitEffect`，也不以异常控制拒绝流程。
周期拒绝晚于起手回执时，经施放结果监听和结束通知报告；Fabric 将同一原因发给施放者动作栏。

`addCastEndListener` / `TechniqueFabric.CAST_ENDED` 提供
`TechniqueCastEnded(entityUuid, castId, reason, outcome)`。原因包括正常完成、失败、后式替换、僵直、
死亡、卸载和下线。身体结束后通知一次；表现清理重试不阻塞附属释放资源，也不重复通知。
附属应按实体和 `cast_id` 保存幂等记录，并在结束时整组删除。
重载时冷存档的残留进度由 `recoverOnLoad` 清理，只有本服务仍持有的活动会话需要通知世界接管者。

Fabric 接入原版死亡、实体卸载与玩家下线；其他宿主应在撤销身体访问前调用对应的
`cancelOnDeath`、`cancelOnUnload` 或 `cancelOnDisconnect`。
`TechniqueFabric.SERVICE_STARTED` 在最终目录及服务装配完毕后触发，附属可校验自己的跨仓声明；
校验异常中止启动，不能依赖不同模组 `SERVER_STARTED` 回调的注册顺序。

`block_work` 的首次与各周期事件携带稳定 `effect_id`。绑定组织的最慢 `tempo_peak` 在起手冻结，
阶段与事件时刻向上取整缩放，间隔和持续时间共同拉长；每个原始周期边界单独缩放，避免累计取整丢事件。
没有绑定组织或旧存档没有速度字段时倍率为 1。

`grapple` 和 `throw` 各是一次附属效果，经 `TechniqueFabric.EFFECT_HANDLER` 交给认领处理器 ID 的附属（袖手拳
`meridian_villager:grapple`）。意图带起手冻结的书级 `ArmRules`，附属按 `base_damage` × 倍率结算打击。
擒的时长、一靠时刻和飞行时间按起手冻结的速度缩放；倒地与免摔时长属于被摔的人，不缩放。
附属用 `CAST_ENDED` 放开该施放擒着的目标；被擒、倒地落在有宿主的目标上时写 `HOLD` / `DOWN` 僵直，
没有宿主的原版生物由附属自己锁。

`organ_refine` 每批是一次附属效果，经 `TechniqueFabric.EFFECT_HANDLER` 交给认领该配方族的宿主，
`cast_id` 与 `effect_id` 组成幂等身份。批次间隔与窗口终点同样按起手冻结的速度缩放。
施放结束或打断后功法库不再交付后续批次；宿主用 `TechniqueFabric.CAST_ENDED` 释放该施放占用的器官任务，
已开始的那一批照宿主规则做完。

`TechniqueWorldItems.ITEM_FACTS` 让内容附属补充服务端持物巫药种类、品质与用法。
副手放行开关和方块标签随活动与移动锁下发；实际输入拦截由实体宿主实现。

`TechniqueCasting` 只持有不可变 `TechniqueRegistry`。
身体、时钟、释放账户和持久回执都归实现 `TechniqueHost` 的宿主；本库不保留身体缓存或独立账本。
`server/src/test/java/.../MemoryHost.java` 是内存假宿主，底层调用真实 Framework 的 `handleActivity`。
`TechniqueHostDirectory` 通过 Fabric 的 `meridian_technique_host` entrypoint 找到唯一认领者；
Fabric 装配纯 Java `TechniqueService`，负责主线程 tick、学会命令和效果转发。

内容附属可直接在 `fabric.mod.json` 声明清单，不需要 Java 入口：

```json
"custom": {
  "meridian_technique:catalogs": ["data/example/techniques.txtpb", "data/example/extra.binpb"]
}
```

单个路径也可直接写字符串。清单是 `TechniqueCatalog`，须包含 `schema_version: 1`；
附属须硬依赖 `meridian_technique` 及其实际内容依赖，并在两端安装相同的目录资源。
包含卷轴的内容包使用 `environment: "*"`；所有目录按模组 ID 排序发现，再合并校验一次。

需要代码装配的附属仍声明 `meridian_technique_catalog` entrypoint，可选择以下接口：

- `TechniqueCatalogEntrypoint.registerCatalogs(source, catalogs)`：调用
  `catalogs.register(source, addons, catalog)` 收集原始目录，允许引用其他模组尚未加载的清单。
- 既有 `TechniqueRegistryEntrypoint.registry()`：仍返回不可变注册表。加载器保留其原始目录与模板上下文，
  与所有清单及其他入口重新合并校验；入口数量不再限制为一个。旧接口构建时仍须独立合法，
  如需引用仅存在于其他来源的书卷或式，应改用上面的收集接口。

入口的 `phase()` 返回 `TechniqueCatalogPhase`：新收集接口默认 `MOD_INITIALIZATION`，
两端初始化时求值一次并固定目录，可自动生成卷轴；旧注册表接口默认 `SERVER_STARTED`，
每次服务器启动重新求值，物品注册表此时已冻结，因此不生成卷轴。
旧接口可显式返回 `MOD_INITIALIZATION`，前提是构造器和目录装配都可在两端无世界环境运行；
新接口需要世界状态时也可显式返回 `SERVER_STARTED`。入口实例和阶段声明在初始化期读取，
阶段只控制目录回调时机。不同阶段的贡献者保留原发现位置，最终服务端注册表仍统一校验。

卷轴学习自动走本页的服务端宿主入口，内容附属不需要另写右键代码或注册物品。
完整身份、创造栏、tooltip、生存掉落和消耗规则见[数据契约](Contracts.md)。内容包可提供
`assets/<namespace>/textures/item/<卷路径>_scroll.png` 和同路径的 `models/item/<卷路径>_scroll.json`；
无专用贴图时会使用功法库的通用卷轴，缺失只警告一次，不影响学习。

客户端可监听 `TechniqueScrollClient.LEARNED`，在服务端成功学习后收到不可变的
`TechniqueScrollCatalog.Scroll`，回调运行在客户端主线程。内置只读阅读界面也监听此回调并自动打开。
通知通道为 `meridian_technique:scroll_learned`，只传卷 ID，没有客户端学习请求或确认回包。
`TechniqueScrollClient.background(scroll)` 返回 `textures/gui/scroll/<卷路径>.png` 的资源 ID；缺图时
阅读界面使用功法库内置通用纸面并对该资源告警一次。背景建议为 1536×1024；正文在不同 GUI 缩放下
保持换行，并裁切在纸面中间视口内。书名·卷名、式语言键名称、`presentation.description` 和前置卷均来自
不可变目录展示数据。`NamedTechnique.definition()` 保留只读定义，数值行直接从费用、阶段与效果生成。
式名按语言条目、`presentation.display_name`、可读占位依次解析，绝不回退为资源 ID。
滚轮浏览正文；ESC、合上按钮、纸面外点击、背包键、右键或使用键均可关闭，键位跟随改绑。
客户端类只能在客户端入口引用；没有接收端时不发阅读通知，服务端学习与物品消耗照常完成。

### 功法谱与来源登记

功法谱是物品 `meridian_technique:technique_codex`（一本一叠，排在功法创造栏最前），配方是书加线，
身上有卷轴或用卷轴学会一卷时解锁配方。物品不记任何进度：右键只在客户端触发
`TechniqueCodex.OPEN`（客户端主线程，不消耗物品，也不发包），书页由界面附属登记，翻开看到的是持书人自己学会的卷。

两个进度触发器按已学全量核对，命令学会的、老档早已学会的都算：

- `meridian_technique:book_completed`（可选字段 `book`）：某本书的每一卷都学会了。
- `meridian_technique:codex_completed`：所有有卷轴的书都凑齐了。

核对时机是 `KNOWN_CHANGED` 发生时和玩家进服时；原版只授予还没完成的进度，重复核对不重复给。
「学会某卷」用 `meridian_technique:volume_learned`（可选字段 `volume`）。读卷轴和附属授卷（如出身天赋）
都调 `TechniqueLearned.announce(player, volumeId)`：触发这个进度，推研习横幅，玩家第一次学会任何一卷时在聊天栏讲一次
槽位用法（玩家身上记标签 `meridian.hint.technique.slots`）。管理命令学会不走这里。
这个触发器在卷轴减掉之后发；读掉手上最后一卷时，进度奖励会落进读空的那只手，卷轴把手上此刻的东西报给原版，
不会被当成空手清掉。

功法谱的来源暗示（「某种生物到某境界身上有这卷」「某个出身的仇家身上有这卷」）由服务端登记处汇总，
只用来在书页上拼展示句子，不参与学卷、掉落或任何判定：

```java
TechniqueVolumeSources.register(Identifier.fromNamespaceAndPath("example", "volume_table"),
        server -> List.of(VolumeSource.newBuilder()
                .setVolumeId("example:upper")
                .setKnower(VolumeKnower.newBuilder()
                        .setEntityType("minecraft:pillager").setRealm(Realm.TRUE_QI).setShare(0.25))
                .build()));
```

- 在模组初始化期登记，同一身份只能登记一次；回调在服务端主线程调用，按登记顺序汇总。
- `VolumeKnower`：实体 ID、`Realm`（不能是 `REALM_UNSPECIFIED`）、占比 (0, 1]（这种生物到这个境界时会这卷的比例）。
- `VolumeFoe`：出身的语言键，书页拿它拼「某个出身的仇家」。
- 卷必须在功法目录里；条目不完整、超过 4096 条时，开服（功法服务建好那一刻）就失败，报错带登记方身份。
  功法谱只列有卷轴的卷，没有卷轴的卷照样核对，但不发给客户端。
- 玩家进服时整份发到 `meridian_technique:volume_sources`，客户端读 `TechniqueVolumeSourcesClient.current()`，断线清空。
  来源在运行中变了（例如重载配置）就调 `TechniqueVolumeSources.refresh(server)` 给在线玩家各发一份新的。

附属在公共 JAR 的 `META-INF/kizuna_meridian/technique_template_groups.list` 中登记模板组清单。
每行是本 JAR 内的资源路径，例如 `data/human/technique_template_groups.txtpb`。
纯 Java 与 Fabric 共用这份索引。文本与二进制分别用 `.txtpb` 和 `.binpb`，每份清单写 `schema_version: 1`。
可在同一清单声明若干组，也可给其他附属的组追加成员。例如两个附属分别提供以下条目。

```protobuf
groups {
  id: "human:humanoid"
  base { id: "human:adult" version: 1 }
  members { id: "human:adult" version: 1 }
}
```

```protobuf
additions {
  group_id: "human:humanoid"
  members { id: "meridian_undead:corpse" version: 1 }
}
```

加载器先收齐声明，再处理追加项。重复声明、未声明的组、重复成员、未登记的精确模板都会阻止启动。
成员须有基准的部位 ID、同种组织上的所需标签和经脉标签。器官留给各式在实际身体上绑定。
读取和校验错误带有来源包与清单路径。显式装配可将已校验的组传给 `TechniqueRegistry.loadSources`。

清单校验需要 Framework 的模板和符号。启动器按直绑模板、组基准与成员引用的命名空间读取已安装附属导出的
`META-INF/kizuna_meridian/addons/<namespace>.pb`，递归收集其声明依赖，以 `AddonRegistry.load` 校验完整内容包集合。
采用 `meridian:java_reference` 校验画像及参考核心已实现的能力；这是只读目录校验，不替代实体宿主的实际运行能力。
包必须支持该画像，模板精确版本必须存在；缺资源、依赖不兼容、循环或格式错误均中止启动。
同一路径存在多个副本时只允许内容相同，不按类路径顺序覆盖。
Human 已导出的 `human.pb` 可直接使用，功法库不依赖 Human Java 类，也不改写其身体注册表。
没有这类导出资源的宿主可用编程式入口传入自己的 `AddonRegistry`。

测试目录与宿主仅在测试源集和 GameTest 资源中声明，不进入正式产物。
宿主和战斗 UI 在服务器启动后通过唯一公开入口 `TechniqueFabric.service()` 取得当前服务；
服务器尚未启动、已停止或没有目录时抛出 `IllegalStateException`，不返回 `null`。
服务只在服务端主线程使用，网络请求须先切回该线程，客户端不能直接调用。

僵直有三个写入方：原版伤害附属在非致死命中提交后写 `HIT`，Brewing 按脑力判定写 `CHARM`，
袖手拳写擒拿的 `HOLD` 和摔倒的 `DOWN`。其他宿主只消费期限与事件，不自行判定受击、魅惑或擒摔：

```java
TechniqueService service = TechniqueFabric.service();
service.stagger(entity.getUUID(),
        new TechniqueService.Stagger(durationMillis, movementMultiplier, TechniqueService.StaggerKind.HIT));
```

玩家、类人和以后的宿主都经过这一入口。每个实体按种类独立保存身体时钟到期毫秒；
同种多次取较晚到期、不累加，不同种互不缩短或延长。时长 0 不记录也不打断。
`HIT` 和 `DOWN` 的移动倍率在 (0, 1]，Damage 默认给 0.5；`CHARM` 和 `HOLD` 必须为 0。
旧两参数 `Stagger` 构造器保留 `HIT` 语义，魅惑调用方必须显式传枚举。
僵直期间新起式回执 `STAGGERED`（「僵直中」），已在出手或收势的施放照常完成；
起手中且声明 `interruptible_by_damage` 的施放立即打断；连招段起势里且该段声明可打断的，整套断开。
到期由 `tick()` 按身体时钟结束。
`releaseStagger(entity, kind)` 提前结束指定种类（如挣脱擒拿），其他种类照旧；没有该种记录时什么也不发。
`staggerRemainingMillis(entity)` 读取各种期限的最大剩余值，带 `kind` 的重载只读指定种类。
`addStaggerListener` 在开始、延长和结束时通知
`StaggerChanged(entity, remainingMillis, movementMultiplier, kind)`，该种类结束通知为 `0 / 1.0`。
Fabric 层给 `HIT` 和 `DOWN` 添加临时移动减速，分别用 `meridian_technique:stagger` 和
`meridian_technique:stagger_down` 两个属性修饰符；`CHARM`、`HOLD` 的定身和动作门禁由宿主执行。
Human 对 `CHARM`、`HOLD` 把移动/跳跃属性归零，三种都锁攻击、用物品、挖掘和施放，`DOWN` 另把玩家摆成爬行姿势；
Threatening 对这三种都停生物大脑，保留重力和击退。
`TechniqueStaggers.downed(entity)` 按倒地修饰判断是否倒地；移速属性随原版同步，客户端也能据此摆姿势、画倒地。
任一种结束都不会撤掉另一种属性。
移动倍率换成移速属性修饰由 Fabric 层的 `TechniqueMovementSpeed` 换算：玩家照倍率加，
怪物（`Mob`）按 √倍率 加。原版 `Mob.setSpeed` 同时把前进输入设成同一个值，怪物的地面加速度跟移速属性的
平方成正比；开平方后两边的实际移速都是倍率倍。僵直减速，以及怪物宿主的施放限速和身体 tempo 都经这一层；
玩家宿主直接照倍率加，和这一层对玩家的换算相同。原版药水照原版，不经这一层。
`meridian_technique:stagger` 网络载荷始终同步各种的最大剩余时间
（`StaggerStatus` protobuf）发给追踪者和本人，客户端 `TechniqueStaggerClient.remainingMillis` 只供界面读取。
卸载、下线和死亡清除全部僵直记录。

施放与查询同样调用 `service.cast(entity.getUUID(), request)`、`service.known(entity.getUUID())`；
目录使用 `service.registry()`，与命令、状态机共享启动时的同一份不可变目录。

分段做功由 `service.tick()` 在各开始事件提交，先支付再交付同刻效果。
直接使用 `TechniqueCasting.advance(host, previousMillis)` 的宿主必须交付返回批次并保存
`advancedMillis`，再继续推进到当前时刻；不能把一次返回当作已经跨完所有到期事件。
不带游标的阶段接口会逐边界结算费用，但不负责交付世界效果。
单次操作中的 `inspect`、活动与效果须串行，沿用同一身体时钟，不能为补扣费用伪造历史时刻。

| 宿主方法 | 必须履行的行为 |
|---|---|
| `inspect()` | 先按旧动作结算至可信当前身体时刻，再返回 `Inspection(body, heldItems, facts)`；身体、双手、移动状态与鞋事实同时采集 |
| `findActivity(requestId)` | 重新验证授权，查同一身体、`TechniqueHost.CALLER_ID` 下 Framework 持久活动回执 |
| `submit(Submission)` | 检查 `expectedRevision`，走 `handleActivity`，原子保存身体、回执及释放账户；返回实际活动和 revision |
| `submitEffect(EffectSubmission)` | 校验 `EffectIntent`，幂等执行冲量、表现、移动限速、持物打击、劈门、整叠消耗或状态增益；本库不直接改世界 |

公开的两参数 `Inspection(body, heldItems)` 保留旧宿主兼容。它不认定宿主已着地，腿法和拳掌返回
`NOT_GROUNDED` 且不扣费；普通功法仍可施放。接入腿法或拳掌须使用三参数构造器提供同次采集的移动事实。

`inspect` 要结清时间并交出整具身体，是这条链上最贵的一步。服务按下面的规则少调它：

- **路由**：实体第一次解析时逐个探测全部宿主；确认唯一认领者以后只问它。它回 `UNBOUND` 时路由作废并重新探测，实体卸载、玩家下线时服务主动作废。「没有认领者」不缓存。
- **路由确认**：路由每隔 200 tick（10 秒，`TechniqueHostDirectory.CONFIRM_TICKS`）重新确认一次，认领宿主 `inspect` 失败时当场确认：把其余宿主也问一遍，另有宿主认领同一实体就作废路由。施放中的查询和清理不抛；下一次解析重新探测全部宿主，照常抛多重认领。
- **`bodyStamp(entityUuid)`**：`TechniqueHostEntrypoint` 的可选方法，不结清、不构造身体，只回两个数：已提交的身体 revision，以及此刻 `inspect` 结清后 `settled_at` 会是多少毫秒。僵直到期只读其中的时钟；落僵直时用的是解析那一次 `inspect` 的回执，`inspect` 失败就不落。
- **读数只在 `inspect` 也会成功时用**：路由上最近一次 `inspect` 失败、或路由确认已过期时，服务不读 `bodyStamp`，退回 `inspect`；`inspect` 成功并重新确认以后才恢复。所以宿主的 `inspect` 开始失败、读数却还答得出时，安静施放最晚 200 tick 后服务才会看到；其间任何一次 `inspect`（起式、落僵直、到期边界）都会当场发现。
- **每 tick 推进**：施放中的身体一个 tick 只 `inspect` 一次，查到的快照逐个边界往下传；某个边界向宿主提交过活动或交付过效果，下一个边界就重新 `inspect`。
- **安静 tick**：宿主报的 revision 仍是本会话上次查询到的那一版，并且按宿主报的时钟用那份身体试算（`TechniqueCasting.quietAt`），没有到期的曲线、做功、效果和收势时，这个 tick 不查询身体。revision 对不上、宿主不提供读数、有未交付的批次或正在清理时，照常查询。

宿主实现 `bodyStamp` 的要求：revision 必须是已提交身体的版本；时钟必须与随后一次 `inspect` 回执的 `settled_at` 相同；
身体已死、尚未绑定、寿元会在这个时钟之前到期（结清会停在死亡点）或拿不准时返回空，服务退回 `inspect`。不实现这个方法的宿主行为不变。
安静 tick 期间身体不被结清，流逝的时间在下一次 `inspect` 时一并补算。

**进程内 `inspect(entityUuid)`**：`TechniqueHostEntrypoint` 的可选方法。认领条件、时间结清、死后恢复都与字节 `inspect`
完全相同，只是回执（`TechniqueProtocol.HostReply`）不经编码和解析，身体直接给宿主手里的快照。实现了它的宿主，
目录的探测、解析和每次 `inspect` 都走这条路，不再把整具身体编码成字节再解回来；返回空的宿主照旧走 `exchange`。
活动提交和效果仍走字节协议。宿主实现的要求：

- 不认领回 `UNBOUND`、拒绝回 `FAILURE`，与字节回执同一套结果；`BODY` 回执必须带快照，其余结果不能带。
- 身体快照和回执里的协议消息用 `TechniqueBodyCache` 按身体 ID 和 revision 缓存：同一版本只转一次消息，之后直接给缓存。
  一份缓存只对应一具身体（一个 Store 里的一个身体 ID），随宿主的身体对象存亡；读档、换 Store 换新对象。
- 正确性靠 Framework 的约定：身体每提交一次 revision 加一，Store 换上一份新的不可变快照。缓存命中时再核对快照对象，
  版本相同而对象和内容都变了，说明有一处写身体没推进版本：缓存照样换成当前身体，记一次违约
  （`TechniqueBodyCache.violations()`）并报错，宿主的回归用例据此断言没有漏推版本的写入。
- 双手和宿主事实在宿主自己的拒绝处理里用 `TechniqueProtocol.validateInspectFacts` 校验，失败与字节路径一样回内部故障。

所有调用必须与该身体的其他事件串行。拒绝抛 `TechniqueErrors.HostRejected`，包含原始 Framework 失败码；
不确定的存储结果由调用方用原 `cast_id` 重试，不允许换 ID 再扣一次。
身份和身体归属必须由宿主认证，不能从客户端请求中的身体 ID 推导权限。
宿主为库活动授权的固定调用身份为 `meridian_technique:caster`；这不是绕过玩家授权的通行证。

起手流程按以下顺序进行：

1. 校验 `CastRequest`。客户端不能上传费用、效果剂量或知识记录。
2. 按 `technique_start_<cast_id>` 查持久回执；相同请求返回原起手结果并标记 `replayed`，不同请求返回冲突。
3. 宿主结算时间并提供身体、双手与 `TechniqueHostFacts`。检查存活、精确功法版本、可信 `known`、冷却及旧曲线结束；
   有其他施放时必须存在合法承接窗口。重新绑定并按书级规则选手，没有可用手时拒绝。
4. 按每项 `QiCost.distribution` 扣除绑定经脉的内腔费用：`EACH` 每条经脉扣 `amount`，`EVEN` 在全部绑定经脉间平摊总 `amount`，`BY_BALANCE` 按各经脉可付余额比例分摊总 `amount`；释放实际扣除的真元，不能扣外壁、未开拓经脉或不符合 `matching` 的余额。
5. 生成一份 `BodyActivity`，包括 `accounts`、`released_qi`、`efforts`、`start_actions`、`add_modifiers`、`progress`。
   组织和器官占用取并集。经脉不因施放自动接管自然扩散；新增修正和扣费同一 revision 原子生效。
   承接时在同一活动中加入前式 `stop_actions`，原子替换动作，不先独立取消前式，也不提前其冷却。
6. 预检力量、完整做功区间与原子活动，再交给宿主提交。成功提交只增加一次身体 revision。
   AI 读候选时可先调 `TechniqueAvailability.workable` 做同一份做功预检，见[数据契约](Contracts.md)。

冷却从正常收势结束算；僵直打断、卸载、下线等提前终止从实际终止身体时刻算。
起手先保存计划冷却结束时间，终止活动再原子改写；迟到的正常收势仍以原收势边界计算。
所有费用起手一次付清（分段做功和连招段费到各自起点再付，见[数据契约](Contracts.md)），提前终止不退费；练招等级不改费用，纯步法的闪避返还只从下一次起手少付，见下文「练招事实」。
Framework 负责复核 `旧总量 = 新总量 + 释放`、余额、容量、功率、耐力和动作有效性。
库只构造计划，不负责把默认释放账户再转入某个世界区域。
`EVEN` 的每条经脉余额单独预检，任一不足就整笔拒绝；扣费后的不平衡由 Framework 的 `PassiveQiDiffusion` 自然回流，本库不再分配。

`advance(host)` 根据保存的身体时钟边界返回 `WARMUP`、`EFFECTIVE`、`RECOVERING`。
收势结束再提交一份活动，停止本次动作、清 `active_cast`，保留知识和冷却。
没有逐毫秒循环，也不会因查询阶段状态修改资源或执行世界变化。
需要效果意图时，宿主用 `advance(host, previousMillis)`；返回的 `AdvanceResult.effects` 是区间内到期的世界效果，
`recoveryCommit` 是收势或取消活动的可信终止回执。组织修正不走效果意图，而是在起手活动里随曲线提交。
`advancedMillis` 是该结果实际读取并调度到的身体时刻；成功分发后用它更新游标，不能另行 inspect 后猜测。
失败结果保留原 `previousMillis`，不能据此跳过效果。

`interruptByStagger(host, previousMillis)` 只由服务的僵直入口调用。起手窗口是半开区间 `[start, warmup_end)`，
只有该窗口内且声明可打断时停止。起手结束边界上的僵直不取消施放。
`service.interruptWarmup(entityUuid, castId)` 供服务端附属按观察到的施放身份中断起手，适用于免受击打断的功法。
返回 `true` 表示已经中断，结束事件原因为 `INTERRUPTED`，费用与冷却沿用提前终止规则。
施放已换、已离开起手或正在交付效果时返回 `false`。需要重试的宿主应重新观察当前起手。该入口不施加僵直。
`cancelOnUnload(host, previousMillis)`、`cancelOnDisconnect(host, previousMillis)` 清当前施放与动作，
不退任何费用，并重算冷却。三个提前结束入口都返回 `AdvanceResult`；若 `previousMillis` 已达到表现的
生效时刻，则同时返回对应 `PresentationAction.STOP`，一次性表现同样停止。
限制移速的施放还会返回 `UNLOCK`；重复清理必须幂等。
宿主必须在冻结、撤销访问权或销毁实体之前完成停止提交；失败须处理或重试。
多次查询到空施放返回 `IDLE`。

`TechniqueService.cast(entity, request)` 先解析唯一宿主，再调用现有状态机；无人认领返回 `NO_HOST`，多个认领抛出接线错误。
有会话时沿用其宿主的活动回执与实时快照，避免认领探测快照在推进前式后过期。
新 `cast_id` 起手前先推进并交付前式到期效果和待确认批次；未全部确认时拒绝替换，不扣后式费用。
承接活动把前式清理保存到后式 `predecessor_cleanup`，交付顺序是前式 STOP/UNLOCK，再后式 LOCK/START。
直接调用低层 `TechniqueCasting` 的宿主必须自行保证同样的前式交付、确认及清理顺序。
`known(entity)` 读取可信 `TechniqueProgress`，返回精确功法 ID 和目录名称。`learn(entity, technique)` 生成只含
`progress` 的 `BodyActivity`，使用身体 revision 原子提交；成功后发布 `KNOWN_CHANGED`，重复学会保持幂等。
Fabric 模组在 Framework 的 `/meridian` 注册点登记 `technique learn`，只允许权限 2；ID 可为书、卷或单式，指令写法见 [Framework 指令页](https://github.com/Kizunad/Kizuna-Meridian-Mod-Framework/wiki/Commands)。
ID 补全取当前服务器目录中的书、卷、式身份，去重排序，支持命名空间过滤。
`learn(entity, volumeId)` 先检查同书前置卷的全部精确式版本已学会，再以一次活动学会整卷，一次发布 `KNOWN_CHANGED`。
`learn(entity, bookId)` 将书内所有卷的精确式版本以一次活动原子学会；同次学习包含其同书前置卷，
提交失败不留下部分知识，成功只增加一次 revision、发布一次通知；重复学习保持幂等。
已有列表仍只存单式，不保存额外卷进度；单式 ID 命令继续选择最高版本，精确引用学习入口也保留。
每 tick 只推进已成功起手的实体，正常推进和收势共用一次 `advance`。
效果请求 ID 固定为 `technique_effect_<cast_id>_<effect_id>`，与事件游标和批次无关。
服务保留整份待确认结果，全部效果收到回执才更新到 `advancedMillis`。收势活动可能已经提交，效果暂时拒绝时
仍重试原批次，不重新读取空施放后丢掉意图；部分已成功的效果由回执去重。重复 `cast` 不重置现有游标。

`BlockedAttack` 由伤害宿主在确认盾、通用格挡或硬物阻挡后调用 `recordBlockedAttack` 写入攻击者身体。
宿主必须提供稳定事件 ID、可信来源和已经结清的身体时刻，不能用客户端时间或 `StrikeReport` 代替。
功法服务按攻击者 UUID 路由到其身体，回执按事件 ID 去重，版本冲突重试同一提交；承接成功时和活动提交一起清掉匹配事实。
卸载、断线、死亡和恢复清理由对应生命周期入口调用，避免旧事实跨会话存留。

`ConsumeHeldItemIntent` 只携带起手冻结的 `CONSUME_SELECTED_STACK` 策略和稳定效果身份。
宿主按 `selected_hand` 读取当前物品，执行整叠清空并以 `technique_effect_<cast_id>_<effect_id>` 持久去重。
耐久组件、附魔、无法破坏、物品耗尽和创造模式规则均由宿主按原版处理；Framework 不自行 shrink、扣耐久或修改库存。
同一效果的重试必须返回原执行回执，不能重复消费。

`REVISION_CONFLICT`、`TIME_REQUIRES_SETTLEMENT`、`PENDING_TIME_EVENT`、`ENVIRONMENT_UNAVAILABLE`、
`ENVIRONMENT_REVISION_CONFLICT` 和 `INTERNAL_ERROR` 保留会话供下一 tick 重试。
其他业务拒绝（包括目标消失返回的 `MODULE_UNAVAILABLE`）、`UNBOUND/BODY_NOT_FOUND` 或损坏状态
使会话转入终止，不再补发尚未成功的业务效果。身体取消和每项 STOP/UNLOCK 各自保存完成状态；
某项清理拒绝不能阻塞其他清理，任何拒绝码都保留到原宿主重新接受并返回成功。
`UNBOUND` 仅表示访问不可用，不能据此认定实体已销毁或释放清理责任。
清理意图在起手时按保存声明生成，包含可能尚未开始的表现及前式清理；宿主必须允许对未开始表现幂等 STOP。
身份、完整载荷及原计划收势时刻固定，取消时收到即执行，不按未来时刻再次排期。
全部外部清理和身体取消都成功后才移除会话。尚在清理的实体不能开始另一施放。

同一实体的交付不允许重入。效果回调中的取消、断线或僵直打断请求先排队，当前批次退出后再处理；
重复迁移合并，卸载与断线优先于伤害。回调内取消返回空结果表示已排队，不能解释为取消失败或没有会话。
再次排队留给下一 tick，避免同步递归；回调内 `tick` 不重入该实体，新施放暂时拒绝。

`ServerEntityEvents.ENTITY_UNLOAD` 回调里只登记实体和它这一刻的会话，取消留到本 tick 末尾做：
回调可能落在区块降级当中，那时读宿主会同步载区块。末尾只取消登记时的那份会话；同一 UUID
在这一 tick 里换上新实体（看完终末之诗重生、跨维度）又起了一式时，那一式、新实体的宿主路由和
阻挡事实都不动。玩家断线由
`ServerPlayConnectionEvents.DISCONNECT` 调用 `cancelOnDisconnect`，避免同次下线重复处理。
服务器停止前取消剩余施放；`shutdown()` 在清理仍被拒绝时明确报错并保留会话。
实体宿主必须让这些回调先于撤销身体访问执行，失败后继续提供取消和清理访问，已支付费用不退回。

所有状态保存在 `addon_progress["meridian_technique:state"]` 的 `TechniqueProgress`：

- `known`：精确功法版本、熟练度与累计经验、可信来源与学会身体时刻；管理命令是当前学会入口。
- `practice_bouts`、`step_refund_joules`、`active_cast.practice`、`last_cast.practice`：逐式练招的本场计次、步法返还和起手锁定的倍率，见[数据契约](Contracts.md)。
- `cooldowns`：功法 ID 到冷却结束身体毫秒；跨功法版本共用冷却。
- `curve_ends`：功法 ID 到已提交修正最晚到期毫秒；提前终止也保留完整曲线。
- `active_cast.pending_modifiers`：选择到时登记的已绑定曲线；起手只保存计划，登记和清除待办原子提交。
  提前终止丢弃尚未登记项，已经登记项仍自然到期。宿主预测未来能力时可把未到期的待登记曲线
  加入只读候选；实际做功与伤害只能使用已登记的身体修正。
- `active_cast`：原始请求、三段固定边界、动作身份、绑定、打断规则、选手、移动限速、冷却长度及表现声明；至多一份。
  同时保存 `clip_start_millis`、起手书级 `held_item_rules` 和直接前式 `predecessor_cleanup`，可跨重试稳定清理。
- `last_cast`：最近施放的精确式版本、cast ID、原定生效/收势结束边界和终止原因；仅正常结束可用于历史承接窗口。

损坏、类型不符、未来版本或超限进度拒绝，不按空进度覆盖。
快照和 Framework 回执必须一起保存/恢复；只恢复快照会丢失已结束施放的去重能力。
历史重试返回原起手结果，当前实际状态应另调 `advance` 检查。
同一 ID 的方向或目标变化也视为不同请求。
内容卸载后仍能解除已保存动作、停止已开始表现并移除限速；新状态保留清理所需声明。

效果游标、待确认结果及终止中的独立清理只保存在服务器内存，不跨重启恢复，
也不补发离线期间的冲量或表现。身体已收势而清理尚未成功时，进程崩溃可能丢失该内存清理，
本接口不提供跨身体存储和实体副作用的崩溃事务。
正常卸载、下线和停服会先取消当前施放；异常退出遗留的 `active_cast` 必须由宿主在恢复身体时、
重新对外认领之前，调用 `TechniqueService.recoverOnLoad(entityUuid, recoveryHost)` 清理。
`TechniqueRecoveryHost` 不依赖实体目录已认领：`snapshot()` 返回权威事实，`submitEffect` 先处理幂等的 STOP/UNLOCK，
`submitRecovery` 再将库生成的
`BodyCommand` 按类型交给 Framework 的 `handleActivity` 或 `handleAddonProgress`，保留原始请求 ID、
`expected_revision` 和失败码，并返回实际提交版本。调用与身体事件串行，恢复前由宿主结清时间。
存活身体通过活动同时清施放与动作；死体动作已被 Framework 清空，因此只通过可信进度入口清 `active_cast`，
同时清掉附行；死体上没有残留施放、只有附行时也会单独清，见[五行附行](#五行附行)。
成功后清除内存旧会话；任一清理效果或进度提交拒绝都不当作成功，可用原身份重试。
恢复只清理当前及已保存前式的 STOP/UNLOCK，不补发冲量、打击、劈门或 START；
保留知识、已付费用和曲线，并按恢复终止身体时刻重算冷却，不开放承接窗口。
只有正常 `FINISHED` 使用原定收势边界计算冷却；`CANCELLED/INTERRUPTED` 使用实际终止身体时刻，
即使恢复已晚于原定收势结束，存活身体与死体也遵循同一规则。
服务不枚举存档身体，不恢复旧施放或重建效果游标；损坏进度仍明确拒绝。

Human 宿主需要同步适配以下契约：

1. `TechniqueRecoveryHost` 新增必需方法
   `TechniqueHost.EffectCommit submitEffect(TechniqueHost.EffectSubmission submission)`，属于源码不兼容变更。
   默认 composite build 直接引用相邻 Technique 服务，旧恢复实现缺少此方法会编译失败，
   与 Damage §5 的先前报告一致。不能用空实现返回成功掩盖缺少实体清理。
2. 恢复适配器应在宿主对外认领前、死体清理时也可执行 STOP/UNLOCK，并按原 request ID、cast ID 和 effect ID
   幂等处理；内容冲突拒绝，成功返回原 request ID 的 `EffectCommit`，失败抛 `TechniqueErrors.HostRejected`。
   可由 `HumanTechniqueHost` 创建带实体上下文的恢复适配器，委托身体的 `snapshot/submitRecovery`，
   与正常效果路径共用执行器。恢复效果不能经当前 `exchange` 重新路由：未认领时它返回 `UNBOUND`，
   且 inspect 的死体恢复路径可能再次进入恢复。保留先清理效果、再提交进度、最后认领的顺序。
3. `HumanTechniqueHost` 的 BODY 回执必须提供同次采集的双手物品 ID、标签、显式
   `damageable/contains_items` 和主手侧；空手也需提供明确的空物品消息，否则新协议拒绝 inspect。
4. 正常实体效果路径还需执行移动 LOCK/UNLOCK、支持 BACKWARD，并让表现 START/PLAY_ONCE 使用
   `start_millis`、STOP 清理已启动表现。移动限速按 cast ID 管理并同步客户端，生命周期终止要移除限速，不能阻断冲量。
   开发依赖和 Fabric 本地产物也需同步更新；未执行的意图不能直接确认成功。
5. 新增 `weapon_strike`、`break_blocks` 和 `leg_strike` 的 oneof 分支，必须按下列规则执行后再确认；
   并按 cast 和 `dedup_group` 保存命中记录，接入末击耐久、Damage 手臂侧和双手做功、玩家破门权限。
   不能静默接受未执行的分支。

6b 收尾时只读可见 Human 工作区已有 `HumanTechniqueRecovery.submitEffect`，inspect 已调用双手采集，
效果执行器已分派移动限速、BACKWARD 和表现；`weapon_strike/break_blocks` 仍进入 `MODULE_UNAVAILABLE` 拒绝分支。
以上源码核对不等于集成验收，本轮没有修改或构建 Human；完整接线与实体执行由 Human 侧完成。

持物打击目录须显式填写 `dedup_group`，横扫两半圈同组，连门三刀分别一组。
目标 helper 的参数已由单个 `Set<String>` 改为当前 cast 的 `Map<String, Set<String>>`，键为组名；
宿主不得再用一份整 cast 的集合禁止跨组重击，也不能把不同组或不同 cast 的命中相互混用。
全部组的不同目标并集仍受 `cast_target_limit` 限制。去重组不替代稳定效果身份和回执，重试仍须幂等。

Framework 现有接口限制已记录，未修改依赖：

- 活动做功没有力量字段。本库提交前用 `TissueCapabilities.exert` 校验同一 revision 的力量和完整时段，
  提交时复核 revision；Framework 回执只携带功率/秒，不独立保留力量要求。
- Framework 没有全局标签目录或模板枚举；本库使用显式模板引用校验词汇。
- Framework 死亡会清动作并保留附属进度，但拒绝死体 `BodyActivity`。
  宿主优先在死亡前取消；身体已致死或恢复旧死体时，使用上述 `recoverOnLoad` 走可信进度清理。
  此入口不复活身体，也不补回死亡释放的资源。

字节适配的 `TechniqueHostRequest.expected_revision` 显式携带活动提交依据的版本，宿主必须在同一实体事件队列中复核。
`presentation` 通过 `effect` 交由宿主执行，开始时从 `start_millis` 播放；持续型在正常收势停止，
提前终止停止已开始的持续型及一次性表现。缺省倍率 1 的式在首 tick 下发起手效果；
`movement_speed_multiplier<1` 的式在起手活动成功后立即下发 LOCK、倍率及同刻效果，
收势、承接、打断、死亡、卸载、下线或恢复时 UNLOCK。两种效果保留原稳定身份。
宿主按 cast ID 派生属性 UUID，用 `MULTIPLY_TOTAL=(属性倍率-1)` 管理临时移速属性并同步客户端；
属性倍率玩家就是倍率，怪物是 √倍率（见上文僵直一节的 `TechniqueMovementSpeed`）。重复操作去重，移除不存在的修正无副作用。
倍率必须在 [0,1] 内，缺省为 1；0 表示站定，不拦冲量或跳跃。
玩家宿主在 LOCK 到 UNLOCK 之间拦原版输入：左键攻击实体、攻击方块与挥手包一律拦；右键（用物品、放方块、
与方块或实体交互）在 LOCK 的 `allow_use_while_casting=false` 时拦，为 true 时放行。Human 在同一处注册这几个回调。
本库只发意图，真实属性、动画和速度执行仍属宿主。
inspect 字节身体分支必须提供双手 ID/标签/显式耐久与装物状态、主手侧，以及着地、水中、攀爬、骑乘、滑翔和成对鞋事实，详见 [数据契约](Contracts.md)。
GameTest 覆盖表现 START/STOP 和冲量下发，正式源码不提供任何表现内容。

持物效果的宿主执行约定：

| 环节 | 宿主责任 |
|---|---|
| 时刻与回执 | `scheduled_millis` 保留原身体时刻；按传入顺序执行到期意图。以 request ID、cast ID、effect ID 和完整载荷持久去重，冲突拒绝；执行结果、回执和命中记录需原子记录，重试不能重复伤害、耐久或破门 |
| 清理时刻 | 提前终止或承接的 STOP/UNLOCK 可能带未来的原计划收势时刻，收到立即执行；该值用于稳定身份载荷，不能再次排期 |
| 固定手、当前物品 | 起手只固定逻辑手位；每击读取该手当前物品，重新按意图中的规则匹配类别、耐久和装物状态。空手或装着东西按落空，不退费；不自动换另一手 |
| 当前朝向 | 每击按当时视角加 `facing_offset` 取目标，左右用 `TechniqueStrikeSides.resolve` 换算（写了 `mirror_by_hand` 的式副手翻一次，惯用左手再翻一次，兵器长度也在这里加）；不把起手方向锁成打击朝向。同一施放里有钉住目标的一击或定距短移时，此后各击改用那一刻冻结的朝向 |
| 单体/扇形 | 单体先取视线距离内第一个生物，无命中则在 60° 后备锥取最近一个；扇形按距离、角度、朝向筛选，近到远取上限 |
| 敌我与去重 | 框架只排除自己、死亡、旁观者、视线外和标记盔甲架；敌我（含同队、原版同伴）全部由宿主谓词决定，框架不按 `isAlliedTo` 预筛。按 cast、`dedup_group` 保存命中集合，同组每目标一次、跨组可重击；全部组的不同目标并集不超 `cast_target_limit`。可复用 `TechniqueStrikeTargets.select`，成功执行后原子更新对应组与回执 |
| 伤害 | 当前物品主手攻击属性及按目标计算的伤害附魔，依书级类别取倍率或固定伤害，再乘本击倍率；不算暴击和原版攻击冷却。`injury_override` 优先于类别致伤，剂量交 Damage 做肌肉系数、护甲与做功 |
| 双手 | `can_two_hand` 且另一手空时乘 `two_hand_multiplier`（设计值 1.2），Damage 按两臂合计出力及基础功率比例分摊做功；另一手有物品时只用单臂。物理左右由 inspect 主手侧解释 |
| 破盾 | 仅 `break_shield=true` 时结合当前类别；斧类先破盾并使本击打入，使用 `shield_break_millis`（设计值 5000）；剑类本击仍被挡，随后用 `shield_cooldown_millis`（设计值 2000）冷却；无破盾类别不处理。类别放行时，打击上写了 `shield_interaction` 就按它选两种破法之一（`TechniqueShieldModes.mode`），没写按类别。只在目标正在格挡且来源算作正面时处理：正面判定与 26.2 原版 `LivingEntity.applyItemBlocking` 相同，取头部水平朝向与来源水平方向的夹角，不超过格挡物品的水平格挡角（盾为 90°，含正侧方）|
| 末击耐久 | 仅 `last_strike=true` 时结算一次，命中或挥空都算；基数乘当前物品书级耐久倍率。有耐久走原版耐久附魔、无法破坏和损坏，无耐久消耗一叠中的 1 个；创造玩家及生物不扣，只扣选定手 |
| 原版攻击/表现 | 施放时屏蔽原版左键攻击，右键按 `allow_use_while_casting` 屏蔽或放行，每击调用挥手，结束重置攻击冷却；动画、另一手覆盖层、物品耗尽及破门声效由宿主处理 |
| 劈门类别与范围 | 只有当前匹配类别 `can_break_doors=true` 才执行；按前方距离、宽度和任一方块标签选取，门上下两半合并为一扇，合计不超过 `maximum_doors` |
| 劈门权限 | 玩家检查 `world.mayInteract` 与服主总开关，出生点保护可阻止；生物检查 `mob_griefing`。两者统一通过 `world.destroyBlock(pos, true, actor)` 破坏并掉落，使用原版声音和粒子 |

腿击效果的宿主执行约定：

| 环节 | 宿主责任 |
|---|---|
| 起手条件 | 读取同次 inspect 的移动事实；未着地、水中、攀爬、骑乘或滑翔时拒绝 `NOT_GROUNDED`，不得扣费 |
| 目标与伤害 | 按 `StrikeFacing`、距离、形状、`LegSelection` 和当前朝向选目标；直接读取目录提供的 `damage_type_id`，不拼接固定命名空间；剂量使用 `base_damage + armor_damage × boot_armor` |
| 击退与盾 | 执行推开、横推、绊、踩落及大小；`knockback_when_blocked` 为真时即使盾挡住也执行击退；击退抗性由原版处理 |
| 去重与鞋 | 复用 `TechniqueStrikeTargets.select` 的同组去重和整式目标预算；仅 `last_strike=true` 结算一次鞋耐久，挥空也算，创造或无靴由宿主按事实处理 |
| 做功与冲量 | 每次腿击的 Damage 做功由宿主按腿与部位提交；施放费用中的训练做功已经记录，冲量位移不另记走路做功 |

肢击效果（`EffectIntent.limb_strike`）按腿击同一张表执行，另有几处不同：

- 出力肢由 `LimbStrike.leg` 或 `arm` 给出；出拳掌时剂量用意图里 `ArmRules.base_damage`，不读手持物品，也不加护甲项。
- 咬、顶撞（`LimbStrike.head`）的剂量用意图里 `HeadRules.base_damage`，不读手持物品，宿主不挥手。
- `LIFT` 击退给目标一个 `lift_speed` 的竖直速度，水平分量按 `knockback` 执行，可为 0。
- 拳掌没有鞋耐久结算；出腿的肢击照腿击结算。
- 目标筛选用 `TechniqueStrikeTargets.select(LimbStrike, …)`，去重和整式预算与腿击相同。
- 腿击意图可经 `TechniqueLimbStrikes.fromLeg` 换成肢击意图，交给同一个执行器。

宿主每次肢击结算完一个目标，可以调用 `service.reportStrike(new StrikeReport(castId, technique, caster, target,
outcome))` 报告结果，`castId` 和 `technique` 取自意图的 `cast_id` 与 `technique`，意图没带式就不报：`HIT` 造成了伤害，`BLOCKED` 被盾挡下，`CAUGHT` 被对方的接招接住；挥空不报告。
引用未登记功法时抛 `IllegalArgumentException`。`addStrikeListener`/`removeStrikeListener` 订阅这些报告，
监听器在服务端主线程同步调用，抛出的运行时异常被吞掉，不影响打击本身。

Fabric 的 `dev.kizuna.meridian.technique.fabric.world` 提供上述世界操作的共享实现，
由 Human、Threatening 等宿主主动调用；功法服务仍只交付意图，不自行操作世界。
`TechniqueWorldEffects` 接收权限策略、敌我判定和一次出手做功边界，避免两种宿主重复伤害与耐久逻辑。
兵器打击逐个伤到目标期间，`TechniqueStrikeScope.current(来源)` 给出这一击的打击意图（施放号、精确式、选定手、权威生效时刻）、出击当刻选定手上的物品副本，以及按结算先后排列的本击目标。只有本击自己的伤害来源能读到；附伤、反伤和调用返回之后读到的都是空。伤害附属和内容模组用它认出一击属于哪次施放的哪一拍，不要按伤害类型或时间去猜。
冲量声明了 `maximum_distance` 时，宿主算好方向后交给同一执行器的 `step(effect, direction)`，不要自己设速度；`SIDE` 方向用 `TechniqueWorldImpulses.side(朝向, 输入)` 取。量距离、冻结朝向、受阻取消打击和钉住目标都记在执行器的本次施放状态里，两种宿主共用。
玩家和生物共用方块破坏入口；出手类别按所选手判断，副手斧可直接劈门。
物品耐久仅在功法末击结算，方块破坏不额外磨损工具。
`TechniqueWorldImpulses` 分别替换水平推进和竖直跳跃分量，同刻 INPUT 与 UP 可按任意顺序组合；
宿主按效果身份去重，已成功效果重试不重新修改速度。

## 射击宿主接入

远程起手的物品观察、弹药事实与身体必须来自同一次 inspect；保留阶段 8 的移动和鞋事实。
公开预判先调用 `TechniqueHeldItems.find(rules, items, definition)`，有手位后再调用
`TechniqueBinder.bind(body, definition, selectedHand, heldItems.getMainHandSide())`。
相对手臂槽由内容列出左右组织 ID，库按持武器手和主手解剖侧过滤候选；费用预览不得另固定左右臂。
没有观察时不能假设有弹药；创造、无限或生物不耗箭也由宿主明确回传可射出事实。

起手成功后立即收到 `target_lock`，包含搜索距离。按 cast 保存目标 ID 或落点、位置和速度；
没有生物时按视线落点，后续目标消失也不能重新吸附另一个目标。
锁定先于同刻射击，重复回执须幂等；宿主在结束、取消和卸载时释放 cast 的锁定缓存。
普通 look/look_offset 仍使用撒放时朝向。偏航正值向右，mirror_by_hand 按起手 selected_hand 镜像；
左主手与副手不同，不能按实体的主手解剖侧决定扇面镜像。

每发 `launch_projectile` 下发起手手位、书级规则、原计划身体时刻、起手身体时刻与承接剪辑偏移。
宿主重新检查该手武器与弹药，执行原版箭/烟花创建、附魔、药箭、声音、弹药消耗与耐久；
中途弹药用尽仍确认效果但只空弦，不退费用、不扣耐久。不得消费或改写弩的原有装填组件。
拉弦系数按 draw_strength_arm 在撒放时查询，查询不产生做功；箭命中不能再走近战系数重复缩放。
物理求解、附魔和原版对象行为由 Human/生物宿主实现，本库只验证和转发参数。

汇聚先按 reference_shot_millis 对齐参考平射，扣除 clip_start_millis 后加 cast_started_millis，
再以参考时刻预计拉弦系数和 reference_speed_multiplier 估算飞行时间，加 arrival_delay_millis。
按锁定速度外推目标，逐 tick 积分求解；低于 minimum_elevation 或超过 fallback 的速度上限时用普通抛射。
曲线预测是只读查询，不能提前结算身体或另提交做功。射击时刻迟到也不能改变协议里的计划时刻。
数值、原版阻力/重力和解的误差验收由宿主记录；本库测试不冒充实体命中、附魔或弹道验收。

弓梢仍调用 `TechniqueWorldEffects.strike`；声明完整主副手 damage_type_id 时直接读对应注册表身份，
不使用构造器的默认伤害命名空间拼接。构造器与其他持物内容不变。
施放输入拦截继续使用已有 LOCK/UNLOCK 契约，行矢目录不放行原版右键。
分段做功仍缺 Framework 活动起始偏移；不能把多个未来拉弦段当成已经得到正确的区间校验。

## 兵器长度与辅助瞄准

**兵器长度**：持兵器的打击判定距离 = 目录里的 `weapon_strike.distance`（出手距离）+ 选定那只手上兵器的长度。

- 长度来自数据包 `data/<命名空间>/meridian_weapon_length/*.json`：
  `{"entries": [{"item": "#minecraft:swords", "length": 1.0}, {"item": "minecraft:trident", "length": 1.6}]}`，带 `#` 的是物品标签。
  - 物品 ID 优先于标签；一件物品命中多个标签取最长的；同一键在多个文件里取最长的。长度须在 (0, 4] 米。
  - 任何一份写错，整张表沿用上一张并报错。
- 本库自带 `meridian_technique:meridian_weapon_length/vanilla.json`：剑 1.0、斧 0.7、长矛 1.8、三叉戟 1.6、锤 0.6、锄 0.8、锹 0.7、镐 0.6。
- 空手和表外物品长度为 0；拳脚（`leg_strike`、`limb_strike`）不加长度。扇形角度、目标上限和 `pinned_drift` 都不变。
- 本库的打击执行器（`TechniqueWorldEffects.strike`）在每击开头按选定手的物品加长，之后的判定、建缠、泼金都用加长后的距离。
- 平砍（左键）也按同一个长度算：登记兵器时用 `TechniqueWeaponReach.swing(长度)` 写进原版的 `ATTACK_RANGE` 组件，枪矛用 `thrust(长度)`。
  - 玩家 = 空手 3 格 + 0.8 × 长度；枪矛贴身打不着（从眼前 2 格起才算），同原版矛。
  - NPC = 原版怪物空手的距离（从脚下中心量约 1.1 格）+ 0.8 × 长度，加的那一截和玩家一样，比玩家近。招式不分玩家和 NPC。
  - 组件在登记物品时就定了，数据包改长度表不会跟着改平砍；登记的一方要有用例核对两处的长度一致。
  - 本库不改原版物品的平砍距离。
- 宿主自己估距离时用：
  - `TechniqueWeaponLengths.of(stack)` 或 `extend(strike, stack)`；
  - 选式情境 `TechniqueSelector.Situation` 的 `weaponLengthMeters`：带兵器打击的式，`ai_hints.maximum_distance` 跟着加长；
  - 预报 `TechniqueForecasts.FirstHit.armed()`：为真时宿主按施放者手上的兵器补上长度。

**辅助瞄准（只给玩家）**：

- 一击按原规则没打到人时，把准星附近的一个合法目标吸过来，这一击就打它。
- 吸附范围比本击扇形宽 `aim_assist_extra_angle_degrees`（缺省 15°），比判定距离远 `aim_assist_extra_distance_meters`（缺省 0.75 米），写在 `config/meridian-technique-feel.toml`。
- 一击只吸一个；要看得见（视线检查）；施放时选中的目标（效果的 `target_id`）在范围里就打它，没有就取离准星最近的。
- 「钉住目标」的打击照旧按钉住的人打，不吸。
- 偏好按玩家记在服务端，缺省开：`TechniqueAimAssist.prefer(玩家 UUID, ON/OFF)`；也可用 `/meridian technique aim_assist on|off`。
  - 关掉以后和不加辅助完全一样。
  - 断线后回到缺省。客户端的偏好记在 `config/meridian-technique-feel.toml` 的 `aim_assist`（缺省开），
    `TechniqueAimAssistClient` 在进世界时和设置页保存时经 `meridian_technique:aim_assist`（`TechniqueAimAssistNetworking`，
    只有一个布尔）发给服务端，服务端只改发包那个人自己的偏好。中央设置的功法手感页有这个开关。
- 这份文件客户端、服务端都读。客户端保存（设置页、`/meridian combat feel`）只改自己那几项的行，输入缓冲、辅助瞄准放宽数值和注释原样留着；
  原来整份重写，单机里每保存一次就把服务端那几项冲回默认。
- NPC 不吸附。
- 拳脚的式由宿主自己选目标，按原规则没打到人时调用 `TechniqueAimAssist.pick(actor, zone, eligible)`，人体附属的拳脚已接。

## 长身子

身子比碰撞箱长得多的生物实现 `LongBodied`，实体的位置和碰撞箱只管头，`longBody()` 给出这一刻整条身子的 `BodyPose`。
进出世界时自动登记，不用宿主管。登记以后：

- 按箱子找实体时，身子伸进箱子就找得到，和末影龙的分段一样；`hasEntities` 不管这个。
- 式的选人、辅助瞄准、跃步撞人、准星、弹丸、服务端核对出手距离，都按离出手的人最近的一段算。
- 视线也看最近的那一段，头在土里不影响。
- 挪一步不算闪开。
- 人和别的生物能站在背上：缓的地方踩得住，陡的侧面滑下去，挡在身前的把人推开。身子动时背上的人跟着走，要另给 `longBodyBefore()`（上一刻的位置）。
- 头离得再远，身子在跟前就看得见、打得中、站得上：发给谁、画不画都按最近那段身子算，客户端没有头所在的区块也照样走时间。
- 身子一百六十格内有人时，头所在的区块不会停；头和身子都没加载时不会自己冒出来，由宿主（比如建木的存档）去叫。

画面由宿主的渲染器画：整条身子一次交出，各节自己筛镜头、按各节所在处取光。客户端刚看见它时没有以前的路，
宿主要把 `BodyTrail.points()` 随实体一起发过去，用 `BodyTrail.restore` 还原。

`server` 模块的 `longbody` 包不引用 Minecraft：`BodyTrail` 记头走过的路，`BodyPlan` 写每节多长多粗、算哪个部位，
`BodyPose` 答最近一点、和线求交、和箱子相碰、脚下站不站得住，`BodySteering` 限制头能拐多急。画面和部位要用同一份路。
打中哪一节就伤哪一节的部位（`LongBodied` 就是 `PartHitTarget`）：弹丸按飞行的线，近身按视线，线没碰到身子和爆炸这类按最近的一节。
部位名填伤害附属里按身体模板登记的瞄准组名；式上写的落点对它不起作用。

## 声音

声音不经宿主效果接口，Human、Threatening 等宿主不需要改动：

- `CASTER`：`TechniqueService` 分发到期效果时，把 `sound` 意图交给声音监听者（`addSoundListener`），
  不提交给宿主。Fabric 层 `TechniqueSounds` 在服务器启动时注册监听，按实体 UUID 找到施放者，
  在其位置调用 `world.playSeededSound(null, pos, event, source, volume, pitch, seed)`，`source` 按施放者取，见下。
  同一施放的批次重试按效果身份去重，不会重复播放。
- `TARGET`：随 `weapon_strike` 意图的 `hit_sounds` 下发。`TechniqueWorldEffects` 对 `hurt` 返回 true 的每个目标
  在其位置播放；宿主照常调用共享打击实现即可。
- 跃步起跳：`TechniqueLeaps` 在服务端付费成功、施加初速度后播放 `takeoff_sound`；客户端预测不播，
  施放者本人只听到服务端下发的一次。落地仍是原版方块脚步声，类别同样按施放者取。
- 打断、取消、卸载后不再分发后续效果，之后的声音自然不播。
- 声音类别按施放者取，`TARGET` 声音也跟施放者而不跟目标：玩家为 `PLAYERS`；其他实体实现原版 `Enemy`
  接口的为 `HOSTILE`，否则为 `NEUTRAL`。玩家可在客户端音量设置里分别调这三类。
  这里不读 `Entity.getSoundSource()`：原版杀手兔等个别生物自报 `HOSTILE` 但不是 `Enemy`，按本规则归 `NEUTRAL`。
- 原版按距离与音量衰减；本库不另设距离上限。

## 五行附行

附行经普通活动入口写进身体进度，不发效果意图，Human、Threatening 等宿主不需要改动。
数据规则见[契约](Contracts.md#五行附行)。

**伤害附属怎么用。** 可附伤的命中真的打进去以后，伤害附属按下面的顺序做：

1. 检视主人身体，目标有身体时也检视目标身体。
2. 剂量取主击过肌肉、未过护甲的原版伤害，调 `TechniqueInfusions.strike(owner, target, doseHp)`。
3. 拿到 `InfusionStrike`，就自己打出本行伤害、做原版附带、在目标位置播命中声。

下面这些都归伤害附属，本库不管：

- 判定哪些伤害能带附伤；
- 找附行的主人，比如召唤物按主人查；
- 附伤落在哪个部位，原版 HP 怎么换成身体 HP；
- 原版附带的具体做法。

本库不依赖伤害附属，依赖方向和僵直一样：伤害附属调用本库。

**剩余时长查询。** `TechniqueService.infusionRemainingMillis(entityUuid)` 经宿主目录 inspect 一次，返回附行还剩多少毫秒。
宿主不认领、拒绝查询都返回 0。生物 AI 可以用它决定什么时候重放附行。

**死亡。**

- 玩家：Human 在原版死亡前调用 `beforeDeath`（`cancelOnUnload` 加 `recoverOnLoad`），重生前对死体再调一次 `recoverOnLoad`。
  身体死了时，附行随死体恢复清掉，重生后没有附行。
- 原版死亡、但修炼身体没有死时（虚空、`/kill` 这类不经身体伤害的死亡），身体不是死体，恢复不清附行。
  附行保留到自然到期，最长是一条曲线的长度，例如五脏诀中卷的 18 s。
- 生物：死了实体就移除，不用处理。

## 数据驱动状态与跃步

初始化目录的 `status_benefit` 在注册表冻结前创建原版有益 `MobEffect`，因此原版 `/effect give`
和补全均可使用内容身份。效果固定 ambient、无粒子、显示内容图标；重复施放只刷新同一状态，不叠加。
宿主调用 `TechniqueStatusBenefits.apply`，不在人体或类人里硬编码具体功法 ID。

`LeapProfile` 指定每次做功、直线预算、升降上限、吸附半径、起跳速度与飞行 tick 范围、落地间隔、动画身份与 AI 门槛。
准星命中点先夹到升降上限，再沿起点方向缩进 `maximum_path` 球内；候选在同一球内扫描，先吸附准星邻域，
再沿视线带搜索脚下一格以外的顶面，都没有时落向投影后的准星并标记回退。
飞行 tick 为 `round(直线长度 / (launch_speed / 20))` 夹到最短与最长之间；离散弧顶低于两端较高者 0.5 格时
每次加 2 tick 直到满足或到上限（`TechniqueLeap.flightTicks`/`apex`），再反解初速度。
玩家按键先补发一次原版位置与视线包，再发送有界 Protobuf `LeapMotion.REQUEST`；服务端按同一起点和准星求解。
客户端使用同一纯求解器预测：START 回执的起点差 ≤0.05 格且初速度差 ≤0.02 格/tick 时只采用权威落点高度，
否则从权威起点重放本地已飞的 tick；飞行期间客户端位置不能覆盖权威轨迹。
服务端每推进一次玩家飞行就同步原版移动包的比较基准，落地后的首个移动包不会按空中旧位置判为 moved wrongly 而触发传送。
落地不发传送包：FINISH 回执带服务端落点与 `ready_tick`，客户端本地落点差 ≤0.25 格时不移动（原版移动包让服务端跟随），
超过才按差值纠正；落地间隔以服务端世界时间为准，客户端预测起跳后到收到 FINISH 前不再预测下一跳，间隔内不发包。
服务端变慢时客户端的世界时间会超前，站在地上只差落地间隔的请求由服务端挂起到 `ready_tick` 再起跳，
挂起期间位置与视线包都不采纳，起点和准星与客户端预测时一致，不回拉也不提前缩短间隔。
位移走原版碰撞，落地声取脚下方块，额外跌落仍调用原版摔伤和 Damage 身体链。

每次跃步通过 `TechniqueService.submitLeap` 重新解析身体宿主、检查组织槽位并提交 Framework 做功活动，
返回实际提交的组织做功或拒绝原因（`NO_HOST`、`ACTIVE_CAST`、`NO_BINDING` 或组织能力拒绝名）；`exertLeap` 只返回是否接受，
不扣真元、不改学会记录、不中断既有施放。命令给予的状态不要求学会功法或开脉，身体组织能力仍需满足。
动画通过 `presentLeap` 进入已有宿主 PA 接线，起跳 START、落地 STOP；客户端落点线框不生成粒子。
原版生物目标驱动同一求解器，AI 最小距离和决策间隔来自目录。
单体视线命中以碰撞盒交点计算距离；没有视线命中时，后备锥及扇区按实体位置计算距离。
纯服务测试验证意图、时序、预算与回执；共享工具及真实宿主 GameTest 验证实际世界变化。
跨伤害和持久化的原子边界必须由具体宿主设计；不能仅把请求 ID 存在本库内存会话里。

## 组织能力状态

`TechniqueStatusBenefits` 只注册原版状态与不可变目录关联，`TechniqueTissueEffects` 适配实体生命周期，
`TechniqueStatusTissues` 负责纯 Java 绑定、修正计划和归属校验。身体修改仍由现有宿主提交到
Framework 的 `handleActivity`；内容包只维护 `status_benefit.tissue`、语言和 `textures/mob_effect/`。

功法库客户端用 `TechniqueEffectTooltips.lines(MobEffectInstance)` 提供组织状态的灰字说明，
不包含效果名；非组织状态返回空列表。Meridian UI 客户端通过
`StatusNotes.register(TechniqueEffectTooltips::lines)` 将说明接到统一状态图标的名字和时间下面，
功法库正式源码不依赖界面框架。内容包为每条修正写部位语言
`effect.<namespace>.<状态路径>.<slot_id>`，例如「两臂」。
写法和总时长的取法见[数据契约](Contracts.md#状态提示)。

`activeLeap` 明确筛选跃步能力，旧 `active` 是兼容宿主与 AI 的同义入口，不能把组织状态当轻身。
输入、预测、飞行和 AI 都只消费跃步配置，状态的注册顺序及原版添加顺序不改变结果。

同种重新施放从曲线起点重启、零级且不叠加。普通命令先执行原版实例合并，只有实际接受的新时长/等级
才重启曲线；显示参数更新或被拒绝的短覆盖不重建能力。高 amplifier 不增加倍率，隐藏等级链保留原版语义。
有限命令时长把完整曲线等比例映射到该次总时长，超过 Framework 单条上限时仅在窗口边界续接剩余段。
无限命令在接受时规范为目录有限时长，不逐 tick 改写原版实例。
直接命令不要求学会、境界、开脉或支付费用，只绑定有效身体上的相应组织；无身体实体不产生能力。

自然到期、牛奶、命令清除和死亡撤销实际存在的自有修正，已经自然到期的 ID 为幂等空操作。
刷新用新修正 ID，在同笔活动撤销旧组并加入新组；容量、版本等拒绝不会先发布图标或留下两组修正。
普通功法活动的禁止提前移除规则保留，受限状态活动只能含 `add_modifiers/remove_modifiers`，
协议拒绝任何旧 `cast/` 身份；持久归属还必须匹配状态身份及身体身份。

原版效果实例是剩余时间的唯一来源。实体存档额外保存 Protobuf `TissueBenefitLeases`，
只记录状态 ID、身体 ID、总 tick 和拥有的修正 ID；不记录另一个到期时钟。
正常卸载/断线/停服先撤下曲线，加载后按保存总时长与原版剩余时长恢复相位，不重新扣费、补起手或加满时长。
正常维度切换保留剩余效果，死亡清理归属，复活不沿用旧组织。
生命周期操作在服务端身体事件线程串行执行，常规 tick 只检查是否需要加载对账或长曲线续接。

## 可信施放准入

目录可为单式声明 `learn_requires_open_meridians`。学习提交以同一身体快照核对该式的 `minimum_realm` 和全部 `require_opened` 经脉槽。读卷、整书、单式与精确版本共用此检查，通过后一次写入各式。学习不扣真元，起手另查费用、所持兵器和完整绑定。

宿主可在 `SERVICE_STARTED` 回调中通过 `TechniqueService.addCastGuard(BiPredicate<UUID, CastRequest>)`
登记施放准入。所有 `cast` 在读取或修改身体前依次检查；任一返回 false，回执为 Framework `ACCESS_DENIED`，
并沿同一施放观察者发布。已支付施放的推进、费用、冷却和结束流程保持既有语义。
准入仅属于可信服务端装配，不能由客户端注册。Human 受控会话只在一次同步代发调用内放行该请求对象，
不能以相同 cast ID 或另一份请求复制品绕过主动施放拒绝。

## 客户端视野不随自家移速修正缩放

原版按移速属性缩放视野。功法限速、定身、点穴、冰冻、练功站桩把移速压到 0 时，视野会猛缩，结束时再弹回。
本库客户端在算视野时去掉命名空间为 `meridian` 或以 `meridian_` 开头的移速修正，其余修正照原版公式重算；
没有这类修正时直接用原版值。原版疾跑、速度与缓慢药水的修正在 `minecraft` 命名空间下，视野变化照旧。
附属给玩家加移速修正时，修正身份用自己的 `meridian_*` 命名空间即可，不必另行接线；
直接给玩家挂原版缓慢等药水效果的，视野仍按原版收窄。

## 调试入口

调试用途，不进正式玩法。以下两个登记点只在服务端回调，由调试附属在初始化时登记一次；权限检查留在调试命令层。

- `TechniqueFabric.CAST_OBSERVED`：每次 `cast` 返回前回调 `(entityUuid, outcome)`，
  覆盖成功起手、无宿主、冷却、僵直等全部返回路径，载荷就是返回给施放方的同一份回执。
  它转发服务实例上的 `TechniqueService.addCastListener`，服务随服务器启停重建，事件不随之失效。
- `TechniqueLeaps.addLeapListener`/`removeLeapListener`：服务端每次付费起跳回调一次 `LeapAttempt`，
  带实体、落点（含 `SUPPORTED`/`FALLBACK`）、结果和 `LeapExertion`。成功为 `LEAP` 并带实际提交的各组织做功，
  被拒为 `ORDINARY` 并带拒绝原因；落地间隔内的 `WAIT` 与客户端预测不回调。

监听器抛出的运行时异常被吞掉（跃步另记一条警告），不改变回执、做功或飞行。

### 吐纳运功

目录的 `maintained_breathing` 声明 `effect_id`、`color_rgb`、`qi_per_second` 和两个呼吸因子。
目录须在两端注册表冻结前提供。起式使用有限的起手时长，生效段和收势段均为零。
玩家宿主在正常起式完结后将施放身份、冻结的目录值和身体付讫毫秒记入
`meridian_technique:breathing_practice`，并挂上原版无限图标。另一式可随即使用前台。
维持时按全身内腔的实际体积分摊费用，允许未开脉。已付时间、撤效和向环境释放的元随身体活动提交。
外部清图标通过 `TechniqueBreathingStatuses.REMOVED` 通知身体宿主按当刻收功。

### 兵器牵制

目录在起手末声明 `weapon_bind`，在有效段末声明带 `release_bound_arm` 的单体末击。两端分别登记状态，持续时间与有效段相同。中间的每个 `bound_arm_cut` 在目录指定的时刻以自己的倍率割同一条前臂，继承末击的伤害身份和护甲规则。一旦解除，余下小割失效。打击后紧跟的同刻 TARGET 声音和 `hit_particle_id` 在目标实际受伤处播放。

`TechniqueWorldItems.inspect` 返回两手实物与当前受缚手位 `bound_hand`。持物选手和固定出手侧的拳掌预检共用该事实。传送越界、换剑、取消、死亡、卸载和驱散会释放双方；自然抽回才写入施放者身体的施放身份及时刻。后式可声明 `after_bind_release_millis`，使实际承接与时间轴提示都取真实抽回窗口和普通收势窗口的交集。

### 占手来源

别的附属让一只手腾不出来（例如吊在吊臂带里）时，初始化期登记一次：

```java
TechniqueWeaponBinds.registerHeldHand(id, (entity, hand) -> /* 这只手此刻占着吗 */);
```

- 没有兵器牵制时，`bound_hand` 取自这里；任一来源说占着就算占着。
- 被占的手不能选作出手侧，挥手、普攻和拉弓一起拦下，另一只手照常。
- 来源只在服务端逻辑线程上被问；同一 `id` 重复登记抛 `IllegalStateException`。
- `bound_hand` 只装得下一只手，两只都占着时报主手，登记方不要让一个人两只手都占着。

## 练招事实

经验只认服务端结算出来的事实。宿主不判断能不能入账，只在结算点把事实交回功法服务，裁定、去重和计次都在功法库：

- **兵器打击**：`TechniqueWorldEffects` 对每个目标调过 `hurtServer` 后，受了伤报 `StrikeReport(HIT)`，没受伤而举盾挡着报 `BLOCKED`。
  空挥不报。被守式整个接住、伤害为零时由伤害宿主另报。
- **拳脚**：肢击执行器照旧按打中、盾挡报 `StrikeReport`；`reportStrike` 收到 `HIT`、`CAUGHT` 时自动转成练招事实。
- **守式**：伤害宿主在受伤结算成功后，若这一击带剂量、由某次守式接住且守参数确有减免，
  对守方那次施放报 `GUARD_PREVENTED`；这一击若在兵器打击作用域内（`TechniqueStrikeScope.current(source)`），
  再对打出这一击的施放报 `STRIKE_CAUGHT`。人体宿主用 `HumanPracticeFacts` 订阅伤害附属的受伤观察，玩家和生人共用。
- **步法**：实体宿主执行冲量之前调 `TechniqueDodges.stepped(actor, effect)`，只登记开放练级的纯步法，记下起点和服务器刻。
  兵器执行器和肢击执行器每一击选完目标后调 `TechniqueDodges.resolve`：闪避者须是出击者的合法敌手，
  起步不早于对方这次起手（按 `CastObserved` 记的起手刻）、在起步后两秒内；`wouldHit` 判他站在起点会被这一击选上、
  站在现位不会，并且他不在这一击实际够得着的人里。兵器打击的 `wouldHit` 与选人同一套规则
  （`TechniqueWorldTargets.wouldStrike`）：视线看挪过去的眼睛；单体击射线被方块截断，射线上更近的合法目标先挨打，
  射线上没人才退回后备扇区。钉击（`pinned_drift`）只选钉住的那一个人，且他离钉住处水平不超过漂移：
  钉住的人起步时还在漂移以内、现在挪出了漂移或扇区，算躲开（这是钉击设计里的躲法）；扇区里的旁人站哪儿都选不上，
  不算。兵器执行器用 `TechniqueWorldTargets.dodgeRule` 取这套规则。肢击执行器的 `wouldHit` 也须按它自己的选人规则判。

事实都经 `recordPractice` 排队，下一次服务 `tick()` 才写身体；宿主可以在受伤结算或打击执行中直接调用。

## 命中挂状态的宿主接线

兵器打击由 `TechniqueWorldEffects` 在命中处直接挂，宿主不用另写。自己结算肢击的宿主在目标真正受伤后调
`TechniqueAfflictions.strike(TechniqueAfflictions.hit(actor, target, strike.getTargetStatusesList(), effect, hitHp))`，
`hitHp` 是这一下打进的原版 HP，内伤按它定档。伤害宿主每次结算出打中部位时调 `TechniqueAfflictions.recordHitPart(target, partId)`；人体附属的伤害观察方已经接上，内伤按它分胸肺、腹中。
执行 `status_benefit` 意图的宿主调三参 `TechniqueStatusBenefits.apply(entity, benefit, bodyScale(effect))`，引用和通用状态都走叠层规则。
类人大脑在 `TechniqueAfflictions.immobilized` 为真时不决策、不导航。医疗类附属读条读满后调 `cure(target, stack)`，物品扣不扣由它自己定。
