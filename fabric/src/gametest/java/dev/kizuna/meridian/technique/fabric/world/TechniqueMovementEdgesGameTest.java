package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LeapProfile;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;
import java.util.List;

import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 位移的边角情形：跃步轨迹跟着实体的生命周期走，死了、卸载了、被传走了都要结束，等它落地的回调拿到 CANCELLED；
 * 定距短移的方向没有水平分量时按走不了算。
 */
public final class TechniqueMovementEdgesGameTest {
    private static final double TELEPORT_DISTANCE = 10;
    private static final double SHOVE_DISTANCE = 0.5;
    private static final int TICK_END = 2;
    private static final float LETHAL_DAMAGE = 1000;
    private static final int STEP_FLOOR = 4;
    private static final double STEP_DISTANCE = 2;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void deathEndsLeapAndReportsCancelled(GameTestHelper context) {
        // 半空中被打死：死亡回调当场收掉轨迹。
        var actor = context.spawn(EntityTypes.HUSK, 1, 2, 1);
        actor.setNoAi(true /* aiDisabled */);
        List<TechniqueLeaps.LeapResult> results = leap(actor);
        var level = context.getLevel();
        actor.hurtServer(level, level.damageSources().generic(), LETHAL_DAMAGE);
        context.assertTrue(!actor.isAlive(), "致死伤害没打死");
        context.assertTrue(!TechniqueLeaps.leaping(actor), "死了还挂着跃步轨迹");
        context.assertTrue(results.equals(List.of(TechniqueLeaps.LeapResult.CANCELLED)),
                "死亡后等落地的回调没收到 CANCELLED：" + results);
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void unloadEndsLeapAtTickEnd(GameTestHelper context) {
        // 卸载回调里只登记，tick 末尾再收；之后 travel 再也不会来，回调必须在这里发。
        var actor = context.spawn(EntityTypes.HUSK, 1, 2, 1);
        actor.setNoAi(true /* aiDisabled */);
        List<TechniqueLeaps.LeapResult> results = leap(actor);
        actor.discard();
        context.runAfterDelay(TICK_END, () -> {
            context.assertTrue(!TechniqueLeaps.leaping(actor), "卸载后还挂着跃步轨迹");
            context.assertTrue(results.equals(List.of(TechniqueLeaps.LeapResult.CANCELLED)),
                    "卸载后等落地的回调没收到 CANCELLED：" + results);
            context.succeed();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void teleportOrWorldChangeCountsAsDisplaced(GameTestHelper context) {
        // 两次 travel 之间被挪开十格，或者换了世界，轨迹不能接着按旧位置飞；挤推半格不算。
        var actor = context.spawn(EntityTypes.HUSK, 1, 2, 1);
        actor.setNoAi(true /* aiDisabled */);
        leap(actor);
        TechniqueLeapFlight flight = ((TechniqueLeapAccess) actor).meridian$getLeap();
        context.assertTrue(!TechniqueLeaps.displaced(actor, flight), "第一次 travel 前就判成被传走");
        flight.level = actor.level();
        flight.lastPosition = actor.position();
        actor.setPos(actor.position().add(SHOVE_DISTANCE, 0, 0));
        context.assertTrue(!TechniqueLeaps.displaced(actor, flight), "挤推半格被当成传送");
        actor.setPos(actor.position().add(TELEPORT_DISTANCE, 0, 0));
        context.assertTrue(TechniqueLeaps.displaced(actor, flight), "被传开十格仍接着飞");
        actor.setPos(flight.lastPosition);
        for (var other : context.getLevel().getServer().getAllLevels()) {
            if (other != actor.level()) {
                flight.level = other;
                break;
            }
        }
        context.assertTrue(flight.level != actor.level(), "测试服只有一个世界，换不了");
        context.assertTrue(TechniqueLeaps.displaced(actor, flight), "换了世界仍接着飞");
        ((TechniqueLeapAccess) actor).meridian$setLeap(null);
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void stepWithoutHorizontalDirectionReachesNothing(GameTestHelper context) {
        // 站在石板上朝正下方、正上方定距短移：一步也走不了，交给调用方按受阻处理；朝水平方向照常量出距离。
        for (int x = 0; x < STEP_FLOOR; x++) {
            context.setBlock(new BlockPos(x, 1, 1), Blocks.STONE);
        }
        var actor = context.spawn(EntityTypes.HUSK, new Vec3(0.5, 2, 1.5));
        actor.setNoAi(true /* aiDisabled */);
        context.assertTrue(TechniqueWorldSteps.reach(actor, new Vec3(0, -1, 0), STEP_DISTANCE) == 0,
                "朝正下方量出了能走的距离");
        context.assertTrue(TechniqueWorldSteps.reach(actor, new Vec3(0, 1, 0), STEP_DISTANCE) == 0,
                "朝正上方量出了能走的距离");
        context.assertTrue(TechniqueWorldSteps.reach(actor, new Vec3(1, 0, 0), STEP_DISTANCE) > 0,
                "沿石板水平方向反而走不了");
        context.succeed();
    }

    private static List<TechniqueLeaps.LeapResult> leap(LivingEntity actor) {
        // 直接挂一条轨迹，不走起跳收费；记下完成回调收到的结果。
        var results = new ArrayList<TechniqueLeaps.LeapResult>();
        var start = new TechniqueLeapFlight.Start(LeapProfile.getDefaultInstance(), "leap_lifecycle",
                actor.getY(), actor.position(), new Vec3(0, 0.4, 0), "leap_lifecycle_cast",
                TechniqueLeapFlight.WallCollisionPolicy.CONTINUE, results::add, target -> { });
        ((TechniqueLeapAccess) actor).meridian$setLeap(new TechniqueLeapFlight(start));
        return results;
    }
}
