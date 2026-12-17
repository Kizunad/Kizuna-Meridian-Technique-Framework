package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Timing;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TimingKind;
import dev.kizuna.meridian.technique.server.TechniqueService;
import dev.kizuna.meridian.technique.server.TechniqueTimings;
import dev.kizuna.meridian.technique.server.TechniqueTimings.CastWindow;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;

/**
 * 时机：打中人的那一刻看对方自己那一式走到哪里，在起手就截断，在收招就加重。
 *
 * <p>兵器击由功法库自己走；拳脚和行矢由宿主（人体）按同样三步走：扣血前 {@link #judge}，伤害乘
 * {@link Judgement#doseMultiplier}；扣血套在 {@link #during} 里，命中提示才知道这是截击还是加重；
 * 真打中（没被盾挡住）以后 {@link #settle}。要在扣血前判，因为受击硬直会先把对方的起手打断。</p>
 */
public final class TechniqueTimingScope {
    private static final double UNCHANGED = 1;
    /** punishCue：这一下加重那一声已经有人认领（响过或判定不该响）。 */
    private record Landing(LivingEntity target, DamageSource source, Judgement judgement, AtomicBoolean punishCue) { }
    private static final ScopedValue<Landing> LANDING = ScopedValue.newInstance();
    private static TechniqueTimingSettings settings = TechniqueTimingSettings.DEFAULT;

    private TechniqueTimingScope() {
        // 判定只随当前调用栈传递，不保存。
    }

    /** 这一下的判定；没写时机或没抓住时是 {@link #NONE}。 */
    public record Judgement(TimingKind kind, CastWindow window, long staggerMillis, double doseMultiplier) {
        public static final Judgement NONE = new Judgement(TimingKind.TIMING_KIND_UNSPECIFIED, null, 0, UNCHANGED);

        /** 抓住了对方的起手。 */
        public boolean intercepted() {
            return kind == TimingKind.INTERCEPT;
        }

        /** 抓住了对方的收招。 */
        public boolean punished() {
            return kind == TimingKind.PUNISH;
        }
    }

    /** 开服时重读配置。 */
    public static void start() {
        settings = TechniqueTimingSettings.load();
    }

    /** 扣血前问：对方此刻在不在这一下要抓的窗口里。 */
    public static Judgement judge(LivingEntity target, Timing timing) {
        // 没写时机的式不去查对方的身体。
        if (timing.getKind() == TimingKind.TIMING_KIND_UNSPECIFIED) {
            return Judgement.NONE;
        }
        return TechniqueFabric.service().castWindow(target.getUUID())
                .filter(window -> TechniqueTimings.matches(timing, window.window()))
                .map(window -> new Judgement(timing.getKind(), window, timing.getStaggerMillis(),
                        timing.hasPunishMultiplier() ? timing.getPunishMultiplier().getValue() : UNCHANGED))
                .orElse(Judgement.NONE);
    }

    /** 扣血套在这里面，命中提示据此标截击、把加重跳一档。 */
    public static boolean during(LivingEntity target, DamageSource source, Judgement judgement, BooleanSupplier hit) {
        // 有身体的人挨直接伤害（透劲的拳脚、泼金这类）不经原版受伤入口，命中提示响不了加重；
        // 真扣了血就在收尾时补一声，命中提示响过的不再响。
        Landing landing = new Landing(target, source, judgement, new AtomicBoolean());
        return ScopedValue.where(LANDING, landing).call(() -> {
            boolean landed = hit.getAsBoolean();
            if (landed && judgement.punished()) {
                TechniquePunishCue.fallback(target, source);
            }
            return landed;
        });
    }

    /** 认领这一下加重那一声；不在这一层里（或不是这一下）算没人认领过。认领到了返回 true。 */
    static boolean claimPunishCue(LivingEntity target, DamageSource source) {
        if (LANDING.isBound() && LANDING.get().target() == target && LANDING.get().source() == source) {
            return LANDING.get().punishCue().compareAndSet(false, true);
        }
        return true;
    }

    /** 这一下的判定；只认同一个目标、同一个来源对象，附伤和反伤不继承。 */
    static Judgement current(LivingEntity target, DamageSource source) {
        if (LANDING.isBound()) {
            Landing landing = LANDING.get();
            if (landing.target() == target && landing.source() == source) {
                return landing.judgement();
            }
        }
        return Judgement.NONE;
    }

    /** 目标此刻举着盾、正对着这一下；宿主据此不把盾整下接住的当成打中。 */
    public static boolean shielded(LivingEntity target, DamageSource source) {
        return target.isBlocking() && TechniqueWorldBlocking.facesSource(target, source);
    }

    /** 接续给的硬直：基准毫秒按施放者身体加成缩放，目标能力比按 1，和时机同一套上下限与移动倍率。 */
    static void stagger(LivingEntity target, long baseMillis, double casterScale) {
        long millis = settings.scale().millis(baseMillis, casterScale, 1);
        TechniqueFabric.service().stagger(target.getUUID(), new TechniqueService.Stagger(millis,
                settings.movementMultiplier()));
    }

    /** 真打中以后：截击断掉对方那一式并出一声，两种都按双方身体给硬直。casterScale 是施放者的身体加成。 */
    public static void settle(LivingEntity target, Judgement judgement, double casterScale) {
        // 已经打死的不再给硬直；那一式可能已被这一下的受击硬直断掉，照样算截击。
        if (judgement.window() == null || !target.isAlive()) {
            return;
        }
        UUID uuid = target.getUUID();
        TechniqueService service = TechniqueFabric.service();
        if (judgement.intercepted()) {
            service.interceptCast(uuid, judgement.window().castId());
            TechniqueSettleFeel.intercepted(target);
        }
        long millis = settings.scale().millis(judgement.staggerMillis(), casterScale,
                judgement.window().capability());
        service.stagger(uuid, new TechniqueService.Stagger(millis, settings.movementMultiplier()));
    }
}
