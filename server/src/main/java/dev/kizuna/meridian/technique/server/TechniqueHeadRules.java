package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeadRules;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;

/** 咬、顶撞的书级条件的目录边界。 */
final class TechniqueHeadRules {
    private TechniqueHeadRules() {
        // 书级规则只描述数据，不读取宿主物品或身体状态。
    }

    static void validate(HeadRules rules) {
        // 要不要着地必须写明，基础伤害不能依赖默认值；头上出力本来就不看手里的东西，不另写。
        if (!rules.hasRequireGrounded()) {
            throw TechniqueErrors.invalid("head_rules", "咬、顶撞须写明要不要着地");
        }
        TechniqueValues.positive(rules.getBaseDamage(), Unit.DAMAGE_POINT,
                TechniqueValues.MAX_QUANTITY, "head_rules.base_damage");
    }
}
