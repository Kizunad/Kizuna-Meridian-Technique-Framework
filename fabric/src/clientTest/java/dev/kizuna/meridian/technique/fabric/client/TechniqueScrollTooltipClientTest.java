package dev.kizuna.meridian.technique.fabric.client;

import dev.kizuna.meridian.technique.fabric.TechniqueScrollItem;
import dev.kizuna.meridian.technique.fabric.TechniqueScrollItems;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.GameType;

/**
 * 功法卷轴悬浮说明不出屏幕（12-14 回归看图：五脏诀·养的说明右侧冲出屏幕）。
 * 854×480（原版默认窗口）和 640×480（自动界面尺寸下界面坐标 320×240，原版能缩到的最小界面）下逐卷取真实说明，
 * 按原版悬浮框的摆法（DefaultTooltipPositioner、背景外扩 3）在整屏各处放鼠标，断言每行不超可用宽度、整框不出屏幕；
 * 略去中间几行时，提示里的数字必须等于真正没显示的行数，最后的「右键学习」那行必须还在。
 * 最长的五卷在真背包里悬停各截一张。只用原版接口，没改的主线上也能编译，应当在那里红。
 */
public final class TechniqueScrollTooltipClientTest implements FabricClientGameTest {
    private static final Path REPORT = Path.of("../scroll-tooltip-results.txt");
    private static final Path STATUS_REPORT = Path.of("../status-client-results.txt");
    private static final List<int[]> WINDOWS = List.of(new int[]{854, 480}, new int[]{640, 480});
    private static final int SHOTS = 5;
    /** 原版悬浮框：鼠标偏移 12、左端最小 4、背景每边外扩 3、每行高 10、单行时减 2。 */
    private static final int MOUSE_OFFSET = 12;
    private static final int MIN_LEFT = 4;
    private static final int PADDING = 3;
    private static final int LINE_HEIGHT = 10;
    private static final int SINGLE_LINE_TRIM = 2;
    /** 每行可用宽度：屏幕宽减左端 4、背景右侧 3、再留 1。 */
    private static final int HORIZONTAL_ROOM = 8;
    /** 鼠标上缘：鼠标在最上 15 像素以内时原版本来就不往下推，与卷轴无关。 */
    private static final int MOUSE_TOP = MOUSE_OFFSET + PADDING;
    private static final int GRID = 8;
    private static final String TRUNCATED_KEY = "tooltip.meridian_technique.scroll.truncated";
    private static final String LEARN_KEY = "tooltip.meridian_technique.scroll.learn";
    private static final String INNATE_KEY = "tooltip.meridian_technique.scroll.innate";
    private static final int HOTBAR_MENU_SLOT = 36;
    private static final int SETTLE_TICKS = 10;

