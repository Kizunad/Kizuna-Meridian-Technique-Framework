package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.*;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.*;
import org.junit.Test;

import static dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure.*;
import static dev.kizuna.meridian.technique.server.Fixtures.*;
import static org.junit.Assert.*;

/** 起手拒绝说清缺的是哪一样：力竭的筋肉、没有的器官、没有余力的器官；失败码保持原样且不落账。 */
public final class TechniqueRejectionTextTest {
    private static final double TIRED_ORGAN_JOULES = 995;

    @Test
    public void exhaustedTissueIsNamed() {
        // 疲劳到上限的组织不可绑定，说明写出组织显示名和「力竭」。
        var message = BodyProtobuf.toMessage(body(Shape.TENDRIL));
        TissueState tired = message.getTissueStates(0).toBuilder().setFatigue(ENDURANCE).build();
        BodySnapshot body = BodyProtobuf.fromMessage(message.toBuilder().setTissueStates(0, tired).build());
        BindingOutcome result = TechniqueBinder.bind(body, definition());
        assertEquals(MODULE_UNAVAILABLE, result.getFailure());
        assertEquals("测试组织力竭", result.getReason());
    }

    @Test
    public void closedMeridiansNameWhatTheFormUsesAndNeverCount() {
        // 要某一类里两条、只通了一条：点名通了的，说其余的没通；一条没通时说这一类都没通。都不报条数。
        var message = BodyProtobuf.toMessage(body(Shape.PAIRED));
        var base = definition();
        var both = base.toBuilder().setSlots(0, base.getSlots(0).toBuilder().setMinimumCount(2).setMaximumCount(2));
        BindingOutcome all = TechniqueBinder.bind(closed(message, 0, 1), both.build());
        assertEquals(MERIDIAN_NOT_OPENED, all.getFailure());
        assertEquals("这一式要用到的测试经脉、测试经脉还没通", all.getReason());
        BindingOutcome one = TechniqueBinder.bind(closed(message, 1), both.build());
        assertEquals("这一式要用到的测试经脉还没通", one.getReason());
        assertEquals("meridian_name.b", one.getRefusal().getArguments(0).getKey());
        BindingOutcome any = TechniqueBinder.bind(closed(message, 0, 1), base);
        assertEquals("这一式要用到经脉，你的经脉都还没通", any.getReason());
        assertEquals("meridian_tag.sample.source", any.getRefusal().getArguments(0).getKey());
        var slot = base.getSlots(0).toBuilder().setMinimumCount(2).build();
        var line = TechniqueMeridianText.closed(slot, java.util.List.of(new TechniqueMeridianText.Channel("a", "甲脉")),
                java.util.List.of(new TechniqueMeridianText.Channel("b", "乙脉"),
                        new TechniqueMeridianText.Channel("c", "丙脉")));
        assertEquals("这一式要用到经脉，你眼下只通了甲脉，其余的还没通", line.text());
    }

    private static BodySnapshot closed(dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot message,
                                       int... indexes) {
        // 把指定的几条经脉改回未开。
        var opening = MeridianOpening.newBuilder().setStage(MeridianOpeningStage.UNOPENED).setProgress(0).build();
        var changed = message.toBuilder();
        for (int index : indexes) {
            changed.setMeridianStates(index, message.getMeridianStates(index).toBuilder().setOpening(opening));
        }
        return BodyProtobuf.fromMessage(changed.build());
    }

    @Test
    public void missingOrganNamesTheModuleKind() {
        // 构型里根本没有带标签的器官时，说明缺的是器官，不再写「身体尚未准备好」。
        var message = BodyProtobuf.toMessage(body(Shape.TENDRIL));
        var structure = message.getStructure().toBuilder().clearOrgans().build();
        BodySnapshot body = BodyProtobuf.fromMessage(message.toBuilder().setStructure(structure)
                .clearOrganStates().build());
        BindingOutcome result = TechniqueBinder.bind(body, definition());
        assertEquals(MISSING_MODULE, result.getFailure());
        assertEquals("这具身体没有这一式要用的器官", result.getReason());
    }

    @Test
    public void tiredOrganIsNamedWithTheRequiredWorkAndNothingIsCharged() {
        // 器官剩 5 J、功率上限 2 W，付不起 20 W × 0.5 s；起手前就拒绝，并写出器官名和要的功。
        var message = BodyProtobuf.toMessage(body(Shape.TENDRIL));
        OrganState tired = message.getOrganStates(0).toBuilder().setFatigueJoules(TIRED_ORGAN_JOULES).build();
        BodySnapshot before = BodyProtobuf.fromMessage(message.toBuilder().setOrganStates(0, tired).build());
        var host = new MemoryHost(before);
        CastOutcome outcome = new TechniqueCasting(registry(definition())).cast(host, request(before, "tired"));
        assertEquals(INSUFFICIENT_CAPABILITY, outcome.getFailure());
        assertEquals("测试器官耐力不足：每秒需 20，持续 0.5 秒", outcome.getReason());
        assertEquals(before, host.current());
        assertEquals(0, host.activitySubmissions);
    }
}
