package dev.kizuna.meridian.technique.fabric.world;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** 时机配置：缺键用默认，整数小数都收，越界和写错类型报错。 */
public final class TechniqueTimingSettingsTest {
    private static final double EPSILON = 1e-9;

    @Test
    public void missingKeysUseDefaultsAndIntegersAreAccepted() {
        // 空文件全是默认；上限写整数 3 也收。
        assertEquals(TechniqueTimingSettings.DEFAULT, TechniqueTimingSettings.parse(""));
        TechniqueTimingSettings tuned = TechniqueTimingSettings.parse(
                "max_stagger_ratio = 3\nmovement_multiplier = 0.3\n");
        assertEquals(3, tuned.scale().maximumRatio(), EPSILON);
        assertEquals(0.3, tuned.movementMultiplier(), EPSILON);
        assertEquals(TechniqueTimingSettings.DEFAULT.scale().minimumRatio(), tuned.scale().minimumRatio(), EPSILON);
    }

    @Test
    public void outOfRangeOrWrongTypeIsRejected() {
        // 移动倍率 0 会变成定身，能力下限 0 会让硬直无限长；写成字符串也不收。
        for (String bad : new String[] {"movement_multiplier = 0", "movement_multiplier = 1.5",
                "min_capability = 0", "min_stagger_ratio = 4", "max_stagger_ratio = \"2\""}) {
            assertThrows(bad, IllegalArgumentException.class, () -> TechniqueTimingSettings.parse(bad));
        }
    }
}
