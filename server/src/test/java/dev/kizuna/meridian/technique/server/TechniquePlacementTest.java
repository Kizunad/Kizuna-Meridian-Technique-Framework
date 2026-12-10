package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Placement;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import org.junit.Test;

import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.Hit;
import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.strike;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** 落点规则：俯仰差过门槛换组，缺省偏移组用主组，倒地的人头和臂落到躯干。 */
public final class TechniquePlacementTest {
    private static final Placement LIFT = Placement.newBuilder()
            .setMain("arms").setLow("torso").setHigh("head").build();
    private static final Placement SWEEP = Placement.newBuilder().setMain("torso").setLow("legs").build();
    private static final TechniquePlacements.Thresholds DEFAULT = TechniquePlacements.Thresholds.DEFAULT;
    private static final double LEVEL = 0;
    private static final double JUST_UNDER_LOW = 19.9;
    private static final double PAST_LOW = 25;
    private static final double PAST_HIGH = -16;
    private static final double JUST_UNDER_HIGH = -14.9;

    @Test
    public void pitchPicksTheGroupAgainstTheConfiguredThresholds() {
        // 平视和没过门槛都落主组；低头过 20 度落低组，抬头过 15 度落高组。
        assertEquals("arms", choose(LIFT, LEVEL, false /* targetDown */));
        assertEquals("arms", choose(LIFT, JUST_UNDER_LOW, false /* targetDown */));
        assertEquals("arms", choose(LIFT, JUST_UNDER_HIGH, false /* targetDown */));
        assertEquals("torso", choose(LIFT, PAST_LOW, false /* targetDown */));
        assertEquals("head", choose(LIFT, PAST_HIGH, false /* targetDown */));
    }

    @Test
    public void missingOffsetGroupsFallBackToTheMainGroup() {
        // 平扫没写抬头组：抬头也还是扫躯干。
        assertEquals("torso", choose(SWEEP, PAST_HIGH, false /* targetDown */));
        assertEquals("legs", choose(SWEEP, PAST_LOW, false /* targetDown */));
    }

    @Test
    public void aDownedTargetTakesHeadAndArmBlowsOnTheTorso() {
        // 站着挥过去只扫得到躺着的身子；腿和躯干照旧。
        assertEquals("torso", choose(LIFT, LEVEL, true /* targetDown */));
        assertEquals("torso", choose(LIFT, PAST_HIGH, true /* targetDown */));
        assertEquals("legs", choose(SWEEP, PAST_LOW, true /* targetDown */));
    }

    @Test
    public void thresholdsMustLieStrictlyBetweenZeroAndNinety() {
        // 0 度会让平视也换组，90 度永远到不了。
        assertThrows(IllegalArgumentException.class, () -> new TechniquePlacements.Thresholds(0, 15));
        assertThrows(IllegalArgumentException.class, () -> new TechniquePlacements.Thresholds(20, 90));
        assertThrows(IllegalArgumentException.class, () -> new TechniquePlacements.Thresholds(Double.NaN, 15));
    }

    @Test
    public void weaponStrikePlacementNeedsAValidMainGroup() {
        // 兵器击的落点和肢击同一套校验：主组必填，组名是局部标识。
        TechniqueCombatEffects.validateStrike(strike(Hit.LAST).toBuilder().setPlacement(LIFT).build());
        WeaponStrike noMain = strike(Hit.LAST).toBuilder()
                .setPlacement(Placement.newBuilder().setLow("legs")).build();
        assertThrows(IllegalArgumentException.class, () -> TechniqueCombatEffects.validateStrike(noMain));
        WeaponStrike badLow = strike(Hit.LAST).toBuilder()
                .setPlacement(SWEEP.toBuilder().setLow("Legs Left")).build();
        assertThrows(IllegalArgumentException.class, () -> TechniqueCombatEffects.validateStrike(badLow));
    }

    private static String choose(Placement placement, double pitchBelowLine, boolean targetDown) {
        // 用默认门槛挑组。
        return TechniquePlacements.choose(placement, new TechniquePlacements.Aim(pitchBelowLine, targetDown), DEFAULT);
    }
}
