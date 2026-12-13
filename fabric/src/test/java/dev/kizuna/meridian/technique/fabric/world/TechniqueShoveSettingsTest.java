package dev.kizuna.meridian.technique.fabric.world;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** 站位配置：缺键用默认，整数小数都收，越界和写错类型报错。 */
public final class TechniqueShoveSettingsTest {
    private static final double EPSILON = 1e-9;

    @Test
    public void missingKeysUseDefaultsAndIntegersAreAccepted() {
        // 空文件全是默认；上限写整数 4 也收。
        assertEquals(TechniqueShoveSettings.DEFAULT, TechniqueShoveSettings.parse(""));
        TechniqueShoveSettings tuned = TechniqueShoveSettings.parse("max_ratio = 4\npull_gap = 0.2\n");
        assertEquals(4, tuned.scale().maximumRatio(), EPSILON);
        assertEquals(0.2, tuned.pullGapMeters(), EPSILON);
        assertEquals(TechniqueShoveSettings.DEFAULT.scale().minimumRatio(), tuned.scale().minimumRatio(), EPSILON);
    }

    @Test
    public void outOfRangeOrWrongTypeIsRejected() {
        // 移动倍率 0 会变成定身，腿的下限 0 会让人飞出无限远，间隙不能为负；写成字符串也不收。
        for (String bad : new String[] {"movement_multiplier = 0", "min_leg_capability = 0", "pull_gap = -1",
                "min_ratio = 5", "stumble_ratio = 1", "max_ratio = \"2\""}) {
            assertThrows(bad, IllegalArgumentException.class, () -> TechniqueShoveSettings.parse(bad));
        }
    }
}
