package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BodyAbility;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BodyScaling;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LegKnockbackKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LegSelection;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LimbStrike;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Shove;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ShoveKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueEffect;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import dev.kizuna.meridian.technique.server.TechniqueShoves.Footing;
import dev.kizuna.meridian.technique.server.TechniqueShoves.Scale;
import org.junit.Test;

import java.util.List;

import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.Hit;
import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.strike;
import static dev.kizuna.meridian.technique.server.Fixtures.WARMUP;
import static dev.kizuna.meridian.technique.server.Fixtures.definition;
import static dev.kizuna.meridian.technique.server.Fixtures.quantity;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 站位规则：字段写法、位移随双方身体缩放、站不稳的判定、倒地时长。 */
public final class TechniqueShovesTest {
    private static final double EPSILON = 1e-9;
    private static final double BASE_METERS = 1.5;
    private static final long DOWN_MILLIS = 1200;
    private static final Shove PUSH = Shove.newBuilder().setKind(ShoveKind.SHOVE_PUSH)
            .setDistance(quantity(BASE_METERS, Unit.METER)).build();
    private static final Shove TRIP = Shove.newBuilder().setKind(ShoveKind.SHOVE_TRIP)
            .setDownMillis(DOWN_MILLIS).build();
    private static final Shove SWAP = Shove.newBuilder().setKind(ShoveKind.SHOVE_SWAP).build();

    @Test
    public void wellFormedShovesAreAccepted() {
        // 挪人的写距离，绊倒写倒地毫秒，换位什么都不写。
        for (Shove good : List.of(PUSH, PUSH.toBuilder().setKind(ShoveKind.SHOVE_PULL).build(),
                PUSH.toBuilder().setKind(ShoveKind.SHOVE_RETREAT).build(), TRIP, SWAP)) {
            TechniqueShoves.validate(good, "shove");
        }
    }

    @Test
    public void malformedShovesAreRejected() {
        // 没种类、距离缺失或越界、绊倒没写倒地或越界、换位写了距离、逼退写了倒地，都拒绝。
        for (Shove bad : List.of(Shove.getDefaultInstance(),
                PUSH.toBuilder().clearDistance().build(),
                PUSH.toBuilder().setDistance(quantity(0, Unit.METER)).build(),
                PUSH.toBuilder().setDistance(quantity(7, Unit.METER)).build(),
                PUSH.toBuilder().setDistance(quantity(1, Unit.RATIO)).build(),
                PUSH.toBuilder().setDownMillis(DOWN_MILLIS).build(),
                TRIP.toBuilder().setDownMillis(0).build(),
                TRIP.toBuilder().setDownMillis(TechniqueShoves.MAX_DOWN_MILLIS + 1).build(),
                TRIP.toBuilder().setDistance(quantity(1, Unit.METER)).build(),
                SWAP.toBuilder().setDistance(quantity(1, Unit.METER)).build())) {
            assertThrows(bad.toString(), IllegalArgumentException.class, () -> TechniqueShoves.validate(bad, "shove"));
        }
    }

    @Test
    public void shoveReplacesKnockback() {
        // 兵器击写了站位还写原版击退，是两套位移叠在一起，拒绝；击退为 0 才收。
        WeaponStrike quiet = strike(Hit.LAST).toBuilder().setKnockback(quantity(0, Unit.RATIO)).setShove(PUSH).build();
        TechniqueCombatEffects.validateStrike(quiet);
        WeaponStrike both = quiet.toBuilder().setKnockback(quantity(1, Unit.RATIO)).build();
        assertThrows(IllegalArgumentException.class, () -> TechniqueCombatEffects.validateStrike(both));
    }

