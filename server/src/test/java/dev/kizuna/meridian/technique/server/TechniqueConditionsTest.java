package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ActiveCast;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BodyAbility;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BodyScaling;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastOutcome;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CasterCost;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ConditionProfile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.DamageOverTime;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Daze;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HitPresentation;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryRoute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Lingering;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.PartRoute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.SoundAnchor;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.SoundCue;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusAttribute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusAttributeOperation;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusBenefit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Winding;
import java.util.List;
import org.junit.Test;

import static dev.kizuna.meridian.technique.server.Fixtures.ENDURANCE;
import static dev.kizuna.meridian.technique.server.Fixtures.Shape;
import static dev.kizuna.meridian.technique.server.Fixtures.body;
import static dev.kizuna.meridian.technique.server.Fixtures.definition;
import static dev.kizuna.meridian.technique.server.Fixtures.quantity;
import static dev.kizuna.meridian.technique.server.Fixtures.registry;
import static dev.kizuna.meridian.technique.server.Fixtures.request;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 通用状态的契约、挂状态的叠层与强度换算、身体加成在起手时冻结。 */
public final class TechniqueConditionsTest {
    private static final double EXACT = 1e-9;
    private static final int PARTICLES = 4;
    private static final double LOOSE = 1e-3;
    private static final double MINIMUM = 0.5;
    private static final double MAXIMUM = 1.3;
    private static final double TIRED_SHARE = 0.3;
    private static final double TIRED_RATIO = 0.7;
    private static final double HIGH_FLOOR = 0.9;
    private static final int THREE_STACKS = 3;
    private static final int MAX_TIER = 3;
    private static final double ONE_TIER_HP = 4;
    private static final long GAME_DAY_MILLIS = 1_200_000;
    private static final long SHORT_MILLIS = 1000;
    private static final double DAZE_TEMPO = 0.8;
    private static final double DAZE_SPREAD = 8;
    private static final double DAZE_SWAY = 1.5;
    private static final double WINDED_RECOVERY = 0.5;
    private static final double DOUBLE = 2;
    private static final double CRUSHING = 10;

    @Test
    public void strengthRoundTripsThroughTheEffectLevel() {
        // 0.05 一档；不到一档的按一档，超过 256 档的封顶。
        assertEquals(19, TechniqueConditions.amplifier(1));
        assertEquals(1, TechniqueConditions.strength(19), EXACT);
        assertEquals(0, TechniqueConditions.amplifier(0.001));
        assertEquals(TechniqueConditions.MAX_AMPLIFIER, TechniqueConditions.amplifier(1000));
    }

    @Test
    public void nonStackingKeepsTheStrongerAndLongerStackingAddsUpToTheCap() {
        // 不叠：强度、时长各取大；可叠：强度相加到单次 × 上限、时长刷新为新的一次。
        var strong = new TechniqueConditions.Level(TechniqueConditions.amplifier(2), 10);
        var weakLong = new TechniqueConditions.Level(TechniqueConditions.amplifier(1), 60);
        var single = TechniqueConditions.merge(strong, weakLong, 1);
        assertEquals(strong.amplifier(), single.amplifier());
        assertEquals(60, single.ticks());
        var one = new TechniqueConditions.Level(TechniqueConditions.amplifier(1), 40);
        var stacked = one;
        for (int hit = 0; hit < THREE_STACKS + 2; hit++) {
            stacked = TechniqueConditions.merge(stacked, one, THREE_STACKS);
        }
        assertEquals(THREE_STACKS, TechniqueConditions.strength(stacked.amplifier()), EXACT);
        assertEquals(40, stacked.ticks());
    }

    @Test
    public void movementMultiplierScalesWithStrength() {
        // 强度 1 取声明值；强度 2 减速翻倍；减到 0 为止；定身直接为 0。
        var slow = ConditionProfile.newBuilder().setHarmful(true).setMovementSpeedMultiplier(0.6).build();
        assertEquals(0.6, TechniqueConditions.movementMultiplier(slow, 1), EXACT);
        assertEquals(0.2, TechniqueConditions.movementMultiplier(slow, 2), EXACT);
        assertEquals(0, TechniqueConditions.movementMultiplier(slow, THREE_STACKS), EXACT);
        var seal = ConditionProfile.newBuilder().setHarmful(true).setImmobilize(true).build();
        assertEquals(0, TechniqueConditions.movementMultiplier(seal, 1), EXACT);
    }

