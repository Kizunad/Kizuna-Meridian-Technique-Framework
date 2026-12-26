package dev.kizuna.meridian.technique.server;

import com.google.protobuf.InvalidProtocolBufferException;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ArmSelection;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeadSelection;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LegKnockbackKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LegSelection;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LegStrike;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LegStrikeIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LimbStrike;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LimbStrikeIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Numb;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Penetration;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.SoundAnchor;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.SoundCue;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StrikeAttachment;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StrikeFacing;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StrikeShape;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueEffect;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;

import java.util.EnumSet;
import java.util.List;
import java.util.stream.Stream;

import static dev.kizuna.meridian.technique.server.TechniqueValues.MAX_DISTANCE;
import static dev.kizuna.meridian.technique.server.TechniqueValues.MAX_PEAK;
import static dev.kizuna.meridian.technique.server.TechniqueValues.MAX_SPEED;
import static dev.kizuna.meridian.technique.server.TechniqueValues.id;
import static dev.kizuna.meridian.technique.server.TechniqueValues.localId;
import static dev.kizuna.meridian.technique.server.TechniqueValues.positive;
import static dev.kizuna.meridian.technique.server.TechniqueValues.quantity;

/** 拳掌、腿、咬和顶撞的打击参数、腿击换算和整式约束，不读取世界实体。 */
public final class TechniqueLimbStrikes {
    private static final int MAX_TARGETS = 128;
    private static final double FULL_CIRCLE = 360;
    private static final double SINGLE_TARGET_ANGLE = 60;
    private static final int MAX_ATTACHMENTS = 4;
    /** 和能力修正接受的最低倍率一致，再低框架会拒绝。 */
    private static final double MIN_NUMB_MULTIPLIER = 0.05;
    private static final long MAX_NUMB_MILLIS = 300_000;

    private TechniqueLimbStrikes() {
        // 伤害、击退和目标筛选由宿主执行，本类只拒绝无法解释的目录数据。
    }

    public static LimbStrike fromLeg(LegStrike strike) {
        // 两者 1–14 号字段同号同义；按线格式重读，可选字段有没有填写也原样保留。
        try {
            return LimbStrike.parseFrom(strike.toByteString());
        } catch (InvalidProtocolBufferException exception) {
            throw new IllegalStateException("腿击与肢击的字段号不再兼容", exception);
        }
    }

    public static LimbStrikeIntent fromLeg(LegStrikeIntent intent) {
        // 打击、鞋规则和命中声音同号重读，宿主据此把腿击交给肢击执行器。
        try {
            return LimbStrikeIntent.parseFrom(intent.toByteString());
        } catch (InvalidProtocolBufferException exception) {
            throw new IllegalStateException("腿击意图与肢击意图的字段号不再兼容", exception);
        }
    }

    public static void validate(LimbStrike strike) {
        // 肢击不读取持物，目录必须把目标、出力肢、伤害身份和击退写全。
        localId(strike.getDedupGroup(), "limb_strike.dedup_group");
        id(strike.getDamageTypeId(), "limb_strike.damage_type_id");
        positive(strike.getDistance(), Unit.METER, MAX_DISTANCE, "limb_strike.distance");
        double angle = positive(strike.getAngle(), Unit.DEGREE, FULL_CIRCLE, "limb_strike.angle");
        positive(strike.getMultiplier(), Unit.RATIO, MAX_PEAK, "limb_strike.multiplier");
        quantity(strike.getKnockback(), Unit.RATIO, 0, MAX_PEAK, "limb_strike.knockback");
        validateLimb(strike);
        validateBudget(strike);
        validateShape(strike, angle);
        validateKnockback(strike);
        validateDirect(strike);
        TechniqueConditions.validateTargets(strike.getTargetStatusesList(), "limb_strike.target_statuses");
        if (strike.hasCasterCost()) {
            TechniqueConditions.validateCasterCost(strike.getCasterCost(), "limb_strike.caster_cost");
        }
    }

    /** 这一下要不要走可信指定部位的直接伤害：指定了部位、带透劲或带命中附带。目标没绑身体时宿主仍走普通路。 */
    public static boolean direct(LimbStrike strike) {
        return strike.getPartCase() != LimbStrike.PartCase.PART_NOT_SET || strike.hasPenetration()
                || strike.getAttachmentsCount() > 0;
    }

