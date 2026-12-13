package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Shove;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ShoveKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueEffect;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;

import static dev.kizuna.meridian.technique.server.TechniqueValues.positive;

/** 站位的纯规则：字段校验、位移多远、目标站不站得稳、倒地多久。不读世界。 */
public final class TechniqueShoves {
    static final double MAX_DISTANCE_METERS = 6;
    static final long MAX_DOWN_MILLIS = 5000;

    private TechniqueShoves() {
        // 只有静态规则。
    }

    /**
     * 目标此刻的脚下。
     *
     * @param legCapability 两条腿里弱的那条，肌肉当下力量 ÷ 模板基础力量；没有腿部肌肉的身体按 1
     * @param crouching     蹲着
     * @param kicking       正在出一式带腿击的式，单腿撑着
     */
    public record Footing(double legCapability, boolean crouching, boolean kicking) {
        public static final Footing STEADY = new Footing(1, false /* crouching */, false /* kicking */);
    }

    /**
     * 位移和倒地怎么随双方身体缩放。
     *
     * @param minimumLegCapability 腿的能力比最低按这么多算，废了的腿不会让人飞出无限远
     * @param unsteadyLegCapability 弱的那条腿低于这个比值就算站不稳
     * @param crouchMultiplier      蹲着的目标位移乘这么多
     * @param kickingMultiplier     正在出腿的目标位移乘这么多
     * @param minimumBuildRatio     双方体型比的下限
     * @param maximumBuildRatio     双方体型比的上限
     * @param minimumRatio          总位移最少是基准的几倍
     * @param maximumRatio          总位移最多是基准的几倍
     * @param stumbleRatio          踉跄的硬直是倒地基准的几分之几
     */
    public record Scale(double minimumLegCapability, double unsteadyLegCapability, double crouchMultiplier,
                        double kickingMultiplier, double minimumBuildRatio, double maximumBuildRatio,
                        double minimumRatio, double maximumRatio, double stumbleRatio) {
        public static final Scale DEFAULT = new Scale(0.25, 0.6, 1.3, 1.5, 0.5, 2, 0.25, 3, 0.25);

        public Scale {
            // 每个数都是正的有限数，下限不高过上限，踉跄比倒地短。
            boolean positive = minimumLegCapability > 0 && unsteadyLegCapability > 0 && crouchMultiplier > 0
                    && kickingMultiplier > 0 && minimumBuildRatio > 0 && minimumRatio > 0 && stumbleRatio > 0;
            boolean ordered = minimumLegCapability <= 1 && unsteadyLegCapability <= 1
                    && minimumBuildRatio <= maximumBuildRatio && minimumRatio <= maximumRatio && stumbleRatio < 1;
            boolean finite = Double.isFinite(crouchMultiplier) && Double.isFinite(kickingMultiplier)
                    && Double.isFinite(maximumBuildRatio) && Double.isFinite(maximumRatio);
            if (!positive || !ordered || !finite) {
                throw new IllegalArgumentException("站位缩放取值不合法：" + minimumLegCapability + " "
                        + unsteadyLegCapability + " " + crouchMultiplier + " " + kickingMultiplier + " "
                        + minimumBuildRatio + " " + maximumBuildRatio + " " + minimumRatio + " " + maximumRatio
                        + " " + stumbleRatio);
            }
        }

        /** 目标站姿让它多容易被挪动：腿越弱越容易，蹲着、单腿撑着再乘一档。 */
        public double footingMultiplier(Footing footing) {
            double multiplier = 1 / Math.max(minimumLegCapability, footing.legCapability());
            if (footing.crouching()) {
                multiplier *= crouchMultiplier;
            }
            if (footing.kicking()) {
                multiplier *= kickingMultiplier;
            }
            return multiplier;
        }

        /** 位移米数 = 基准 × 施放者身体加成 × 体型比 × 目标站姿，总倍数夹在上下限里。 */
        public double meters(double baseMeters, double casterScale, double buildRatio, Footing footing) {
            double build = Math.clamp(buildRatio, minimumBuildRatio, maximumBuildRatio);
            double ratio = casterScale * build * footingMultiplier(footing);
            return baseMeters * Math.clamp(ratio, minimumRatio, maximumRatio);
        }

        /** 绊倒时目标站不稳：蹲着、单腿撑着、或者弱的那条腿低于门槛。 */
        public boolean unsteady(Footing footing) {
            return footing.crouching() || footing.kicking() || footing.legCapability() < unsteadyLegCapability;
        }

        /** 倒地毫秒 = 基准 × 施放者身体加成，倍数夹在上下限里。 */
        public long downMillis(long baseMillis, double casterScale) {
            return Math.round(baseMillis * Math.clamp(casterScale, minimumRatio, maximumRatio));
        }

        /** 踉跄毫秒：倒地毫秒的一小份。 */
        public long stumbleMillis(long baseMillis, double casterScale) {
            return Math.round(downMillis(baseMillis, casterScale) * stumbleRatio);
        }
    }

    static void validate(Shove shove, String path) {
        // 种类必填；挪人的三种写距离，绊倒写倒地毫秒，换位两样都不写。
        ShoveKind kind = shove.getKind();
        if (kind.getNumber() <= 0 || kind == ShoveKind.UNRECOGNIZED) {
            throw TechniqueErrors.invalid(path + ".kind", "站位必须是逼退、拉近、拉开、绊倒或换位");
        }
        boolean moves = kind == ShoveKind.SHOVE_PUSH || kind == ShoveKind.SHOVE_PULL
                || kind == ShoveKind.SHOVE_RETREAT;
        if (moves) {
            positive(shove.getDistance(), Unit.METER, MAX_DISTANCE_METERS, path + ".distance");
        } else if (shove.hasDistance()) {
            throw TechniqueErrors.invalid(path + ".distance", "绊倒和换位不写距离");
        }
        if (kind == ShoveKind.SHOVE_TRIP) {
            if (shove.getDownMillis() <= 0 || shove.getDownMillis() > MAX_DOWN_MILLIS) {
                throw TechniqueErrors.invalid(path + ".down_millis", "倒地基准要在 (0, " + MAX_DOWN_MILLIS
                        + "] 毫秒");
            }
        } else if (shove.getDownMillis() != 0) {
            throw TechniqueErrors.invalid(path + ".down_millis", "只有绊倒写倒地毫秒");
        }
    }

    static void validateScaling(TechniqueDefinition definition) {
        // 位移和倒地按施放者身体缩放，式上没声明拿哪块肌肉算，就等于写死，拒绝。
        boolean shoves = definition.getEffectsList().stream().anyMatch(TechniqueShoves::shoves);
        if (shoves && !definition.hasBodyScaling()) {
            throw TechniqueErrors.invalid("body_scaling", "写了站位的式必须声明身体加成");
        }
    }

    private static boolean shoves(TechniqueEffect effect) {
        // 只有兵器击和肢击能写站位。
        return effect.getWeaponStrike().hasShove() || effect.getLimbStrike().hasShove();
    }

    /** 一式里有没有出腿：腿击，或者选了腿的肢击。 */
    static boolean kicks(TechniqueDefinition definition) {
        return definition.getEffectsList().stream().anyMatch(effect ->
                effect.getOperationCase() == TechniqueEffect.OperationCase.LEG_STRIKE
                        || effect.getLimbStrike().hasLeg());
    }
}
