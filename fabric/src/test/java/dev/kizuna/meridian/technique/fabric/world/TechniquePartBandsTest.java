package dev.kizuna.meridian.technique.fabric.world;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class TechniquePartBandsTest {
    @Test
    public void humanGroupsStackFromFeetToCrownAndArmsOutlineWiderThanTorso() {
        // 腿在最下、头在最上，两臂和躯干同高但描得更宽，部位闪才分得出这四组。
        var legs = TechniquePartBands.band("legs").orElseThrow();
        var torso = TechniquePartBands.band("torso").orElseThrow();
        var arms = TechniquePartBands.band("arms").orElseThrow();
        var head = TechniquePartBands.band("head").orElseThrow();
        assertTrue(legs.middle() < torso.middle());
        assertTrue(torso.middle() < head.middle());
        assertTrue(arms.widthScale() > torso.widthScale());
        assertTrue(legs.low() >= 0 && head.high() <= 1);
    }

    @Test
    public void aPointOnTheBodyFallsInTheGroupOutlinedThere() {
        // 弹丸扎中点按同一张表分组：腿以下、肩以上按高度，中段躯干宽度以外是臂。
        assertEquals("legs", TechniquePartBands.groupAt(0.2, 0));
        assertEquals("torso", TechniquePartBands.groupAt(0.6, 0.5));
        assertEquals("arms", TechniquePartBands.groupAt(0.6, -0.95));
        assertEquals("head", TechniquePartBands.groupAt(0.9, 0.95));
        // 量出箱外（原版放大了碰撞箱）的照最近的一端算。
        assertEquals("legs", TechniquePartBands.groupAt(-0.1, 0));
        assertEquals("head", TechniquePartBands.groupAt(1.2, 0));
    }

    @Test
    public void unknownGroupHasNoBand() {
        // 别的附属自己加的组不描，也不挪打中高度。
        assertFalse(TechniquePartBands.band("tail").isPresent());
        assertFalse(TechniquePartBands.band("").isPresent());
    }
}
