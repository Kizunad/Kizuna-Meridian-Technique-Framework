package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniqueSettleFeel;
import dev.kizuna.meridian.technique.fabric.world.TechniqueWorldEffects;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BaseDamageSource;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastPhase;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItem;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemCategory;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemRules;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Timing;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TimingKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrikeIntent;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.DoubleSupplier;

import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.Hit;
import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.SECOND_STRIKE;
import static dev.kizuna.meridian.technique.server.Fixtures.Shape;
import static dev.kizuna.meridian.technique.server.Fixtures.WARMUP;
import static dev.kizuna.meridian.technique.server.Fixtures.body;
import static dev.kizuna.meridian.technique.server.Fixtures.quantity;
import static dev.kizuna.meridian.technique.server.Fixtures.request;
import static dev.kizuna.meridian.technique.server.Fixtures.withProgress;
import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 时机：一个正在出式的 NPC 挨正式打击执行器的一下。截击在它起手时打中就断掉那一式，出击以后打中就是普通一下；
 * 加重在它收招时打中伤害乘倍率，起手时打中不加。两种都给硬直，没抓住窗口的不给。
 */
public final class TechniqueTimingGameTest {
    private static final Vec3 ORIGIN = new Vec3(1.5, 1, 1.5);
    private static final double APART = 1.5;
    private static final double BASE_DAMAGE = 2;
    private static final double PUNISH_MULTIPLIER = 2;
    private static final double LOOSE = 0.01;
    private static final long STAGGER = 400;
    private static final long WINDING_MILLIS = WARMUP / 2;
    private static final long BETWEEN_MILLIS = WARMUP + (SECOND_STRIKE - WARMUP) / 2;
    private static final Timing INTERCEPT = Timing.newBuilder()
            .setKind(TimingKind.INTERCEPT).setStaggerMillis(STAGGER).build();
    private static final Timing PUNISH = Timing.newBuilder().setKind(TimingKind.PUNISH)
            .setPunishMultiplier(quantity(PUNISH_MULTIPLIER, Unit.RATIO)).setStaggerMillis(STAGGER).build();

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void interceptBreaksTheTechniqueBeingWoundUp(GameTestHelper context) {
        // 起手中挨截击：那一式当场没了，进硬直，伤害不变。
        Duel duel = duel(context);
        double lost = strikeAt(duel, INTERCEPT, WINDING_MILLIS);
        context.assertTrue(!casting(duel), "截击没有断掉正在起手的那一式");
        context.assertTrue(staggered(duel), "截断以后没有硬直");
        context.assertTrue(Math.abs(lost - BASE_DAMAGE) < LOOSE, "截击改了伤害：" + lost);
        finish(context, duel);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void interceptAfterTheFirstStrikeIsAPlainHit(GameTestHelper context) {
        // 对方第一击已经出去：照常受伤，那一式继续，也没有硬直。
        Duel duel = duel(context);
        double lost = strikeAt(duel, INTERCEPT, BETWEEN_MILLIS);
        context.assertTrue(lost > 0, "这一下没打中，测不出东西");
        context.assertTrue(casting(duel) && !staggered(duel), "已经出击的式还被截断或硬直了");
        finish(context, duel);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void punishHitsHarderWhileTheTargetRecovers(GameTestHelper context) {
        // 最后一击出完、正在收势：伤害翻倍并硬直，但收势照走，不打断。
        Duel duel = duel(context);
        List<String> heard = new CopyOnWriteArrayList<>();
        double lost = listening(heard, () -> strikeAt(duel, PUNISH, SECOND_STRIKE));
        context.assertTrue(Math.abs(lost - BASE_DAMAGE * PUNISH_MULTIPLIER) < LOOSE, "加重后的伤害不对：" + lost);
        context.assertTrue(heard.equals(List.of("punish")), "加重没响那一声闷重的：" + heard);
        context.assertTrue(staggered(duel) && casting(duel), "加重没有硬直，或把收势打断了");
        finish(context, duel);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void punishDuringTheWindupIsAPlainHit(GameTestHelper context) {
        // 加重只认收招：对方起手时打中，伤害照常、没有硬直、不打断。
        Duel duel = duel(context);
        List<String> heard = new CopyOnWriteArrayList<>();
        double lost = listening(heard, () -> strikeAt(duel, PUNISH, WINDING_MILLIS));
        context.assertTrue(Math.abs(lost - BASE_DAMAGE) < LOOSE, "起手时打中也加重了：" + lost);
        context.assertTrue(heard.isEmpty(), "没加重也响了结算音：" + heard);
        context.assertTrue(casting(duel) && !staggered(duel), "加重在起手时打断或硬直了对方");
        finish(context, duel);
    }

    private static double listening(List<String> heard, DoubleSupplier strike) {
        // 只在这一下期间听结算音，记下事件名。
        try (TechniqueSettleFeel.Listening listening = TechniqueSettleFeel.listen((name, at) -> heard.add(name))) {
            return strike.getAsDouble();
        }
    }

    private static Duel duel(GameTestHelper context) {
        // 卫道士朝南站，对面的尸壳正在出两击的斧式（100、200 毫秒），身体时钟由测试拨。
        Mob attacker = stand(context, EntityTypes.VINDICATOR, 0);
        attacker.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STICK));
        Mob target = stand(context, EntityTypes.HUSK, APART);
        MemoryHost host = new MemoryHost(withProgress(body(Shape.TENDRIL), TechniqueState.empty()));
        host.heldItems = HeldTechniqueFixtures.hands(
                HeldTechniqueFixtures.durableItem("minecraft:iron_axe", HeldTechniqueFixtures.AXES),
                HeldItem.getDefaultInstance());
        TechniqueGameTestHost.bind(target.getUUID(), host);
        TechniqueService service = TechniqueFabric.service();
        service.learn(target.getUUID(), TechniqueGameTestHost.COMBAT_VOLUME_ID);
        var definition = service.registry().findLatest(TechniqueGameTestHost.COMBAT_ID).orElseThrow();
        var cast = request(host.current(), "timing_target").toBuilder()
                .setTechnique(TechniqueRegistry.reference(definition)).build();
        context.assertTrue(service.cast(target.getUUID(), cast).getPhase() == CastPhase.WARMUP, "对方没起手");
        return new Duel(attacker, target, host);
    }

    private static Mob stand(GameTestHelper context, EntityType<? extends Mob> type,
                             double south) {
        // 不动的 NPC，朝南平视。
        Mob mob = context.spawnWithNoFreeWill(type, BlockPos.containing(ORIGIN));
        mob.setNoAi(true /* noAi */);
        Vec3 at = context.absoluteVec(ORIGIN).add(0, 0, south);
        mob.snapTo(at.x, at.y, at.z, 0, 0);
        return mob;
    }

    private static double strikeAt(Duel duel, Timing timing, long millis) {
        // 把对方的身体拨到这一刻，再打一下；返回掉了多少血。
        duel.host().nowMillis = millis;
        LivingEntity target = duel.target();
        float before = target.getHealth();
        var effects = new TechniqueWorldEffects(duel.attacker(), () -> TechniqueWorldEffects.Policy.MOB,
                candidate -> candidate == target, (striker, source, strike) -> strike.run(), "minecraft");
        effects.strike(intent(timing));
        return before - target.getHealth();
    }

    private static EffectIntent intent(Timing timing) {
        // 单体一下，固定伤害、不击退，伤害类型用无视护甲的原版通用伤害。
        WeaponStrike strike = CombatTechniqueFixtures.strike(Hit.INTERMEDIATE).toBuilder()
                .setMultiplier(quantity(1, Unit.RATIO))
                .setTwoHandMultiplier(quantity(1, Unit.RATIO))
                .setCanTwoHand(false /* canTwoHand */)
                .setBreakShield(false /* breakShield */)
                .setShieldCooldownMillis(0)
                .setShieldBreakMillis(0)
                .setKnockback(quantity(0, Unit.RATIO))
                .setMainHandDamageTypeId("minecraft:generic")
                .setOffHandDamageTypeId("minecraft:generic")
                .setTiming(timing)
                .build();
        HeldItemRules rules = HeldItemRules.newBuilder()
                .addCategories(HeldItemCategory.newBuilder()
                        .setId("any")
                        .setBaseDamageSource(BaseDamageSource.FIXED_DAMAGE)
                        .setBaseDamage(quantity(BASE_DAMAGE, Unit.DAMAGE_POINT))
                        .setInjuryKind(InjuryKind.BLUNT))
                .build();
        return EffectIntent.newBuilder()
                .setCastId(UUID.randomUUID().toString())
                .setEffectId("timing")
                .setSelectedHand(Hand.MAIN_HAND)
                .setWeaponStrike(WeaponStrikeIntent.newBuilder().setStrike(strike).setHeldItemRules(rules))
                .build();
    }

    private static boolean casting(Duel duel) {
        return TechniqueState.read(duel.host().current()).hasActiveCast();
    }

    private static boolean staggered(Duel duel) {
        // 只看受击这一种硬直。
        return TechniqueFabric.service().staggerRemainingMillis(duel.target().getUUID(),
                TechniqueService.StaggerKind.HIT) > 0;
    }

    private static void finish(GameTestHelper context, Duel duel) {
        // 先走卸载路径再撤销宿主认领。
        duel.target().discard();
        duel.attacker().discard();
        TechniqueGameTestHost.unbind(duel.target().getUUID());
        context.succeed();
    }

    private record Duel(Mob attacker, Mob target, MemoryHost host) { }
}
