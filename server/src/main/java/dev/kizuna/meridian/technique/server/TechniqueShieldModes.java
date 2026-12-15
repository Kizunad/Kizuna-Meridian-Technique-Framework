package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemCategory;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemRules;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ShieldInteraction;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;

/**
 * 一下兵器打击遇盾时怎么破：持物所在类定破不破，式上写了破法就按式，没写按类。
 */
public final class TechniqueShieldModes {
    private TechniqueShieldModes() {
    }

    /** 这一下实际的破法；类不放行或打击不破盾时一律是 NO_SHIELD_BREAK。 */
    public static ShieldInteraction mode(HeldItemCategory category, WeaponStrike strike) {
        // 类上不放行（含没写）就不破；放行时式上的破法优先。
        ShieldInteraction allowed = category.getShieldInteraction();
        if (!strike.getBreakShield() || !breaks(allowed)) {
            return ShieldInteraction.NO_SHIELD_BREAK;
        }
        if (strike.hasShieldInteraction()) {
            return strike.getShieldInteraction();
        }
        return allowed;
    }

    /** 书里有没有一个持物类放行破盾；写了破盾的式所在的书必须有。 */
    public static boolean anyBreaks(HeldItemRules rules) {
        // 任一类是两种真破法之一即可。
        return rules.getCategoriesList().stream().anyMatch(category -> breaks(category.getShieldInteraction()));
    }

    private static boolean breaks(ShieldInteraction interaction) {
        // 只有先破后打和挡后冷却两种算真破盾。
        return interaction == ShieldInteraction.BREAK_BEFORE_HIT
                || interaction == ShieldInteraction.COOLDOWN_AFTER_BLOCK;
    }
}