    @Test
    public void doseMultipliesStrengthAndDurationByBodyScale() {
        // 没写时长用状态自己的；强度缺省 1。
        var status = TargetStatus.newBuilder().setStatusId("sample:poison").build();
        var dose = TechniqueConditions.dose(status, 2000, 1.5);
        assertEquals(1.5, dose.strength(), EXACT);
        assertEquals(3000, dose.durationMillis());
    }

    @Test
    public void conditionProfileRejectsMisdeclaredFields() {
        // 带持续伤害要写间隔；不结算的不许写间隔；增益不写解法；空能力、叠层越界都拒绝。
        assertValid(poison(1000));
        assertInvalid(poison(0));
        var slowWithInterval = profile().setMovementSpeedMultiplier(0.5).setIntervalMillis(1000).build();
        assertInvalid(status(slowWithInterval));
        var buffWithCure = ConditionProfile.newBuilder().setMovementSpeedMultiplier(1).setMaxStacks(1)
                .addCureItemTags("sample:antidotes").build();
        assertInvalid(status(buffWithCure));
        assertInvalid(status(profile().build()));
        assertInvalid(status(profile().setImmobilize(true).setMaxStacks(9).build()));
    }

    @Test
    public void harmfulStatusesCarryTheirOwnHitPresentation() {
        // 有害状态必须写命中粒子和声音；粒子数越界、声音不锚在目标处都拒绝；增益可以不写。
        assertValid(status(profile().setImmobilize(true).build()));
        assertInvalid(status(profile().clearPresentation().setImmobilize(true).build()));
        var noParticles = presentation().setParticleCount(0);
        assertInvalid(status(profile().setPresentation(noParticles).setImmobilize(true).build()));
        assertValid(status(profile().setPresentation(presentation().setHeight(1)).setImmobilize(true).build()));
        for (double height : new double[] {-0.1, 1.1, Double.NaN}) {
            var misplaced = presentation().setHeight(height);
            assertInvalid(status(profile().setPresentation(misplaced).setImmobilize(true).build()));
        }
        assertValid(status(profile().setPresentation(presentation().setForward(2)).setImmobilize(true).build()));
        for (double forward : new double[] {-0.1, 2.1, Double.NaN}) {
            var misplaced = presentation().setForward(forward);
            assertInvalid(status(profile().setPresentation(misplaced).setImmobilize(true).build()));
        }
        var atCaster = presentation().setSound(presentation().getSound().toBuilder().setAnchor(SoundAnchor.CASTER));
        assertInvalid(status(profile().setPresentation(atCaster).setImmobilize(true).build()));
        var buff = ConditionProfile.newBuilder().setMovementSpeedMultiplier(1).setMaxStacks(1).build();
        assertValid(status(buff));
    }

    @Test
    public void lingeringNeverExpiresDoesNotStackAndDeclaresItsRoutes() {
        // 缠身伤势：时长必须 0、max_stacks 必须 1、不能定身；分路要写缺省路，不分路不许写路。
        assertValid(lingering(internal(), 0));
        assertInvalid(lingering(internal(), 1000));
        assertInvalid(lingering(internal().toBuilder().setMaxStacks(2).build(), 0));
        assertInvalid(lingering(internal().toBuilder().setImmobilize(true).build(), 0));
        var noDefault = internal().toBuilder();
        noDefault.getLingeringBuilder().setDefaultRoute(InjuryRoute.INJURY_ROUTE_UNSPECIFIED);
        assertInvalid(lingering(noDefault.build(), 0));
        var unrouted = internal().toBuilder();
        unrouted.getLingeringBuilder().clearPartRoutes();
        assertInvalid(lingering(unrouted.build(), 0));
        unrouted.getLingeringBuilder().clearDefaultRoute().clearQiRoute();
        assertValid(lingering(unrouted.build(), 0));
        var tooFast = internal().toBuilder();
        tooFast.getLingeringBuilder().setRestMillisPerTier(1000);
        assertInvalid(lingering(tooFast.build(), 0));
    }

