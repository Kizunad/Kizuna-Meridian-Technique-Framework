package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ImpulseDirection;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Shove;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ShoveKind;
import dev.kizuna.meridian.technique.server.TechniqueService;
import dev.kizuna.meridian.technique.server.TechniqueService.StaggerKind;
import dev.kizuna.meridian.technique.server.TechniqueShoves.Footing;
import java.util.OptionalDouble;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.EventFactory;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;

/**
 * 站位：这一下真打中以后挪人。逼退、拉近挪目标，拉开挪施放者自己，绊倒给倒地或踉跄，换位两人对调。
 *
 * <p>兵器击由功法库自己走；拳脚由宿主（人体）在真打中（没被盾挡住）以后调 {@link #settle}。
 * 腿有多稳由宿主经 {@link #LEG_CAPABILITY} 报上来；没人报的身体按两腿完好算。</p>
 *
 * <p>写了站位的那一下，打目标的那次受伤套在 {@link #quietly} 里：原版受伤顺带的击退不推，人只由站位挪。
 * 这样伤害类型是整本书共用的（别的式还要原版击退）也不用进 {@code minecraft:no_knockback}。</p>
 */
public final class TechniqueShoveScope {
    /** 每刻最多挪这么多格，免得一下子穿过薄墙。 */
    private static final double MAX_METERS_PER_TICK = 2;
    /** 挪不到这么远就不挪，免得贴墙时抖一下。 */
    private static final double MINIMUM_SHIFT = 0.05;
    private static final double HALF = 0.5;
    private static final ScopedValue<Quiet> QUIET = ScopedValue.newInstance();
    private static TechniqueShoveSettings settings = TechniqueShoveSettings.DEFAULT;

    /** 宿主报一个身体两条腿里弱的那条的能力比；报不出来返回空。 */
    @FunctionalInterface
    public interface LegCapability {
        OptionalDouble legCapability(LivingEntity entity);
    }

    /** 宿主报腿的能力比；几个宿主都报时取最弱的。 */
    public static final Event<LegCapability> LEG_CAPABILITY = EventFactory.createArrayBacked(LegCapability.class,
            listeners -> entity -> {
                OptionalDouble weakest = OptionalDouble.empty();
                for (LegCapability listener : listeners) {
                    OptionalDouble value = listener.legCapability(entity);
                    if (value.isPresent() && (weakest.isEmpty() || value.getAsDouble() < weakest.getAsDouble())) {
                        weakest = value;
                    }
                }
                return weakest;
            });

    private record Quiet(LivingEntity target, DamageSource source) { }

    private TechniqueShoveScope() {
        // 结算只按当前调用执行，不保存。
    }

    /** 开服时重读配置。 */
    public static void start() {
        settings = TechniqueShoveSettings.load();
    }

    /**
     * 打一个目标的那次受伤：这一下写了站位（式本身的，或接续成立换上的），原版受伤顺带的击退就不推；没写照原样打。
     * 兵器击由功法库自己套，拳脚由宿主（人体）在打每个目标时套。
     */
    public static boolean quietly(LivingEntity target, DamageSource source, Shove shove, BooleanSupplier hit) {
        // 只在这次调用栈里认这个目标和来源对象，附伤、反伤用别的来源对象，照旧击退。
        if (shove.getKind() == ShoveKind.SHOVE_KIND_UNSPECIFIED) {
            return hit.getAsBoolean();
        }
        return ScopedValue.where(QUIET, new Quiet(target, source)).call(hit::getAsBoolean);
    }

    /** 原版击退前问：这一下推不推人归站位管。只认同一个目标、同一个来源对象。 */
    public static boolean quieted(LivingEntity target, DamageSource source) {
        // 作用域外、别的目标、别的来源都照原版。
        if (!QUIET.isBound()) {
            return false;
        }
        Quiet quiet = QUIET.get();
        return quiet.target() == target && quiet.source() == source;
    }

    /** 弱的那条腿低于这个能力比算站不稳；接续的腿伤、臂伤也用这个门槛。 */
    public static double unsteadyLegCapability() {
        return settings.scale().unsteadyLegCapability();
    }

    /** 目标此刻的脚下：腿的能力比、蹲没蹲着、在不在出腿。 */
    public static Footing footing(LivingEntity target) {
        double legs = LEG_CAPABILITY.invoker().legCapability(target).orElse(Footing.STEADY.legCapability());
        boolean crouching = target.isCrouching() || target.getPose() == Pose.CROUCHING;
        boolean kicking = TechniqueFabric.service().kicking(target.getUUID());
        return new Footing(legs, crouching, kicking);
    }

    /** 体型比：施放者的碰撞箱体积 ÷ 目标的。大个子推小个子推得远，反过来推不动。 */
    public static double buildRatio(LivingEntity caster, LivingEntity target) {
        return volume(caster) / volume(target);
    }

    private static double volume(LivingEntity entity) {
        // 宽 × 宽 × 高；碰撞箱随蹲、趴、缩放一起变。
        return entity.getBbWidth() * entity.getBbWidth() * entity.getBbHeight();
    }

