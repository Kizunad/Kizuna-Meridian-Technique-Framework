package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 占手来源：任一来源占着就算占着，同一来源不能登记两次。 */
public final class HeldHandsTest {
    private static final Identifier SLING = Identifier.parse("sample:sling");
    private static final Identifier CUFF = Identifier.parse("sample:cuff");

    @Test
    public void anySourceHoldingAHandCounts() {
        HeldHands hands = new HeldHands();
        assertEquals(Hand.HAND_UNSPECIFIED, hands.first(null));
        hands.register(CUFF, (entity, hand) -> false);
        hands.register(SLING, (entity, hand) -> hand == InteractionHand.OFF_HAND);
        assertEquals(Hand.OFF_HAND, hands.first(null));
        assertTrue(hands.held(null, InteractionHand.OFF_HAND));
        assertFalse(hands.held(null, InteractionHand.MAIN_HAND));
    }

    @Test
    public void bothHandsHeldReportsTheMainHandAndStillHoldsTheOther() {
        HeldHands hands = new HeldHands();
        hands.register(SLING, (entity, hand) -> hand == InteractionHand.OFF_HAND);
        hands.register(CUFF, (entity, hand) -> hand == InteractionHand.MAIN_HAND);
        assertEquals(Hand.MAIN_HAND, hands.first(null));
        assertTrue(hands.held(null, InteractionHand.OFF_HAND));
    }

    @Test
    public void sameSourceTwiceIsAnError() {
        HeldHands hands = new HeldHands();
        hands.register(SLING, (entity, hand) -> false);
        assertThrows(IllegalStateException.class, () -> hands.register(SLING, (entity, hand) -> true));
    }
}
