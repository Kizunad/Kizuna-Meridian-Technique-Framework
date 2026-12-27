package dev.kizuna.meridian.technique.fabric.world;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TechniqueWeaponReachTest {
    private static final double EXACT = 1e-5;

    @Test
    public void longerWeaponsReachFarther() {
        // 短兵也比空手远；长枪在原版矛的 4.5 格上下。
        assertTrue(TechniqueWeaponReach.blocks(0.5) > TechniqueWeaponReach.BARE_HANDS);
        assertEquals(4.6, TechniqueWeaponReach.blocks(2), EXACT);
    }

    @Test
    public void onlyThrustsMissAtArmsLength() {
        assertEquals(0, TechniqueWeaponReach.swing(1).minReach(), 0);
        assertEquals(TechniqueWeaponReach.THRUST_MINIMUM, TechniqueWeaponReach.thrust(2).minReach(), 0);
    }

    @Test
    public void npcsGainAsMuchAsPlayers() {
        // 组件里 NPC 的距离 = 最远 × 系数；比原版怪物空手多出来的，正是玩家多出来的那一截。
        for (double length : new double[] {0.6, 1.2, 2}) {
            var range = TechniqueWeaponReach.swing(length);
            assertEquals(TechniqueWeaponReach.mobBlocks(length), range.maxReach() * range.mobFactor(), EXACT);
            assertEquals(range.maxReach() - TechniqueWeaponReach.BARE_HANDS, range.maxReach() * range.mobFactor() - 0.8283, 1e-4);
        }
    }

    @Test
    public void nonsenseLengthsAreRejected() {
        for (double wrong : new double[] {0, -1, 4.1, Double.NaN}) {
            assertThrows(IllegalArgumentException.class, () -> TechniqueWeaponReach.blocks(wrong));
        }
    }
}
