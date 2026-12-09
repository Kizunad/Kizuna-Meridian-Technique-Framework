package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Quantity;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StrikeShape;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import java.util.List;
import java.util.Optional;

import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/** 用实体碰撞盒验证单体射线和后备锥各自的距离边界，以及纯步法闪避按同一套几何裁定。 */
public final class TechniqueWorldTargetsGameTest {
    private static final double REACH = 3;
    private static final double TARGET_CENTER_DISTANCE = 3.2;
    private static final double FALLBACK_ANGLE = 60;
    private static final double SECTOR_ANGLE = 180;
    private static final float FORWARD_YAW = 0;
    private static final float TURNED_YAW = 90;
    private static final double BLOCKER_DISTANCE = 1.2;
    private static final double EVADER_ORIGIN_DISTANCE = 2.4;
    private static final double SIDESTEP_METERS = 3;
    private static final double SECTOR_STAND_DISTANCE = 2;
    private static final double RETREAT_METERS = 3;
    /** 钉击容许钉住的人挪动的水平距离，与清江渡头席的顿剑直刺同值。 */
    private static final double PINNED_DRIFT = 0.6;
    /** 错步横挪一格，挪出钉击的漂移但仍在扇区里。 */
    private static final double PINNED_SIDESTEP = 1;
    /** 小于漂移的挪动，这一剑照样刺中。 */
    private static final double PINNED_SHUFFLE = 0.3;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void singleTargetUsesCollisionIntersectionWithinReach(GameTestHelper context) {
        // 大实体中心可在距离外，但进入射线距离的碰撞盒仍应命中。
        Pair pair = entities(context);
        var strike = strike(StrikeShape.SINGLE_TARGET, FALLBACK_ANGLE);
        List<LivingEntity> selected = TechniqueWorldTargets.candidates(pair.actor(), strike,
                entity -> entity == pair.target());
        context.assertTrue(selected.equals(List.of(pair.target())), "距离内的大实体碰撞盒被原点距离提前排除");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void singleTargetRayFollowsFrozenFacing(GameTestHelper context) {
        // 朝向冻结在 +z 以后出击者转头看向别处，单体击仍沿冻结的朝向打中正前方的人。
        Pair pair = entities(context);
        pair.actor().setYRot(TURNED_YAW);
        pair.actor().setYHeadRot(TURNED_YAW);
        var strike = strike(StrikeShape.SINGLE_TARGET, FALLBACK_ANGLE);
        List<LivingEntity> frozen = TechniqueWorldTargets.candidates(pair.actor(), strike,
                entity -> entity == pair.target(), FORWARD_YAW);
        context.assertTrue(frozen.equals(List.of(pair.target())), "单体击没有沿冻结朝向，按此刻视线挥空");
        List<LivingEntity> live = TechniqueWorldTargets.candidates(pair.actor(), strike,
                entity -> entity == pair.target());
        context.assertTrue(live.isEmpty(), "没冻结朝向时应按此刻视线，转开后打不到");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void sectorKeepsEntityPositionDistanceLimit(GameTestHelper context) {
        // 扇区没有单体射线，实体位置超出半径时仍应排除。
        Pair pair = entities(context);
        var strike = strike(StrikeShape.SECTOR, SECTOR_ANGLE);
        List<LivingEntity> selected = TechniqueWorldTargets.candidates(pair.actor(), strike,
                entity -> entity == pair.target());
        context.assertTrue(selected.isEmpty(), "单体碰撞盒修正扩大了扇区半径");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void alliedTargetIsLeftToHostPredicate(GameTestHelper context) {
        // 框架不再按同队预筛：宿主谓词接受同队目标时照常入选，敌我只由宿主决定。
        Pair pair = entities(context);
        var scoreboard = context.getLevel().getScoreboard();
        var team = scoreboard.addPlayerTeam("allies_" + pair.actor().getStringUUID());
        try {
            scoreboard.addPlayerToTeam(pair.actor().getScoreboardName(), team);
            scoreboard.addPlayerToTeam(pair.target().getScoreboardName(), team);
            context.assertTrue(pair.actor().isAlliedTo(pair.target()), "两只实体没有进同一队伍");
            var strike = strike(StrikeShape.SINGLE_TARGET, FALLBACK_ANGLE);
            List<LivingEntity> selected = TechniqueWorldTargets.candidates(pair.actor(), strike,
                    entity -> entity == pair.target());
            context.assertTrue(selected.equals(List.of(pair.target())), "同队目标被框架预筛排除，宿主谓词没有生效");
        } finally {
            scoreboard.removePlayerTeam(team);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void dodgeBehindAimedTargetIsNotEvasion(GameTestHelper context) {
        // 单体射线先碰到前面的人，站在他身后起步的人原本就打不到，挪开也不算躲开。
        LivingEntity actor = actor(context);
        LivingEntity blocker = zombie(context, actor.position().add(0, 0, BLOCKER_DISTANCE));
        Vec3 origin = actor.position().add(0, 0, EVADER_ORIGIN_DISTANCE);
        LivingEntity evader = zombie(context, actor.position().add(SIDESTEP_METERS, 0, 0));
        var strike = strike(StrikeShape.SINGLE_TARGET, FALLBACK_ANGLE);
        List<LivingEntity> reached = TechniqueWorldTargets.candidates(actor, strike, entity -> true);
        context.assertTrue(reached.equals(List.of(blocker)), "单体射线没有选中前面的人");
        context.assertFalse(evaded(actor, strike, evader, origin, reached), "被前面的人挡住的起点算成了躲开");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void dodgeBehindWallIsNotEvasion(GameTestHelper context) {
        // 射线被方块截断，墙后的起点原本就打不到，挪开也不算躲开。
        LivingEntity actor = actor(context);
        BlockPos wall = BlockPos.containing(actor.getEyePosition().add(0, 0, BLOCKER_DISTANCE));
        context.getLevel().setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
        Vec3 origin = actor.position().add(0, 0, EVADER_ORIGIN_DISTANCE);
        LivingEntity evader = zombie(context, actor.position().add(SIDESTEP_METERS, 0, 0));
        var strike = strike(StrikeShape.SINGLE_TARGET, FALLBACK_ANGLE);
        context.assertFalse(evaded(actor, strike, evader, origin, List.of()), "墙后的起点算成了躲开");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void standingStillInSectorIsNotEvasion(GameTestHelper context) {
        // 没被这一击选上（例如钉击只打钉住的人）但人还在扇区里，没有躲开任何东西。
        LivingEntity actor = actor(context);
        Vec3 origin = actor.position().add(0, 0, SECTOR_STAND_DISTANCE);
        LivingEntity evader = zombie(context, origin);
        var strike = strike(StrikeShape.SECTOR, SECTOR_ANGLE);
        context.assertFalse(evaded(actor, strike, evader, origin, List.of()), "原地没动的人算成了躲开");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void leavingSectorIsEvasion(GameTestHelper context) {
        // 起点在扇区里、现在退到身后，是真躲开。
        LivingEntity actor = actor(context);
        Vec3 origin = actor.position().add(0, 0, SECTOR_STAND_DISTANCE);
        LivingEntity evader = zombie(context, actor.position().add(0, 0, -RETREAT_METERS));
        var strike = strike(StrikeShape.SECTOR, SECTOR_ANGLE);
        context.assertTrue(evaded(actor, strike, evader, origin, List.of()), "退出扇区的一步没有算成躲开");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pinnedTargetSteppingPastDriftIsEvasion(GameTestHelper context) {
        // 钉击钉住了他，起手后他错步横挪出漂移，人还在扇区里，这一剑刺空：这正是钉击设计里的躲法，要算躲开。
        LivingEntity actor = actor(context);
        Vec3 origin = actor.position().add(0, 0, SECTOR_STAND_DISTANCE);
        LivingEntity evader = zombie(context, origin.add(PINNED_SIDESTEP, 0, 0));
        var strike = pinnedStrike();
        var pin = Optional.of(new TechniqueWorldTargets.Pin(evader, origin));
        context.assertTrue(evadedPinned(actor, strike, evader, origin, pin), "钉住的人错步挪出漂移没有算成躲开");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pinnedTargetShufflingWithinDriftIsNotEvasion(GameTestHelper context) {
        // 钉住的人只挪了漂移以内的一点，这一剑照样刺中他，不算躲开。
        LivingEntity actor = actor(context);
        Vec3 origin = actor.position().add(0, 0, SECTOR_STAND_DISTANCE);
        LivingEntity evader = zombie(context, origin.add(PINNED_SHUFFLE, 0, 0));
        var strike = pinnedStrike();
        var pin = Optional.of(new TechniqueWorldTargets.Pin(evader, origin));
        context.assertFalse(evadedPinned(actor, strike, evader, origin, pin), "漂移以内的挪动算成了躲开");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void bystanderLeavingPinnedSectorIsNotEvasion(GameTestHelper context) {
        // 钉住的是别人，扇区里的旁人这一击本来就选不上，他退出扇区也没躲开什么。
        LivingEntity actor = actor(context);
        Vec3 pinnedAt = actor.position().add(0, 0, SECTOR_STAND_DISTANCE);
        LivingEntity pinned = zombie(context, pinnedAt);
        Vec3 origin = actor.position().add(PINNED_SIDESTEP, 0, SECTOR_STAND_DISTANCE);
        LivingEntity bystander = zombie(context, actor.position().add(0, 0, -RETREAT_METERS));
        var strike = pinnedStrike();
        var pin = Optional.of(new TechniqueWorldTargets.Pin(pinned, pinnedAt));
        context.assertFalse(evadedPinned(actor, strike, bystander, origin, pin), "钉击扇区里的旁人退开算成了躲开");
        context.succeed();
    }

    private static boolean evadedPinned(LivingEntity actor, WeaponStrike strike, LivingEntity evader, Vec3 origin,
                                        Optional<TechniqueWorldTargets.Pin> pin) {
        // 和兵器执行器同一种接法：钉击这一刻谁都没刺中，闪避按钉击的选人规则判。
        var rule = TechniqueWorldTargets.dodgeRule(actor, strike, entity -> true, FORWARD_YAW, pin);
        return TechniqueDodges.evaded(evader, origin, rule, List.of());
    }

    private static WeaponStrike pinnedStrike() {
        // 扇区钉击：扇区与普通扇区同宽，另带钉住后容许的漂移。
        return strike(StrikeShape.SECTOR, SECTOR_ANGLE).toBuilder()
                .setPinnedDrift(quantity(PINNED_DRIFT, Unit.METER))
                .build();
    }

    private static boolean evaded(LivingEntity actor, WeaponStrike strike, LivingEntity evader, Vec3 origin,
                                  List<LivingEntity> reached) {
        // 和兵器执行器同一种接法：起点与现位都按本击的选人几何判。
        return TechniqueDodges.evaded(evader, origin,
                (target, position) -> TechniqueWorldTargets.wouldStrike(actor, strike, entity -> true, FORWARD_YAW,
                        target, position),
                reached);
    }

    private static LivingEntity actor(GameTestHelper context) {
        // 出击者朝 +z 平视，禁用 AI 保持朝向。
        var actor = context.spawn(EntityTypes.VINDICATOR, 1, 1, 1);
        actor.setNoAi(true /* aiDisabled */);
        actor.setYRot(FORWARD_YAW);
        actor.setXRot(0);
        return actor;
    }

    private static LivingEntity zombie(GameTestHelper context, Vec3 position) {
        // 旁人放在给定位置，禁用 AI 不让它自己走动。
        var zombie = context.spawn(EntityTypes.ZOMBIE, 1, 1, 1);
        zombie.setNoAi(true /* aiDisabled */);
        zombie.setPos(position);
        return zombie;
    }

    private static Pair entities(GameTestHelper context) {
        // 两个实体共用测试结构坐标，禁用 AI 保持几何不受寻路改变。
        var actor = context.spawn(EntityTypes.VINDICATOR, 1, 1, 1);
        var target = context.spawn(EntityTypes.IRON_GOLEM, 1, 1, 1);
        actor.setNoAi(true /* aiDisabled */);
        target.setNoAi(true /* aiDisabled */);
        actor.setYRot(FORWARD_YAW);
        actor.setXRot(0);
        Vec3 targetPosition = actor.position().add(0, 0, TARGET_CENTER_DISTANCE);
        target.setPos(targetPosition);
        return new Pair(actor, target);
    }

    private static WeaponStrike strike(StrikeShape shape, double angle) {
        // 几何 helper 仅读范围字段，协议完整性由独立服务契约测试覆盖。
        Quantity distance = quantity(REACH, Unit.METER);
        Quantity sectorAngle = quantity(angle, Unit.DEGREE);
        Quantity offset = quantity(0, Unit.DEGREE);
        return WeaponStrike.newBuilder()
                .setShape(shape)
                .setDistance(distance)
                .setAngle(sectorAngle)
                .setFacingOffset(offset)
                .build();
    }

    private static Quantity quantity(double value, Unit unit) {
        // 数值携带协议单位，避免测试依赖字段缺省。
        return Quantity.newBuilder()
                .setValue(value)
                .setUnit(unit)
                .build();
    }

    private record Pair(LivingEntity actor, LivingEntity target) { }
}
