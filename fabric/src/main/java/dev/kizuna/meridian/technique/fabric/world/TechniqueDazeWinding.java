package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ConditionProfile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusBenefit;
import dev.kizuna.meridian.technique.server.TechniqueConditions;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.EventFactory;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.UUID;
import java.util.function.ToDoubleBiFunction;

/**
 * 眩晕、岔气两类状态给别的附属读的入口（状态本身是数据登记的通用状态，带 daze / winding 字段）。
 *
 * <p>出式变慢由本库在起手时乘进去；NPC 出手挑目标时本库按 {@link #aimSpreadDegrees} 把朝向随机偏开（玩家自己瞄，不偏）；
 * 人体读 {@link #recoveryMultiplier} 压耐力、内息回复，并监听 {@link #WINDED} 打断运功和吐纳。</p>
 */
public final class TechniqueDazeWinding {
    /** 岔气挂上或刷新的那一刻（服务端）。只对声明了打断运功的状态发。 */
    public static final Event<Winded> WINDED = EventFactory.createArrayBacked(Winded.class,
            listeners -> (target, status) -> {
                for (Winded listener : listeners) {
                    listener.winded(target, status);
                }
            });

    private TechniqueDazeWinding() {
        // 只读身上的原版效果实例，不另存状态。
    }

    public static double castTempo(LivingEntity entity) {
        // 身上几个眩晕取最慢的那个；没有就是原速。
        return extreme(entity, TechniqueConditions.IDENTITY, true /* lowest */, (profile, strength) ->
                profile.hasDaze() ? TechniqueConditions.dazeTempo(profile.getDaze(), strength)
                        : TechniqueConditions.IDENTITY);
    }

    public static double aimSpreadDegrees(LivingEntity entity) {
        // 身上几个眩晕取偏得最大的那个；没有就是 0。
        return extreme(entity, 0, false /* lowest */, (profile, strength) ->
                profile.hasDaze() ? TechniqueConditions.aimSpreadDegrees(profile.getDaze(), strength) : 0);
    }

    public static double recoveryMultiplier(LivingEntity entity) {
        // 身上几个岔气取压得最狠的那个；没有就是 1。
        return extreme(entity, TechniqueConditions.IDENTITY, true /* lowest */, (profile, strength) ->
                profile.hasWinding() ? TechniqueConditions.windedRecovery(profile.getWinding(), strength)
                        : TechniqueConditions.IDENTITY);
    }

    static Float dazedFacing(LivingEntity actor) {
        // NPC 眩晕时这一击的朝向在实时朝向左右各偏角以内随机取；玩家和没眩晕的返回 null，照常读实时朝向。
        double spread = actor instanceof Player ? 0 : aimSpreadDegrees(actor);
        if (spread <= 0) {
            return null;
        }
        double offset = (actor.getRandom().nextDouble() * 2 - 1) * spread;
        return (float) (actor.getYRot() + offset);
    }

    public static double castTempo(MinecraftServer server, UUID entityUuid) {
        // 起手时按 UUID 找实体；找不到（离线、未加载）按原速。
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(entityUuid);
            if (entity instanceof LivingEntity living) {
                return castTempo(living);
            }
        }
        return TechniqueConditions.IDENTITY;
    }

    static void applied(LivingEntity target, TechniqueConditionEffect condition) {
        // 挂上或刷新后由挂状态那一处调；只有声明了打断运功的岔气往外发。
        ConditionProfile profile = condition.status().getCondition();
        if (!target.level().isClientSide() && profile.hasWinding() && profile.getWinding().getInterruptsBreathing()) {
            WINDED.invoker().winded(target, condition.status());
        }
    }

    private static double extreme(LivingEntity entity, double none, boolean lowest,
                                  ToDoubleBiFunction<ConditionProfile, Double> value) {
        // 遍历身上的通用状态，按强度算值，取最低或最高。
        double result = none;
        for (MobEffectInstance instance : entity.getActiveEffects()) {
            if (instance.getEffect().value() instanceof TechniqueConditionEffect condition) {
                double strength = TechniqueConditions.strength(instance.getAmplifier());
                double current = value.applyAsDouble(condition.status().getCondition(), strength);
                result = lowest ? Math.min(result, current) : Math.max(result, current);
            }
        }
        return result;
    }

    @FunctionalInterface
    public interface Winded {
        void winded(LivingEntity target, StatusBenefit status);
    }
}
