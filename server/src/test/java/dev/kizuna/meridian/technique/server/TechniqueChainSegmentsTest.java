package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.*;
import org.junit.Test;

import java.util.List;

import static dev.kizuna.meridian.technique.server.Fixtures.*;
import static org.junit.Assert.*;

/** 整套连招的后续段：到段起点另扣真元，付不起就断；段起势里受僵直整套断，段间和出手时不断；属性真元付上才附行。 */
public final class TechniqueChainSegmentsTest {
    private static final double SEGMENT_QI = 12;
    private static final long FIRST_START = 150;
    private static final long FIRST_STRIKE = 200;
    private static final long SECOND_START = 300;
    private static final long SECOND_STRIKE = 350;
    private static final long THIRD_START = 450;
    private static final long THIRD_STRIKE = 500;
    private static final double TOLERANCE = 1e-9;
    /** 每条经脉 40 火：起手 10、两段各 12 之后剩 6，属性真元 4 付得起，7 付不起。 */
    private static final double AFFORDABLE_INFUSION_QI = 4;
    private static final double UNAFFORDABLE_INFUSION_QI = 7;
    private static final long INFUSION_AT = SECOND_START + 10;
    private static final String FIRE = "meridian:fire";

    @Test
    public void eachSegmentPaysAtItsStartAndTheChainBreaksWhenQiRunsOut() {
        // 起手 10、两段各 12：40 的库存付得起前两段，第三段付不起，整套在第三段起点断开，已付不退。
        TechniqueDefinition definition = chained(Windup.INTERRUPTIBLE);
        MemoryHost host = host(definition);
        TechniqueCasting casting = new TechniqueCasting(registry(definition));
        assertEquals(CastPhase.WARMUP, casting.cast(host, request(host.current(), "chain")).getPhase());
        double afterStart = host.current().totalQi();
        ActiveCast active = TechniqueState.read(host.current()).getActiveCast();

        host.nowMillis = TechniqueChainSegments.scheduled(active, FIRST_START);
        casting.advance(host);
        assertEquals(1, TechniqueState.read(host.current()).getActiveCast().getPaidSegments());
        assertEquals(afterStart - SEGMENT_QI, host.current().totalQi(), TOLERANCE);

        host.nowMillis = TechniqueChainSegments.scheduled(active, SECOND_START);
        casting.advance(host);
        assertEquals(2, TechniqueState.read(host.current()).getActiveCast().getPaidSegments());
        double beforeBreak = host.current().totalQi();

        host.nowMillis = TechniqueChainSegments.scheduled(active, THIRD_START);
        assertEquals(CastPhase.INTERRUPTED, casting.advance(host).getPhase());
        TechniqueProgress ended = TechniqueState.read(host.current());
        assertFalse(ended.hasActiveCast());
        assertEquals(CastPhase.INTERRUPTED, ended.getLastCast().getEnding());
        assertEquals(beforeBreak, host.current().totalQi(), TOLERANCE);
        assertEquals(0, host.current().actions().size());
    }

    @Test
    public void lateTickPaysEverySegmentItCrossesInOrder() {
        // 一次迟到推进跨过两个段起点，仍逐段扣费；付得起的都付了。
        TechniqueDefinition definition = chained(Windup.INTERRUPTIBLE).toBuilder().removeSegments(2).build();
        MemoryHost host = host(definition);
        TechniqueCasting casting = new TechniqueCasting(registry(definition));
        casting.cast(host, request(host.current(), "late"));
        double afterStart = host.current().totalQi();
        ActiveCast active = TechniqueState.read(host.current()).getActiveCast();
        host.nowMillis = TechniqueChainSegments.scheduled(active, SECOND_START) + 1;
        casting.advance(host);
        assertEquals(2, TechniqueState.read(host.current()).getActiveCast().getPaidSegments());
        assertEquals(afterStart - 2 * SEGMENT_QI, host.current().totalQi(), TOLERANCE);
    }

    @Test
    public void staggerBreaksOnlyInsideAnInterruptibleSegmentWindup() {
        // 段起势 [起点, 首击) 里受僵直断开整套；首击之后、段与段之间照常。
        TechniqueDefinition definition = chained(Windup.INTERRUPTIBLE).toBuilder().removeSegments(2).build();
        MemoryHost host = host(definition);
        TechniqueCasting casting = new TechniqueCasting(registry(definition));
        casting.cast(host, request(host.current(), "stagger"));
        ActiveCast active = TechniqueState.read(host.current()).getActiveCast();

        host.nowMillis = TechniqueChainSegments.scheduled(active, FIRST_STRIKE);
        long previous = host.nowMillis;
        casting.advance(host);
        assertNotEquals(CastPhase.INTERRUPTED,
                casting.interruptByStagger(host, previous).outcome().getPhase());
        assertTrue(TechniqueState.read(host.current()).hasActiveCast());

        host.nowMillis = TechniqueChainSegments.scheduled(active, SECOND_START);
        casting.advance(host);
        assertTrue(TechniqueChainSegments.staggerable(definition, active, host.nowMillis));
        assertEquals(CastPhase.INTERRUPTED,
                casting.interruptByStagger(host, host.nowMillis).outcome().getPhase());
        assertFalse(TechniqueState.read(host.current()).hasActiveCast());
    }

