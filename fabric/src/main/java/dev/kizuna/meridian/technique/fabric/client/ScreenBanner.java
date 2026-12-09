package dev.kizuna.meridian.technique.fabric.client;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.FormattedCharSequence;

/**
 * 屏幕上方居中的短横幅：小标题、一行名目、一句话，停约四秒，淡入淡出。研习有成和出身目标的阶段达成共用这一套样式。
 *
 * <p>同时来了几条时排队，一条放完再放下一条，不互相盖掉。每条带自己的声音，各家挑合适的原版声音事件。
 * 横幅按文字定宽，左右让开原版 toast 列，放不下就折行。状态只在客户端。</p>
 */
public final class ScreenBanner {
    private static final int DISPLAY_TICKS = 80;
    private static final int FADE_TICKS = 10;
    private static final int BANNER_TOP = 18;
    private static final int TOAST_CLEARANCE = 168;
    private static final int BANNER_HORIZONTAL_PADDING = 16;
    private static final int BANNER_VERTICAL_PADDING = 8;
    private static final int BLOCK_GAP = 2;
    private static final int CENTER_DIVISOR = 2;
    private static final int ALPHA_MAX = 255;
    private static final int BANNER_COLOR = 0x241A13;
    private static final int TITLE_COLOR = 0xFFF6E6BC;
    private static final int HEADLINE_COLOR = 0xFFFFFFFF;
    private static final int LINE_COLOR = 0xFFE7D7B4;
    private static final Deque<Entry> QUEUE = new ArrayDeque<>();
    private static Entry current;
    private static int remainingTicks;
    private static boolean initialized;

    /** 横幅响起时播的一声：原版声音事件、音量、音高。 */
    public record Cue(SoundEvent sound, float volume, float pitch) { }

    /** 一条横幅：小标题（界面用语）、名目、一句话，和出现时的声音。 */
    public record Entry(Component title, Component headline, Component line, List<Cue> cues) {
        public Entry {
            cues = List.copyOf(cues);
        }
    }

    private ScreenBanner() { }

