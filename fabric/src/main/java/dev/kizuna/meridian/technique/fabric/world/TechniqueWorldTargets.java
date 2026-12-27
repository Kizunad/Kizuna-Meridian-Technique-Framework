package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StrikeShape;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** 目标几何随每次打击读取实际朝向，敌我策略由实体宿主提供。 */
public final class TechniqueWorldTargets {
    private static final double HALF = 0.5;
    private static final double TARGET_MARGIN = 0.1;
    /** 扇区里探长身子的方向分几份；九十度的扇区约十一度一条，三格远处隔半格多。 */
    private static final int SECTOR_PROBES = 8;

    private TechniqueWorldTargets() {
        // 几何筛选没有施放游标，去重预算由执行器统一处理。
    }

    static List<LivingEntity> candidates(LivingEntity actor, WeaponStrike strike, Predicate<LivingEntity> hostile) {
        return candidates(actor, strike, hostile, null);
    }

    static List<LivingEntity> candidates(LivingEntity actor, WeaponStrike strike, Predicate<LivingEntity> hostile,
                                         Float frozenYaw) {
        // 先统一过滤可伤害对象，再按距离及 UUID 稳定排序；朝向冻结过的，单体射线和扇区都沿冻结的朝向。
        float facingYaw = frozenYaw == null ? actor.getYRot() : frozenYaw;
        double distance = strike.getDistance().getValue();
        List<LivingEntity> nearby = actor.level().getEntitiesOfClass(LivingEntity.class,
                actor.getBoundingBox().inflate(distance), target -> eligible(actor, target, hostile))
                .stream()
                .sorted(Comparator.<LivingEntity>comparingDouble(
                                target -> actor.distanceToSqr(LongBodies.standing(target, actor.position())))
                        .thenComparing(LivingEntity::getStringUUID))
                .toList();
        if (strike.getShape() == StrikeShape.SINGLE_TARGET) {
            LivingEntity aimed = aimed(actor, nearby, distance, frozenYaw);
            if (aimed != null) {
                return List.of(aimed);
            }
        }
        return nearby.stream()
                .filter(target -> inStrikeSector(actor, target, strike, facingYaw))
                .toList();
    }

    static boolean eligible(LivingEntity actor, LivingEntity target, Predicate<LivingEntity> hostile) {
        // 框架只排除自己、死亡、旁观者和视线外的目标；敌我（含同队、同伴）全部交宿主谓词，
        // 宿主才知道「同伴但正是我的敌人」这类例外。
        if (target == actor || !target.isAlive() || target.isSpectator()
                || !sees(actor, target) || !hostile.test(target)) {
            return false;
        }
        return !(target instanceof ArmorStand stand) || !stand.isMarker();
    }

    private static boolean sees(LivingEntity actor, LivingEntity target) {
        // 长身子的头可能在百格外的土里：看得见离自己最近的那一段就算看得见。
        if (!(target instanceof LongBodied)) {
            return actor.hasLineOfSight(target);
        }
        Vec3 eye = actor.getEyePosition();
        return actor.level().clip(new ClipContext(eye, LongBodies.centre(target, eye), ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, actor)).getType() == HitResult.Type.MISS;
    }

    private static LivingEntity aimed(LivingEntity actor, List<LivingEntity> nearby, double distance,
                                      Float frozenYaw) {
        // 方块射线截断视线，避免击中墙后目标；实体碰撞取射线遇到的第一个。
        Vec3 start = actor.getEyePosition();
        Vec3 limit = rayLimit(actor, distance, frozenYaw);
        return nearby.stream()
                .filter(target -> LongBodies.clip(target, start, limit, TARGET_MARGIN).isPresent())
                .min(Comparator.comparingDouble(target -> LongBodies.clip(target, start, limit, TARGET_MARGIN)
                        .orElseThrow().distanceToSqr(start)))
                .orElse(null);
    }

    public static boolean inStrikeSector(LivingEntity actor, LivingEntity target, WeaponStrike strike) {
        return inStrikeSector(actor, target, strike, actor.getYRot());
    }