    @Test
    public void tierComesFromHitHpAndRouteFollowsPrecedence() {
        // 每档 4 HP：4 HP 一档，4.1 HP 两档，100 HP 封顶三档；不是命中按强度取整。
        Lingering lingering = internal().getLingering();
        assertEquals(1, TechniqueConditions.tiers(lingering, ONE_TIER_HP, 1));
        assertEquals(2, TechniqueConditions.tiers(lingering, ONE_TIER_HP + 0.1, 1));
        assertEquals(MAX_TIER, TechniqueConditions.tiers(lingering, 100, 1));
        assertEquals(2, TechniqueConditions.tiers(lingering, 0, 2));
        // 指定路 > 真元式 > 部位表 > 缺省路。
        var none = InjuryRoute.INJURY_ROUTE_UNSPECIFIED;
        assertEquals(InjuryRoute.INJURY_ROUTE_CHEST_LUNG, route(lingering, none, false /* qiPowered */, "chest"));
        assertEquals(InjuryRoute.INJURY_ROUTE_MERIDIAN, route(lingering, none, false /* qiPowered */, "left_arm"));
        assertEquals(InjuryRoute.INJURY_ROUTE_MERIDIAN, route(lingering, none, true /* qiPowered */, "chest"));
        assertEquals(InjuryRoute.INJURY_ROUTE_ABDOMEN,
                route(lingering, InjuryRoute.INJURY_ROUTE_ABDOMEN, true /* qiPowered */, "chest"));
        var unrouted = lingering.toBuilder().clearPartRoutes().clearDefaultRoute().clearQiRoute().build();
        assertEquals(none, route(unrouted, InjuryRoute.INJURY_ROUTE_ABDOMEN, true, "chest"));
    }

    private static InjuryRoute route(Lingering lingering, InjuryRoute explicit, boolean qiPowered, String part) {
        return TechniqueConditions.route(lingering, new TechniqueConditions.RouteFacts(explicit, qiPowered, part));
    }

    private static ConditionProfile internal() {
        // 和功法框架自带的内伤同一组数：三档、一天一档、每档 4 HP，胸、腹分路，其余和真元式算经脉。
        var lingering = Lingering.newBuilder().setMaxTier(MAX_TIER).setRestMillisPerTier(GAME_DAY_MILLIS)
                .setHpPerTier(ONE_TIER_HP)
                .setDefaultRoute(InjuryRoute.INJURY_ROUTE_MERIDIAN)
                .setQiRoute(InjuryRoute.INJURY_ROUTE_MERIDIAN)
                .addPartRoutes(route("chest", InjuryRoute.INJURY_ROUTE_CHEST_LUNG))
                .addPartRoutes(route("abdomen", InjuryRoute.INJURY_ROUTE_ABDOMEN));
        return profile().addAttributes(StatusAttribute.newBuilder().setAttributeId("minecraft:attack_damage")
                        .setAmount(-0.1).setOperation(StatusAttributeOperation.ADD_MULTIPLIED_TOTAL))
                .setLingering(lingering).build();
    }

    private static PartRoute route(String partId, InjuryRoute route) {
        return PartRoute.newBuilder().setPartId(partId).setRoute(route).build();
    }

    private static StatusBenefit lingering(ConditionProfile profile, long durationMillis) {
        return StatusBenefit.newBuilder().setId("sample:internal").setDurationMillis(durationMillis)
                .setCondition(profile).build();
    }

    @Test
    public void bareIdIsAReferenceAndPassesValidation() {
        // 标了 reference 的状态增益是引用，可以带覆盖时长；引用里写了颜色或能力就拒绝；没标的空状态也拒绝。
        var reference = StatusBenefit.newBuilder().setId("sample:might").setDurationMillis(1000).setReference(true)
                .build();
        assertTrue(TechniqueBenefits.reference(reference));
        TechniqueBenefits.validate(reference);
        assertInvalid(reference.toBuilder().setColorRgb(1).build());
        assertInvalid(reference.toBuilder().setReference(false).build());
    }

    @Test
    public void targetStatusesAreBounded() {
        // 最多四条、同一状态不重复；强度、几率要大于 0。
        var poison = TargetStatus.newBuilder().setStatusId("sample:poison").build();
        TechniqueConditions.validateTargets(List.of(poison), "strike");
        assertThrows(IllegalArgumentException.class,
                () -> TechniqueConditions.validateTargets(List.of(poison, poison), "strike"));
        var zero = poison.toBuilder().setStrength(quantity(0, Unit.RATIO)).build();
        assertThrows(IllegalArgumentException.class,
                () -> TechniqueConditions.validateTargets(List.of(zero), "strike"));
        var never = poison.toBuilder().setChance(quantity(0, Unit.RATIO)).build();
        assertThrows(IllegalArgumentException.class,
                () -> TechniqueConditions.validateTargets(List.of(never), "strike"));
    }

