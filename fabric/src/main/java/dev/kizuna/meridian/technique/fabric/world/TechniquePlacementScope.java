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

    /** 施放者的视线比「眼睛看向目标躯干中心」那条线低多少度，往下为正。 */
    public static double pitchBelowLine(LivingEntity caster, LivingEntity target) {
        Vec3 eye = caster.getEyePosition();
        double torsoY = target.getY() + target.getBbHeight() * settings.torsoHeightRatio();
        double dx = target.getX() - eye.x;
        double dz = target.getZ() - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        // 原版俯仰往下为正；看向躯干中心那条线的俯仰同号。
        double linePitch = Math.toDegrees(Math.atan2(eye.y - torsoY, horizontal));
        return Mth.wrapDegrees(caster.getXRot() - linePitch);
    }
}
