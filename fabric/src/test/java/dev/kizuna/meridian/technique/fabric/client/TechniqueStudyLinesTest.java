package dev.kizuna.meridian.technique.fabric.client;

import net.minecraft.resources.Identifier;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** 研习完成语按卷查找并保持随机选择可重现。 */
public final class TechniqueStudyLinesTest {
    private static final Identifier VOLUME = Identifier.parse("sample:upper_scroll");
    private static final int SCREEN_WIDTH = 1280;
    private static final int CONTENT_WIDTH = 1200;
    private static final int TOAST_CLEARANCE = 168;

    @Test
    public void keyUsesNamespaceAndVolumePath() {
        // 键名要能区分不同命名空间的同名卷。
        assertEquals("technique.sample.upper_scroll.studied.3", TechniqueStudyLines.key(VOLUME, 3));
    }

    @Test
    public void selectionIsReproducibleAndFallsBackWhenNoDedicatedLineExists() {
        // 同一玩家与卷的种子每次从同一个位置开始，专属池为空时返回通用池位置。
        int first = TechniqueStudyLines.firstAvailable(VOLUME, 17L, 8, key -> key.endsWith(".studied.4"));
        int repeat = TechniqueStudyLines.firstAvailable(VOLUME, 17L, 8, key -> key.endsWith(".studied.4"));
        int fallback = TechniqueStudyLines.firstAvailable(VOLUME, 17L, 8, key -> false);
        assertEquals(4, first);
        assertEquals(first, repeat);
        assertEquals(2, fallback);
    }

    @Test
    public void bannerLeavesTheVanillaToastColumn() {
        // 横幅即使内容很宽，也必须在原版 toast 列左侧结束。
        int right = TechniqueStudyToast.bannerRight(SCREEN_WIDTH, CONTENT_WIDTH);
        assertTrue(right <= SCREEN_WIDTH - TOAST_CLEARANCE);
    }
}