    @Test
    public void casterCostIsOneRoutedTierWithAMessageKey() {
        // 出招代价：要写路和语言键；不许写强度、几率、时长、饶凡人，也不许一条都没有。
        var meridian = TargetStatus.newBuilder().setStatusId("sample:internal")
                .setRoute(InjuryRoute.INJURY_ROUTE_MERIDIAN).build();
        var good = CasterCost.newBuilder().addStatuses(meridian).setMessageKey("book.sample.remnant.backlash").build();
        TechniqueConditions.validateCasterCost(good, "cost");
        List<CasterCost> bad = List.of(
                good.toBuilder().clearStatuses().build(),
                good.toBuilder().setMessageKey("").build(),
                cost(good, meridian.toBuilder().clearRoute().build()),
                cost(good, meridian.toBuilder().setStrength(quantity(2, Unit.RATIO)).build()),
                cost(good, meridian.toBuilder().setChance(quantity(MINIMUM, Unit.RATIO)).build()),
                cost(good, meridian.toBuilder().setDurationMillis(SHORT_MILLIS).build()),
                cost(good, meridian.toBuilder().setSparesMortals(true /* sparesMortals */).build()));
        for (CasterCost cost : bad) {
            assertThrows(IllegalArgumentException.class, () -> TechniqueConditions.validateCasterCost(cost, "cost"));
        }
    }

    private static CasterCost cost(CasterCost base, TargetStatus status) {
        // 换掉唯一那一条代价。
        return base.toBuilder().setStatuses(0, status).build();
    }

    @Test
    public void statusFileAcceptsOnlyConditions() {
        // 数据文件只登记通用状态；跃步之类要随功法声明。
        String good = "statuses { id: \"sample:slow\" duration_millis: 1000 "
                + "condition { harmful: true movement_speed_multiplier: 0.5 max_stacks: 1 "
                + "presentation { particle_id: \"minecraft:ash\" particle_count: 4 "
                + "sound { sound_id: \"minecraft:block.honey_block.slide\" anchor: TARGET } } } }";
        assertEquals(1, TechniqueStatusFiles.parseText("good", good).getStatusesCount());
        String plain = "statuses { id: \"sample:plain\" duration_millis: 1000 plain { } }";
        assertThrows(IllegalArgumentException.class, () -> TechniqueStatusFiles.parseText("plain", plain));
        String twice = good + good;
        assertThrows(IllegalArgumentException.class, () -> TechniqueStatusFiles.parseText("twice", twice));
    }

    @Test
    public void bodyScalingMustPointAtATissueSlot() {
        // 指向经脉槽的身体加成在目录加载时就拒绝。
        var meridian = scaling("source", MINIMUM);
        TechniqueDefinition bad = definition().toBuilder().setBodyScaling(meridian).build();
        assertThrows(IllegalArgumentException.class, () -> registry(bad));
    }

    @Test
    public void bodyScaleIsFrozenAtCastStartFromTheActuatorMuscles() {
        // 满状态的肌肉系数为 1；同一块肌肉累了三成，系数约 0.7；下限 0.9 时夹到 0.9。
        assertEquals(1, castScale(body(Shape.TENDRIL), MINIMUM), EXACT);
        BodySnapshot tired = tired(body(Shape.TENDRIL));
        assertEquals(TIRED_RATIO, castScale(tired, MINIMUM), LOOSE);
        assertEquals(HIGH_FLOOR, castScale(tired, HIGH_FLOOR), EXACT);
    }

    private static double castScale(BodySnapshot body, double minimum) {
        // 真起手一次，读活动存档里冻结的系数。
        TechniqueDefinition definition = definition().toBuilder().setBodyScaling(scaling("actuator", minimum)).build();
        var host = new MemoryHost(body);
        CastOutcome outcome = new TechniqueCasting(registry(definition)).cast(host, request(body, "scale"));
        assertEquals(outcome.getReason(), TechniqueFailure.TECHNIQUE_FAILURE_UNSPECIFIED, outcome.getFailure());
        ActiveCast active = TechniqueState.read(host.current()).getActiveCast();
        assertTrue(active.hasBodyScale());
        return active.getBodyScale();
    }

    private static BodySnapshot tired(BodySnapshot body) {
        // 每块组织累三成：可用能力乘 0.7。
        var message = BodyProtobuf.toMessage(body).toBuilder();
        for (var tissue : message.getTissueStatesBuilderList()) {
            tissue.setFatigue(ENDURANCE * TIRED_SHARE);
        }
        return BodyProtobuf.fromMessage(message.build());
    }