    @Test
    public void nonInterruptibleSegmentsIgnoreStagger() {
        // 段没声明可打断，起势里受僵直也打完。
        TechniqueDefinition definition = chained(Windup.STEADY).toBuilder().removeSegments(2).build();
        MemoryHost host = host(definition);
        TechniqueCasting casting = new TechniqueCasting(registry(definition));
        casting.cast(host, request(host.current(), "steady"));
        ActiveCast active = TechniqueState.read(host.current()).getActiveCast();
        host.nowMillis = TechniqueChainSegments.scheduled(active, FIRST_START);
        casting.advance(host);
        assertNotEquals(CastPhase.INTERRUPTED,
                casting.interruptByStagger(host, host.nowMillis).outcome().getPhase());
        assertTrue(TechniqueState.read(host.current()).hasActiveCast());
    }

    @Test
    public void forecastReportsSegmentWindupAsInterruptible() {
        // 对手读预报时，段起势也算能打断的窗口。
        TechniqueDefinition definition = chained(Windup.INTERRUPTIBLE).toBuilder().removeSegments(2).build();
        MemoryHost host = host(definition);
        TechniqueCasting casting = new TechniqueCasting(registry(definition));
        casting.cast(host, request(host.current(), "forecast"));
        ActiveCast active = TechniqueState.read(host.current()).getActiveCast();
        long inWindup = TechniqueChainSegments.scheduled(active, FIRST_START);
        long afterStrike = TechniqueChainSegments.scheduled(active, FIRST_STRIKE);
        TechniqueProgress progress = TechniqueState.read(host.current());
        assertTrue(TechniqueForecasts.forecast(registry(definition), progress, inWindup)
                .orElseThrow().interruptible());
        assertFalse(TechniqueForecasts.forecast(registry(definition), progress, afterStrike)
                .orElseThrow().interruptible());
    }

    @Test
    public void validationRejectsMisplacedSegments() {
        // 段起点不晚于起手结束、不递增、首击早于起点或晚于收势、段数超限、付款槽不存在，目录一律拒绝。
        TechniqueDefinition base = chained(Windup.INTERRUPTIBLE);
        assertRejected(replaced(base, 0, WARMUP, FIRST_STRIKE));
        assertRejected(replaced(base, 1, FIRST_START, SECOND_STRIKE));
        assertRejected(replaced(base, 0, FIRST_START, FIRST_START - 1));
        assertRejected(replaced(base, 2, THIRD_START, WARMUP + ACTIVE + RECOVERY + 1));
        var tooMany = base.toBuilder().clearSegments();
        for (int index = 0; index <= TechniqueChainSegments.MAX_SEGMENTS; index++) {
            tooMany.addSegments(segment(WARMUP + 1 + index, WARMUP + 1 + index, Windup.INTERRUPTIBLE));
        }
        assertRejected(tooMany.build());
        QiCost missing = base.getCost().getQi(0).toBuilder().setSlotId("missing").build();
        ChainSegment unknownSlot = segment(FIRST_START, FIRST_STRIKE, Windup.INTERRUPTIBLE).toBuilder()
                .setQi(0, missing).build();
        assertRejected(base.toBuilder().setSegments(0, unknownSlot).build());
        registry(base);
    }

    @Test
    public void segmentInfusionAppliesOnlyWhenItsAttributeQiIsPaid() {
        // 第二段带火行附行：属性真元付得起就附；付不起本段只扣段费照出，不附行，整套也不断。
        MemoryHost paidHost = runInfused(AFFORDABLE_INFUSION_QI, "infused");
        ActiveCast paid = TechniqueState.read(paidHost.current()).getActiveCast();
        assertEquals(List.of(2), paid.getInfusedSegmentsList());
        assertEquals("infused", TechniqueState.read(paidHost.current()).getActiveInfusion().getCastId());

        MemoryHost plainHost = runInfused(UNAFFORDABLE_INFUSION_QI, "plain");
        TechniqueProgress plain = TechniqueState.read(plainHost.current());
        assertEquals(2, plain.getActiveCast().getPaidSegments());
        assertTrue(plain.getActiveCast().getInfusedSegmentsList().isEmpty());
        assertFalse(plain.hasActiveInfusion());
        assertTrue(plain.hasActiveCast());
    }

