package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BodyAbility;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BodyScaling;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastPhase;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueEffect;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Timing;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TimingKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.CAST_END;
import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.Hit;
import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.strike;
import static dev.kizuna.meridian.technique.server.Fixtures.ACTIVE;
import static dev.kizuna.meridian.technique.server.Fixtures.Shape;
import static dev.kizuna.meridian.technique.server.Fixtures.WARMUP;
import static dev.kizuna.meridian.technique.server.Fixtures.body;
import static dev.kizuna.meridian.technique.server.Fixtures.definition;
import static dev.kizuna.meridian.technique.server.Fixtures.progress;
import static dev.kizuna.meridian.technique.server.Fixtures.quantity;
import static dev.kizuna.meridian.technique.server.Fixtures.request;
import static dev.kizuna.meridian.technique.server.Fixtures.withProgress;
import static dev.kizuna.meridian.technique.server.HeldTechniqueFixtures.ENTITY;
import static dev.kizuna.meridian.technique.server.HeldTechniqueFixtures.service;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 时机规则：窗口按出击时刻算，截击只断还没出击的那一式，硬直随双方身体缩放。 */
public final class TechniqueTimingsTest {
    private static final long BASE_STAGGER = 400;
    private static final double FRESH_TOLERANCE = 0.05;
    /** 第一击晚于起手阶段，最后一击早于生效阶段结束。 */
    private static final long LATE_FIRST = WARMUP + 50;
    private static final long LAST = WARMUP + 100;
    private static final String CAST = "timed";
    private static final Timing INTERCEPT = Timing.newBuilder()
            .setKind(TimingKind.INTERCEPT).setStaggerMillis(BASE_STAGGER).build();
    private static final Timing PUNISH = Timing.newBuilder().setKind(TimingKind.PUNISH)
            .setPunishMultiplier(quantity(1.5, Unit.RATIO)).setStaggerMillis(BASE_STAGGER).build();

    @Test
    public void windowsFollowTheAttacksNotThePhases() {
        // 起手阶段过了、第一击还没出，仍算起手；两击之间哪头都抓不到；最后一击起到收势结束是收招。
        MemoryHost host = learnedHost(uninterruptible());
        TechniqueService service = service(host, heldRegistry(uninterruptible()));
        assertEquals(Optional.empty(), service.castWindow(ENTITY));
        start(service, host);
        assertEquals(TechniqueTimings.Window.WINDUP, windowAt(service, host, LATE_FIRST - 1));
        assertEquals(TechniqueTimings.Window.NONE, windowAt(service, host, LATE_FIRST));
        assertEquals(TechniqueTimings.Window.NONE, windowAt(service, host, LAST - 1));
        assertEquals(TechniqueTimings.Window.RECOVERY, windowAt(service, host, LAST));
        assertEquals(TechniqueTimings.Window.RECOVERY, windowAt(service, host, CAST_END - 1));
        assertEquals(TechniqueTimings.Window.NONE, windowAt(service, host, CAST_END));
    }

    @Test
    public void openingsTellHowLongIsLeftAndTheForecastCarriesThem() {
        // 起手剩到第一击，收招剩到收势结束，两击之间剩 0；宿主 AI 从预报里读到的是同一份。
        MemoryHost host = learnedHost(uninterruptible());
        var registry = heldRegistry(uninterruptible());
        start(service(host, registry), host);
        assertEquals(new TechniqueTimings.Opening(TechniqueTimings.Window.WINDUP, LATE_FIRST),
                openingAt(registry, host, 0));
        assertEquals(new TechniqueTimings.Opening(TechniqueTimings.Window.WINDUP, 1),
                openingAt(registry, host, LATE_FIRST - 1));
        assertEquals(TechniqueTimings.Opening.NONE, openingAt(registry, host, LATE_FIRST));
        assertEquals(new TechniqueTimings.Opening(TechniqueTimings.Window.RECOVERY, CAST_END - LAST),
                openingAt(registry, host, LAST));
    }

    @Test
    public void firstTimingReadsTheEarliestAttack() {
        // 只看最早打到人的那一下：它没写就是空的，后面那一下写了也不算；不打人的式也是空的。
        TechniqueDefinition early = definition().toBuilder()
                .addEffects(attack(LAST, strike(Hit.LAST)))
                .addEffects(attack(LATE_FIRST, timed(INTERCEPT))).build();
        TechniqueDefinition late = definition().toBuilder()
                .addEffects(attack(LATE_FIRST, strike(Hit.INTERMEDIATE)))
                .addEffects(attack(LAST, timed(PUNISH))).build();
        assertEquals(INTERCEPT, TechniqueTimings.firstTiming(early));
        assertEquals(Timing.getDefaultInstance(), TechniqueTimings.firstTiming(late));
        assertEquals(Timing.getDefaultInstance(), TechniqueTimings.firstTiming(definition()));
    }

