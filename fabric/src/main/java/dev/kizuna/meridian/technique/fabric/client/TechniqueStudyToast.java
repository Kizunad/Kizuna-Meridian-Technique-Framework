package dev.kizuna.meridian.technique.fabric.client;

import dev.kizuna.meridian.sounds.MeridianSounds;
import dev.kizuna.meridian.technique.server.TechniqueScrollCatalog;
import dev.kizuna.meridian.technique.server.TechniqueScrollText;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** 合卷后的研习完成横幅：研习有成、卷名、一句完成语，交给共用的 {@link ScreenBanner} 放。 */
final class TechniqueStudyToast {
    private static final int GENERIC_LINE_COUNT = 8;
    private static final String GENERIC_PREFIX = "screen.meridian_technique.studied.generic.";
    private static final String TITLE_KEY = "screen.meridian_technique.studied.title";
    private static final float PAGE_TURN_VOLUME = 0.7F;
    private static final float PAGE_TURN_PITCH = 1.0F;
    private static final float RESONANCE_VOLUME = 0.65F;
    private static final float RESONANCE_PITCH = 1.0F;
    /** 翻书声加三声渐高的清音。 */
    private static final List<ScreenBanner.Cue> CUES = List.of(
            new ScreenBanner.Cue(MeridianSounds.get("ui.page.turn"), PAGE_TURN_VOLUME, PAGE_TURN_PITCH),
            new ScreenBanner.Cue(MeridianSounds.get("ui.study.done"), RESONANCE_VOLUME, RESONANCE_PITCH));

    private TechniqueStudyToast() {
        // 横幅状态只存在客户端，不参与学习结果。
    }

    static void initialize() {
        ScreenBanner.initialize();
    }

    static void show(TechniqueScrollCatalog.Scroll learnedScroll) {
        // 完成语在合卷这一刻定下，放的时候不再重算。
        Language language = Language.getInstance();
        String volumeKey = TechniqueScrollText.key("volume", learnedScroll.volume().getId());
        String volumeName = TechniqueScrollText.name(volumeKey, learnedScroll.displayName(), language::getOrDefault);
        Component title = Component.translatable(TITLE_KEY);
        Component volume = Component.literal(volumeName);
        Component line = studiedLine(learnedScroll, language, Minecraft.getInstance());
        ScreenBanner.show(new ScreenBanner.Entry(title, volume, line, CUES));
    }

    static boolean active() {
        return ScreenBanner.active();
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
}