    private static BodyScaling scaling(String slot, double minimum) {
        return BodyScaling.newBuilder()
                .addSlotIds(slot)
                .setAbility(BodyAbility.STRENGTH)
                .setMinimum(quantity(minimum, Unit.RATIO))
                .setMaximum(quantity(MAXIMUM, Unit.RATIO))
                .build();
    }

    @Test
    public void dazeAndWindingMustBeHarmfulNonStackingAndInRange() {
        // 合法的眩晕、岔气能过；叠层、增益、倍率出界、角度超封顶都拒。
        assertValid(status(profile().setDaze(daze()).build()));
        assertValid(status(profile().setWinding(winding()).build()));
        assertInvalid(status(profile().setDaze(daze()).setMaxStacks(THREE_STACKS).build()));
        assertInvalid(status(profile().setWinding(winding()).setHarmful(false).clearPresentation().build()));
        assertInvalid(status(profile().setDaze(daze().setTempoMultiplier(1)).build()));
        assertInvalid(status(profile().setDaze(daze().setTempoMultiplier(0)).build()));
        assertInvalid(status(profile().setDaze(daze().setAimSpreadDegrees(31)).build()));
        assertInvalid(status(profile().setDaze(daze().setViewSwayDegrees(6)).build()));
        assertInvalid(status(profile().setWinding(winding().setRecoveryMultiplier(1)).build()));
    }

    @Test
    public void dazeAndWindingScaleWithStrengthAndStopAtTheirCaps() {
        // 强度 1 取声明值；翻倍更重；再重也停在下限或封顶。
        Daze daze = daze().build();
        assertEquals(DAZE_TEMPO, TechniqueConditions.dazeTempo(daze, 1), EXACT);
        assertEquals(1 - (1 - DAZE_TEMPO) * DOUBLE, TechniqueConditions.dazeTempo(daze, DOUBLE), EXACT);
        assertEquals(TechniqueConditions.MIN_DAZE_TEMPO, TechniqueConditions.dazeTempo(daze, CRUSHING), EXACT);
        assertEquals(DAZE_SPREAD * DOUBLE, TechniqueConditions.aimSpreadDegrees(daze, DOUBLE), EXACT);
        assertEquals(30, TechniqueConditions.aimSpreadDegrees(daze, CRUSHING), EXACT);
        assertEquals(5, TechniqueConditions.viewSwayDegrees(daze, CRUSHING), EXACT);
        Winding winding = winding().build();
        assertEquals(WINDED_RECOVERY, TechniqueConditions.windedRecovery(winding, 1), EXACT);
        assertEquals(TechniqueConditions.MIN_WINDED_RECOVERY,
                TechniqueConditions.windedRecovery(winding, CRUSHING), EXACT);
    }

    private static Daze.Builder daze() {
        return Daze.newBuilder().setTempoMultiplier(DAZE_TEMPO).setAimSpreadDegrees(DAZE_SPREAD)
                .setViewSwayDegrees(DAZE_SWAY);
    }

    private static Winding.Builder winding() {
        return Winding.newBuilder().setInterruptsBreathing(true).setRecoveryMultiplier(WINDED_RECOVERY);
    }

    private static ConditionProfile.Builder profile() {
        return ConditionProfile.newBuilder().setHarmful(true).setMaxStacks(1).setPresentation(presentation());
    }

    private static HitPresentation.Builder presentation() {
        // 合法的命中表现：一个原版粒子、一条锚在目标处的声音。
        var sound = SoundCue.newBuilder()
                .setSoundId("minecraft:entity.puffer_fish.sting")
                .setAnchor(SoundAnchor.TARGET);
        return HitPresentation.newBuilder()
                .setParticleId("minecraft:sneeze")
                .setParticleCount(PARTICLES)
                .setSound(sound);
    }

    private static StatusBenefit poison(long interval) {
        var dot = DamageOverTime.newBuilder().setDamageTypeId("sample:poison").setDamageHp(0.5);
        return status(profile().setDamageOverTime(dot).setIntervalMillis(interval).build());
    }

    private static StatusBenefit status(ConditionProfile profile) {
        return StatusBenefit.newBuilder().setId("sample:status").setDurationMillis(1000).setCondition(profile).build();
    }

    private static void assertValid(StatusBenefit status) {
        TechniqueBenefits.validate(status);
    }

    private static void assertInvalid(StatusBenefit status) {
        assertThrows(IllegalArgumentException.class, () -> TechniqueBenefits.validate(status));
    }
}