    @Test
    public void castsWithoutAttacksGiveNoWindow() {
        // 只有费用没有出击的式，没有起手可截，也没有收招可抓。
        MemoryHost host = learnedHost(definition());
        TechniqueService service = service(host, Fixtures.registry(definition()));
        start(service, host);
        assertEquals(TechniqueTimings.Window.NONE, windowAt(service, host, 0));
        assertFalse(service.interceptCast(ENTITY, CAST));
        assertTrue(TechniqueState.read(host.current()).hasActiveCast());
    }

    @Test
    public void interceptBreaksEvenAnUninterruptibleWindup() {
        // 受击打不断的式也会被截断，而且过了起手阶段、第一击之前还截得到；只断指名的那一次。
        MemoryHost host = learnedHost(uninterruptible());
        TechniqueService service = service(host, heldRegistry(uninterruptible()));
        List<TechniqueCastEnded> events = new ArrayList<>();
        service.addCastEndListener(events::add);
        start(service, host);
        service.stagger(ENTITY, Fixtures.HIT_STAGGER);
        assertTrue(TechniqueState.read(host.current()).hasActiveCast());
        host.nowMillis = LATE_FIRST - 1;
        assertFalse(service.interceptCast(ENTITY, "another"));
        assertTrue(service.interceptCast(ENTITY, CAST));
        assertFalse(service.interceptCast(ENTITY, CAST));
        assertFalse(TechniqueState.read(host.current()).hasActiveCast());
        assertEquals(1, events.size());
        assertEquals(TechniqueCastEndReason.STAGGERED, events.getFirst().reason());
    }

    @Test
    public void interceptCannotBreakACastThatHasStruck() {
        // 第一击到点以后再截就晚了。
        MemoryHost host = learnedHost(uninterruptible());
        TechniqueService service = service(host, heldRegistry(uninterruptible()));
        start(service, host);
        host.nowMillis = LATE_FIRST;
        assertFalse(service.interceptCast(ENTITY, CAST));
        assertTrue(TechniqueState.read(host.current()).hasActiveCast());
    }

    @Test
    public void eachKindMatchesOnlyItsOwnWindow() {
        // 截击只认起手，加重只认收招。
        assertTrue(TechniqueTimings.matches(INTERCEPT, TechniqueTimings.Window.WINDUP));
        assertFalse(TechniqueTimings.matches(INTERCEPT, TechniqueTimings.Window.RECOVERY));
        assertTrue(TechniqueTimings.matches(PUNISH, TechniqueTimings.Window.RECOVERY));
        assertFalse(TechniqueTimings.matches(PUNISH, TechniqueTimings.Window.WINDUP));
        assertFalse(TechniqueTimings.matches(PUNISH, TechniqueTimings.Window.NONE));
    }

    @Test
    public void staggerScalesWithBothBodiesAndStaysBounded() {
        // 施放者越壮越长，对方越壮越短；能力比有下限，总倍数夹在 0.5 到 2 之间。
        var scale = TechniqueTimings.StaggerScale.DEFAULT;
        assertEquals(BASE_STAGGER, scale.millis(BASE_STAGGER, 1, 1));
        assertEquals(600, scale.millis(BASE_STAGGER, 1.5, 1));
        assertEquals(500, scale.millis(BASE_STAGGER, 1, 0.8));
        assertEquals(320, scale.millis(BASE_STAGGER, 1, 1.25));
        assertEquals(BASE_STAGGER * 2, scale.millis(BASE_STAGGER, 1, 0));
        assertEquals(BASE_STAGGER / 2, scale.millis(BASE_STAGGER, 0.1, 1));
        assertThrows(IllegalArgumentException.class, () -> new TechniqueTimings.StaggerScale(0, 0.5, 2));
        assertThrows(IllegalArgumentException.class, () -> new TechniqueTimings.StaggerScale(0.25, 3, 2));
        assertThrows(IllegalArgumentException.class,
                () -> new TechniqueTimings.StaggerScale(0.25, 0.5, Double.POSITIVE_INFINITY));
    }

    @Test
    public void capabilityReadsTheMusclesOfTheCast() {
        // 没受伤的身体接近 1；起手那点做功只累掉一点点。
        MemoryHost host = learnedHost(uninterruptible());
        TechniqueService service = service(host, heldRegistry(uninterruptible()));
        start(service, host);
        assertEquals(1, service.castWindow(ENTITY).orElseThrow().capability(), FRESH_TOLERANCE);
    }

