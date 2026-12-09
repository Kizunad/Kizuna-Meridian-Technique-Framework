package dev.kizuna.meridian.technique.fabric.world;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/** 跃步的两道服务端关口：着地由服务端自己看脚下碰撞；请求包每 tick 最多处理一个，体力被拒后短冷却。 */
public final class TechniqueLeapGuardGameTest {
    private static final BlockPos FLOOR = new BlockPos(1, 1, 1);
    private static final double AIR_HEIGHT = 3;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void clientClaimedGroundInMidAirIsNotGrounded(GameTestHelper context) {
        // 客户端谎报着地：脚下三格是空气，服务端不能当成站在地上收费起跳。
        context.setBlock(FLOOR, Blocks.STONE);
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        Vec3 top = context.absoluteVec(Vec3.atBottomCenterOf(FLOOR.above()));
        player.snapTo(top.x, top.y + AIR_HEIGHT, top.z, 0, 0);
        player.setDeltaMovement(Vec3.ZERO);
        player.setOnGround(true);
        context.assertTrue(!TechniqueLeaps.grounded(player), "半空中信了客户端的着地标记");
        player.snapTo(top.x, top.y, top.z, 0, 0);
        context.assertTrue(TechniqueLeaps.grounded(player), "站在石头上却判成没着地");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void requestsAreThrottledPerTickAndAfterRejection(GameTestHelper context) {
        // 同一 tick 只处理第一个请求包；体力被拒后冷却期内的包不再重走付费，冷却过后恢复。
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        context.assertTrue(TechniqueLeapNetworking.admit(player), "第一个请求包被丢弃");
        context.assertTrue(!TechniqueLeapNetworking.admit(player), "同一 tick 的第二个请求包也被处理");
        TechniqueLeapNetworking.noteRejected(player);
        context.runAfterDelay(1, () -> context.assertTrue(!TechniqueLeapNetworking.admit(player),
                "体力被拒后的冷却期内又重走了一遍付费"));
        context.runAfterDelay(TechniqueLeapNetworking.REJECT_COOLDOWN_TICKS + 2, () -> {
            context.assertTrue(TechniqueLeapNetworking.admit(player), "冷却过后请求仍被丢弃");
            context.succeed();
        });
    }
}
