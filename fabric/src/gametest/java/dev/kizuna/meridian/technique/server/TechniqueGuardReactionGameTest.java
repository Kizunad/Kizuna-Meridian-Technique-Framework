package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniqueGuardReactions;
import dev.kizuna.meridian.technique.fabric.world.TechniqueSettleFeel;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Guard;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.GuardReaction;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Shove;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ShoveKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.server.TechniqueService.StaggerKind;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static dev.kizuna.meridian.technique.server.Fixtures.Shape;
import static dev.kizuna.meridian.technique.server.Fixtures.body;
import static dev.kizuna.meridian.technique.server.Fixtures.quantity;
import static dev.kizuna.meridian.technique.server.Fixtures.withProgress;
import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 守式还手：架住就把来人推开（按守的人身体加成），成架后窗口以内架住的给来人硬直、响瞬格声；
 * 窗口外架住的、没写还手的守式、挡住的是箭，都不还手。
 */
public final class TechniqueGuardReactionGameTest {
    private static final Vec3 ORIGIN = new Vec3(2.5, 1, 1.5);
    private static final double APART = 1.5;
    private static final double LANE = 3;
    private static final double PUSH_METERS = 1;
    private static final double WEAK = 1;
    private static final double STRONG = 2;
    /** 强的那一下至少推出弱的这么多倍（同站位用例的余量）。 */
    private static final double FARTHER = 1.6;
    private static final double MOVED_SHARE = 0.6;
    private static final double STILL = 0.05;
    private static final long WINDOW = 250;
    private static final long INSIDE = 100;
    private static final long OUTSIDE = 400;
    private static final long STAGGER = 600;
    private static final int SETTLE_TICKS = 30;
    private static final int FLOOR_SIZE = 8;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void guardPushShovesTheAttackerFartherForAStrongerGuarder(GameTestHelper context) {
        // 两对人并排，同一个会推的守式各架住一下，守的人身体加成 1 和 2：来人都被推开，后者推得远得多。
        Pair weak = pair(context, 0);
        Pair strong = pair(context, LANE);
        Vec3 weakStart = weak.attacker().position();
        Vec3 strongStart = strong.attacker().position();
        GuardReaction push = GuardReaction.newBuilder().setShove(push()).build();
        List<String> heard = heard(() -> {
            TechniqueGuardReactions.blocked(weak.guarder(), melee(weak), state(push, WEAK, INSIDE));
            TechniqueGuardReactions.blocked(strong.guarder(), melee(strong), state(push, STRONG, INSIDE));
            TechniqueGuardReactions.flush();
        });
        context.assertTrue(heard.equals(List.of("push", "push")), "推开来人该各响一声逼退：" + heard);
        context.runAfterDelay(SETTLE_TICKS, () -> {
            double near = flat(weak.attacker().position().subtract(weakStart));
            double far = flat(strong.attacker().position().subtract(strongStart));
            context.assertTrue(near > PUSH_METERS * MOVED_SHARE, "架住以后来人几乎没被推动：" + near);
            context.assertTrue(far > near * FARTHER, "守的人身体加成翻倍，推得没变远：" + near + " → " + far);
            context.assertTrue(weak.attacker().getZ() > weakStart.z, "把来人往守的人这边推了");
            finish(context, weak, strong);
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void parryInsideTheWindowStaggersTheAttackerAndSoundsApart(GameTestHelper context) {
        // 同一个瞬格守式：成架 100 毫秒就架住的，来人进受击硬直、响瞬格声；成架 400 毫秒才架住的，什么都没有。
        Pair quick = pair(context, 0);
        Pair late = pair(context, LANE);
        GuardReaction parry = GuardReaction.newBuilder().setParryWindowMillis(WINDOW).setStaggerMillis(STAGGER).build();
        List<TechniqueGuardReactions.Settled> settled = new CopyOnWriteArrayList<>();
        List<String> heard;
        try (var listening = TechniqueGuardReactions.listen(settled::add)) {
            heard = heard(() -> {
                TechniqueGuardReactions.blocked(quick.guarder(), melee(quick), state(parry, WEAK, INSIDE));
                TechniqueGuardReactions.blocked(late.guarder(), melee(late), state(parry, WEAK, OUTSIDE));
                TechniqueGuardReactions.flush();
            });
        }
        TechniqueService service = TechniqueFabric.service();
        context.assertTrue(service.staggerRemainingMillis(quick.attacker().getUUID(), StaggerKind.HIT) > 0,
                "窗口内架住，来人没进硬直");
        context.assertTrue(service.staggerRemainingMillis(late.attacker().getUUID()) == 0,
                "窗口外架住的也给了来人硬直");
        context.assertTrue(heard.equals(List.of("parry")), "该只响一声瞬格：" + heard);
        context.assertTrue(settled.size() == 2 && settled.get(0).parried() && !settled.get(1).parried(),
                "瞬格只该在窗口内成立：" + settled);
        finish(context, quick, late);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void guardWithoutReactionOrAgainstArrowsLeavesTheAttackerAlone(GameTestHelper context) {
        // 没写还手的守式照旧只挡；写了还手但挡住的是箭（射手在远处），也不推、不僵。
        Pair plain = pair(context, 0);
        Pair archer = pair(context, LANE);
        Vec3 plainStart = plain.attacker().position();
        Vec3 archerStart = archer.attacker().position();
        GuardReaction both = GuardReaction.newBuilder().setShove(push()).setParryWindowMillis(WINDOW)
                .setStaggerMillis(STAGGER).build();
        GuardState noReaction = new GuardState("body", "cast", reference(), guard(), WEAK, INSIDE);
        AbstractArrow arrow = context.spawn(EntityTypes.ARROW, BlockPos.containing(ORIGIN.add(LANE, 1, 0)));
        var shot = archer.attacker().level().damageSources().arrow(arrow, archer.attacker());
        List<TechniqueGuardReactions.Settled> settled = new CopyOnWriteArrayList<>();
        List<String> heard;
        try (var listening = TechniqueGuardReactions.listen(settled::add)) {
            heard = heard(() -> {
                TechniqueGuardReactions.blocked(plain.guarder(), melee(plain), noReaction);
                TechniqueGuardReactions.blocked(archer.guarder(), shot, state(both, WEAK, INSIDE));
                TechniqueGuardReactions.flush();
            });
        }
        context.assertTrue(settled.isEmpty() && heard.isEmpty(), "不该还手的还手了：" + settled + heard);
        context.runAfterDelay(SETTLE_TICKS, () -> {
            TechniqueService service = TechniqueFabric.service();
            context.assertTrue(flat(plain.attacker().position().subtract(plainStart)) < STILL,
                    "没写还手的守式把人推动了");
            context.assertTrue(flat(archer.attacker().position().subtract(archerStart)) < STILL, "挡住箭也推了射手");
            context.assertTrue(service.staggerRemainingMillis(archer.attacker().getUUID()) == 0, "挡住箭也僵了射手");
            arrow.discard();
            finish(context, plain, archer);
        });
    }

    private static List<String> heard(Runnable settle) {
        // 只在这一次结算期间听结算音。
        List<String> heard = new CopyOnWriteArrayList<>();
        try (TechniqueSettleFeel.Listening listening = TechniqueSettleFeel.listen((name, at) -> heard.add(name))) {
            settle.run();
        }
        return heard;
    }

    private static GuardState state(GuardReaction reaction, double scale, long heldMillis) {
        // 一个冻结了还手的守状态：身体加成和成架时长由用例给。
        return new GuardState("body", "cast", reference(), guard().toBuilder().setReaction(reaction).build(), scale,
                heldMillis);
    }

    private static Guard guard() {
        // 正面 120° 挡住玩家近战、只剩两成的普通守。
        return Guard.newBuilder().setAngle(quantity(120, Unit.DEGREE)).setDamageMultiplier(quantity(0.2, Unit.RATIO))
                .addDamageTags("minecraft:is_player_attack").build();
    }

    private static TechniqueReference reference() {
        // 守式身份只用来标结算，不进目录。
        return TechniqueReference.newBuilder().setId("sample:guard").setVersion(1).build();
    }

    private static Shove push() {
        // 推开的基准米数，同站位的逼退。
        return Shove.newBuilder().setKind(ShoveKind.SHOVE_PUSH).setDistance(quantity(PUSH_METERS, Unit.METER)).build();
    }

    private static net.minecraft.world.damagesource.DamageSource melee(Pair pair) {
        // 近身打来的一下：直接来源和出手的人是同一个。
        return pair.attacker().level().damageSources().mobAttack(pair.attacker());
    }

    private static Pair pair(GameTestHelper context, double east) {
        // 守的人朝南站，来人在它南边；来人绑一个内存身体，才能挨硬直。
        floor(context);
        Mob guarder = stand(context, east, 0);
        Mob attacker = stand(context, east, APART);
        TechniqueGameTestHost.bind(attacker.getUUID(),
                new MemoryHost(withProgress(body(Shape.TENDRIL), TechniqueState.empty())));
        return new Pair(guarder, attacker);
    }

    private static void floor(GameTestHelper context) {
        // 铺一块石头地：脚下是空气的话两人会掉下去，推的距离量不准。
        for (int x = 0; x < FLOOR_SIZE; x++) {
            for (int z = 0; z < FLOOR_SIZE; z++) {
                context.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
            }
        }
    }

    private static Mob stand(GameTestHelper context, double east, double south) {
        // 不自己走动、不设 NoAi（NoAi 的生物不按速度移动，推不动），朝南平视，按站稳算。
        Mob mob = context.spawnWithNoFreeWill(EntityTypes.VINDICATOR, BlockPos.containing(ORIGIN));
        Vec3 at = context.absoluteVec(ORIGIN).add(east, 0, south);
        mob.snapTo(at.x, at.y, at.z, 0, 0);
        mob.setDeltaMovement(Vec3.ZERO);
        mob.setOnGround(true /* onGround */);
        return mob;
    }

    private static double flat(Vec3 delta) {
        // 只量水平距离，被推时的上下跳不算。
        return Math.sqrt(delta.x * delta.x + delta.z * delta.z);
    }

    private static void finish(GameTestHelper context, Pair... pairs) {
        // 先走卸载路径再撤销宿主认领。
        for (Pair pair : pairs) {
            pair.attacker().discard();
            pair.guarder().discard();
            TechniqueGameTestHost.unbind(pair.attacker().getUUID());
        }
        context.succeed();
    }

    private record Pair(LivingEntity guarder, LivingEntity attacker) { }
}