    @Test
    public void validationRejectsMisplacedSegmentInfusion() {
        // 属性真元不能任意属性、属性须与附行一致；附行须落在带属性真元的那一段里，没有附行也不行。
        TechniqueDefinition valid = infusedChain(AFFORDABLE_INFUSION_QI);
        registry(valid);
        QiCost own = valid.getSegments(1).getInfusionQi(0);
        QiCost any = own.toBuilder().clearAttribute()
                .setMatching(QiCostMatching.ANY_ATTRIBUTE_AT_LEAST_PHASE).build();
        assertRejected(withInfusionQi(valid, any));
        QiCost water = own.toBuilder().setAttribute("meridian:water").build();
        assertRejected(withInfusionQi(valid, water));
        int effect = valid.getEffectsCount() - 1;
        TechniqueEffect early = valid.getEffects(effect).toBuilder().setAtMillis(FIRST_START).build();
        assertRejected(valid.toBuilder().setEffects(effect, early).build());
        assertRejected(valid.toBuilder().removeEffects(effect).build());
    }

    private static MemoryHost runInfused(double infusionQi, String castId) {
        // 起手后推进到第二段起点和附行时刻，返回宿主供核对。
        TechniqueDefinition definition = infusedChain(infusionQi);
        MemoryHost host = host(definition);
        TechniqueCasting casting = new TechniqueCasting(registry(definition));
        casting.cast(host, request(host.current(), castId));
        ActiveCast active = TechniqueState.read(host.current()).getActiveCast();
        host.nowMillis = TechniqueChainSegments.scheduled(active, SECOND_START);
        casting.advance(host);
        host.nowMillis = TechniqueChainSegments.scheduled(active, INFUSION_AT);
        assertNotEquals(CastPhase.INTERRUPTED, casting.advance(host).getPhase());
        return host;
    }

    private static TechniqueDefinition infusedChain(double infusionQi) {
        // 两段连招，第二段另带一笔火行属性真元，火行附行落在第二段里。
        TechniqueDefinition base = chained(Windup.INTERRUPTIBLE).toBuilder().removeSegments(2).build();
        QiCost fire = base.getCost().getQi(0).toBuilder()
                .setAmount(quantity(infusionQi, Unit.QI))
                .build();
        ElementalInfusion infusion = ElementalInfusion.newBuilder()
                .setAttribute(FIRE)
                .setDamageTypeId("sample:fire_infusion")
                .setRatio(quantity(1, Unit.RATIO))
                .addCurve(point(0, 0))
                .addCurve(point(100, 1))
                .addCurve(point(200, 0))
                .build();
        TechniqueEffect effect = TechniqueEffect.newBuilder()
                .setAtMillis(INFUSION_AT)
                .setElementalInfusion(infusion)
                .build();
        return withInfusionQi(base, fire).toBuilder().addEffects(effect).build();
    }

    private static TechniqueDefinition withInfusionQi(TechniqueDefinition base, QiCost qi) {
        // 第二段的属性真元换成给定的一笔。
        ChainSegment second = base.getSegments(1).toBuilder().clearInfusionQi().addInfusionQi(qi).build();
        return base.toBuilder().setSegments(1, second).build();
    }

    private static TechniqueDefinition replaced(TechniqueDefinition base, int index, long start, long strike) {
        // 把第 index 段换成给定起点和首击的可打断段。
        ChainSegment segment = segment(start, strike, Windup.INTERRUPTIBLE);
        return base.toBuilder().setSegments(index, segment).build();
    }

    private static void assertRejected(TechniqueDefinition definition) {
        // 目录加载按字段路径报错。
        assertThrows(IllegalArgumentException.class, () -> registry(definition));
    }

    private enum Windup { INTERRUPTIBLE, STEADY }

    private static TechniqueDefinition chained(Windup windup) {
        // 测试功法的有限施放后面接三段，每段另扣一笔同属性真元。
        return definition().toBuilder()
                .addAllSegments(List.of(
                        segment(FIRST_START, FIRST_STRIKE, windup),
                        segment(SECOND_START, SECOND_STRIKE, windup),
                        segment(THIRD_START, THIRD_STRIKE, windup)))
                .build();
    }

    private static ChainSegment segment(long start, long strike, Windup windup) {
        // 每段一笔费用，沿用起手的经脉槽和属性。
        QiCost qi = definition().getCost().getQi(0).toBuilder()
                .setAmount(quantity(SEGMENT_QI, Unit.QI))
                .build();
        return ChainSegment.newBuilder()
                .setStartMillis(start)
                .setStrikeMillis(strike)
                .addQi(qi)
                .setInterruptibleByDamage(windup == Windup.INTERRUPTIBLE)
                .build();
    }

    private static MemoryHost host(TechniqueDefinition definition) {
        // 唯一身体账本由 Framework 测试宿主提供。
        return new MemoryHost(withProgress(body(Shape.TENDRIL), progress(definition)));
    }
}
