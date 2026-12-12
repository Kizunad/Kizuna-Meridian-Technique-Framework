package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ActiveCast;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BodyAbility;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueEffect;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Timing;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TimingKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalDouble;

import static dev.kizuna.meridian.technique.server.TechniqueValues.quantity;

/** 时机的纯规则：目标那一式此刻在起手还是收招，这一下算不算截击或加重，硬直多久。不读世界。 */
public final class TechniqueTimings {
    static final double MAX_PUNISH_MULTIPLIER = 3;
    static final long MAX_BASE_STAGGER_MILLIS = 5000;

    private TechniqueTimings() {
        // 只有静态规则。
    }

    /** 目标那一式走到哪里：WINDUP 还没出第一击，RECOVERY 出完最后一击在收势，NONE 正在连续出击或没有出击。 */
    public enum Window { NONE, WINDUP, RECOVERY }

    /** 一次施放此刻的窗口和剩余毫秒：起手剩到第一次出击，收招剩到收势结束；不在窗口里剩 0。 */
    public record Opening(Window window, long remainingMillis) {
        public static final Opening NONE = new Opening(Window.NONE, 0);
    }

    /**
     * 目标正在进行的施放此刻的时机。
     *
     * @param castId     那次施放的身份，截击只打断它
     * @param window     走到哪里
     * @param capability 出那一式的肌肉当下力量 ÷ 模板基础力量；受伤、疲劳、压制小于 1，练出来的大于 1
     */
    public record CastWindow(String castId, Window window, double capability) { }

    /**
     * 硬直怎么随双方身体缩放。
     *
     * @param minimumCapability 目标能力比最低按这么多算，废了的手脚不会让硬直无限长
     * @param minimumRatio      硬直最短是基准的几倍
     * @param maximumRatio      硬直最长是基准的几倍
     */
    public record StaggerScale(double minimumCapability, double minimumRatio, double maximumRatio) {
        public static final StaggerScale DEFAULT = new StaggerScale(0.25, 0.5, 2);

        public StaggerScale {
            // 三个数都是正的有限数，下限不能高过上限。
            boolean valid = minimumCapability > 0 && minimumCapability <= 1 && minimumRatio > 0
                    && minimumRatio <= maximumRatio && Double.isFinite(maximumRatio);
            if (!valid) {
                throw new IllegalArgumentException("硬直缩放要满足 0 < min_capability ≤ 1、0 < min_stagger_ratio ≤ "
                        + "max_stagger_ratio：" + minimumCapability + " " + minimumRatio + " " + maximumRatio);
            }
        }

        /** 基准毫秒 × 施放者身体加成 ÷ 目标能力比，夹在上下限里。 */
        public long millis(long baseMillis, double casterScale, double targetCapability) {
            double ratio = casterScale / Math.max(minimumCapability, targetCapability);
            return Math.round(baseMillis * Math.clamp(ratio, minimumRatio, maximumRatio));
        }
    }

    static void validate(Timing timing, String path) {
        // 种类和硬直必填；倍率只有加重写，截击写了也没有地方用，直接拒绝。
        if (timing.getKind() != TimingKind.INTERCEPT && timing.getKind() != TimingKind.PUNISH) {
            throw TechniqueErrors.invalid(path + ".kind", "时机必须是截击或加重");
        }
        if (timing.getStaggerMillis() <= 0 || timing.getStaggerMillis() > MAX_BASE_STAGGER_MILLIS) {
            throw TechniqueErrors.invalid(path + ".stagger_millis", "硬直基准要在 (0, " + MAX_BASE_STAGGER_MILLIS
                    + "] 毫秒");
        }
        if (timing.getKind() == TimingKind.INTERCEPT) {
            if (timing.hasPunishMultiplier()) {
                throw TechniqueErrors.invalid(path + ".punish_multiplier", "只有加重能写伤害倍率");
            }
            return;
        }
        double multiplier = quantity(timing.getPunishMultiplier(), Unit.RATIO, 1, MAX_PUNISH_MULTIPLIER,
                path + ".punish_multiplier");
        if (multiplier == 1) {
            throw TechniqueErrors.invalid(path + ".punish_multiplier", "加重的倍率要大于 1");
        }
    }

