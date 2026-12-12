package dev.kizuna.meridian.technique.fabric.client;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 眩晕视角晃动开关：没写按开着，写 false 关掉，写错类型或语法报错。 */
public final class TechniqueDazeSwayClientTest {
    @Test
    public void swayIsOnUnlessTurnedOff() {
        assertTrue(TechniqueDazeSwayClient.parse(""));
        assertTrue(TechniqueDazeSwayClient.parse("daze_sway = true\n"));
        assertFalse(TechniqueDazeSwayClient.parse("daze_sway = false\n"));
    }

    @Test
    public void otherFeelSwitchesDoNotTouchSway() {
        // 关掉打击反馈的其它开关不连带关晃动。
        assertTrue(TechniqueDazeSwayClient.parse("camera_shake = false\nview_punch = false\n"));
    }

    @Test
    public void wrongTypeOrBrokenFileIsReported() {
        assertThrows(RuntimeException.class, () -> TechniqueDazeSwayClient.parse("daze_sway = \"off\"\n"));
        assertThrows(IllegalArgumentException.class, () -> TechniqueDazeSwayClient.parse("daze_sway = = true\n"));
    }

    @Test
    public void defaultFileKeepsSwayOn() {
        assertTrue(TechniqueDazeSwayClient.parse(TechniqueFeelSettings.DEFAULTS));
    }
}
