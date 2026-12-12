package dev.kizuna.meridian.technique.fabric.client;

import dev.kizuna.meridian.technique.fabric.world.TechniqueConditionEffect;
import dev.kizuna.meridian.technique.server.TechniqueConditions;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tomlj.Toml;
import org.tomlj.TomlParseResult;

/**
 * 眩晕时本人视角的轻晃：身上有带 daze 的通用状态就慢慢晃，状态没了慢慢停。
 * 存在 config/meridian-technique-feel.toml 的 daze_sway（缺省开）；关了只是不晃，眩晕别的后果照旧。
 */
public final class TechniqueDazeSwayClient {
    private static final String KEY = "daze_sway";
    private static final Logger LOG = LoggerFactory.getLogger("meridian_technique/daze_sway");
    /** 左右晃一个来回约三秒，上下比它快一点、错开相位，合起来不是死板的钟摆。 */
    private static final double YAW_HERTZ = 0.33;
    private static final double PITCH_HERTZ = 0.47;
    private static final double PITCH_PHASE = 1.3;
    private static final double PITCH_SHARE = 0.5;
    /** 每刻向目标摆幅靠近的比例：挂上和解开都约一秒过渡，不突然一跳。 */
    private static final double EASE_PER_TICK = 0.1;
    private static final double SECONDS_PER_TICK = 0.05;
    private static final double TWO_PI = Math.PI * 2;
    private static boolean enabled = true;
    private static double amplitude;
    private static long ticks;

    private TechniqueDazeSwayClient() {
        // 只有静态入口。
    }

    static void initialize() {
        // 进世界读一次开关；每刻按身上眩晕的强度收放摆幅。
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> enabled = loadSafely());
        ClientTickEvents.END_CLIENT_TICK.register(TechniqueDazeSwayClient::tick);
    }

    private static boolean loadSafely() {
        // 配置写坏了不拦进世界，照缺省开着并记一笔。
        try {
            return parse(TechniqueFeelFile.read(TechniqueFeelSettings.DEFAULTS));
        } catch (RuntimeException failure) {
            LOG.warn("眩晕视角开关没读到，照开着处理：{}", failure.getMessage());
            return true;
        }
    }

    static boolean parse(String text) {
        // 没写按开着算；写错类型直接报错，不悄悄当成默认。
        TomlParseResult toml = Toml.parse(text);
        if (toml.hasErrors()) {
            throw new IllegalArgumentException(TechniqueFeelFile.NAME + " 写错了：" + toml.errors().getFirst());
        }
        Boolean value = toml.getBoolean(KEY);
        return value == null || value;
    }

    private static void tick(Minecraft client) {
        // 暂停时不走钟；关了开关或没进世界时摆幅归零。
        if (client.isPaused()) {
            return;
        }
        ticks++;
        double target = enabled && client.player != null ? swayDegrees(client.player) : 0;
        amplitude += (target - amplitude) * EASE_PER_TICK;
    }

    static double swayDegrees(LivingEntity entity) {
        // 身上几个带眩晕的状态取晃得最大的那个。
        double widest = 0;
        for (MobEffectInstance instance : entity.getActiveEffects()) {
            if (instance.getEffect().value() instanceof TechniqueConditionEffect condition
                    && condition.status().getCondition().hasDaze()) {
                double strength = TechniqueConditions.strength(instance.getAmplifier());
                widest = Math.max(widest,
                        TechniqueConditions.viewSwayDegrees(condition.status().getCondition().getDaze(), strength));
            }
        }
        return widest;
    }

    public static float yawOffset(float partialTick) {
        // 叠在镜头朝向上的左右偏角。
        return (float) (amplitude * Math.sin(TWO_PI * YAW_HERTZ * seconds(partialTick)));
    }

    public static float pitchOffset(float partialTick) {
        // 叠在镜头朝向上的上下偏角，幅度是左右的一半。
        return (float) (amplitude * PITCH_SHARE * Math.sin(TWO_PI * PITCH_HERTZ * seconds(partialTick) + PITCH_PHASE));
    }

    private static double seconds(float partialTick) {
        return (ticks + partialTick) * SECONDS_PER_TICK;
    }
}