    static void validateScaling(TechniqueDefinition definition) {
        // 硬直按施放者身体缩放，式上没声明拿哪块肌肉算，就等于写死，拒绝。
        boolean timed = definition.getEffectsList().stream().anyMatch(TechniqueTimings::timed);
        if (timed && !definition.hasBodyScaling()) {
            throw TechniqueErrors.invalid("body_scaling", "写了时机的式必须声明身体加成");
        }
    }

    private static boolean timed(TechniqueEffect effect) {
        // 只有兵器击、肢击和行矢三处能写时机。
        return effect.getWeaponStrike().hasTiming() || effect.getLimbStrike().hasTiming()
                || effect.getLaunchProjectile().hasTiming();
    }

    /** 时机成不成立：截击要对方在起手，加重要对方在收招。 */
    public static boolean matches(Timing timing, Window window) {
        return switch (timing.getKind()) {
            case INTERCEPT -> window == Window.WINDUP;
            case PUNISH -> window == Window.RECOVERY;
            default -> false;
        };
    }

    /** 这次施放此刻在哪个窗口。 */
    public static Window window(TechniqueDefinition definition, ActiveCast active, long nowMillis) {
        return opening(definition, active, nowMillis).window();
    }

    /** 此刻的窗口和它还剩多久。承接跳过的剪辑、动作放慢都按这次施放实际的算，和调度器发效果同一套时刻。 */
    public static Opening opening(TechniqueDefinition definition, ActiveCast active, long nowMillis) {
        // 结束时刻未定的持续式（守式）没有起手和收招可抓。
        List<Long> attacks = attackMillis(definition, active);
        if (attacks.isEmpty() || TechniqueSustained.unknownEnd(active)) {
            return Opening.NONE;
        }
        long elapsed = nowMillis - active.getStartedMillis();
        long first = Collections.min(attacks);
        if (elapsed < first) {
            return new Opening(Window.WINDUP, first - elapsed);
        }
        long recoveryLeft = active.getRecoveryEndMillis() - nowMillis;
        if (elapsed >= Collections.max(attacks) && recoveryLeft > 0) {
            return new Opening(Window.RECOVERY, recoveryLeft);
        }
        return Opening.NONE;
    }

    /** 一式最早打到人的那一下写的时机；那一下没写、或者整式不打人，是空的默认值。宿主 AI 选截击、加重的式用。 */
    public static Timing firstTiming(TechniqueDefinition definition) {
        return definition.getEffectsList().stream()
                .filter(TechniqueTimings::attacks)
                .min(Comparator.comparingLong(TechniqueEffect::getAtMillis))
                .map(TechniqueTimings::timing)
                .orElse(Timing.getDefaultInstance());
    }

    private static Timing timing(TechniqueEffect effect) {
        // 能写时机的三处各取各的，别的效果没有。
        return switch (effect.getOperationCase()) {
            case WEAPON_STRIKE -> effect.getWeaponStrike().getTiming();
            case LIMB_STRIKE -> effect.getLimbStrike().getTiming();
            case LAUNCH_PROJECTILE -> effect.getLaunchProjectile().getTiming();
            default -> Timing.getDefaultInstance();
        };
    }

    private static List<Long> attackMillis(TechniqueDefinition definition, ActiveCast active) {
        // 各次出击相对起手的实际毫秒；承接跳过的那一段不算。
        double tempo = TechniqueTempo.multiplier(active);
        var millis = new ArrayList<Long>();
        for (TechniqueEffect effect : definition.getEffectsList()) {
            long offset = effect.getAtMillis() - active.getClipStartMillis();
            if (offset >= 0 && attacks(effect)) {
                millis.add(TechniqueTempo.scale(offset, tempo));
            }
        }
        return millis;
    }

    private static boolean attacks(TechniqueEffect effect) {
        // 真正冲着人去的才算出击；只钉人不伤人的那一下不算。
        return switch (effect.getOperationCase()) {
            case WEAPON_STRIKE -> !effect.getWeaponStrike().getPinTarget();
            case LEG_STRIKE, LIMB_STRIKE, LAUNCH_PROJECTILE, GRAPPLE, THROW -> true;
            default -> false;
        };
    }

    static double capability(BodySnapshot body, ActiveCast active) {
        // 出那一式绑定的肌肉当下的力量比；没绑肌肉的式按原样。
        OptionalDouble ratio = TechniqueConditions.abilityRatio(body, BodyAbility.STRENGTH,
                active.getBinding().getSlotsList());
        return ratio.orElse(TechniqueConditions.IDENTITY);
    }
}
