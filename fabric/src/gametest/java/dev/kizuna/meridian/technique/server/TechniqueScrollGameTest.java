package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.TechniqueLearned;
import dev.kizuna.meridian.technique.fabric.TechniqueScrollItem;
import dev.kizuna.meridian.technique.fabric.TechniqueScrollItems;
import dev.kizuna.meridian.technique.fabric.TechniqueScrollNetworking;
import dev.kizuna.meridian.technique.fabric.testing.RecordingConnection;
import dev.kizuna.meridian.technique.fabric.testing.TestPlayers;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.KeybindContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.GameType;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static dev.kizuna.meridian.technique.server.Fixtures.Shape;
import static dev.kizuna.meridian.technique.server.Fixtures.body;
import static dev.kizuna.meridian.technique.server.Fixtures.withProgress;
import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/** 真实服务端玩家通过原版物品交互入口学习清单卷轴。 */
public final class TechniqueScrollGameTest {
    private static final String BASIC = "sample_scrolls:basic";
    private static final String ADVANCED = "sample_scrolls:advanced";
    private static final int INITIAL_COUNT = 2;
    private static final int BOTH_VOLUMES_KNOWN = 2;
    private static final PermissionSet LEARN_PERMISSION = LevelBasedPermissionSet.GAMEMASTER;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void registeredScrollKeepsReadableNamesAndCatalogDetails(GameTestHelper context) {
        // 正式注册卷轴携带完整定义，客户端读数不再依赖 ID 或单独硬编码数值。
        var item = TechniqueScrollItems.scrolls().get(Identifier.parse(BASIC + "_scroll"));
        var scroll = item.scroll();
        context.assertTrue(!scroll.displayName().contains(":"), "卷标题暴露资源 ID");
        for (var technique : scroll.techniques()) {
            context.assertTrue(!technique.fallbackName().contains(":"), "式名回退暴露资源 ID");
            context.assertTrue(technique.definition().getId().equals(technique.reference().getId()),
                    "阅读数据丢失正式目录定义");
            context.assertTrue(!TechniqueScrollText.details(technique.definition()).isEmpty(), "阅读数值为空");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void learnCommandCompletesBooksVolumesAndTechniquesAndExecutesBook(GameTestHelper context) {
        // 真实命令树补全的书、卷和式都来自目录，书级选项可直接执行。
        Prepared prepared = prepare(context, GameType.CREATIVE);
        var player = prepared.player();
        var source = player.createCommandSourceStack().withPermission(LEARN_PERMISSION);
        var host = prepared.host();
        var dispatcher = player.level().getServer().getCommands().getDispatcher();
        String prefix = "meridian technique learn @s sample_scrolls:";
        try {
            var suggestions = dispatcher.getCompletionSuggestions(dispatcher.parse(prefix, source)).join()
                    .getList()
                    .stream()
                    .map(suggestion -> suggestion.getText())
                    .collect(Collectors.toSet());
            context.assertTrue(suggestions.equals(Set.of("sample_scrolls:book", BASIC, ADVANCED,
                    "sample_scrolls:first", "sample_scrolls:second")), "学习命令缺少书、卷或式补全");
            long revision = host.current().revision();
            context.assertTrue(GameTestCommands.run(source,
                    "meridian technique learn @s sample_scrolls:book") == 1, "补全的书 ID 不能执行");
            context.assertTrue(TechniqueFabric.service().known(player.getUUID()).size()
                    == BOTH_VOLUMES_KNOWN + GuardTechniqueFixtures.INNATE_COUNT,
                    "整书学习遗漏书内功法");
            context.assertTrue(host.current().revision() == revision + 1, "整书没有一次提交");
        } finally {
            release(player);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void survivalLearnsAndConsumesOnceThenRejectsDuplicate(GameTestHelper context) {
        // 成功提交知识后才消耗一个，重复使用不改变身体版本或物品数量。
        Prepared prepared = prepare(context, GameType.SURVIVAL);
        ServerPlayer player = prepared.player();
        ItemStack stack = scroll(BASIC);
        try {
            context.assertTrue(consumed(use(player, stack)), "生存玩家未成功使用卷轴");
            context.assertTrue(stack.getCount() == INITIAL_COUNT - 1, "生存学习没有只消耗一个卷轴");
            context.assertTrue(TechniqueFabric.service().known(player.getUUID()).size()
                    == 1 + GuardTechniqueFixtures.INNATE_COUNT,
                    "卷轴未写入可信已学记录");
            long revision = prepared.host().current().revision();
            context.assertTrue(use(player, stack) == InteractionResult.FAIL, "重复学习没有拒绝");
            context.assertTrue(stack.getCount() == INITIAL_COUNT - 1, "重复学习消耗了卷轴");
            context.assertTrue(prepared.host().current().revision() == revision, "重复学习写入了身体");
        } finally {
            release(player);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void readingAScrollHandsOverTheVeryCopyThatWasRead(GameTestHelper context) {
        // 学会才报一次，交出的那一份带着原来的组件；重复使用没学成，不再报。
        Prepared prepared = prepare(context, GameType.SURVIVAL);
        ServerPlayer player = prepared.player();
        List<ItemStack> read = new ArrayList<>();
        TechniqueScrollItem.READ.register((reader, copy) -> {
            if (reader == player) {
                read.add(copy);
            }
        });
        ItemStack stack = scroll(BASIC);
        stack.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, Component.literal("抄本"));
        try {
            context.assertTrue(consumed(use(player, stack)), "没学会这一卷");
            use(player, stack);
            context.assertTrue(read.size() == 1, "读卷事件次数 " + read.size());
            context.assertTrue(read.getFirst().getCount() == 1
                    && read.getFirst().getHoverName().getString().equals("抄本"), "交出的不是读掉的那一份");
        } finally {
            release(player);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void scrollTooltipTellsHowToLearn(GameTestHelper context) {
        // 物品提示最后一行写怎么学、学了卷轴会不会没。
        List<Component> lines = tooltip(scroll(BASIC));
        context.assertTrue(translationKey(lines.getLast()).equals("tooltip.meridian_technique.scroll.learn"),
                "卷轴提示没有写怎么学：" + lines);
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void scrollTooltipShowsTechniqueAndBookNotes(GameTestHelper context) {
        // 测试语言文件给第一式和整本书各配了一句补充说明：式的接在那一式后面，书的单独一行。
        List<Component> lines = tooltip(scroll(BASIC));
        boolean techniqueNote = lines.getFirst().getSiblings().stream()
                .anyMatch(part -> translationKey(part).equals("technique.sample_scrolls.first.note"));
        context.assertTrue(techniqueNote, "式的补充说明没有接在式后面：" + lines.getFirst());
        long bookNotes = lines.stream()
                .filter(line -> translationKey(line).equals("book.sample_scrolls.book.note"))
                .count();
        context.assertTrue(bookNotes == 1, "整本书的补充说明没有单独一行：" + lines);
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void scrollTooltipShowsTheVolumeNoteOnlyOnThatVolume(GameTestHelper context) {
        // 测试语言文件只给第一卷配了一句卷的补充说明：第一卷的卷轴单独一行，另一卷的卷轴没有。
        String key = "volume.sample_scrolls.basic.note";
        long onBasic = tooltip(scroll(BASIC)).stream().filter(line -> translationKey(line).equals(key)).count();
        long onAdvanced = tooltip(scroll(ADVANCED)).stream().filter(line -> translationKey(line).equals(key)).count();
        context.assertTrue(onBasic == 1, "这一卷的补充说明没有单独一行");
        context.assertTrue(onAdvanced == 0, "别的卷不该带上这一卷的补充说明");
        context.succeed();
    }

    private static List<Component> tooltip(ItemStack stack) {
        // 与客户端悬停时走同一个物品入口。
        List<Component> lines = new ArrayList<>();
        stack.getItem().appendHoverText(stack, Item.TooltipContext.EMPTY, TooltipDisplay.DEFAULT, lines::add,
                TooltipFlag.NORMAL);
        return lines;
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void firstLearnedVolumeExplainsSlotsOnce(GameTestHelper context) {
        // 学会第一卷时聊天里讲怎么放槽位、怎么进架势，两个键名按玩家的按键绑定显示；学第二卷不再讲。
        ServerPlayer player = TestPlayers.detached(context.getLevel(), "scroll_help");
        var connection = new RecordingConnection(List.of());
        TestPlayers.logIn(player, connection);
        player.setGameMode(GameType.SURVIVAL);
        TechniqueGameTestHost.bind(player.getUUID(),
                new MemoryHost(withProgress(body(Shape.TENDRIL), TechniqueState.empty())));
        try {
            context.assertTrue(consumed(use(player, scroll(BASIC))), "没学会第一卷");
            List<Component> first = slotHelps(connection);
            context.assertTrue(first.size() == 1, "学会第一卷没有恰好讲一次槽位和架势：" + first.size());
            List<String> keys = Stream.of(((TranslatableContents) first.getFirst().getContents()).getArgs())
                    .map(argument -> ((KeybindContents) ((Component) argument).getContents()).getName())
                    .toList();
            context.assertTrue(keys.equals(List.of("key.kizuna_inventory_ui.workspace", "key.meridian_combat.stance")),
                    "键名不是按键绑定：" + keys);
            context.assertTrue(consumed(use(player, scroll(ADVANCED))), "没学会第二卷");
            context.assertTrue(slotHelps(connection).size() == 1, "学第二卷又讲了一遍");
        } finally {
            connection.disconnectFromClient();
            TechniqueGameTestHost.unbind(player.getUUID());
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void originGrantedVolumeExplainsSlotsOnceAndAnnounces(GameTestHelper context) {
        // 走查 D8：出身授卷不经卷轴，也要走同一个收尾：讲一次槽位、推研习横幅；之后读卷轴学别的卷不再讲。
        ServerPlayer player = TestPlayers.detached(context.getLevel(), "granted_help");
        var connection = new RecordingConnection(List.of(TechniqueScrollNetworking.LEARNED.id()));
        TestPlayers.logIn(player, connection);
        player.setGameMode(GameType.SURVIVAL);
        TechniqueGameTestHost.bind(player.getUUID(),
                new MemoryHost(withProgress(body(Shape.TENDRIL), TechniqueState.empty())));
        try {
            TechniqueFabric.service().learn(player.getUUID(), BASIC);
            TechniqueLearned.announce(player, BASIC);
            context.assertTrue(slotHelps(connection).size() == 1, "出身授卷没有讲槽位");
            context.assertTrue(player.entityTags().contains(TechniqueLearned.SLOT_HELP_TAG), "讲过以后没记在玩家身上");
            long banners = connection.packets().stream()
                    .filter(packet -> packet instanceof net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket custom
                            && custom.payload() instanceof TechniqueScrollNetworking.Learned learned
                            && learned.volume().toString().equals(BASIC))
                    .count();
            context.assertTrue(banners == 1, "出身授卷没有推研习横幅：" + banners);
            context.assertTrue(consumed(use(player, scroll(ADVANCED))), "没学会第二卷");
            context.assertTrue(slotHelps(connection).size() == 1, "读卷学第二卷又讲了一遍槽位");
        } finally {
            connection.disconnectFromClient();
            TechniqueGameTestHost.unbind(player.getUUID());
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void missingPrerequisiteNamesTheVolumeNotItsId(GameTestHelper context) {
        // 走查 D6：缺前置卷时动作栏报卷名，不露资源 ID。
        ServerPlayer player = TestPlayers.detached(context.getLevel(), "prereq_name");
        var connection = new RecordingConnection(List.of());
        TestPlayers.logIn(player, connection);
        player.setGameMode(GameType.SURVIVAL);
        TechniqueGameTestHost.bind(player.getUUID(),
                new MemoryHost(withProgress(body(Shape.TENDRIL), TechniqueState.empty())));
        try {
            context.assertTrue(use(player, scroll(ADVANCED)) == InteractionResult.FAIL, "缺前置卷仍学会了");
            String shown = connection.packets().stream()
                    .filter(ClientboundSystemChatPacket.class::isInstance)
                    .map(ClientboundSystemChatPacket.class::cast)
                    .filter(ClientboundSystemChatPacket::overlay)
                    .map(packet -> packet.content().getString())
                    .reduce((first, second) -> second).orElse("");
            context.assertTrue(shown.contains("基础卷") && !shown.contains("sample_scrolls:"),
                    "缺前置卷的提示没有报卷名：" + shown);
        } finally {
            connection.disconnectFromClient();
            TechniqueGameTestHost.unbind(player.getUUID());
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void tooltipListsRequiredOpenedMeridians(GameTestHelper context) {
        // 走查 D7：每个必须已开通、至少一条的经脉槽写一行；可选槽、不要求开通的槽不写；类别名查不到时叫「经脉」。
        var definition = dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition.newBuilder()
                .addSlots(slot(List.of("sample:no_such_tag"), 2, true))
                .addSlots(slot(List.of("sample:a", "sample:b"), 1, true))
                .addSlots(slot(List.of("sample:a"), 0, true))
                .addSlots(slot(List.of("sample:a"), 3, false))
                .build();
        var technique = new TechniqueScrollCatalog.NamedTechnique(
                dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference.newBuilder()
                        .setId("sample_scrolls:meridian").setVersion(1).build(), definition);
        var lines = TechniqueScrollItem.meridianRequirements(technique);
        context.assertTrue(lines.size() == 2, "开脉要求行数不对：" + lines);
        var first = (TranslatableContents) lines.getFirst().getContents();
        context.assertTrue(first.getKey().equals("tooltip.meridian_technique.scroll.requires_opened")
                        && first.getArgs()[1].equals(2)
                        && translationKey((Component) first.getArgs()[0]).equals("tooltip.meridian_technique.scroll.any_meridian"),
                "开脉要求的写法不对：" + lines.getFirst());
        context.succeed();
    }

    private static dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueSlot slot(List<String> tags,
            int minimum, boolean opened) {
        return dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueSlot.newBuilder()
                .setId("meridian_" + tags.size() + "_" + minimum + "_" + opened)
                .setModule(dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ModuleKind.MERIDIAN)
                .addAllTags(tags).setMinimumCount(minimum).setRequireOpened(opened).build();
    }

    private static List<Component> slotHelps(RecordingConnection connection) {
        // 只数聊天栏里的那一句，动作栏的「学会《…》」不算。
        return connection.packets().stream()
                .filter(ClientboundSystemChatPacket.class::isInstance)
                .map(ClientboundSystemChatPacket.class::cast)
                .filter(packet -> !packet.overlay())
                .map(ClientboundSystemChatPacket::content)
                .filter(content -> translationKey(content).equals("help.meridian_technique.slots"))
                .toList();
    }

    private static String translationKey(Component text) {
        // 不是语言键的文字返回空串。
        if (text.getContents() instanceof TranslatableContents translatable) {
            return translatable.getKey();
        }
        return "";
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void closedMeridiansReachThePlayerAsTranslatableText(GameTestHelper context) {
        // 经脉没通的说明以语言键送到客户端，不再是一句写死的中文，也不报还差几条。
        var refusal = TechniqueMeridianText.message(TechniqueMeridianText.closed(
                slot(List.of("human:hand_meridian"), 2, true),
                List.of(new TechniqueMeridianText.Channel("left_lung_meridian", "左手太阴肺经")),
                List.of(new TechniqueMeridianText.Channel("left_heart_meridian", "左手少阴心经"),
                        new TechniqueMeridianText.Channel("right_heart_meridian", "右手少阴心经"))));
        var shown = dev.kizuna.meridian.technique.fabric.world.TechniqueInputBuffer.failureMessage(
                dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastOutcome.newBuilder()
                        .setReason("写死的中文").setRefusal(refusal).build());
        context.assertTrue(translationKey(shown).equals("text.meridian_technique.refusal.meridian.partial"),
                "动作栏没用语言键：" + shown);
        var arguments = ((TranslatableContents) shown.getContents()).getArgs();
        context.assertTrue(translationKey((Component) arguments[0]).equals("meridian_tag.human.hand_meridian")
                && translationKey((Component) arguments[1]).equals("meridian_name.left_lung_meridian"),
                "没点名通了的那条：" + shown);
        context.assertTrue(!shown.getString().matches(".*[0-9].*"), "说明里报了条数：" + shown.getString());
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void missingPrerequisiteRejectsWithoutConsumingOrWriting(GameTestHelper context) {
        // 前置卷不足必须在身体活动提交和物品消耗之前拒绝。
        Prepared prepared = prepare(context, GameType.SURVIVAL);
        ServerPlayer player = prepared.player();
        ItemStack stack = scroll(ADVANCED);
        long revision = prepared.host().current().revision();
        try {
            context.assertTrue(use(player, stack) == InteractionResult.FAIL, "缺少前置卷仍成功使用");
            context.assertTrue(stack.getCount() == INITIAL_COUNT, "前置拒绝消耗了卷轴");
            context.assertTrue(TechniqueFabric.service().known(player.getUUID()).size()
                    == GuardTechniqueFixtures.INNATE_COUNT, "前置拒绝写入了知识");
            context.assertTrue(prepared.host().current().revision() == revision, "前置拒绝改写了身体");
        } finally {
            release(player);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void creativeLearnsBothVolumesWithoutConsuming(GameTestHelper context) {
        // 创造玩家仍须逐卷满足前置，成功学习后保持两卷物品数量。
        Prepared prepared = prepare(context, GameType.CREATIVE);
        ServerPlayer player = prepared.player();
        ItemStack basic = scroll(BASIC);
        ItemStack advanced = scroll(ADVANCED);
        try {
            context.assertTrue(consumed(use(player, basic)), "创造玩家未学会基础卷");
            context.assertTrue(consumed(use(player, advanced)), "满足前置后未学会进阶卷");
            context.assertTrue(basic.getCount() == INITIAL_COUNT && advanced.getCount() == INITIAL_COUNT,
                    "创造学习消耗了卷轴");
            context.assertTrue(TechniqueFabric.service().known(player.getUUID()).size()
                    == BOTH_VOLUMES_KNOWN + GuardTechniqueFixtures.INNATE_COUNT,
                    "创造学习没有保留两卷的全部式");
        } finally {
            release(player);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void unboundPlayerRejectsWithoutConsuming(GameTestHelper context) {
        // 没有宿主认领的玩家使用卷轴时不创建身体或消耗物品。
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        player.setGameMode(GameType.SURVIVAL);
        ItemStack stack = scroll(BASIC);
        try {
            context.assertTrue(use(player, stack) == InteractionResult.FAIL, "无身体玩家仍成功使用");
            context.assertTrue(stack.getCount() == INITIAL_COUNT, "无身体拒绝消耗了卷轴");
        } finally {
            release(player);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void creativeGroupContainsEveryEarlyVolumeInBookOrder(GameTestHelper context) {
        // 核对真实注册表、创造展示列表和搜索列表：功法谱在最前，后面按书序排卷轴，晚到入口不增加物品。
        CreativeModeTab group = TechniqueScrollItems.group();
        var world = context.getLevel();
        var display = new CreativeModeTab.ItemDisplayParameters(world.enabledFeatures(), true /* hasPermissions */,
                world.registryAccess());
        group.buildContents(display);
        List<String> expected = List.of("sample_manifest:volume_scroll", BASIC + "_scroll", ADVANCED + "_scroll");
        List<String> registered = TechniqueScrollItems.scrolls().keySet().stream().map(Identifier::toString).toList();
        List<String> visible = group.getDisplayItems().stream()
                .map(stack -> BuiltInRegistries.ITEM.getKey(stack.getItem()).toString())
                .toList();
        List<String> searchable = group.getSearchTabDisplayItems().stream()
                .map(stack -> BuiltInRegistries.ITEM.getKey(stack.getItem()).toString())
                .toList();
        List<String> shown = Stream.concat(Stream.of("meridian_technique:technique_codex"), expected.stream()).toList();
        context.assertTrue(registered.equals(expected), "初始化卷轴注册顺序或范围不正确");
        context.assertTrue(visible.equals(shown) && searchable.equals(shown),
                "功法创造栏没把功法谱排最前，或遗漏、打乱了卷轴");
        context.assertTrue(BuiltInRegistries.ITEM.getKey(group.getIconItem().getItem()).toString().equals(expected.get(0)),
                "功法栏图标不是第一卷");
        context.assertTrue(TechniqueFabric.service().registry().findVolume(HeldTechniqueFixtures.UPPER).isPresent(),
                "晚到目录不应从服务端注册表消失");
        context.succeed();
    }

    private static Prepared prepare(GameTestHelper context, GameType mode) {
        // 使用有网络处理器的服务端测试玩家，身体由内存宿主单独认领。
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        player.setGameMode(mode);
        MemoryHost host = new MemoryHost(withProgress(body(Shape.TENDRIL), TechniqueState.empty()));
        TechniqueGameTestHost.bind(player.getUUID(), host);
        return new Prepared(player, host);
    }

    private static ItemStack scroll(String volumeId) {
        // 从 Minecraft 正式物品注册表取物品，不能在测试中另造卷轴实现。
        var item = TechniqueScrollItems.scrolls().get(Identifier.parse(volumeId + "_scroll"));
        if (item == null) {
            throw new AssertionError("清单卷轴未注册：" + volumeId);
        }
        return new ItemStack(item, INITIAL_COUNT);
    }

    private static InteractionResult use(ServerPlayer player, ItemStack stack) {
        // 与服务端右键包共用物品交互入口，涵盖原版创造模式数量恢复规则。
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        return player.gameMode.useItem(player, player.level(), stack, InteractionHand.MAIN_HAND);
    }

    private static boolean consumed(InteractionResult result) {
        // 26.2 的物品使用结果会另带手中物品，不能再按常量同一性比较；服务端成功且不挥手即 1.20.1 的 CONSUME。
        return result instanceof InteractionResult.Success success
                && success.swingSource() == InteractionResult.SwingSource.NONE;
    }

    private static void release(ServerPlayer player) {
        // 移除测试玩家并释放宿主，避免同一服务器中的后续测试受到影响。
        player.level().getServer().getPlayerList().remove(player);
        TechniqueGameTestHost.unbind(player.getUUID());
    }

    private record Prepared(ServerPlayer player, MemoryHost host) { }
}
