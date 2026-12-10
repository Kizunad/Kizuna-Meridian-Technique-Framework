package dev.kizuna.meridian.technique.fabric.world;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** 落点配置：缺键用默认，整数小数都收，越界和写错类型报错。 */
public final class TechniquePlacementSettingsTest {
    private static final double EPSILON = 1e-9;

    @Test
    public void missingKeysUseDefaultsAndIntegersAreAccepted() {
        // 空文件全是默认；low 写整数 25 也收。
        TechniquePlacementSettings empty = TechniquePlacementSettings.parse("");
        assertEquals(TechniquePlacementSettings.DEFAULT, empty);
        TechniquePlacementSettings tuned = TechniquePlacementSettings.parse("low_degrees = 25\nhigh_degrees = 12.5\n");
        assertEquals(25, tuned.thresholds().lowDegrees(), EPSILON);
        assertEquals(12.5, tuned.thresholds().highDegrees(), EPSILON);
        assertEquals(TechniquePlacementSettings.DEFAULT_TORSO_HEIGHT_RATIO, tuned.torsoHeightRatio(), EPSILON);
    }

    @Test
    public void outOfRangeOrWrongTypeIsRejected() {
        // 门槛 0、90 和躯干比例 1 都不收；写成字符串也不收。
        assertThrows(IllegalArgumentException.class, () -> TechniquePlacementSettings.parse("low_degrees = 0"));
        assertThrows(IllegalArgumentException.class, () -> TechniquePlacementSettings.parse("high_degrees = 90"));
        assertThrows(IllegalArgumentException.class, () -> TechniquePlacementSettings.parse("torso_height_ratio = 1"));
        assertThrows(IllegalArgumentException.class, () -> TechniquePlacementSettings.parse("low_degrees = \"20\""));
    }
}
