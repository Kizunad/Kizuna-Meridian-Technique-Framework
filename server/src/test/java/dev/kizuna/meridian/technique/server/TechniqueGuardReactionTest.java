package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BodyAbility;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BodyScaling;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Guard;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.GuardReaction;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Shove;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ShoveKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueEffect;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import org.junit.Test;

import java.util.List;

import static dev.kizuna.meridian.technique.server.Fixtures.quantity;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

/** 守式还手（Guard.reaction）的写法：站位只许逼退、绊倒，瞬格窗口和硬直同写同不写，写了还手要声明身体加成。 */
public final class TechniqueGuardReactionTest {
    private static final long WINDOW = 250;
    private static final long STAGGER = 600;
    private static final Shove PUSH = Shove.newBuilder().setKind(ShoveKind.SHOVE_PUSH)
            .setDistance(quantity(1, Unit.METER)).build();
    private static final Shove TRIP = Shove.newBuilder().setKind(ShoveKind.SHOVE_TRIP).setDownMillis(1500).build();
    private static final GuardReaction PARRY = GuardReaction.newBuilder()
            .setParryWindowMillis(WINDOW).setStaggerMillis(STAGGER).build();

    @Test
    public void wellFormedReactionsAreAccepted() {
        // 只推、只绊、只瞬格、推加瞬格都收；没写还手的守式照旧收。
        for (GuardReaction good : List.of(GuardReaction.newBuilder().setShove(PUSH).build(),
                GuardReaction.newBuilder().setShove(TRIP).build(), PARRY, PARRY.toBuilder().setShove(PUSH).build())) {
            TechniqueSustained.validateGuard(guard().toBuilder().setReaction(good).build());
        }
        TechniqueSustained.validateGuard(guard());
    }

    @Test
    public void malformedReactionsAreRejected() {
        // 空的还手、拉近换位拉开、站位本身写错、窗口没硬直、硬直没窗口、越界，都拒绝。
        for (GuardReaction bad : List.of(GuardReaction.getDefaultInstance(),
                GuardReaction.newBuilder().setShove(PUSH.toBuilder().setKind(ShoveKind.SHOVE_PULL)).build(),
                GuardReaction.newBuilder().setShove(PUSH.toBuilder().setKind(ShoveKind.SHOVE_RETREAT)).build(),
                GuardReaction.newBuilder().setShove(Shove.newBuilder().setKind(ShoveKind.SHOVE_SWAP)).build(),
                GuardReaction.newBuilder().setShove(PUSH.toBuilder().clearDistance()).build(),
                PARRY.toBuilder().clearStaggerMillis().build(),
                PARRY.toBuilder().clearParryWindowMillis().build(),
                PARRY.toBuilder().setParryWindowMillis(2001).build(),
                PARRY.toBuilder().setStaggerMillis(5001).build(),
                PARRY.toBuilder().setParryWindowMillis(-1).build())) {
            Guard guard = guard().toBuilder().setReaction(bad).build();
            assertThrows(bad.toString(), IllegalArgumentException.class, () -> TechniqueSustained.validateGuard(guard));
        }
    }

    @Test
    public void reactingGuardsMustDeclareBodyScaling() {
        // 写了还手却没声明身体加成，等于推多远、僵多久写死；补上就收；不写还手的守式不要求。
        TechniqueDefinition plain = GuardTechniqueFixtures.guard();
        TechniqueSustained.validateScaling(plain);
        TechniqueDefinition reacting = withReaction(plain, PARRY);
        assertThrows(IllegalArgumentException.class, () -> TechniqueSustained.validateScaling(reacting));
        BodyScaling scaling = BodyScaling.newBuilder().addSlotIds("actuator").setAbility(BodyAbility.STRENGTH)
                .setMinimum(quantity(0.5, Unit.RATIO)).setMaximum(quantity(2, Unit.RATIO)).build();
        TechniqueSustained.validateScaling(reacting.toBuilder().setBodyScaling(scaling).build());
    }

    @Test
    public void frozenGuardKeepsTheReaction() {
        // 起手冻结的守连同还手一起带进施放，挡掉的份额照旧按等级放大。
        TechniqueDefinition reacting = withReaction(GuardTechniqueFixtures.guard(), PARRY);
        Guard frozen = TechniqueSustained.freeze(reacting, 1, 2).getGuard();
        assertEquals(PARRY, frozen.getReaction());
    }

    @Test
    public void legacyGuardStateHasNoParryWindow() {
        // 旧的四项写法：身体加成按 1，成架时长未知，任何瞬格窗口都不成立。
        GuardState legacy = new GuardState("body", "cast", TechniqueReference.newBuilder().setId("sample:guard")
                .setVersion(1).build(), guard());
        assertEquals(1, legacy.bodyScale(), 0);
        assertEquals(GuardState.HELD_UNKNOWN, legacy.heldMillis());
        assertFalse(legacy.heldMillis() <= WINDOW);
    }

    private static Guard guard() {
        // 现成的守式样例里取那一个守效果，在它上面加还手。
        return GuardTechniqueFixtures.guard().getEffectsList().stream().filter(TechniqueEffect::hasGuard)
                .findFirst().orElseThrow().getGuard();
    }

    private static TechniqueDefinition withReaction(TechniqueDefinition definition, GuardReaction reaction) {
        // 把样本守式里那一条守换成带还手的。
        var builder = definition.toBuilder();
        for (int index = 0; index < builder.getEffectsCount(); index++) {
            TechniqueEffect effect = builder.getEffects(index);
            if (effect.hasGuard()) {
                builder.setEffects(index, effect.toBuilder()
                        .setGuard(effect.getGuard().toBuilder().setReaction(reaction)));
            }
        }
        return builder.build();
    }
}