    @Test
    public void shovingTechniquesMustDeclareBodyScaling() {
        // 写了站位却没声明身体加成，等于位移写死；补上就收。
        TechniqueDefinition shoving = definition().toBuilder().addEffects(TechniqueEffect.newBuilder()
                .setAtMillis(WARMUP).setWeaponStrike(strike(Hit.LAST).toBuilder().setShove(PUSH))).build();
        assertThrows(IllegalArgumentException.class, () -> TechniqueShoves.validateScaling(shoving));
        BodyScaling scaling = BodyScaling.newBuilder().addSlotIds("actuator").setAbility(BodyAbility.STRENGTH)
                .setMinimum(quantity(0.5, Unit.RATIO)).setMaximum(quantity(2, Unit.RATIO)).build();
        TechniqueShoves.validateScaling(shoving.toBuilder().setBodyScaling(scaling).build());
        TechniqueShoves.validateScaling(definition());
    }

    @Test
    public void distanceFollowsCasterBuildAndFooting() {
        // 身体加成翻倍推远一倍；对方块头大一倍推近一半；腿伤、蹲着、出腿都推得更远；总倍数夹在上下限里。
        Scale scale = Scale.DEFAULT;
        Footing steady = Footing.STEADY;
        assertEquals(BASE_METERS, scale.meters(BASE_METERS, 1, 1, steady), EPSILON);
        assertEquals(BASE_METERS * 2, scale.meters(BASE_METERS, 2, 1, steady), EPSILON);
        assertEquals(BASE_METERS / 2, scale.meters(BASE_METERS, 1, 0.5, steady), EPSILON);
        double lame = scale.meters(BASE_METERS, 1, 1, new Footing(0.5, false, false));
        assertEquals(BASE_METERS * 2, lame, EPSILON);
        assertTrue(scale.meters(BASE_METERS, 1, 1, new Footing(1, true, false)) > BASE_METERS);
        assertTrue(scale.meters(BASE_METERS, 1, 1, new Footing(1, false, true)) > BASE_METERS);
        assertEquals(BASE_METERS * scale.maximumRatio(), scale.meters(BASE_METERS, 10, 10, steady), EPSILON);
        assertEquals(BASE_METERS * scale.minimumRatio(), scale.meters(BASE_METERS, 0.01, 0.01, steady), EPSILON);
    }

    @Test
    public void onlyAnUnsteadyTargetGoesDown() {
        // 腿过门槛、蹲着、单腿撑着都算站不稳；两腿好好站着的不算。
        Scale scale = Scale.DEFAULT;
        assertFalse(scale.unsteady(Footing.STEADY));
        assertTrue(scale.unsteady(new Footing(scale.unsteadyLegCapability() / 2, false, false)));
        assertTrue(scale.unsteady(new Footing(1, true, false)));
        assertTrue(scale.unsteady(new Footing(1, false, true)));
        assertEquals(DOWN_MILLIS * 2, scale.downMillis(DOWN_MILLIS, 2));
        assertTrue(scale.stumbleMillis(DOWN_MILLIS, 1) < scale.downMillis(DOWN_MILLIS, 1));
    }

    @Test
    public void kicksAreRecognised() {
        // 腿击和选了腿的肢击算出腿；兵器击不算。
        TechniqueDefinition kick = definition().toBuilder().addEffects(TechniqueEffect.newBuilder()
                .setLimbStrike(LimbStrike.newBuilder().setLeg(LegSelection.FRONT_LEG)
                        .setKnockbackKind(LegKnockbackKind.NONE))).build();
        assertTrue(TechniqueShoves.kicks(kick));
        assertFalse(TechniqueShoves.kicks(definition()));
    }

    @Test
    public void scaleRejectsNonsense() {
        // 下限高过上限、踉跄不短于倒地，都拒绝。
        assertThrows(IllegalArgumentException.class, () -> new Scale(0.25, 0.6, 1.3, 1.5, 2, 0.5, 0.25, 3, 0.25));
        assertThrows(IllegalArgumentException.class, () -> new Scale(0.25, 0.6, 1.3, 1.5, 0.5, 2, 0.25, 3, 1));
    }
}
