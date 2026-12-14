package dev.kizuna.meridian.technique.fabric.client;

import dev.kizuna.meridian.technique.fabric.TechniqueScrollItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * 功法卷轴悬浮说明按屏幕排（12-14 发布前修补）：比屏幕宽的行折行；折完仍比屏幕高，就略去中间几行，
 * 在略去处插一行提示，卷名、前面几式和最后的「右键学习」那几行照旧显示。放得下的说明一字不动。
 * 宽高按原版悬浮框的摆法算（DefaultTooltipPositioner：左端不小于 4，超出底边就整体上推，背景每边外扩 3）。
 */
public final class TechniqueScrollTooltipFit {
    static final String LEARN_KEY = "tooltip.meridian_technique.scroll.learn";
    static final String INNATE_KEY = "tooltip.meridian_technique.scroll.innate";
    static final String TRUNCATED_KEY = "tooltip.meridian_technique.scroll.truncated";
    /** 原版摆法左端最小 4，背景右侧外扩 3，再留 1 不贴边。 */
    public static final int HORIZONTAL_ROOM = 8;
    /** 原版每行文字高 10（ClientTextTooltip）。 */
    public static final int LINE_HEIGHT = 10;
    /** 原版上推后背景上下各外扩 3。 */
    public static final int VERTICAL_ROOM = 6;

    private TechniqueScrollTooltipFit() {
    }

    public static void initialize() {
        // 原版在 appendHoverText、高级信息之后才调这个回调，这里拿到的是整张说明。
        ItemTooltipCallback.EVENT.register((stack, context, flag, lines) -> {
            if (!(stack.getItem() instanceof TechniqueScrollItem)) {
                return;
            }
            Minecraft client = Minecraft.getInstance();
            var window = client.getWindow();
            List<Component> fitted = fit(client.font, lines, window.getGuiScaledWidth(), window.getGuiScaledHeight());
            lines.clear();
            lines.addAll(fitted);
        });
    }

    /** 每行最多多宽（界面坐标）：放在屏幕任何位置、无论翻到鼠标哪一侧都不出左右边。 */
    public static int maxWidth(int screenWidth) {
        return screenWidth - HORIZONTAL_ROOM;
    }

    /** 最多几行（含卷名）：原版上推后上下都不出屏幕。 */
    public static int maxLines(int screenHeight) {
        return (screenHeight - VERTICAL_ROOM) / LINE_HEIGHT;
    }

    public static List<Component> fit(Font font, List<Component> lines, int screenWidth, int screenHeight) {
        int width = maxWidth(screenWidth);
        List<Component> wrapped = new ArrayList<>();
        int tailStart = -1;
        for (int index = 0; index < lines.size(); index++) {
            Component line = lines.get(index);
            if (tailStart < 0 && index > 0 && isLearnHint(line)) {
                tailStart = wrapped.size();
            }
            wrapped.addAll(wrap(font, line, width));
        }
        int limit = maxLines(screenHeight);
        if (wrapped.size() <= limit) {
            return wrapped;
        }
        // 没认出「右键学习」那行（别的模组改过说明）时，只保住最后一行。
        if (tailStart < 0) {
            tailStart = wrapped.size() - 1;
        }
        List<Component> head = wrapped.subList(0, tailStart);
        List<Component> tail = wrapped.subList(tailStart, wrapped.size());
        // 提示折几行取决于数字位数，反复算到略去行数不再变，提示里的数字就是真正略去的行数。
        int hidden = head.size();
        List<Component> hint = List.of();
        for (int pass = 0; pass < 4; pass++) {
            hint = wrap(font, Component.translatable(TRUNCATED_KEY, hidden), width);
            int keep = Math.max(1, limit - tail.size() - hint.size());
            int next = Math.max(0, head.size() - keep);
            if (next == hidden) {
                break;
            }
            hidden = next;
        }
        hint = hidden > 0 ? wrap(font, Component.translatable(TRUNCATED_KEY, hidden), width) : List.of();
        List<Component> result = new ArrayList<>(head.subList(0, head.size() - hidden));
        result.addAll(hint);
        // 极端窄高时尾部本身也放不下，就从尾部末端截掉，保证不出屏幕。
        int room = Math.max(0, limit - result.size());
        result.addAll(tail.subList(0, Math.min(room, tail.size())));
        return result;
    }

    private static boolean isLearnHint(Component line) {
        return line.getContents() instanceof TranslatableContents translatable
                && (LEARN_KEY.equals(translatable.getKey()) || INNATE_KEY.equals(translatable.getKey()));
    }

    /** 放得下的行原样返回；放不下的按字体折行，每段保留原来的样式。 */
    static List<Component> wrap(Font font, Component line, int width) {
        if (font.width(line) <= width) {
            return List.of(line);
        }
        List<Component> parts = new ArrayList<>();
        for (FormattedText part : font.getSplitter().splitLines(line, width, Style.EMPTY)) {
            MutableComponent piece = Component.empty();
            part.visit((style, text) -> {
                piece.append(Component.literal(text).setStyle(style));
                return Optional.empty();
            }, Style.EMPTY);
            parts.add(piece);
        }
        return parts;
    }
}