    /** 这一下的逼退、拉近、拉开要挪几米；给测试和 AI 预判用，不改任何状态。 */
    public static double meters(LivingEntity caster, LivingEntity target, Shove shove, double casterScale) {
        double base = shove.getDistance().getValue();
        if (shove.getKind() == ShoveKind.SHOVE_RETREAT) {
            // 自己退开只看自己的身体，不看对方站得稳不稳。
            return settings.scale().meters(base, casterScale, 1, Footing.STEADY);
        }
        return settings.scale().meters(base, casterScale, buildRatio(caster, target), footing(target));
    }

    /** 真打中以后结算站位；目标已死就不挪。casterScale 是施放者的身体加成。 */
    public static void settle(LivingEntity caster, LivingEntity target, Shove shove, double casterScale) {
        if (shove.getKind() == ShoveKind.SHOVE_KIND_UNSPECIFIED || !target.isAlive() || !caster.isAlive()) {
            return;
        }
        Vec3 away = horizontal(target.position().subtract(caster.position()), caster);
        // 真挪动了人才扬土出声；贴墙挪不动的不出。
        switch (shove.getKind()) {
            case SHOVE_PUSH -> {
                if (shift(target, away, meters(caster, target, shove, casterScale))) {
                    TechniqueSettleFeel.shifted(caster, target, TechniqueSettleFeel.Shift.PUSH);
                }
            }
            case SHOVE_PULL -> {
                if (shift(target, away.reverse(),
                        Math.min(meters(caster, target, shove, casterScale), pullRoom(caster, target)))) {
                    TechniqueSettleFeel.shifted(caster, target, TechniqueSettleFeel.Shift.PULL);
                }
            }
            case SHOVE_RETREAT -> {
                if (shift(caster, away.reverse(), meters(caster, target, shove, casterScale))) {
                    TechniqueSettleFeel.shifted(caster, caster, TechniqueSettleFeel.Shift.RETREAT);
                }
            }
            case SHOVE_TRIP -> trip(target, shove, casterScale);
            case SHOVE_SWAP -> swap(caster, target);
            default -> { /* 校验已拒绝别的种类。 */ }
        }
    }

    private static Vec3 horizontal(Vec3 delta, LivingEntity caster) {
        // 两人水平重合时沿施放者面朝的方向。
        Vec3 flat = new Vec3(delta.x, 0, delta.z);
        if (flat.lengthSqr() == 0) {
            return Vec3.directionFromRotation(0, caster.getYRot());
        }
        return flat.normalize();
    }

    private static double pullRoom(LivingEntity caster, LivingEntity target) {
        // 两人碰撞箱之间还空着多远，减去留的间隙；拉近不拉进对方身体里。
        double between = Math.sqrt(caster.distanceToSqr(target.getX(), caster.getY(), target.getZ()));
        double room = between - (caster.getBbWidth() + target.getBbWidth()) * HALF - settings.pullGapMeters();
        return Math.max(0, room);
    }

    private static boolean shift(LivingEntity entity, Vec3 direction, double meters) {
        // 只量墙不量脚下：被逼到崖边就该掉下去。量出能走多远，按脚下还是腾空折算初速度；返回挪没挪。
        double reach = TechniqueWorldSteps.clearance(entity, direction, meters);
        if (reach < MINIMUM_SHIFT) {
            return false;
        }
        boolean grounded = entity.onGround();
        if (grounded) {
            groundHop(entity);
        }
        Vec3 velocity = TechniqueWorldSteps.velocity(direction, reach, MAX_METERS_PER_TICK, grounded);
        TechniqueWorldImpulses.apply(entity, ImpulseDirection.FORWARD, velocity);
        return true;
    }

    private static void groundHop(LivingEntity entity) {
        // 这一击原版受伤时的击退会把站着的人往上抛；站位接管这一击的位移，人贴地滑开，
        // 按地面摩擦折算的距离才准，不然腾空只受空气阻力、滑出去近两倍。
        Vec3 current = entity.getDeltaMovement();
        entity.setDeltaMovement(current.x, Math.min(current.y, 0), current.z);
    }

    private static void trip(LivingEntity target, Shove shove, double casterScale) {
        // 站不稳的倒地，站得稳的只踉跄一下。
        TechniqueService service = TechniqueFabric.service();
        var scale = settings.scale();
        if (scale.unsteady(footing(target))) {
            long millis = scale.downMillis(shove.getDownMillis(), casterScale);
            service.stagger(target.getUUID(), new TechniqueService.Stagger(millis, settings.movementMultiplier(),
                    StaggerKind.DOWN));
            return;
        }
        long millis = scale.stumbleMillis(shove.getDownMillis(), casterScale);
        service.stagger(target.getUUID(), new TechniqueService.Stagger(millis, settings.movementMultiplier()));
    }

    private static void swap(LivingEntity caster, LivingEntity target) {
        // 两边都放得下才换；一边卡墙就都不动。
        Vec3 casterAt = caster.position();
        Vec3 targetAt = target.position();
        Vec3 delta = targetAt.subtract(casterAt);
        boolean casterFits = caster.level().noCollision(caster, caster.getBoundingBox().move(delta));
        boolean targetFits = target.level().noCollision(target, target.getBoundingBox().move(delta.reverse()));
        if (!casterFits || !targetFits) {
            return;
        }
        caster.teleportTo(targetAt.x, targetAt.y, targetAt.z);
        target.teleportTo(casterAt.x, casterAt.y, casterAt.z);
        TechniqueSettleFeel.swapped(caster, casterAt, targetAt);
    }
}