    @Test
    public void timingFieldsAreCheckedWithTheStrike() {
        // 种类、硬直必填；加重要写大于 1 的倍率，截击不能写倍率。
        TechniqueCombatEffects.validateStrike(timed(INTERCEPT));
        TechniqueCombatEffects.validateStrike(timed(PUNISH));
        for (Timing bad : List.of(Timing.getDefaultInstance(),
                INTERCEPT.toBuilder().clearKind().build(),
                INTERCEPT.toBuilder().setStaggerMillis(0).build(),
                INTERCEPT.toBuilder().setStaggerMillis(TechniqueTimings.MAX_BASE_STAGGER_MILLIS + 1).build(),
                INTERCEPT.toBuilder().setPunishMultiplier(quantity(1.5, Unit.RATIO)).build(),
                PUNISH.toBuilder().clearPunishMultiplier().build(),
                PUNISH.toBuilder().setPunishMultiplier(quantity(1, Unit.RATIO)).build(),
                PUNISH.toBuilder().setPunishMultiplier(quantity(3.5, Unit.RATIO)).build())) {
            assertThrows(bad.toString(), IllegalArgumentException.class,
                    () -> TechniqueCombatEffects.validateStrike(timed(bad)));
        }
    }

    @Test
    public void timedTechniquesMustDeclareBodyScaling() {
        // 写了时机却没声明身体加成，等于硬直写死；补上就收，没写时机的式不要求。
        TechniqueDefinition timed = definition().toBuilder().addEffects(attack(WARMUP, timed(INTERCEPT))).build();
        assertThrows(IllegalArgumentException.class, () -> TechniqueTimings.validateScaling(timed));
        BodyScaling scaling = BodyScaling.newBuilder().addSlotIds("actuator").setAbility(BodyAbility.STRENGTH)
                .setMinimum(quantity(0.5, Unit.RATIO)).setMaximum(quantity(2, Unit.RATIO)).build();
        TechniqueTimings.validateScaling(timed.toBuilder().setBodyScaling(scaling).build());
        TechniqueTimings.validateScaling(uninterruptible());
    }

    private static TechniqueTimings.Opening openingAt(TechniqueRegistry registry, MemoryHost host, long nowMillis) {
        // 宿主 AI 那条路：读预报，不经过服务。
        return TechniqueForecasts.forecast(registry, TechniqueState.read(host.current()), nowMillis)
                .orElseThrow().opening();
    }

    private static TechniqueDefinition uninterruptible() {
        // 受击打不断的两击式：第一击落在生效阶段里。
        TechniqueDefinition base = definition();
        return base.toBuilder()
                .setPhases(base.getPhases().toBuilder().setInterruptibleByDamage(false /* interruptibleByDamage */))
                .addEffects(attack(LATE_FIRST, strike(Hit.INTERMEDIATE)))
                .addEffects(attack(LAST, strike(Hit.LAST)))
                .build();
    }

    private static TechniqueRegistry heldRegistry(TechniqueDefinition definition) {
        // 兵器击要归在声明持物规则的书里，借持物书卷目录换掉第一式。
        return TechniqueRegistry.load(Fixtures.addons(),
                List.of(CombatTechniqueFixtures.combatCatalog().toBuilder().setDefinitions(0, definition).build()));
    }

    private static TechniqueEffect attack(long atMillis, WeaponStrike strike) {
        // 一次兵器击。
        return TechniqueEffect.newBuilder().setAtMillis(atMillis).setWeaponStrike(strike).build();
    }

    private static WeaponStrike timed(Timing timing) {
        // 合法的末击加上要试的时机。
        return strike(Hit.LAST).toBuilder().setTiming(timing).build();
    }

    private static MemoryHost learnedHost(TechniqueDefinition definition) {
        // 已学会这一式、手里拿着斧的身体。
        MemoryHost host = new MemoryHost(withProgress(body(Shape.TENDRIL), progress(definition)));
        host.heldItems = CombatTechniqueFixtures.combatHost().heldItems;
        return host;
    }

    private static void start(TechniqueService service, MemoryHost host) {
        // 从 0 毫秒起手。
        assertEquals(CastPhase.WARMUP, service.cast(ENTITY, request(host.current(), CAST)).getPhase());
    }

    private static TechniqueTimings.Window windowAt(TechniqueService service, MemoryHost host, long millis) {
        // 只拨身体时钟，不推进服务：读到的就是那一刻的窗口。
        assertTrue(LAST <= WARMUP + ACTIVE);
        host.nowMillis = millis;
        return service.castWindow(ENTITY).orElseThrow().window();
    }
}