    private static void validateDirect(LimbStrike strike) {
        // 部位选法、透劲、命中附带、卸兵器各自写全；缺省的那几样不检查。
        switch (strike.getPartCase()) {
            case FIXED_PART_ID -> localId(strike.getFixedPartId(), "limb_strike.fixed_part_id");
            case ARMED_FOREARM -> require(strike.getArmedForearm(), "limb_strike.armed_forearm",
                    "对方持械前臂只接受 true");
            case PART_NOT_SET -> { /* 照伤害类型的部位组选。 */ }
        }
        if (strike.hasPenetration()) {
            Penetration penetration = strike.getPenetration();
            quantity(penetration.getOrganShare(), Unit.RATIO, 0, 1, "limb_strike.penetration.organ_share");
            quantity(penetration.getArmorMultiplier(), Unit.RATIO, 0, 1,
                    "limb_strike.penetration.armor_multiplier");
        }
        if (strike.hasPlacement()) {
            // 落点按俯仰挑组，点名部位是钉死一处，两样同时写说不清听哪个。
            require(strike.getPartCase() == LimbStrike.PartCase.PART_NOT_SET, "limb_strike.placement",
                    "落点和点名部位不能同时写");
            TechniquePlacements.validate(strike.getPlacement(), "limb_strike.placement");
        }
        if (strike.hasTiming()) {
            TechniqueTimings.validate(strike.getTiming(), "limb_strike.timing");
        }
        if (strike.hasShove()) {
            // 站位接管了挪人这件事，旧的击退方式只能是不击退。
            TechniqueShoves.validate(strike.getShove(), "limb_strike.shove");
            require(strike.getKnockbackKind() == LegKnockbackKind.NONE, "limb_strike.knockback_kind",
                    "写了站位的肢击击退方式必须为 NONE");
        }
        if (strike.hasExploit()) {
            // 接续改落点和点名部位一样说不清听哪个；接续换上的站位同样要求不击退。
            TechniqueExploits.validate(strike.getExploit(), "limb_strike.exploit");
            require(!strike.getExploit().hasPlacement() || strike.getPartCase() == LimbStrike.PartCase.PART_NOT_SET,
                    "limb_strike.exploit.placement", "接续的落点和点名部位不能同时写");
            require(!strike.getExploit().hasShove() || strike.getKnockbackKind() == LegKnockbackKind.NONE,
                    "limb_strike.knockback_kind", "接续写了站位的肢击击退方式必须为 NONE");
        }
        validateAttachments(strike.getAttachmentsList());
        require(!strike.hasDisarm() || strike.getDisarm(), "limb_strike.disarm", "卸兵器只接受 true");
    }

    private static void validateAttachments(List<StrikeAttachment> attachments) {
        // 附带最多 4 条，同一种只能有一条；麻的倍数和时长落在能力修正接受的范围里。
        require(attachments.size() <= MAX_ATTACHMENTS, "limb_strike.attachments", "命中附带最多 4 条");
        var kinds = EnumSet.noneOf(StrikeAttachment.KindCase.class);
        for (StrikeAttachment attachment : attachments) {
            require(attachment.getKindCase() != StrikeAttachment.KindCase.KIND_NOT_SET
                    && kinds.add(attachment.getKindCase()), "limb_strike.attachments", "命中附带缺少种类或同一种重复");
            Numb numb = attachment.getNumb();
            double multiplier = quantity(numb.getMultiplier(), Unit.RATIO, MIN_NUMB_MULTIPLIER, 1,
                    "limb_strike.attachments.numb.multiplier");
            require(multiplier < 1 && numb.getDurationMillis() > 0 && numb.getDurationMillis() <= MAX_NUMB_MILLIS,
                    "limb_strike.attachments.numb", "麻的倍数要小于 1，时长在 (0, 300000] 毫秒");
        }
    }

    private static void require(boolean satisfied, String path, String message) {
        // 条件不成立时按目录校验错误抛出。
        if (!satisfied) {
            throw TechniqueErrors.invalid(path, message);
        }
    }

    public static void validateIntent(LimbStrikeIntent intent) {
        // 意图只带出力肢对应的那份书级规则，命中声音都在目标处播放。
        LimbStrike strike = intent.getStrike();
        validate(strike);
        long carried = Stream.of(intent.hasArmRules(), intent.hasLegRules(), intent.hasHeadRules())
                .filter(present -> present).count();
        if (carried > 1) {
            throw TechniqueErrors.invalid("limb_strike", "肢击只能携带出力肢对应的书级规则");
        }
        switch (strike.getLimbCase()) {
            case ARM -> TechniqueArmRules.validate(intent.getArmRules());
            case HEAD -> TechniqueHeadRules.validate(intent.getHeadRules());
            default -> TechniqueLegRules.validate(intent.getLegRules());
        }
        for (SoundCue cue : intent.getHitSoundsList()) {
            TechniqueSoundCues.validateAnchor(cue, SoundAnchor.TARGET, "limb_strike.hit_sounds");
        }
    }

    private static void validateLimb(LimbStrike strike) {
        // 出力肢在拳掌、腿、头之间三选一，取值必须是已知的。
        boolean known = switch (strike.getLimbCase()) {
            case LEG -> strike.getLegValue() > 0 && strike.getLeg() != LegSelection.UNRECOGNIZED;
            case ARM -> strike.getArmValue() > 0 && strike.getArm() != ArmSelection.UNRECOGNIZED;
            case HEAD -> strike.getHeadValue() > 0 && strike.getHead() != HeadSelection.UNRECOGNIZED;
            case LIMB_NOT_SET -> false;
        };
        if (!known) {
            throw TechniqueErrors.invalid("limb_strike.limb", "缺少出力肢或出力肢未知");
        }
    }

