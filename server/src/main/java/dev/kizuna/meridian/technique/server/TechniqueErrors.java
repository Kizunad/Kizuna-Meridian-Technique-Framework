package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BindingOutcome;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.RefusalText;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;

/** 目录诊断保留可定位说明，运行拒绝提供结构化码和玩家感受。 */
public final class TechniqueErrors {
    /** 只出拳掌的式没站在地上时的玩家文本；腿法沿用 NOT_GROUNDED 的通用文本。 */
    static final String ARMS_NOT_GROUNDED = "要站在地上才能出拳";
    static final String HEAD_NOT_GROUNDED = "要站在地上才能使这一式";

    private TechniqueErrors() {
        // 错误只描述拒绝事实，不持有身体或执行补偿。
    }

    static IllegalArgumentException invalid(String path, String reason) {
        // 字段路径保留英文标识，方便内容作者直接定位定义。
        return new IllegalArgumentException(path + "：" + reason);
    }

    static IllegalArgumentException at(String location, IllegalArgumentException cause) {
        // 清单来源和条目位置附加在原始诊断之前，保留原因链。
        return new IllegalArgumentException(location + "：" + cause.getMessage(), cause);
    }

    static Rejected rejected(TechniqueFailure code) {
        // 没有更具体事实的拒绝使用 playerReason 的通用感受。
        return new Rejected(code, playerReason(code));
    }

    static Rejected rejected(TechniqueFailure code, String reason) {
        // 绑定和支付能说清缺哪一样时，结构化码不变，玩家文本换成具体说明。
        return new Rejected(code, reason);
    }

    static Rejected rejected(TechniqueFailure code, String reason, String translationKey) {
        // 附属费用失败同时保留其本地化键和诊断原因。
        return new Rejected(code, reason, translationKey);
    }

    static Rejected rejected(BindingOutcome binding) {
        // 绑定失败原样带上中文原因和可翻译的说明。
        return new Rejected(binding.getFailure(), binding.getReason(), "", binding.getRefusal());
    }

    static String playerReason(TechniqueFailure code) {
        // 玩家只看到身体感受，失败码仍由结构化字段提供给宿主和测试。
        return switch (code) {
            case UNKNOWN_TECHNIQUE, NOT_KNOWN -> "你还不会这门功法";
            case COOLING_DOWN -> "招式冷却中";
            case ALREADY_CASTING -> "正在施放其他招式";
            case BODY_UNAVAILABLE -> "你已无法施放";
            case BODY_TEMPLATE_MISMATCH -> "这具身体用不了这一式";
            case REALM_TOO_LOW -> "境界不够，无法施放";
            case MISSING_MODULE -> "这具身体没有这一式要用的部位";
            case MODULE_UNAVAILABLE -> "所需身体部位暂时无法使用";
            case MERIDIAN_NOT_OPENED -> "经脉未通";
            case INSUFFICIENT_CAPABILITY -> "你过于疲惫";
            case INSUFFICIENT_QI -> "真元不足";
            case INSUFFICIENT_ADDON_COST -> "施放所需的额外消耗不足";
            case CAST_ID_CONFLICT -> "招式状态冲突，请重试";
            case INVALID_STATE -> "招式状态异常，暂时无法施放";
            case FRAMEWORK_REJECTED -> "身体状态暂时无法调整";
            case INVALID_REQUEST -> "施放请求无效，无法使用";
            case NO_HOST -> "暂时无法施放";
            case HELD_ITEM_REQUIRED -> "需要手持物品";
            case HELD_ITEM_UNUSABLE -> "当前手持物品不适用于这一式";
            case FOLLOW_UP_REQUIRED -> "这一式只能接在前置招式后施放";
            case FOLLOW_UP_UNAVAILABLE -> "承接的时机已过，先稳住架势";
            case STAGGERED -> "僵直中";
            case NOT_GROUNDED -> "要站在地上才能出腿";
            case BOW_REQUIRED -> "这一式需要弓";
            case CROSSBOW_REQUIRED -> "这一式需要弩";
            case OTHER_HAND_AMMUNITION_REQUIRED -> "另一只手要空着或拿着箭";
            case AMMUNITION_REQUIRED -> "没有箭";
            case EFFECT_REJECTED -> "招式效果未能生效";
            case DRINK_BREW_REQUIRED -> "要拿一瓶饮用的巫药";
            case SPLASH_BREW_REQUIRED -> "要喷溅型的巫药";
            case BREW_REQUIRED -> "要拿一瓶巫药";
            case ANOINT_OFF_HAND_REQUIRED -> "敷药要空出副手";
            case BREW_KIND_REQUIRED -> "这种巫药不能用于这一式";
            case INSUFFICIENT_ATTRIBUTE_QI -> "缺少足够的对应五行真元";
            default -> "暂时无法施放";
        };
    }

    static String frameworkPlayerReason(FailureCode failure) {
        // Framework 的技术失败码只用于选择合适的感受描述，不直接展示枚举名。
        return switch (failure) {
            case BODY_DEAD -> playerReason(TechniqueFailure.BODY_UNAVAILABLE);
            case TIME_REQUIRES_SETTLEMENT -> "身体状态正在更新，请稍后再试";
            case REVISION_CONFLICT -> "身体状态发生变动，请重新施放";
            default -> playerReason(TechniqueFailure.FRAMEWORK_REJECTED);
        };
    }

    static final class Rejected extends RuntimeException {
        final TechniqueFailure code;
        final String reason;
        final String translationKey;
        /** 可翻译的说明；没有时是默认实例。 */
        final RefusalText refusal;

        Rejected(TechniqueFailure code, String reason) {
            // 校验拒绝不产生任何候选状态的持久写入；说明随拒绝一起交给回执。
            this(code, reason, "");
        }

        Rejected(TechniqueFailure code, String reason, String translationKey) {
            // 翻译键只由提供该拒绝语义的附属给出。
            this(code, reason, translationKey, RefusalText.getDefaultInstance());
        }

        Rejected(TechniqueFailure code, String reason, String translationKey, RefusalText refusal) {
            // 说明只有绑定器给得出，其余拒绝留空。
            super(code.name());
            this.code = code;
            this.reason = reason;
            this.translationKey = translationKey;
            this.refusal = refusal;
        }
    }

    public static final class HostRejected extends RuntimeException {
        private final FailureCode failure;

        public HostRejected(FailureCode failure) {
            // 宿主保留 Framework 的失败码，不能把提交失败当成成功施放。
            super("宿主拒绝提交身体活动：" + failure);
            this.failure = failure;
        }

        public FailureCode failure() {
            // 原始失败码用于判断版本冲突与后续重试。
            return failure;
        }
    }
}
