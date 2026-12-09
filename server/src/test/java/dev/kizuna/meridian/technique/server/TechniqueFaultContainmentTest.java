package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastOutcome;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastPhase;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static dev.kizuna.meridian.technique.server.Fixtures.*;
import static dev.kizuna.meridian.technique.server.HeldTechniqueFixtures.ENTITY;
import static org.junit.Assert.*;

/** 附属或宿主的意外异常只结束出事的那一式，不能冒出服务 tick 或停服流程。 */
public class TechniqueFaultContainmentTest {
    private static final long FIRST_EVENT = 1_000;

    @Test
    public void throwingEffectHandlerFailsTheCastInsteadOfEscapingTick() {
        // 附属处理器抛 NPE 时按效果被拒结束施放，tick 照常返回。
        Fixture fixture = fixture(TechniqueBrewEffectsTest.blockDefinition());
        fixture.service.setEffectHandler(event -> {
            throw new NullPointerException("附属处理器内部状态缺失");
        });
        fixture.host.nowMillis = FIRST_EVENT;
        fixture.service.tick();
        assertEquals(1, fixture.ended.size());
        TechniqueCastEnded ended = fixture.ended.getFirst();
        assertEquals(TechniqueCastEndReason.FAILED, ended.reason());
        assertEquals(TechniqueFailure.EFFECT_REJECTED, ended.outcome().getFailure());
        assertFalse(ended.outcome().getReason().isBlank());
        assertFalse(TechniqueState.read(fixture.host.current()).hasActiveCast());
        fixture.service.tick();
        assertEquals(1, fixture.ended.size());
    }

    @Test
    public void unexpectedHostExceptionEndsTheCastAndLaterTicksFinishCleanup() {
        // 宿主回执对不上时抛的 ISE 不属于业务拒绝，同样只让这一式失败；宿主恢复后清理照常完成。
        Fixture fixture = fixture(HeldTechniqueFixtures.movementDefinition());
        fixture.host.effectObserver = submission -> {
            throw new IllegalStateException("回执与计划不符");
        };
        fixture.host.nowMillis = FIRST_EVENT;
        fixture.service.tick();
        fixture.service.tick();
        fixture.host.effectObserver = submission -> { /* 宿主恢复。 */ };
        fixture.service.tick();
        assertEquals(1, fixture.ended.size());
        assertEquals(TechniqueCastEndReason.FAILED, fixture.ended.getFirst().reason());
        assertFalse(TechniqueState.read(fixture.host.current()).hasActiveCast());
        assertTrue(fixture.host.current().actions().isEmpty());
    }

    @Test
    public void shutdownWithRejectedCleanupStillEndsEverySessionWithoutThrowing() {
        // 停服时清理效果被拒，也不能抛出让原版跳过存盘；会话照样收尾、结束通知只发一次。
        Fixture fixture = fixture(HeldTechniqueFixtures.movementDefinition());
        fixture.host.effectObserver = submission -> {
            throw new TechniqueErrors.HostRejected(FailureCode.MODULE_UNAVAILABLE);
        };
        fixture.service.shutdown();
        assertEquals(1, fixture.ended.size());
        assertEquals(TechniqueCastEndReason.UNLOADED, fixture.ended.getFirst().reason());
        assertFalse(TechniqueState.read(fixture.host.current()).hasActiveCast());
        fixture.service.shutdown();
        assertEquals(1, fixture.ended.size());
    }

    @Test
    public void permanentlyRejectedCleanupStopsBlockingTheEntityAfterTheCap() {
        // 清理效果一直被拒时，收势不能无限重试：超过上限后强制收尾，这个实体之后的起式不再一律 pending。
        Fixture fixture = fixture(HeldTechniqueFixtures.movementDefinition());
        fixture.host.effectObserver = submission -> {
            throw new TechniqueErrors.HostRejected(FailureCode.MODULE_UNAVAILABLE);
        };
        long now = FIRST_EVENT;
        for (int tick = 0; tick <= TechniqueService.MAX_TERMINATION_ATTEMPTS + 5; tick++) {
            fixture.host.nowMillis = now;
            fixture.service.tick();
            now += 50;
        }
        assertEquals(1, fixture.ended.size());
        assertEquals(TechniqueCastEndReason.FAILED, fixture.ended.getFirst().reason());
        CastOutcome next = fixture.service.cast(ENTITY, request(fixture.host.current(), "after-stuck"));
        assertNotEquals("收势卡住后新起式仍被挡成 pending", "气息尚未接续，请稍候再试", next.getReason());
    }

    private static Fixture fixture(TechniqueDefinition definition) {
        // 走真实 Framework 起手，附属和宿主故障由测试注入。
        MemoryHost host = new MemoryHost(withProgress(body(Shape.TENDRIL), progress(definition)));
        TechniqueService service = HeldTechniqueFixtures.service(host, registry(definition));
        List<TechniqueCastEnded> ended = new ArrayList<>();
        service.addCastEndListener(ended::add);
        assertEquals(CastPhase.WARMUP, service.cast(ENTITY, request(host.current(), "fault")).getPhase());
        return new Fixture(host, service, ended);
    }

    private record Fixture(MemoryHost host, TechniqueService service, List<TechniqueCastEnded> ended) { }
}
