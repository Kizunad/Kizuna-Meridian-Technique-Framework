package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Exploit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ExploitCondition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ExploitState;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LaunchProjectile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Placement;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ProjectileWeaponCategory;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Shove;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ShoveKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import org.junit.Test;

import static dev.kizuna.meridian.technique.server.Fixtures.quantity;
import static dev.kizuna.meridian.technique.server.ProjectileTechniqueFixtures.projectile;
import static dev.kizuna.meridian.technique.server.ProjectileTechniqueFixtures.shot;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * 弹丸的落点（允许的组）和接续：纯新增，不写照旧；写了按打击的规矩校验，接续不收站位和挂状态。
 */
public class TechniqueProjectileLandingTest {
    private static final double DOSE = 1.5;
    private static final long STAGGER = 400;

    @Test
    public void unwrittenProjectilesAreUnchanged() {
        // 没写这两项的弹丸照旧通过校验，也读不出接续：旧书不受影响。
        LaunchProjectile plain = projectile(ProjectileWeaponCategory.BOW);
        TechniqueProjectiles.validate(plain);
        assertFalse(plain.hasPlacement());
        assertFalse(plain.hasExploit());
        assertTrue(TechniqueExploits.exploit(shot(plain, 0)).isEmpty());
    }

    @Test
    public void placementOnAProjectileIsCheckedLikeAStrike() {
        // 主组必填，低头、抬头组可省；主组空的拒绝。
        LaunchProjectile allowed = projectile(ProjectileWeaponCategory.BOW).toBuilder()
                .setPlacement(Placement.newBuilder().setMain("torso").setLow("legs").setHigh("head")).build();
        TechniqueProjectiles.validate(allowed);
        LaunchProjectile empty = projectile(ProjectileWeaponCategory.BOW).toBuilder()
                .setPlacement(Placement.newBuilder().setLow("legs")).build();
        assertThrows(IllegalArgumentException.class, () -> TechniqueProjectiles.validate(empty));
    }

    @Test
    public void projectileExploitTakesDoseAndStaggerButNotShoveOrStatuses() {
        // 剂量、硬直、落点、不被挡能写；站位、命中挂状态要施放者在场，弹丸写了就拒。
        LaunchProjectile dosed = withExploit(exploit().setStaggerMillis(STAGGER).build());
        TechniqueProjectiles.validate(dosed);
        assertEquals(dosed.getExploit(), TechniqueExploits.exploit(shot(dosed, 0)).orElseThrow());
        LaunchProjectile shoving = withExploit(exploit().setShove(Shove.newBuilder()
                .setKind(ShoveKind.SHOVE_PUSH).setDistance(quantity(1, Unit.METER))).build());
        assertThrows(IllegalArgumentException.class, () -> TechniqueProjectiles.validate(shoving));
        LaunchProjectile status = withExploit(exploit().addTargetStatuses(TargetStatus.newBuilder()
                .setStatusId("sample:poison")).build());
        assertThrows(IllegalArgumentException.class, () -> TechniqueProjectiles.validate(status));
    }

    @Test
    public void projectileExploitWithStaggerNeedsBodyScaling() {
        // 接续写了硬直就按身体缩放：式上没声明身体加成的拒绝，和打击一样。
        LaunchProjectile staggering = withExploit(exploit().setStaggerMillis(STAGGER).build());
        TechniqueDefinition unscaled = TechniqueDefinition.newBuilder().addEffects(shot(staggering, 0)).build();
        assertThrows(IllegalArgumentException.class, () -> TechniqueExploits.validateScaling(unscaled));
    }

    private static Exploit.Builder exploit() {
        // 目标硬直中，伤害再乘一点五。
        return Exploit.newBuilder()
                .addAny(ExploitCondition.newBuilder().setState(ExploitState.EXPLOIT_STAGGERED))
                .setDoseMultiplier(quantity(DOSE, Unit.RATIO));
    }

    private static LaunchProjectile withExploit(Exploit exploit) {
        // 在测试弓箭上挂一条接续。
        return projectile(ProjectileWeaponCategory.BOW).toBuilder().setExploit(exploit).build();
    }
}
