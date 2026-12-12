package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HitPresentation;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import dev.kizuna.meridian.technique.server.TechniqueConditions;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 眩晕、岔气：眩晕的 NPC 出手朝向偏开、偏角不过封顶，玩家不偏；眩晕压出式速度、岔气压回复，都不低于下限；
 * 岔气挂上时往外发打断运功的事件，眩晕不发。
 */
public final class TechniqueDazeWindingGameTest {
    private static final String DAZED = "meridian_technique:dazed";
    private static final String WINDED = "meridian_technique:winded";
    private static final Vec3 ORIGIN = new Vec3(1.5, 1, 1.5);
    private static final double BODY_SCALE = 1;
    private static final double STRONG_BODY = 3;
    private static final double MAX_AIM_SPREAD = 30;
    private static final int SAMPLES = 64;
    private static final double EXACT = 1e-6;
    /** 原版转头用查表正弦，方向长度有十万分之几的误差；一毫米相当于偏不到四度。 */
    private static final double AHEAD_TOLERANCE = 1e-3;
    /** 岔气事件只能注册不能摘，测试按 UUID 记下谁收到过。 */
    private static final Set<UUID> WINDED_SEEN = new HashSet<>();
    private static boolean listening;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void dazedNpcAimsOffWithinTheSpreadAndPlayersDoNot(GameTestHelper context) {
        // 没眩晕的不偏；眩晕后每一击的朝向都在偏角以内、而且确实有偏开的；眩晕的玩家照常用自己的朝向。
        Mob husk = husk(context);
        context.assertTrue(TechniqueDazeWinding.dazedFacing(husk) == null, "没眩晕也偏了");
        TechniqueAfflictions.apply(husk, status(DAZED), BODY_SCALE);
        double spread = TechniqueDazeWinding.aimSpreadDegrees(husk);
        context.assertTrue(spread > 0 && spread <= MAX_AIM_SPREAD, "眩晕偏角不在 (0, 30] 里：" + spread);
        boolean drifted = false;
        for (int sample = 0; sample < SAMPLES; sample++) {
            double offset = TechniqueDazeWinding.dazedFacing(husk) - husk.getYRot();
            context.assertTrue(Math.abs(offset) <= spread + EXACT, "朝向偏出了偏角：" + offset + " > " + spread);
            drifted |= Math.abs(offset) > EXACT;
        }
        context.assertTrue(drifted, "眩晕的 NPC 出手一次都没偏");
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        TechniqueAfflictions.apply(player, status(DAZED), BODY_SCALE);
        context.assertTrue(TechniqueDazeWinding.dazedFacing(player) == null, "玩家眩晕也被系统偏了准头");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void strongerHitsDazeHarderButNeverPastTheCaps(GameTestHelper context) {
        // 眩晕压出式速度，身体加成越高压得越狠但不低于下限；岔气压回复同理；偏角越大但不过封顶。
        Mob light = husk(context);
        Mob heavy = husk(context);
        context.assertTrue(TechniqueDazeWinding.castTempo(light) == TechniqueConditions.IDENTITY, "没眩晕也变慢了");
        TechniqueAfflictions.apply(light, status(DAZED), BODY_SCALE);
        TechniqueAfflictions.apply(heavy, status(DAZED), STRONG_BODY);
        double lightTempo = TechniqueDazeWinding.castTempo(light);
        double heavyTempo = TechniqueDazeWinding.castTempo(heavy);
        context.assertTrue(lightTempo < TechniqueConditions.IDENTITY, "眩晕没压出式速度");
        context.assertTrue(heavyTempo <= lightTempo && heavyTempo >= TechniqueConditions.MIN_DAZE_TEMPO,
                "重击的眩晕没更慢或低过下限：" + heavyTempo);
        context.assertTrue(TechniqueDazeWinding.aimSpreadDegrees(heavy) <= MAX_AIM_SPREAD, "偏角过了封顶");
        context.assertTrue(TechniqueDazeWinding.recoveryMultiplier(light) == TechniqueConditions.IDENTITY,
                "眩晕不该压回复");
        TechniqueAfflictions.apply(light, status(WINDED), STRONG_BODY);
        double recovery = TechniqueDazeWinding.recoveryMultiplier(light);
        context.assertTrue(recovery < TechniqueConditions.IDENTITY
                && recovery >= TechniqueConditions.MIN_WINDED_RECOVERY, "岔气回复倍数不在下限和 1 之间：" + recovery);
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void windedAnnouncesTheBreathingInterruptAndDazedDoesNot(GameTestHelper context) {
        // 人体附属靠这个事件打断运功和吐纳：岔气挂上就发，眩晕不发。
        listen();
        Mob dazed = husk(context);
        Mob winded = husk(context);
        TechniqueAfflictions.apply(dazed, status(DAZED), BODY_SCALE);
        TechniqueAfflictions.apply(winded, status(WINDED), BODY_SCALE);
        context.assertTrue(WINDED_SEEN.contains(winded.getUUID()), "岔气挂上没发打断运功的事件");
        context.assertTrue(!WINDED_SEEN.contains(dazed.getUUID()), "眩晕也发了打断运功的事件");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void starsSitOnTheHeadAndBreathLeavesTheFace(GameTestHelper context) {
        // 金星出在头顶正中；散气出在脸前，人转了头也跟着转，不会跑到脑后。
        Mob husk = husk(context);
        Vec3 stars = TechniqueAfflictions.particleOrigin(husk, presentation(DAZED));
        context.assertTrue(stars.distanceTo(husk.position().add(0, husk.getBbHeight(), 0)) < EXACT,
                "金星不在头顶：" + stars);
        for (float yaw : new float[] {0, 90, -135}) {
            husk.setYHeadRot(yaw);
            Vec3 breath = TechniqueAfflictions.particleOrigin(husk, presentation(WINDED));
            Vec3 ahead = breath.subtract(husk.position()).multiply(1, 0, 1);
            double facing = ahead.dot(Vec3.directionFromRotation(0, yaw));
            context.assertTrue(facing > husk.getBbWidth() / 2 && Math.abs(facing - ahead.length()) < AHEAD_TOLERANCE,
                    "散气不在脸的正前方：转头 " + yaw + "，偏移 " + ahead);
            context.assertTrue(breath.y > husk.getY(0.5) && breath.y < husk.getY(1), "散气不在嘴的高度：" + breath);
        }
        context.succeed();
    }

    private static HitPresentation presentation(String status) {
        // 取随包数据里这个状态的命中表现。
        return TechniqueStatusBenefits.get(status).benefit().getCondition().getPresentation();
    }

    private static synchronized void listen() {
        // 整个测试服只注册一次。
        if (!listening) {
            listening = true;
            TechniqueDazeWinding.WINDED.register((target, status) -> WINDED_SEEN.add(target.getUUID()));
        }
    }

    private static Mob husk(GameTestHelper context) {
        // 关掉 AI 的尸壳：白天不着火，不会自己走开。
        Mob husk = context.spawnWithNoFreeWill(EntityTypes.HUSK, BlockPos.containing(ORIGIN));
        husk.setNoAi(true /* noAi */);
        return husk;
    }

    private static TargetStatus status(String id) {
        return TargetStatus.newBuilder().setStatusId(id).build();
    }
}