    @Override
    public void runTest(ClientGameTestContext context) {
        // 挂状态动图另跑，这里让开；其余跟状态验收同一次客户端。
        if (Boolean.getBoolean("meridian.afflictionClientTest")) {
            return;
        }
        List<String> failures = new ArrayList<>();
        StringBuilder report = new StringBuilder();
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            world.getConnection().waitForChunksRender();
            context.runOnClient(client -> {
                client.options.pauseOnLostFocus = false;
                client.getTutorial().setStep(TutorialSteps.NONE);
                client.options.languageCode = "zh_cn";
                client.getLanguageManager().setSelected("zh_cn");
            });
            var reload = context.computeOnClient(Minecraft::reloadResourcePacks);
            while (!reload.isDone()) {
                context.waitTick();
            }
            reload.join();
            context.waitTicks(SETTLE_TICKS);
            world.getServer().runOnServer(server -> server.getPlayerList().getPlayers()
                    .forEach(player -> player.setGameMode(GameType.SURVIVAL)));
            List<Identifier> ids = context.computeOnClient(client -> TechniqueScrollItems.scrolls().keySet().stream()
                    .sorted(Comparator.comparing(Identifier::toString)).toList());
            if (ids.isEmpty()) {
                failures.add("完整装配里一卷功法卷轴都没有");
            }
            report.append("scrolls=").append(ids.size()).append('\n');
            List<Identifier> longest = List.of();
            for (int[] size : WINDOWS) {
                resize(context, size);
                context.runOnClient(client -> measureAll(client, ids, size, failures, report));
                if (longest.isEmpty()) {
                    longest = context.computeOnClient(client -> longest(client, ids));
                    report.append("longest=").append(longest).append('\n');
                }
            }
            for (int[] size : WINDOWS) {
                resize(context, size);
                for (Identifier id : longest) {
                    shoot(context, world, id, size, failures);
                }
            }
            context.runOnClient(client -> client.gui.setScreen(null));
        } catch (Throwable failure) {
            failures.add("验收中断：" + failure);
        }
        report.insert(0, "success=" + failures.isEmpty() + "\nfailures=" + failures.size() + "\n");
        failures.forEach(failure -> report.append("FAIL ").append(failure).append('\n'));
        try {
            Files.writeString(REPORT, report.toString());
            if (!failures.isEmpty()) {
                // 状态验收的结果文件是 kz 判过的依据，这里没过就一起标红。
                Files.writeString(STATUS_REPORT, "success=false\nfailure=卷轴悬浮说明验收没过，见 scroll-tooltip-results.txt\n");
            }
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("卷轴悬浮说明出屏幕：" + failures.size() + " 处，首条 " + failures.getFirst());
        }
    }

    private static void resize(ClientGameTestContext context, int[] size) {
        // 界面尺寸设成自动：原版按窗口挑最大的整数倍，640×480 得到界面坐标 320×240。
        context.getInput().resizeWindow(size[0], size[1]);
        context.runOnClient(client -> {
            client.options.guiScale().set(0);
            client.resizeGui();
        });
        context.waitTicks(SETTLE_TICKS);
    }

    private static void measureAll(Minecraft client, List<Identifier> ids, int[] size, List<String> failures,
                                   StringBuilder report) {
        int width = client.getWindow().getGuiScaledWidth();
        int height = client.getWindow().getGuiScaledHeight();
        report.append("window=").append(size[0]).append('x').append(size[1])
                .append(" gui=").append(width).append('x').append(height).append('\n');
        for (Identifier id : ids) {
            measure(client, id, width, height, size, failures, report);
        }
    }

    private static void measure(Minecraft client, Identifier id, int width, int height, int[] size,
                                List<String> failures, StringBuilder report) {
        Font font = client.font;
        ItemStack stack = new ItemStack(TechniqueScrollItems.scrolls().get(id));
        List<Component> shown = Screen.getTooltipFromItem(client, stack);
        String where = size[0] + "x" + size[1] + " " + id;
        int lineRoom = width - HORIZONTAL_ROOM;
        int boxWidth = 0;
        for (Component line : shown) {
            int lineWidth = font.width(line);
            boxWidth = Math.max(boxWidth, lineWidth);
            if (lineWidth > lineRoom) {
                failures.add(where + " 有一行宽 " + lineWidth + "，可用 " + lineRoom + "：" + line.getString());
                break;
            }
        }
        int boxHeight = shown.size() * LINE_HEIGHT - (shown.size() == 1 ? SINGLE_LINE_TRIM : 0);
        String offscreen = offscreen(boxWidth, boxHeight, width, height);
        if (offscreen != null) {
            failures.add(where + " " + shown.size() + " 行，" + offscreen);
        }
        // 略去中间几行时，数字要对得上真正没显示的行数，最后的「右键学习」那行要在。
        int natural = naturalLines(client, stack, lineRoom);
        int hidden = 0;
        int hintLines = 0;
        for (Component line : shown) {
            if (line.getContents() instanceof TranslatableContents translatable
                    && TRUNCATED_KEY.equals(translatable.getKey())) {
                hidden = Integer.parseInt(String.valueOf(translatable.getArgs()[0]));
                hintLines++;
            }
        }
        if (hidden > 0 && natural != shown.size() - hintLines + hidden) {
            failures.add(where + " 提示略去 " + hidden + " 行，实际原文 " + natural + " 行、显示 "
                    + (shown.size() - hintLines) + " 行");
        }
        // 按文字比对：学习提示行本身被折成几段时也认得出。
        String all = shown.stream().map(Component::getString).collect(java.util.stream.Collectors.joining());
        boolean learnLine = all.contains(Component.translatable(LEARN_KEY).getString())
                || all.contains(Component.translatable(INNATE_KEY).getString());
        if (!learnLine) {
            failures.add(where + " 最后的学习提示行没显示");
        }
        report.append(where).append(" shown=").append(shown.size()).append(" natural=").append(natural)
                .append(" hidden=").append(hidden).append(" width=").append(boxWidth).append('\n');
    }

    /** 按原版摆法在整屏网格上放鼠标，返回第一处文字或左、上、下边框出屏幕的描述，全在屏幕里返回 null。 */
    private static String offscreen(int boxWidth, int boxHeight, int width, int height) {
        for (int column = 0; column <= GRID; column++) {
            for (int row = 0; row <= GRID; row++) {
                int mouseX = Math.min(width - 1, column * width / GRID);
                int mouseY = Math.min(height - 1, MOUSE_TOP + row * (height - MOUSE_TOP) / GRID);
                int x = mouseX + MOUSE_OFFSET;
                int y = mouseY - MOUSE_OFFSET;
                if (x + boxWidth > width) {
                    x = Math.max(x - 2 * MOUSE_OFFSET - boxWidth, MIN_LEFT);
                }
                if (y + boxHeight + PADDING > height) {
                    y = height - boxHeight - PADDING;
                }
                // 原版摆法比较右边时不算 3 像素的边框（DefaultTooltipPositioner 只看 x + 文字宽），
                // 所以任何物品的说明框在右边都可能多出至多 3 像素边框；文字本身必须全在屏幕里。
                if (x - PADDING < 0 || x + boxWidth > width || y - PADDING < 0
                        || y + boxHeight + PADDING > height) {
                    return "鼠标在 (" + mouseX + "," + mouseY + ") 时框占 x " + (x - PADDING) + ".."
                            + (x + boxWidth + PADDING) + "、y " + (y - PADDING) + ".." + (y + boxHeight + PADDING)
                            + "，屏幕 " + width + "x" + height;
                }
            }
        }
        return null;
    }

    /** 卷轴原文（卷名加 appendHoverText 的各行）按可用宽度折完一共几行。 */
    private static int naturalLines(Minecraft client, ItemStack stack, int lineRoom) {
        List<Component> raw = new ArrayList<>();
        raw.add(stack.getHoverName());
        stack.getItem().appendHoverText(stack, Item.TooltipContext.of(client.level), TooltipDisplay.DEFAULT, raw::add,
                TooltipFlag.NORMAL);
        return raw.stream().mapToInt(line -> Math.max(1, client.font.split(line, lineRoom).size())).sum();
    }

    /** 最长的五卷：按 854×480 下原文折完的行数排，行数一样按卷 ID。 */
    private static List<Identifier> longest(Minecraft client, List<Identifier> ids) {
        int lineRoom = client.getWindow().getGuiScaledWidth() - HORIZONTAL_ROOM;
        Map<Identifier, TechniqueScrollItem> scrolls = TechniqueScrollItems.scrolls();
        return ids.stream()
                .sorted(Comparator.comparingInt((Identifier id) -> -naturalLines(client, new ItemStack(scrolls.get(id)),
                        lineRoom)).thenComparing(Identifier::toString))
                .limit(SHOTS)
                .toList();
    }

    private static void shoot(ClientGameTestContext context, TestSingleplayerContext world, Identifier id, int[] size,
                              List<String> failures) {
        // 卷轴放进快捷栏第一格，打开原版背包，把鼠标停在这一格上，等说明画出来再截。
        world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().forEach(player ->
                player.getInventory().setItem(0, new ItemStack(TechniqueScrollItems.scrolls().get(id)))));
        context.waitTicks(SETTLE_TICKS);
        context.runOnClient(client -> client.gui.setScreen(new InventoryScreen(client.player)));
        context.waitTicks(SETTLE_TICKS);
        double[] cursor = context.computeOnClient(TechniqueScrollTooltipClientTest::hotbarCursor);
        context.getInput().setCursorPos(cursor[0], cursor[1]);
        context.waitTicks(SETTLE_TICKS);
        String hovered = context.computeOnClient(TechniqueScrollTooltipClientTest::hoveredItem);
        String expected = id.toString();
        if (!expected.equals(hovered)) {
            failures.add(size[0] + "x" + size[1] + " " + id + " 截图时鼠标下不是这卷卷轴：" + hovered);
        }
        // 发卷轴会弹「新配方」「进度达成」的提示，截图前收掉，免得压在说明框上。
        context.runOnClient(client -> client.gui.toastManager().clear());
        context.waitTicks(1);
        String name = "scroll-tooltip-" + size[0] + "x" + size[1] + "-" + id.getPath();
        context.takeScreenshot(TestScreenshotOptions.of(name));
        context.runOnClient(client -> client.gui.setScreen(null));
    }

    private static double[] hotbarCursor(Minecraft client) {
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> screen)) {
            throw new AssertionError("背包没打开");
        }
        Slot slot = screen.getMenu().slots.get(HOTBAR_MENU_SLOT);
        int left = intField(screen, "leftPos");
        int top = intField(screen, "topPos");
        double scale = client.getWindow().getGuiScale();
        return new double[]{(left + slot.x + 8) * scale, (top + slot.y + 8) * scale};
    }

    private static String hoveredItem(Minecraft client) {
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> screen)) {
            return "背包没打开";
        }
        try {
            Field field = AbstractContainerScreen.class.getDeclaredField("hoveredSlot");
            field.setAccessible(true);
            Slot slot = (Slot) field.get(screen);
            return slot == null ? "没有悬停格" : String.valueOf(
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(slot.getItem().getItem()));
        } catch (ReflectiveOperationException exception) {
            return exception.toString();
        }
    }

    private static int intField(AbstractContainerScreen<?> screen, String name) {
        try {
            Field field = AbstractContainerScreen.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.getInt(screen);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError("取不到背包界面的 " + name + "：" + exception);
        }
    }
}
