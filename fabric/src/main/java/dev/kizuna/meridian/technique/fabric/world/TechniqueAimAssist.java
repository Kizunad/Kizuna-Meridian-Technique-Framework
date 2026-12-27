package dev.kizuna.meridian.technique.fabric.world;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * 玩家的辅助瞄准：一击按原规则没打到人时，把准星附近的一个合法目标吸过来，这一击就打它。
 * 吸附范围比本击的扇形宽 {@code aim_assist_extra_angle_degrees}、比判定距离远 {@code aim_assist_extra_distance_meters}
 * （config/meridian-technique-feel.toml）。一击只吸一个，不借此打多人；隔墙的不吸；施放时选中的目标（效果里的
 * {@code target_id}）在范围里就打它，没有就取离准星最近的。
 *
 * <p>偏好按玩家记在服务端，缺省开；关掉以后和不加辅助完全一样。NPC 不走这里，它们只按兵器长度那条规则变。
 * 吸附只改这一击打谁，不转玩家的视角。</p>
 */
public final class TechniqueAimAssist {
    private static final double HALF = 0.5;
    private static final double MAX_HALF_ANGLE = 180;
    private static final Map<UUID, Preference> PREFERENCES = new HashMap<>();
    private static TechniqueAimAssistSettings settings = TechniqueAimAssistSettings.DEFAULTS;

    /** 玩家的偏好：开着时吸附，关着时判定和不加辅助一样。 */
    public enum Preference { ON, OFF }

    /** 本击原本的判定区：判定距离（已含兵器长度）、扇形全角、朝向，以及施放时选中的目标（可为空串）。 */
    public record Zone(double distance, double angle, float facingYaw, String preferredTarget) { }

    private TechniqueAimAssist() {
        // 偏好只在服务端主线程读写。
    }

    /** 开服时重读配置、清空上一个世界留下的偏好。 */
    public static void start() {
        settings = TechniqueAimAssistSettings.load();
        PREFERENCES.clear();
    }

    public static void prefer(UUID player, Preference preference) {
        PREFERENCES.put(player, preference);
    }

    public static Preference preference(UUID player) {
        return PREFERENCES.getOrDefault(player, Preference.ON);
    }

    public static void forget(UUID player) {
        PREFERENCES.remove(player);
    }

    /** 按原规则没打到人时吸过来的那一个；NPC、关着辅助或范围里没人时为空。 */
    public static Optional<LivingEntity> pick(LivingEntity actor, Zone zone, Predicate<LivingEntity> eligible) {
        if (!(actor instanceof ServerPlayer) || preference(actor.getUUID()) == Preference.OFF) {
            return Optional.empty();
        }
        double reach = zone.distance() + settings.extraDistanceMeters();
        double halfAngle = Math.min(MAX_HALF_ANGLE, (zone.angle() + settings.extraAngleDegrees()) * HALF);
        double threshold = Math.cos(Math.toRadians(halfAngle));
        Vec3 facing = Vec3.directionFromRotation(0, zone.facingYaw());
        Vec3 eye = actor.getEyePosition();
        Vec3 look = actor.getViewVector(1);
        return actor.level().getEntitiesOfClass(LivingEntity.class, actor.getBoundingBox().inflate(reach),
                        eligible::test)
                .stream()
                .filter(target -> actor.distanceToSqr(LongBodies.standing(target, actor.position())) <= reach * reach)
                .filter(target -> within(actor, target, facing, threshold))
                .min(Comparator.<LivingEntity>comparingInt(target -> preferred(zone, target))
                        .thenComparingDouble(target -> offCrosshair(eye, look, target))
                        .thenComparing(LivingEntity::getStringUUID));
    }

    private static int preferred(Zone zone, LivingEntity target) {
        // 选中的目标排在最前；其余同级，再按离准星远近排。
        return target.getStringUUID().equals(zone.preferredTarget()) ? 0 : 1;
    }

    private static boolean within(LivingEntity actor, LivingEntity target, Vec3 facing, double threshold) {
        // 和本击的扇形一样只比水平方向。
        Vec3 delta = LongBodies.standing(target, actor.position()).subtract(actor.position()).multiply(1, 0, 1);
        return delta.lengthSqr() == 0 || facing.dot(delta.normalize()) >= threshold;
    }

    private static double offCrosshair(Vec3 eye, Vec3 look, LivingEntity target) {
        // 准星方向与「眼睛到目标身体中心」夹角越小越优先；用 1 − cos 排序，不必开反三角。
        Vec3 toward = LongBodies.centre(target, eye).subtract(eye);
        if (toward.lengthSqr() == 0) {
            return 0;
        }
        return 1 - look.dot(toward.normalize());
    }
}
