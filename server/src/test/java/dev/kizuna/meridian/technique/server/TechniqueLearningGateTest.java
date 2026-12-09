package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.Realm;
import org.junit.Test;

import static dev.kizuna.meridian.technique.server.Fixtures.*;
import static dev.kizuna.meridian.technique.server.HeldTechniqueFixtures.ENTITY;
import static org.junit.Assert.*;

public class TechniqueLearningGateTest {
    @Test
    public void ungatedTechniqueLearnsBelowItsRealm() {
        // 不带学习门槛的式：境界不够也学得会，境界只在起式时核。
        var service = HeldTechniqueFixtures.service(lowRealmHost(), registry(definition()));
        assertTrue(service.known(ENTITY).isEmpty());
        assertFalse(service.learn(ENTITY, TECHNIQUE_ID).isEmpty());
        assertEquals(1, service.known(ENTITY).size());
    }

    @Test
    public void meridianGatedTechniqueStillRefusesLowRealm() {
        // 负对照：仍声明学习要开脉的式，境界不足照旧拒学，身体不写。
        var gated = definition().toBuilder().setLearnRequiresOpenMeridians(true).build();
        var host = lowRealmHost();
        var before = host.current();
        var service = HeldTechniqueFixtures.service(host, registry(gated));
        assertThrows(TechniqueService.LearningDeniedException.class, () -> service.learn(ENTITY, TECHNIQUE_ID));
        assertTrue(service.known(ENTITY).isEmpty());
        assertEquals(before, host.current());
    }

    private static MemoryHost lowRealmHost() {
        var high = body(Shape.PAIRED);
        // 夹具身体预置了已学本式，学习会直接短路；这里清空进度，让学习真正走门槛判定。
        var low = BodyProtobuf.toMessage(high).toBuilder().setRealm(Realm.WANDERING_QI).build();
        return new MemoryHost(withProgress(BodyProtobuf.fromMessage(low), TechniqueState.empty()));
    }
}
