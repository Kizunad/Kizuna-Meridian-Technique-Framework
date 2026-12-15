package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemCategory;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemRules;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ShieldInteraction;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueBook;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueCatalog;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueEffect;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.Test;

import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.combatCatalog;
import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.strike;
import static dev.kizuna.meridian.technique.server.Fixtures.addons;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/**
 * 破盾的破法：物品类定破不破，式定怎么破；写了破盾的式所在书没有放行破盾的类时，加载即拒绝。
 */
public class TechniqueShieldModesTest {
    private static final HeldItemCategory NONE = category(ShieldInteraction.NO_SHIELD_BREAK);
    private static final HeldItemCategory COOLDOWN = category(ShieldInteraction.COOLDOWN_AFTER_BLOCK);
    private static final HeldItemCategory THROUGH = category(ShieldInteraction.BREAK_BEFORE_HIT);

    @Test
    public void categoryDecidesWhetherAndStrikeDecidesHow() {
        // 类不放行时式上写什么都不破；类放行时没写按类、写了按式；不破盾的打击一律不破。
        WeaponStrike plain = strike(CombatTechniqueFixtures.Hit.LAST);
        WeaponStrike through = plain.toBuilder().setShieldInteraction(ShieldInteraction.BREAK_BEFORE_HIT).build();
        WeaponStrike noBreak = plain.toBuilder().setBreakShield(false).build();
        assertEquals(ShieldInteraction.NO_SHIELD_BREAK, TechniqueShieldModes.mode(NONE, through));
        assertEquals(ShieldInteraction.COOLDOWN_AFTER_BLOCK, TechniqueShieldModes.mode(COOLDOWN, plain));
        assertEquals(ShieldInteraction.BREAK_BEFORE_HIT, TechniqueShieldModes.mode(COOLDOWN, through));
        assertEquals(ShieldInteraction.BREAK_BEFORE_HIT, TechniqueShieldModes.mode(THROUGH, plain));
        assertEquals(ShieldInteraction.NO_SHIELD_BREAK, TechniqueShieldModes.mode(THROUGH, noBreak));
    }

    @Test
    public void bookWithoutAnyBreakingCategoryRejectsShieldBreakingForms() {
        // 样例书的式都写了破盾；把书上各类全改成不放行，整份目录加载失败。
        TechniqueCatalog catalog = combatCatalog();
        load(catalog);
        TechniqueBook book = catalog.getBooks(0);
        HeldItemRules.Builder rules = book.getHeldItemRules().toBuilder();
        for (int index = 0; index < rules.getCategoriesCount(); index++) {
            rules.setCategories(index, rules.getCategories(index).toBuilder()
                    .setShieldInteraction(ShieldInteraction.NO_SHIELD_BREAK));
        }
        TechniqueBook closed = book.toBuilder().setHeldItemRules(rules).build();
        assertRejected(catalog.toBuilder().setBooks(0, closed).build());
    }

    @Test
    public void strikeOverrideMustBeARealBreakOnABreakingStrike() {
        // 按式破法只能写在破盾的打击上，且只能是两种真破法；写对了照常加载。
        TechniqueCatalog catalog = combatCatalog();
        load(withStrikes(catalog, strike -> strike.toBuilder()
                .setShieldInteraction(ShieldInteraction.BREAK_BEFORE_HIT).build()));
        assertRejected(withStrikes(catalog, strike -> strike.toBuilder()
                .setShieldInteraction(ShieldInteraction.NO_SHIELD_BREAK).build()));
        assertRejected(withStrikes(catalog, strike -> strike.toBuilder()
                .setBreakShield(false)
                .setShieldCooldownMillis(0)
                .setShieldBreakMillis(0)
                .setShieldInteraction(ShieldInteraction.COOLDOWN_AFTER_BLOCK).build()));
    }

    private static HeldItemCategory category(ShieldInteraction interaction) {
        // 只看破盾这一项的类。
        return HeldItemCategory.newBuilder().setId("sample").setShieldInteraction(interaction).build();
    }

    private static TechniqueCatalog withStrikes(TechniqueCatalog catalog, UnaryOperator<WeaponStrike> change) {
        // 把目录里每一式的每一下兵器打击都换一遍。
        TechniqueCatalog.Builder builder = catalog.toBuilder();
        for (int index = 0; index < builder.getDefinitionsCount(); index++) {
            TechniqueDefinition.Builder definition = builder.getDefinitions(index).toBuilder();
            for (int at = 0; at < definition.getEffectsCount(); at++) {
                TechniqueEffect effect = definition.getEffects(at);
                if (effect.hasWeaponStrike()) {
                    WeaponStrike changed = change.apply(effect.getWeaponStrike());
                    definition.setEffects(at, effect.toBuilder().setWeaponStrike(changed));
                }
            }
            builder.setDefinitions(index, definition);
        }
        return builder.build();
    }

    private static TechniqueRegistry load(TechniqueCatalog catalog) {
        // 走真实目录边界，不单独调内部校验。
        return TechniqueRegistry.load(addons(), List.of(catalog));
    }

    private static void assertRejected(TechniqueCatalog catalog) {
        // 整份目录加载失败。
        assertThrows(IllegalArgumentException.class, () -> load(catalog));
    }
}
