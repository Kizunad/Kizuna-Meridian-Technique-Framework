package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Placement;
import dev.kizuna.meridian.technique.server.TechniquePlacements;
import dev.kizuna.meridian.technique.server.TechniqueService.StaggerKind;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * 落点：出手打人时套在那一下原版伤害或直接伤害外面，伤害附属给这个目标挑部位时只在选出的组里挑。
 * 兵器击由功法库自己套；拳脚由宿主（人体）在打每个目标时套。附伤、反伤用别的来源对象，不继承。
 */
public final class TechniquePlacementScope {
    private record Landing(LivingEntity target, DamageSource source, String group) { }
    private static final double LEAN_MARGIN_DEGREES = 4;
    private static final double MAX_GAZE_PITCH_DEGREES = 85;
    private static final double MIN_GAZE_DISTANCE = 0.3;
    private static final ScopedValue<Landing> LANDING = ScopedValue.newInstance();
    private static TechniquePlacementSettings settings = TechniquePlacementSettings.DEFAULT;

    private TechniquePlacementScope() {
        // 落点只随当前调用栈传递，不保存。
    }

    /** 开服时重读配置。 */
    public static void start() {
        settings = TechniquePlacementSettings.load();
    }

    /** 打一个目标：式上写了落点就按施放者此刻的视线挑组，在这一组里结算；没写就照原样打。 */
    public static boolean land(LivingEntity caster, LivingEntity target, DamageSource source, Placement placement,
                               BooleanSupplier hit) {
        if (placement.getMain().isEmpty()) {
            return hit.getAsBoolean();
        }
        var landing = new Landing(target, source, group(caster, target, placement));
        return ScopedValue.where(LANDING, landing).call(hit::getAsBoolean);
    }

    /** 伤害附属挑部位前问：这一下是不是落在某一组。只认同一个目标、同一个来源对象。 */
    public static Optional<String> aimedGroup(LivingEntity target, DamageSource source) {
        if (LANDING.isBound()) {
            Landing landing = LANDING.get();
            if (landing.target() == target && landing.source() == source) {
                return Optional.of(landing.group());
            }
        }
        return Optional.empty();
    }

    /** 这一下会落在哪一组；给测试和类人 AI 预判用，不改任何状态。 */
    public static String group(LivingEntity caster, LivingEntity target, Placement placement) {
        boolean down = TechniqueFabric.service().staggerRemainingMillis(target.getUUID(), StaggerKind.DOWN) > 0;
        var aim = new TechniquePlacements.Aim(pitchBelowLine(caster, target), down);
        return TechniquePlacements.choose(placement, aim, settings.thresholds());
    }

    /** NPC 想打哪一档：平视躯干、压低、抬高。 */
    public enum Lean { LEVEL, LOW, HIGH }

    /**
     * NPC 出写了落点的式时眼睛该看哪一点：平视是目标躯干中心；压低、抬高刚好越过门槛再多一点，
     * 和玩家低头抬头走同一个判定。原版默认看对方眼睛，近处会被当成抬头。
     */
    public static Vec3 gazePoint(LivingEntity caster, LivingEntity target, Lean lean) {
        Vec3 eye = caster.getEyePosition();
        double pitch = switch (lean) {
            case LEVEL -> linePitch(caster, target);
            case LOW -> linePitch(caster, target) + settings.thresholds().lowDegrees() + LEAN_MARGIN_DEGREES;
            case HIGH -> linePitch(caster, target) - settings.thresholds().highDegrees() - LEAN_MARGIN_DEGREES;
        };
        double limited = Math.clamp(pitch, -MAX_GAZE_PITCH_DEGREES, MAX_GAZE_PITCH_DEGREES);
        // 贴得太近时水平距离按最小值算，免得看向哪里都是正上正下。
        double horizontal = Math.max(MIN_GAZE_DISTANCE, horizontalDistance(caster, target));
        return new Vec3(target.getX(), eye.y - horizontal * Math.tan(Math.toRadians(limited)), target.getZ());
    }

    private static double horizontalDistance(LivingEntity caster, LivingEntity target) {
        // 眼睛到目标竖轴的水平距离。
        double dx = target.getX() - caster.getX();
        double dz = target.getZ() - caster.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** 眼睛看向目标躯干中心那条线的俯仰，往下为正，和原版同号。 */
    private static double linePitch(LivingEntity caster, LivingEntity target) {
        double torsoY = target.getY() + target.getBbHeight() * settings.torsoHeightRatio();
        return Math.toDegrees(Math.atan2(caster.getEyeY() - torsoY, horizontalDistance(caster, target)));
    }

    /** 施放者的视线比「眼睛看向目标躯干中心」那条线低多少度，往下为正。 */
    public static double pitchBelowLine(LivingEntity caster, LivingEntity target) {
        return Mth.wrapDegrees(caster.getXRot() - linePitch(caster, target));
    }
}