    public static boolean inStrikeSector(LivingEntity actor, LivingEntity target, WeaponStrike strike,
                                         float facingYaw) {
        if (target instanceof LongBodied) {
            return longBodyInSector(actor, target, strike, facingYaw);
        }
        return inStrikeSector(actor, target.position(), strike, facingYaw);
    }

    private static boolean longBodyInSector(LivingEntity actor, LivingEntity target, WeaponStrike strike,
                                            float facingYaw) {
        // 先看最近的一点。它可能在身侧、扇区外，而身子从面前横过去，所以再沿扇区里几个方向各探一条线。
        if (inStrikeSector(actor, LongBodies.standing(target, actor.position()), strike, facingYaw)) {
            return true;
        }
        double reach = strike.getDistance().getValue();
        double middle = facingYaw + strike.getFacingOffset().getValue();
        Vec3 waist = actor.position().add(0, actor.getBbHeight() * HALF, 0);
        for (int probe = 0; probe <= SECTOR_PROBES; probe++) {
            double turn = strike.getAngle().getValue() * ((double) probe / SECTOR_PROBES - HALF);
            Vec3 way = Vec3.directionFromRotation(0, (float) (middle + turn));
            if (LongBodies.clip(target, waist, waist.add(way.scale(reach)), TARGET_MARGIN).isPresent()) {
                return true;
            }
        }
        return false;
    }

    /** 钉击钉住的人和钉住那一刻他站的地方。 */
    record Pin(LivingEntity target, Vec3 at) {
    }

    static BiPredicate<LivingEntity, Vec3> dodgeRule(LivingEntity actor, WeaponStrike strike,
                                                     Predicate<LivingEntity> hostile, Float frozenYaw,
                                                     Optional<Pin> pin) {
        // 闪避按这一击选人的同一套规则判。钉击只打钉住的那一个人，而且他离钉住处不超过容许的漂移：
        // 扇区里其余的人站哪儿都不会被选上；钉住的人挪出漂移，这一剑刺空，正是这一式设计里的躲法。
        BiPredicate<LivingEntity, Vec3> geometry = (target, position) -> wouldStrike(actor, strike, hostile,
                frozenYaw, target, position);
        if (!strike.hasPinnedDrift()) {
            return geometry;
        }
        if (pin.isEmpty()) {
            return (target, position) -> false;
        }
        Pin held = pin.orElseThrow();
        return (target, position) -> target == held.target() && withinPinnedDrift(strike, held.at(), position)
                && geometry.test(target, position);
    }

    static boolean withinPinnedDrift(WeaponStrike strike, Vec3 pinnedAt, Vec3 position) {
        // 钉住的人只按水平挪动量算漂移，上下不算。
        Vec3 drift = position.subtract(pinnedAt).multiply(1, 0, 1);
        double limit = strike.getPinnedDrift().getValue();
        return drift.lengthSqr() <= limit * limit;
    }

    static boolean wouldStrike(LivingEntity actor, WeaponStrike strike, Predicate<LivingEntity> hostile,
                               Float frozenYaw, LivingEntity target, Vec3 position) {
        // 目标若站在 position，这一击会不会选上他，与 candidates 同一套规则：
        // 先看挪过去的眼睛在不在视线里；单体击沿被方块截断的射线，谁更近谁先挨打；射线上没人才退回扇区。
        // 长身子挪一步整条还在原处附近，谈不上闪开：两处答案一样，也就不会算它躲过。
        if (target instanceof LongBodied) {
            return candidates(actor, strike, hostile, frozenYaw).contains(target);
        }
        if (!eligibleAt(actor, target, hostile, position)) {
            return false;
        }
        if (strike.getShape() == StrikeShape.SINGLE_TARGET) {
            double distance = strike.getDistance().getValue();
            Vec3 start = actor.getEyePosition();
            Vec3 limit = rayLimit(actor, distance, frozenYaw);
            AABB moved = target.getBoundingBox().move(position.subtract(target.position())).inflate(TARGET_MARGIN);
            Optional<Double> targetHit = hitDistance(moved, start, limit);
            Optional<Double> otherHit = nearestOtherHit(actor, hostile, target, distance, frozenYaw);
            if (targetHit.isPresent() && otherHit.isPresent()) {
                return targetHit.get() <= otherHit.get();
            }
            if (targetHit.isPresent() || otherHit.isPresent()) {
                return targetHit.isPresent();
            }
        }
        return inStrikeSector(actor, position, strike, frozenYaw == null ? actor.getYRot() : frozenYaw);
    }

