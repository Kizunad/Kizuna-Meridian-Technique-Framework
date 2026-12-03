package dev.kizuna.meridian.technique.fabric.client;

import dev.kizuna.meridian.technique.server.TechniqueScrollCatalog;
import dev.kizuna.meridian.technique.server.TechniqueScrollText;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

/** 合卷后短暂显示研习完成语，展示只读取本地语言资源。 */
final class TechniqueStudyToast {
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
    private static final int VOLUME_COLOR = 0xFFFFFFFF;
    private static final int LINE_COLOR = 0xFFE7D7B4;
    private static final int GENERIC_LINE_COUNT = 8;
    private static final String GENERIC_PREFIX = "screen.meridian_technique.studied.generic.";
    private static final String TITLE_KEY = "screen.meridian_technique.studied.title";
    private static final float PAGE_TURN_VOLUME = 0.7F;
    private static final float PAGE_TURN_PITCH = 1.0F;
    private static final float RESONANCE_VOLUME = 0.65F;
    private static final float RESONANCE_PITCH = 1.15F;
    private static TechniqueScrollCatalog.Scroll scroll;
    private static int remainingTicks;
    private static boolean initialized;

    private TechniqueStudyToast() {
        // 横幅状态只存在客户端，不参与学习结果。
    }

    static void initialize() {
        if (initialized) {
            return;
        }
        initialized = true;
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (remainingTicks > 0) {
                remainingTicks--;
            }
        });
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("meridian_technique", "study_toast"),
                (graphics, deltaTracker) -> render(graphics));
    }

    static void show(TechniqueScrollCatalog.Scroll learnedScroll) {
        scroll = learnedScroll;
        remainingTicks = DISPLAY_TICKS;
        Minecraft client = Minecraft.getInstance();
        if (client.player != null) {
            client.player.playSound(net.minecraft.sounds.SoundEvents.BOOK_PAGE_TURN,
                    PAGE_TURN_VOLUME, PAGE_TURN_PITCH);
            client.player.playSound(net.minecraft.sounds.SoundEvents.ENCHANTMENT_TABLE_USE,
                    RESONANCE_VOLUME, RESONANCE_PITCH);
        }
    }

    static boolean active() {
        return remainingTicks > 0;
    }

    static int bannerRight(int guiWidth, int contentWidth) {
        // 横幅右边界避开原版 toast 列，内容过宽时由可用宽度截住。
        int bannerWidth = bannerWidth(guiWidth, contentWidth);
        int left = (guiWidth - bannerWidth) / CENTER_DIVISOR;
        return left + bannerWidth;
    }

    private static void render(GuiGraphicsExtractor graphics) {
        if (scroll == null || remainingTicks <= 0) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        int availableWidth = availableWidth(graphics.guiWidth());
        int availableTextWidth = availableWidth - BANNER_HORIZONTAL_PADDING * CENTER_DIVISOR;
        if (availableTextWidth <= 0) {
            return;
        }
        Language language = Language.getInstance();
        Component title = Component.translatable(TITLE_KEY);
        String volumeKey = TechniqueScrollText.key("volume", scroll.volume().getId());
        String volumeName = TechniqueScrollText.name(volumeKey, scroll.displayName(), language::getOrDefault);
        Component volume = Component.literal(volumeName);
        Component line = studiedLine(scroll, language, client);
        List<FormattedCharSequence> initialTitleLines = wrap(client, title, availableTextWidth);
        List<FormattedCharSequence> initialVolumeLines = wrap(client, volume, availableTextWidth);
        List<FormattedCharSequence> initialStudiedLines = wrap(client, line, availableTextWidth);
        int titleContentWidth = maxWidth(client, initialTitleLines);
        int volumeContentWidth = maxWidth(client, initialVolumeLines);
        int studiedContentWidth = maxWidth(client, initialStudiedLines);
        int contentWidth = Math.max(titleContentWidth, volumeContentWidth);
        int widestContentWidth = Math.max(contentWidth, studiedContentWidth);
        int bannerWidth = bannerWidth(graphics.guiWidth(), widestContentWidth);
        int innerWidth = Math.max(1, bannerWidth - BANNER_HORIZONTAL_PADDING * CENTER_DIVISOR);
        List<FormattedCharSequence> titleLines = wrap(client, title, innerWidth);
        List<FormattedCharSequence> volumeLines = wrap(client, volume, innerWidth);
        List<FormattedCharSequence> studiedLines = wrap(client, line, innerWidth);
        List<TextRow> rows = rows(titleLines, volumeLines, studiedLines);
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
                                      List<FormattedCharSequence> volumeLines,
                                      List<FormattedCharSequence> studiedLines) {
        List<TextRow> rows = new ArrayList<>();
        addRows(rows, titleLines, TITLE_COLOR);
        addRows(rows, volumeLines, VOLUME_COLOR);
        addRows(rows, studiedLines, LINE_COLOR);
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

    private static Component studiedLine(TechniqueScrollCatalog.Scroll learnedScroll,
                                         Language language, Minecraft client) {
        Identifier volumeId = Identifier.parse(learnedScroll.volume().getId());
        long seed = learnedScroll.volume().getId().hashCode();
        if (client.player != null) {
            seed ^= client.player.getUUID().getLeastSignificantBits();
        }
        int number = TechniqueStudyLines.firstAvailable(volumeId, seed, GENERIC_LINE_COUNT, language::has);
        String key = TechniqueStudyLines.key(volumeId, number);
        if (language.has(key)) {
            return Component.translatable(key);
        }
        return Component.translatable(GENERIC_PREFIX + number);
    }

    private record TextRow(FormattedCharSequence text, int color, int gapAfter) {}

    private static int alphaColor(int alpha, int color) {
        return (alpha << 24) | (color & 0x00FFFFFF);
    }
}
