package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Placement;
import dev.kizuna.meridian.technique.server.TechniquePlacements;
import dev.kizuna.meridian.technique.server.TechniqueService.StaggerKind;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;

/**
 * 落点：出手打人时套在那一下原版伤害或直接伤害外面，伤害附属给这个目标挑部位时只在选出的组里挑。
 * 兵器击由功法库自己套；拳脚由宿主（人体）在打每个目标时套。附伤、反伤用别的来源对象，不继承。
 *
 * <p>弹丸不按俯仰挑组：宿主在射中那一刻用 {@link #impactGroup} 量扎中点落在哪一组，
 * 式写的组里有它才用（{@link #landIn}），箭扎在哪儿就伤在哪儿。</p>
 */
public final class TechniquePlacementScope {
    private record Landing(LivingEntity target, DamageSource source, String group) { }
    private static final double LEAN_MARGIN_DEGREES = 4;
    private static final double MAX_GAZE_PITCH_DEGREES = 85;
    private static final double MIN_GAZE_DISTANCE = 0.3;
    private static final double HALF = 0.5;
    /** 量横向、高度比例时的最小分母，免得零尺寸的碰撞箱除出无穷。 */
    private static final double MIN_HALF_WIDTH = 0.05;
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

    /** 落在已经定好的一组（弹丸量出来的）；空的照原样打。 */
    public static boolean landIn(LivingEntity target, DamageSource source, Optional<String> group,
                                 BooleanSupplier hit) {
        // 和 land 同一个作用域，伤害附属那边不分来路。
        if (group.isEmpty()) {
            return hit.getAsBoolean();
        }
        return ScopedValue.where(LANDING, new Landing(target, source, group.get())).call(hit::getAsBoolean);
    }

    /**
     * 弹丸扎中目标的那一点落在哪一组，且这一组是式允许的（main、low、high 之一）；不允许或没写落点返回空。
     * 分组照 {@link TechniquePartBands#groupAt}，量法见 {@link #impactBand}。
     */
    public static Optional<String> impactGroup(LivingEntity target, Vec3 impact, Placement allowed) {
        // 箭扎在腿上就只可能算腿：不在式允许的组里也不挪到别组，照没写落点结算。
        if (allowed.getMain().isEmpty()) {
            return Optional.empty();
        }
        String group = impactBand(target, impact);
        boolean listed = group.equals(allowed.getMain()) || group.equals(allowed.getLow())
                || group.equals(allowed.getHigh());
        return listed ? Optional.of(group) : Optional.empty();
    }

    /**
     * 扎中点落在哪一组，不管式允不允许；给测试和演出用。站着、蹲着、骑着按碰撞箱高度量，
     * 躺着（睡、游、滑翔）的人碰撞箱只剩一小块，改按身体纵轴量：头那端到脚那端，比例同站着。
     */
    public static String impactBand(LivingEntity target, Vec3 impact) {
        // 横向距离都按身体朝向的左右量，占半个身宽的比例。
        double yaw = Math.toRadians(target.yBodyRot);
        Vec3 forward = new Vec3(-Math.sin(yaw), 0, Math.cos(yaw));
        Vec3 right = new Vec3(-forward.z, 0, forward.x);
        Vec3 offset = impact.subtract(target.position());
        double halfWidth = Math.max(MIN_HALF_WIDTH, target.getBbWidth() * HALF);
        if (lying(target)) {
            // 身长取站着的身高。睡着的人位置在枕头上、脚朝床尾；游、滑翔的人位置在身子中间、头朝前。
            double length = target.getDimensions(Pose.STANDING).height();
            Direction bed = target.getBedOrientation();
            double fromFeet;
            if (target.getPose() == Pose.SLEEPING && bed != null) {
                Vec3 toHead = bed.getUnitVec3();
                Vec3 side = new Vec3(-toHead.z, 0, toHead.x);
                fromFeet = length + offset.dot(toHead);
                return TechniquePartBands.groupAt(fromFeet / length, offset.dot(side) / halfWidth);
            }
            fromFeet = offset.dot(forward) + length * HALF;
            return TechniquePartBands.groupAt(fromFeet / length, offset.dot(right) / halfWidth);
        }
        // 原版判箭中人时把碰撞箱放大一圈，交来的点可能在箱外；收回到箱子上最近的那一点再量。
        var box = target.getBoundingBox();
        Vec3 onBody = new Vec3(Math.clamp(impact.x, box.minX, box.maxX), Math.clamp(impact.y, box.minY, box.maxY),
                Math.clamp(impact.z, box.minZ, box.maxZ));
        double height = (onBody.y - target.getY()) / Math.max(MIN_HALF_WIDTH, target.getBbHeight());
        return TechniquePartBands.groupAt(height, onBody.subtract(target.position()).dot(right) / halfWidth);
    }

    private static boolean lying(LivingEntity target) {
        // 睡、游、滑翔、爬行都是横着的；倒地硬直不改姿势，照站着量。
        Pose pose = target.getPose();
        return pose == Pose.SLEEPING || pose == Pose.SWIMMING || pose == Pose.FALL_FLYING;
    }

    /** 伤害附属挑部位前问：这一下是不是落在某一组。只认同一个目标、同一个来源对象。 */
    public static Optional<String> aimedGroup(LivingEntity target, DamageSource source) {
        // 自己有分部位碰撞箱的目标，打中哪个箱就是哪一组，不看式写的落点。
        if (target instanceof PartHitTarget parts) {
            return parts.hitGroup(source);
        }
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
