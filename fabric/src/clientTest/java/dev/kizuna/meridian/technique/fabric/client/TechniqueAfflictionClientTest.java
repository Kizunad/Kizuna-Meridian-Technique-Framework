package dev.kizuna.meridian.technique.fabric.client;

import dev.kizuna.meridian.technique.fabric.world.TechniqueAfflictions;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.CameraType;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * 效果库第 1 项的客户端动图：点穴定身（走来的尸壳被点住、到时再走）和冰封（玩家按住前进也走不动、屏幕结霜）。
 *
 * <p>只在 {@code -Dmeridian.afflictionClientTest=true} 时跑；逐帧截图写进运行目录 screenshots/，交付时拼成 GIF。
 * 帧之间顺带断言位置：定身期间尸壳不动，冰封期间玩家不动。</p>
 */
public final class TechniqueAfflictionClientTest implements FabricClientGameTest {
    private static final Path REPORT = Path.of("../affliction-client-results.txt");
    private static final String SEAL = "meridian_technique:acupoint_seal";
    private static final String FREEZE = "meridian_technique:freeze";
    private static final int STAND_Y = 65;
    private static final double HUSK_DISTANCE = 9;
    private static final double FREEZE_HUSK_DISTANCE = 3.5;
    private static final double SIDE_OFFSET = 1.5;
    private static final int FRAME_TICKS = 3;
    private static final int SETTLE_TICKS = 40;
    private static final int WALK_FRAMES = 8;
    // 点穴 3000 毫秒合 60 刻：撑过 55 刻算够，截满 40 帧（120 刻）还不解算没到时。
    private static final int SEAL_MIN_TICKS = 55;
    private static final int SEAL_FRAMES_LIMIT = 40;
    private static final int RESUME_FRAMES = 12;
    // 冰封 2500 毫秒合 50 刻：撑过 45 刻算够，截满 40 帧还不化算没到时。
    private static final int FREEZE_MIN_TICKS = 45;
    private static final int FREEZE_FRAMES_LIMIT = 40;
    private static final int THAW_FRAMES = 10;
    private static final double STILL = 0.05;
    private static final double MOVED = 0.3;
    private static final double BODY_SCALE = 1;
    private static final double WALK_SPEED = 1;