    static void initialize() {
        if (initialized) {
            return;
        }
        initialized = true;
        ClientTickEvents.END_CLIENT_TICK.register(client -> tick());
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("meridian_technique", "screen_banner"),
                (graphics, deltaTracker) -> render(graphics));
    }

    /** 排进队尾；前面没有在放的就马上出来。 */
    public static void show(Entry entry) {
        QUEUE.addLast(entry);
        if (current == null) {
            next();
        }
    }

    /** 正有一条横幅在屏幕上。 */
    public static boolean active() {
        return current != null && remainingTicks > 0;
    }

    /** 正在放的那一条；没有时为空。验收用。 */
    public static Optional<Entry> showing() {
        return Optional.ofNullable(current).filter(entry -> remainingTicks > 0);
    }

    static int bannerRight(int guiWidth, int contentWidth) {
        // 横幅右边界避开原版 toast 列，内容过宽时由可用宽度截住。
        int bannerWidth = bannerWidth(guiWidth, contentWidth);
        int left = (guiWidth - bannerWidth) / CENTER_DIVISOR;
        return left + bannerWidth;
    }

    private static void tick() {
        if (current == null) {
            return;
        }
        remainingTicks--;
        if (remainingTicks <= 0) {
            next();
        }
    }

    private static void next() {
        // 换下一条：取出队首、重新计时、响它自己的声音；队空就收起。
        current = QUEUE.pollFirst();
        if (current == null) {
            remainingTicks = 0;
            return;
        }
        remainingTicks = DISPLAY_TICKS;
        var player = Minecraft.getInstance().player;
        if (player == null) {
            return;
        }
        for (Cue cue : current.cues()) {
            player.playSound(cue.sound(), cue.volume(), cue.pitch());
        }
    }

    private static void render(GuiGraphicsExtractor graphics) {
        if (!active()) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        int availableTextWidth = availableWidth(graphics.guiWidth()) - BANNER_HORIZONTAL_PADDING * CENTER_DIVISOR;
        if (availableTextWidth <= 0) {
            return;
        }
        // 先按最宽可用宽度量出三段各自要多宽，定下横幅宽度，再按横幅内宽重新折行。
        var parts = List.of(current.title(), current.headline(), current.line());
        int widest = 0;
        for (Component part : parts) {
            widest = Math.max(widest, maxWidth(client, wrap(client, part, availableTextWidth)));
        }
        int bannerWidth = bannerWidth(graphics.guiWidth(), widest);
        int innerWidth = Math.max(1, bannerWidth - BANNER_HORIZONTAL_PADDING * CENTER_DIVISOR);
        List<TextRow> rows = rows(
                wrap(client, current.title(), innerWidth),
                wrap(client, current.headline(), innerWidth),
                wrap(client, current.line(), innerWidth));
        int bannerHeight = bannerHeight(client, rows);
        int alpha = alpha();
        int left = (graphics.guiWidth() - bannerWidth) / CENTER_DIVISOR;
        graphics.fill(left, BANNER_TOP, left + bannerWidth, BANNER_TOP + bannerHeight,
                alphaColor(alpha, BANNER_COLOR));
        int y = BANNER_TOP + BANNER_VERTICAL_PADDING;
        for (TextRow row : rows) {
            drawCentered(graphics, client, row.text(), y, alphaColor(alpha, row.color()));
            y += client.font.lineHeight + row.gapAfter();
        }
    }

    private static int availableWidth(int guiWidth) {
        // 小窗口没有足够空间时返回零，调用方直接跳过绘制而不越界。
        return Math.max(0, guiWidth - TOAST_CLEARANCE * CENTER_DIVISOR);
    }

    private static int bannerWidth(int guiWidth, int contentWidth) {
        int maximum = availableWidth(guiWidth);
        int paddedContent = contentWidth + BANNER_HORIZONTAL_PADDING * CENTER_DIVISOR;
        return Math.min(maximum, Math.max(0, paddedContent));
    }

    private static List<FormattedCharSequence> wrap(Minecraft client, Component text, int width) {
        if (width <= 0) {
            return List.of();
        }
        return List.copyOf(client.font.split(text, width));
    }

    private static int maxWidth(Minecraft client, List<FormattedCharSequence> lines) {
        int width = 0;
        for (FormattedCharSequence line : lines) {
            width = Math.max(width, client.font.width(line));
        }
        return width;
    }

    private static List<TextRow> rows(List<FormattedCharSequence> titleLines,
                                      List<FormattedCharSequence> headlineLines,
                                      List<FormattedCharSequence> lineLines) {
        List<TextRow> rows = new ArrayList<>();
        addRows(rows, titleLines, TITLE_COLOR);
        addRows(rows, headlineLines, HEADLINE_COLOR);
        addRows(rows, lineLines, LINE_COLOR);
        if (!rows.isEmpty()) {
            TextRow last = rows.removeLast();
            rows.add(new TextRow(last.text(), last.color(), 0));
        }
        return List.copyOf(rows);
    }

    private static void addRows(List<TextRow> rows, List<FormattedCharSequence> lines, int color) {
        for (FormattedCharSequence line : lines) {
            rows.add(new TextRow(line, color, BLOCK_GAP));
        }
    }

    private static int bannerHeight(Minecraft client, List<TextRow> rows) {
        int lineCount = rows.size();
        int gapCount = Math.max(0, lineCount - 1);
        return BANNER_VERTICAL_PADDING * CENTER_DIVISOR
                + lineCount * client.font.lineHeight + gapCount * BLOCK_GAP;
    }

    private static int alpha() {
        int elapsed = DISPLAY_TICKS - remainingTicks;
        int fadeIn = Math.min(ALPHA_MAX, elapsed * ALPHA_MAX / FADE_TICKS);
        int fadeOut = Math.min(ALPHA_MAX, remainingTicks * ALPHA_MAX / FADE_TICKS);
        return Math.min(fadeIn, fadeOut);
    }

    private static void drawCentered(GuiGraphicsExtractor graphics, Minecraft client,
                                     FormattedCharSequence text, int y, int color) {
        int x = (graphics.guiWidth() - client.font.width(text)) / CENTER_DIVISOR;
        graphics.text(client.font, text, x, y, color, false /* shadow */);
    }

    private record TextRow(FormattedCharSequence text, int color, int gapAfter) { }

    private static int alphaColor(int alpha, int color) {
        return (alpha << 24) | (color & 0x00FFFFFF);
    }
}
