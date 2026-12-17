package dev.kizuna.meridian.technique.fabric.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.GameType;

/**
 * 视野不随自家移速修正跳：自家修正把移速压到 0 或翻倍时视野不变，原版缓慢药水照常收窄视野。
 *
 * <p>跟状态图标验收同一个客户端运行；失败时把状态验收的报告改成失败，kz 据此判定。</p>
 */
public final class TechniqueFovClientTest implements FabricClientGameTest {
    private static final Path REPORT = Path.of("../fov-client-results.txt");
    private static final Path STATUS_REPORT = Path.of("../status-client-results.txt");
    private static final Identifier OURS = Identifier.fromNamespaceAndPath("meridian_technique", "fov_test");
    private static final int SYNC_TICKS = 10;
    private static final double STILL_FOV = 1;
    private static final double TOLERANCE = 0.001;
    private static final double NARROWED = 0.95;
    private static final double STOPPED = -1;
    private static final double DOUBLED = 1;
    private static final int SLOWNESS_TICKS = 200;
    private static final int SLOWNESS_LEVEL = 1;

    @Override
    public void runTest(ClientGameTestContext context) {
        // 挂状态动图另跑，这里让开；其余场合跟状态验收一起跑。
        if (Boolean.getBoolean("meridian.afflictionClientTest")) {
            return;
        }
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            world.getConnection().waitForChunksRender();
            TestServerContext server = world.getServer();
            server.runOnServer(host -> player(host).setGameMode(GameType.SURVIVAL));
            context.waitTicks(SYNC_TICKS);
            String plain = expect(context, "站着不动", STILL_FOV);
            String stopped = ours(context, server, STOPPED, "自家修正移速归零");
            String doubled = ours(context, server, DOUBLED, "自家修正移速翻倍");
            String slowed = slowness(context, server);
            report(String.join("\n", plain, stopped, doubled, slowed), null);
        } catch (RuntimeException | Error failure) {
            report("", failure.toString());
            throw failure;
        }
    }

    private static String ours(ClientGameTestContext context, TestServerContext server, double amount, String label) {
        // 服务端挂自家命名空间的移速修正，等同步到客户端后视野仍是站立时的 1。
        server.runOnServer(host -> player(host).getAttribute(Attributes.MOVEMENT_SPEED).addOrUpdateTransientModifier(
                new AttributeModifier(OURS, amount, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL)));
        context.waitTicks(SYNC_TICKS);
        boolean synced = context.computeOnClient(client -> client.player.getAttribute(Attributes.MOVEMENT_SPEED)
                .hasModifier(OURS));
        check(synced, label + "：修正没同步到客户端，测不出视野");
        String line = expect(context, label, STILL_FOV);
        server.runOnServer(host -> player(host).getAttribute(Attributes.MOVEMENT_SPEED).removeModifier(OURS));
        context.waitTicks(SYNC_TICKS);
        return line;
    }

    private static String slowness(ClientGameTestContext context, TestServerContext server) {
        // 原版缓慢药水的修正在 minecraft 命名空间下，视野照原版收窄。
        server.runOnServer(host -> player(host).addEffect(
                new MobEffectInstance(MobEffects.SLOWNESS, SLOWNESS_TICKS, SLOWNESS_LEVEL)));
        context.waitTicks(SYNC_TICKS);
        double fov = fov(context);
        check(fov < NARROWED, "原版缓慢药水没有收窄视野：" + fov);
        server.runOnServer(host -> player(host).removeAllEffects());
        context.waitTicks(SYNC_TICKS);
        return "原版缓慢药水 视野=" + fov;
    }

    private static String expect(ClientGameTestContext context, String label, double expected) {
        // 取客户端本地玩家的视野倍率，跟期望值比。
        double fov = fov(context);
        check(Math.abs(fov - expected) < TOLERANCE, label + "：视野应为 " + expected + "，实际 " + fov);
        return label + " 视野=" + fov;
    }

    private static double fov(ClientGameTestContext context) {
        // 第一人称、原版视野效果强度 1。
        return context.computeOnClient(client -> (double) client.player.getFieldOfViewModifier(true, 1));
    }

    private static ServerPlayer player(MinecraftServer host) {
        // 单人世界只有一个玩家。
        return host.getPlayerList().getPlayers().getFirst();
    }

    private static void check(boolean condition, String message) {
        // 断言失败直接抛出，由入口写报告。
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void report(String lines, String failure) {
        // 写自己的结果；失败时把状态验收报告也改成失败，kz 只看那一份。
        try {
            Files.writeString(REPORT, "success=" + (failure == null) + "\nfailure=" + failure + "\n" + lines + "\n");
            if (failure != null) {
                Files.writeString(STATUS_REPORT, "success=false\nfailure=视野验收没过，见 fov-client-results.txt\n");
            }
        } catch (IOException exception) {
            throw new IllegalStateException("写视野验收报告失败", exception);
        }
    }
}