    @Override
    public void runTest(ClientGameTestContext context) {
        // 别的状态验收同在这个源码集里；不带标记就什么都不做。
        if (!Boolean.getBoolean("meridian.afflictionClientTest")) {
            return;
        }
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            prepare(context, world);
            seal(context, world.getServer());
            freeze(context, world.getServer());
            report(null);
        } catch (RuntimeException | Error failure) {
            report(failure.toString());
            throw failure;
        }
    }

    private static void prepare(ClientGameTestContext context, TestSingleplayerContext world) {
        // 平地、正午、晴天、普通难度；第一人称看向 +Z，HUD 留着让状态图标进画面。
        world.getConnection().waitForChunksRender();
        TestServerContext server = world.getServer();
        server.runCommand("fill -12 64 -4 12 90 20 air");
        server.runCommand("fill -12 64 -4 12 64 20 grass_block");
        server.runCommand("time set noon");
        server.runCommand("weather clear");
        server.runCommand("difficulty normal");
        server.runOnServer(host -> {
            ServerPlayer player = player(host);
            player.setGameMode(GameType.SURVIVAL);
            player.teleportTo(0.5, STAND_Y, 0.5);
            player.setInvulnerable(true /* invulnerable */);
        });
        context.runOnClient(client -> {
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.chatVisibility().set(ChatVisiblity.HIDDEN);
        });
        context.getInput().lookAt(0, 0);
        context.waitTicks(SETTLE_TICKS);
    }

    private static void seal(ClientGameTestContext context, TestServerContext server) {
        // 尸壳朝玩家走几帧，点穴后整段定住，到时自己再走。
        UUID husk = server.computeOnServer(host -> spawnHusk(host, 0, HUSK_DISTANCE));
        Vec3 start = position(server, husk);
        frames(context, "seal-walk", 0, WALK_FRAMES, () -> server.runOnServer(host -> steer(host, husk)));
        Vec3 walked = position(server, husk);
        check(walked.distanceTo(start) > MOVED, "点穴前尸壳没有走近：" + start + " → " + walked);
        server.runOnServer(host -> hit(host, living(host, husk), status(SEAL)));
        context.waitTicks(1);
        int heldFrames = held(context, server, husk);
        context.waitTicks(SETTLE_TICKS);
        Vec3 released = position(server, husk);
        int resumeFirst = WALK_FRAMES + heldFrames;
        frames(context, "seal-resume", resumeFirst, RESUME_FRAMES, () -> server.runOnServer(host -> steer(host, husk)));
        check(position(server, husk).distanceTo(released) > MOVED, "定身到时后尸壳没有再走");
        server.runOnServer(host -> living(host, husk).discard());
    }

    private static void freeze(ClientGameTestContext context, TestServerContext server) {
        // 玩家和身边的尸壳一起冰封；玩家按住前进，画面结霜但走不动；化开后照常走。
        UUID husk = server.computeOnServer(host -> spawnHusk(host, SIDE_OFFSET, FREEZE_HUSK_DISTANCE));
        server.runOnServer(host -> {
            hit(host, player(host), status(FREEZE));
            hit(host, living(host, husk), status(FREEZE));
        });
        context.waitTicks(1);
        Vec3 frozen = server.computeOnServer(host -> player(host).position());
        context.getInput().holdKey(GLFW.GLFW_KEY_W);
        int heldFrames = frozenFrames(context, server, frozen);
        context.waitTicks(1);
        frames(context, "freeze-thaw", heldFrames, THAW_FRAMES);
        context.getInput().releaseKey(GLFW.GLFW_KEY_W);
        check(server.computeOnServer(host -> player(host).position()).distanceTo(frozen) > MOVED,
                "冰封化开后按住前进没有走");
        server.runOnServer(host -> living(host, husk).discard());
    }

    private static int held(ClientGameTestContext context, TestServerContext server, UUID husk) {
        // 定身还在的每一帧都不许挪；解开时按服务端刻数核定身撑够了时长，不按截了几帧算。
        Vec3 sealed = position(server, husk);
        long start = gameTime(server);
        int frame = 0;
        while (frame < SEAL_FRAMES_LIMIT && server.computeOnServer(host -> immobilized(host, husk))) {
            Vec3 drift = position(server, husk).subtract(sealed);
            check(drift.length() < STILL, "定身期间尸壳还在走：第 " + frame + " 帧挪了 " + drift + "；"
                    + server.computeOnServer(host -> describe(living(host, husk))));
            frames(context, "seal-held", WALK_FRAMES + frame, 1, () -> server.runOnServer(host -> steer(host, husk)));
            frame++;
        }
        long lasted = gameTime(server) - start;
        check(lasted >= SEAL_MIN_TICKS, "定身只撑了 " + lasted + " 刻，应不少于 " + SEAL_MIN_TICKS);
        check(frame < SEAL_FRAMES_LIMIT, "定身截了 " + frame + " 帧还没解开");
        return frame;
    }

    private static int frozenFrames(ClientGameTestContext context, TestServerContext server, Vec3 frozen) {
        // 冰封还在的每一帧，按住前进的玩家都不许挪；化开时按服务端刻数核冰封撑够了时长，不按截了几帧算。
        long start = gameTime(server);
        int frame = 0;
        while (frame < FREEZE_FRAMES_LIMIT && server.computeOnServer(host -> playerFrozen(host))) {
            Vec3 drift = server.computeOnServer(host -> player(host).position()).subtract(frozen);
            check(drift.length() < STILL, "冰封期间按住前进还在走：第 " + frame + " 帧挪了 " + drift + "；"
                    + server.computeOnServer(host -> describe(player(host))));
            frames(context, "freeze-held", frame, 1);
            frame++;
        }
        long lasted = gameTime(server) - start;
        check(lasted >= FREEZE_MIN_TICKS, "冰封只撑了 " + lasted + " 刻，应不少于 " + FREEZE_MIN_TICKS);
        check(frame < FREEZE_FRAMES_LIMIT, "冰封截了 " + frame + " 帧还没化开");
        return frame;
    }

    private static boolean playerFrozen(MinecraftServer host) {
        // 服务端玩家身上还有没有冰封带来的定身。
        return TechniqueAfflictions.immobilized(player(host));
    }

    private static boolean immobilized(MinecraftServer host, UUID husk) {
        // 服务端那只尸壳身上还有没有定身。
        return TechniqueAfflictions.immobilized(living(host, husk));
    }

    private static long gameTime(TestServerContext server) {
        // 主世界的服务端刻数，量定身实际撑了多久。
        return server.computeOnServer(host -> host.overworld().getGameTime());
    }

    private static void frames(ClientGameTestContext context, String name, int first, int count) {
        // 不需要每帧驱动的段落。
        frames(context, name, first, count, () -> { });
    }

    private static void frames(ClientGameTestContext context, String name, int first, int count, Runnable eachFrame) {
        // 每隔几刻截一张，编号接着上一段排，拼 GIF 时按文件名排序；每帧先跑一次驱动。
        for (int frame = 0; frame < count; frame++) {
            eachFrame.run();
            String file = String.format("affliction-%s-%03d", name, first + frame);
            context.takeScreenshot(TestScreenshotOptions.of(file).disableCounterPrefix());
            context.waitTicks(FRAME_TICKS);
        }
    }

    private static void hit(MinecraftServer host, LivingEntity target, TargetStatus status) {
        // 走命中入口挂状态，画面里连同这个状态自己的命中粒子和声音一起录下。
        TechniqueAfflictions.strike(new TechniqueAfflictions.Hit(player(host), target, List.of(status), BODY_SCALE));
    }

    private static UUID spawnHusk(MinecraftServer host, double x, double z) {
        // 尸壳白天不着火；玩家无敌时它不会把玩家当目标，走动由每帧的 steer 驱动。
        ServerPlayer player = player(host);
        Husk husk = EntityTypes.HUSK.create(player.level(), EntitySpawnReason.COMMAND);
        husk.setPos(player.position().add(x, 0, z));
        husk.setYRot(180);
        player.level().addFreshEntity(husk);
        return husk.getUUID();
    }

    private static void steer(MinecraftServer host, UUID entity) {
        // 每帧把尸壳的移动目标设在玩家脚下：寻路会被它自己的 AI 改掉，移动控制照移速属性走，定身时属性为 0 就走不动。
        ServerPlayer player = player(host);
        var husk = (Husk) living(host, entity);
        husk.getNavigation().stop();
        husk.getMoveControl().setWantedPosition(player.getX(), player.getY(), player.getZ(), WALK_SPEED);
        husk.getLookControl().setLookAt(player);
    }

    private static TargetStatus status(String id) {
        // 缺省强度 1、用状态自己的时长、必中。
        return TargetStatus.newBuilder().setStatusId(id).build();
    }

    private static String describe(LivingEntity entity) {
        // 定身没站住时把能说明原因的都报出来：移速、速度、着地、身上的效果。
        return "移速 " + entity.getAttributeValue(Attributes.MOVEMENT_SPEED) + "，速度 " + entity.getDeltaMovement()
                + "，着地 " + entity.onGround() + "，效果 " + entity.getActiveEffects();
    }

    private static Vec3 position(TestServerContext server, UUID entity) {
        return server.computeOnServer(host -> living(host, entity).position());
    }

    private static LivingEntity living(MinecraftServer host, UUID entity) {
        // 场景只在主世界。
        return (LivingEntity) host.overworld().getEntity(entity);
    }

    private static ServerPlayer player(MinecraftServer host) {
        return host.getPlayerList().getPlayers().getFirst();
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void report(String failure) {
        // 结果文件首行给 kz 判过没过。
        try {
            Files.writeString(REPORT, "success=" + (failure == null) + "\nfailure=" + failure + "\n");
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