    private static void validateBudget(LimbStrike strike) {
        // 每次范围肢击共享整式不同目标上限，盾规则和最后一击都要显式声明。
        int maximumTargets = strike.getMaximumTargets();
        int castTargetLimit = strike.getCastTargetLimit();
        if (strike.getFacingValue() <= 0 || strike.getFacing() == StrikeFacing.UNRECOGNIZED
                || !strike.hasMaximumTargets() || !strike.hasCastTargetLimit()
                || !strike.hasKnockbackWhenBlocked() || !strike.hasLastStrike()
                || maximumTargets < 1 || castTargetLimit < maximumTargets || castTargetLimit > MAX_TARGETS) {
            throw TechniqueErrors.invalid("limb_strike", "缺少显式朝向、盾规则或目标预算");
        }
    }

    private static void validateShape(LimbStrike strike, double angle) {
        // 单体目标沿用持物打击的六十度后备锥，扇形允许身前或身后朝向。
        if (strike.getShape() != StrikeShape.SINGLE_TARGET && strike.getShape() != StrikeShape.SECTOR) {
            throw TechniqueErrors.invalid("limb_strike.shape", "未知打击形状");
        }
        if (strike.getShape() == StrikeShape.SINGLE_TARGET
                && (strike.getMaximumTargets() != 1 || angle != SINGLE_TARGET_ANGLE)) {
            throw TechniqueErrors.invalid("limb_strike", "单体必须最多一个目标且后备锥为 60 度");
        }
    }

    private static void validateKnockback(LimbStrike strike) {
        // 无击退必须填零；掀起另给竖直速度、水平分量可为零；其余击退须有正大小。
        LegKnockbackKind kind = strike.getKnockbackKind();
        if (kind.getNumber() <= 0 || kind == LegKnockbackKind.UNRECOGNIZED) {
            throw TechniqueErrors.invalid("limb_strike.knockback_kind", "未知击退方式");
        }
        if (kind == LegKnockbackKind.LIFT) {
            positive(strike.getLiftSpeed(), Unit.METERS_PER_SECOND, MAX_SPEED, "limb_strike.lift_speed");
            return;
        }
        if (strike.hasLiftSpeed()) {
            throw TechniqueErrors.invalid("limb_strike.lift_speed", "只有掀起才填写竖直速度");
        }
        boolean noKnockback = kind == LegKnockbackKind.NONE;
        boolean zeroAmount = strike.getKnockback().getValue() == 0;
        if (noKnockback != zeroAmount) {
            throw TechniqueErrors.invalid("limb_strike.knockback", "击退大小必须与击退方式匹配");
        }
    }

    static void validateSequence(TechniqueDefinition definition) {
        // 肢击不和腿击混用；多段肢击目标预算一致，只有最后一段声明最后一击。
        List<LimbStrike> strikes = strikes(definition).toList();
        if (strikes.isEmpty()) {
            return;
        }
        if (TechniqueCombatEffects.hasLegStrike(definition)) {
            throw TechniqueErrors.invalid(definition.getId(), "同一式不能混用腿击与肢击");
        }
        LimbStrike first = strikes.get(0);
        int lastIndex = strikes.size() - 1;
        for (int index = 0; index < strikes.size(); index++) {
            LimbStrike strike = strikes.get(index);
            boolean last = index == lastIndex;
            if (strike.getCastTargetLimit() != first.getCastTargetLimit() || strike.getLastStrike() != last) {
                throw TechniqueErrors.invalid(definition.getId(), "肢击整式目标上限或最后一击声明不一致");
            }
        }
    }

    static boolean usesArms(TechniqueDefinition definition) {
        // 出拳掌的肢击和擒、摔都按书级拳掌规则结算。
        return strikes(definition).anyMatch(strike -> strike.getLimbCase() == LimbStrike.LimbCase.ARM)
                || TechniqueGrapples.usesGrapple(definition);
    }

    static boolean usesHead(TechniqueDefinition definition) {
        // 咬、顶撞按书级 head_rules 结算。
        return strikes(definition).anyMatch(strike -> strike.getLimbCase() == LimbStrike.LimbCase.HEAD);
    }

    static boolean usesLegs(TechniqueDefinition definition) {
        // 腿击和出腿的肢击都要求书级腿法规则。
        return TechniqueCombatEffects.hasLegStrike(definition)
                || strikes(definition).anyMatch(strike -> strike.getLimbCase() == LimbStrike.LimbCase.LEG);
    }

    private static Stream<LimbStrike> strikes(TechniqueDefinition definition) {
        // 按目录顺序取出全部肢击，供整式约束和书级规则判断共用。
        return definition.getEffectsList().stream()
                .filter(TechniqueEffect::hasLimbStrike)
                .map(TechniqueEffect::getLimbStrike);
    }
}