    private static boolean eligibleAt(LivingEntity actor, LivingEntity target, Predicate<LivingEntity> hostile,
                                      Vec3 position) {
        // 与 eligible 相同，只是视线看挪到 position 后的眼睛：起点在墙后，这一击本来就选不上他。
        if (target == actor || !target.isAlive() || target.isSpectator() || !hostile.test(target)) {
            return false;
        }
        if (target instanceof ArmorStand stand && stand.isMarker()) {
            return false;
        }
        Vec3 eye = position.add(0, target.getEyeHeight(), 0);
        var sight = actor.level().clip(new ClipContext(actor.getEyePosition(), eye, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, actor));
        return sight.getType() == HitResult.Type.MISS;
    }

    private static Vec3 rayLimit(LivingEntity actor, double distance, Float frozenYaw) {
        // 单体击的视线射线在第一块挡路的方块处截断；朝向冻结过的沿冻结的水平朝向，俯仰仍取此刻。
        Vec3 start = actor.getEyePosition();
        Vec3 direction = frozenYaw == null ? actor.getViewVector(1)
                : Vec3.directionFromRotation(actor.getXRot(), frozenYaw);
        Vec3 end = start.add(direction.scale(distance));
        var block = actor.level().clip(new ClipContext(start, end, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, actor));
        return block.getLocation();
    }

    private static Optional<Double> nearestOtherHit(LivingEntity actor, Predicate<LivingEntity> hostile,
                                                    LivingEntity target, double distance, Float frozenYaw) {
        // 射线上其他合法目标里离眼睛最近的交点；有人更近，这一击就先落在他身上。
        Vec3 start = actor.getEyePosition();
        Vec3 limit = rayLimit(actor, distance, frozenYaw);
        List<LivingEntity> others = actor.level().getEntitiesOfClass(LivingEntity.class,
                actor.getBoundingBox().inflate(distance), other -> other != target && eligible(actor, other, hostile));
        Optional<Double> nearest = Optional.empty();
        for (LivingEntity other : others) {
            Optional<Double> hit = LongBodies.clip(other, start, limit, TARGET_MARGIN)
                    .map(point -> point.distanceToSqr(start));
            if (hit.isPresent() && (nearest.isEmpty() || hit.get() < nearest.get())) {
                nearest = hit;
            }
        }
        return nearest;
    }

    private static Optional<Double> hitDistance(AABB box, Vec3 start, Vec3 limit) {
        // 射线与碰撞箱的交点到眼睛的距离平方；不相交为空。
        return box.clip(start, limit).map(point -> point.distanceToSqr(start));
    }

    private static boolean inStrikeSector(LivingEntity actor, Vec3 position, WeaponStrike strike, float facingYaw) {
        // 扇区只比较水平方向，纵向仍由最大距离约束。
        double reach = strike.getDistance().getValue();
        if (actor.position().distanceToSqr(position) > reach * reach) {
            return false;
        }
        Vec3 facing = Vec3.directionFromRotation(0, facingYaw + (float) strike.getFacingOffset().getValue());
        Vec3 delta = position.subtract(actor.position()).multiply(1, 0, 1);
        if (delta.lengthSqr() == 0) {
            return true;
        }
        double threshold = Math.cos(Math.toRadians(strike.getAngle().getValue() * HALF));
        return facing.dot(delta.normalize()) >= threshold;
    }
}
