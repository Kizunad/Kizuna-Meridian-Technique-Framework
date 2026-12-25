package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.testing.RecordingConnection;
import dev.kizuna.meridian.technique.fabric.testing.TestPlayers;
import dev.kizuna.meridian.technique.fabric.world.TechniqueInputBuffer;
import dev.kizuna.meridian.technique.fabric.world.TechniqueWeaponBinds;
import dev.kizuna.meridian.technique.fabric.world.TechniqueWorldItems;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastPhase;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static dev.kizuna.meridian.technique.server.Fixtures.*;
import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/** 别的附属登记的占手来源：兵器在被占的手里就起不了手，换到另一只手照常；真实玩家、真实持物采集。 */
public final class TechniqueHeldHandGameTest {
    private static final int NAME_ID_LENGTH = 8;
    private static final Map<UUID, InteractionHand> HELD = new HashMap<>();

    static {
        TechniqueWeaponBinds.registerHeldHand(Identifier.parse("sample:held_hand"),
                (entity, hand) -> HELD.get(entity.getUUID()) == hand);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void heldHandCannotCastAndTheOtherHandStillCan(GameTestHelper context) {
        ServerPlayer player = TestPlayers.detached(context.getLevel(),
                "held_" + UUID.randomUUID().toString().substring(0, NAME_ID_LENGTH));
        RecordingConnection connection = new RecordingConnection(List.of());
        BodySnapshot initial = withProgress(body(Shape.TENDRIL), TechniqueState.empty());
        MemoryHost host = new MemoryHost(initial);
        TechniqueGameTestHost.bind(player.getUUID(), host);
        TestPlayers.logIn(player, connection);
        TechniqueFabric.service().learn(player.getUUID(), TechniqueGameTestHost.COMBAT_VOLUME_ID);
        HELD.put(player.getUUID(), InteractionHand.MAIN_HAND);

        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_AXE));
        host.heldItems = TechniqueWorldItems.inspect(player);
        context.assertTrue(host.heldItems.getBoundHand() == Hand.MAIN_HAND, "占着的主手没有报给起手检查");
        context.assertTrue(TechniqueWeaponBinds.locked(player, InteractionHand.MAIN_HAND)
                && !TechniqueWeaponBinds.locked(player, InteractionHand.OFF_HAND), "只该锁住主手");
        var refused = press(player, host, "main");
        context.assertTrue(refused.outcome().getFailure() == TechniqueFailure.HELD_ITEM_UNUSABLE,
                "斧子在占着的手里，应当起不了手：" + refused);

        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.IRON_AXE));
        host.heldItems = TechniqueWorldItems.inspect(player);
        var cast = press(player, host, "off");
        context.assertTrue(cast.outcome().getPhase() == CastPhase.WARMUP, "斧子换到另一只手，应当照常起手：" + cast);

        HELD.remove(player.getUUID());
        context.assertTrue(TechniqueWorldItems.inspect(player).getBoundHand() == Hand.HAND_UNSPECIFIED,
                "松开以后不该还占着");
        connection.disconnectFromClient();
        TechniqueGameTestHost.unbind(player.getUUID());
        context.succeed();
    }

    private static TechniqueInputBuffer.Press press(ServerPlayer player, MemoryHost host, String id) {
        var definition = TechniqueFabric.service().registry().findLatest(TechniqueGameTestHost.COMBAT_ID).orElseThrow();
        return TechniqueInputBuffer.press(player, Fixtures.request(host.current(), id + "_" + player.getUUID())
                .toBuilder().setTechnique(TechniqueRegistry.reference(definition)).build());
    }
}
