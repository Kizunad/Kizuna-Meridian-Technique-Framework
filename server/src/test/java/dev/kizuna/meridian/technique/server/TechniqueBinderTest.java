package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.*;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.*;
import org.junit.Test;

import java.util.List;

import static dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure.*;
import static dev.kizuna.meridian.technique.server.Fixtures.*;
import static org.junit.Assert.*;

public class TechniqueBinderTest {
    private static final long CHANGED_REVISION = 17;
    private static final double WEAK_STRENGTH = 0.5;

    @Test
    public void bindsDifferentBodiesDeterministicallyWithRevision() {
        // 同一功法选择不同构型中的实际模块，且结果固定为读取时的身体版本。
        TechniqueDefinition definition = definition();
        for (Shape shape : Shape.values()) {
            BodySnapshot body = body(shape);
            BindingOutcome outcome = TechniqueBinder.bind(body, definition);
            assertTrue(outcome.getReason(), outcome.hasBinding());
            String selected = "a";
            if (shape == Shape.TENDRIL) {
                selected = "tendril";
            }
            assertEquals(body.revision(), outcome.getBinding().getRevision());
            assertEquals(body.id().value(), outcome.getBinding().getBodyId());
            assertEquals(List.of(selected), outcome.getBinding().getSlots(0).getModuleIdsList());
            assertEquals(List.of(selected), outcome.getBinding().getSlots(1).getModuleIdsList());
        }
    }

    @Test
    public void bindingReportsUnopenedUnavailableAndRealm() {
        // 开拓、失能和境界不足各有原因码和中文说明。
        BodySnapshot body = body(Shape.TENDRIL);
        var message = BodyProtobuf.toMessage(body);
        MeridianOpening unopened = MeridianOpening.newBuilder()
                .setStage(MeridianOpeningStage.UNOPENED)
                .setProgress(0)
                .build();
        MeridianState closedState = message.getMeridianStates(0).toBuilder().setOpening(unopened).build();
        BodySnapshot closed = BodyProtobuf.fromMessage(message.toBuilder().setMeridianStates(0, closedState).build());
        assertFailure(closed, MERIDIAN_NOT_OPENED, "经脉未通：测试经脉，还要开通 1 条");
        TissueState disabledState = message.getTissueStates(0).toBuilder().setHp(0).build();
        BodySnapshot disabled = BodyProtobuf.fromMessage(message.toBuilder().setTissueStates(0, disabledState).build());
        assertFailure(disabled, MODULE_UNAVAILABLE, "测试组织伤了，这一式用不了");
        BodySnapshot lowRealm = BodyProtobuf.fromMessage(message.toBuilder().setRealm(Realm.WANDERING_QI).build());
        assertFailure(lowRealm, REALM_TOO_LOW, "境界不够：这一式要真炁，你现在是游炁");
        TissueCapacity weakCapacity = message.getStructure().getTissues(0).getCapacity().toBuilder()
                .setStrengthNewtons(WEAK_STRENGTH)
                .build();
        TissueDefinition weakTissue = message.getStructure().getTissues(0).toBuilder()
                .setCapacity(weakCapacity)
                .build();
        BodyStructure weakStructure = message.getStructure().toBuilder().setTissues(0, weakTissue).build();
        BodySnapshot weak = BodyProtobuf.fromMessage(message.toBuilder().setStructure(weakStructure).build());
        assertFailure(weak, INSUFFICIENT_CAPABILITY, "测试组织力量不够");
    }

    @Test
    public void rebindsChangedRevisionAndSupportsOptionalSlots() {
        // 损伤后的身体重新选择仍可用候选，可选器官缺失不会阻止主体槽位绑定。
        TechniqueDefinition base = definition();
        var original = BodyProtobuf.toMessage(body(Shape.PAIRED));
        TissueState disabled = original.getTissueStates(0).toBuilder().setHp(0).build();
        var changed = original.toBuilder()
                .setRevision(CHANGED_REVISION)
                .setTissueStates(0, disabled)
                .build();
        BindingOutcome result = TechniqueBinder.bind(BodyProtobuf.fromMessage(changed), base);
        assertEquals(CHANGED_REVISION, result.getBinding().getRevision());
        assertEquals(List.of("b"), result.getBinding().getSlots(1).getModuleIdsList());
        TechniqueSlot optional = base.getSlots(2).toBuilder()
                .clearTags()
                .setKind("sample:control")
                .setMinimumCount(0)
                .build();
        TechniqueCost cost = base.getCost().toBuilder().removeWork(1).build();
        TechniqueDefinition definition = base.toBuilder()
                .setSlots(2, optional)
                .setCost(cost)
                .build();
        TechniqueDefinition loaded = registry(definition).find(TechniqueRegistry.reference(definition)).orElseThrow();
        var withoutOrgan = original.toBuilder().clearOrganStates();
        BodyStructure structure = original.getStructure().toBuilder().clearOrgans().build();
        withoutOrgan.setStructure(structure);
        BindingOutcome missing = TechniqueBinder.bind(BodyProtobuf.fromMessage(withoutOrgan.build()), loaded);
        assertTrue(missing.hasBinding());
        assertEquals(0, missing.getBinding().getSlots(2).getModuleIdsCount());
    }

    @Test
    public void meridianPayerSkipsLinesThatCannotPayTheirShare() {
        // 按 ID 排在前面的经脉付不起时改选付得起的那条；都付不起仍按余量选，拒绝留给起手扣费。
        assertEquals(List.of("b"), source(withFire(10 - 1, 40)));
        assertEquals(List.of("a"), source(withFire(40, 10 - 1)));
        assertEquals(List.of("b"), source(withFire(1, 2)));
        assertEquals(List.of("a"), source(withFire(2, 1)));
    }

    @Test
    public void meridianPayerChoiceIsStableOnEqualBalances() {
        // 余量相同（无论都够还是都不够）时按 ID 取，同一身体反复绑定结果不变。
        for (double amount : new double[] {40, 3}) {
            BodySnapshot body = withFire(amount, amount);
            for (int round = 0; round < 3; round++) {
                assertEquals(List.of("a"), source(body));
            }
        }
    }

    private static List<String> source(BodySnapshot body) {
        // 只看付真元的经脉槽选了哪条。
        BindingOutcome outcome = TechniqueBinder.bind(body, definition());
        assertTrue(outcome.getReason(), outcome.hasBinding());
        return outcome.getBinding().getSlots(0).getModuleIdsList();
    }

    private static BodySnapshot withFire(double a, double b) {
        // 两条经脉内腔分别只留指定数量的火属性气态真元。
        var message = BodyProtobuf.toMessage(body(Shape.PAIRED)).toBuilder();
        double[] amounts = {a, b};
        for (int index = 0; index < 2; index++) {
            var state = message.getMeridianStates(index);
            QiInventory lumen = state.getLumenQi().toBuilder()
                    .setEntries(0, state.getLumenQi().getEntries(0).toBuilder().setAmount(amounts[index]))
                    .build();
            message.setMeridianStates(index, state.toBuilder().setLumenQi(lumen));
        }
        return BodyProtobuf.fromMessage(message.build());
    }

    private static void assertFailure(BodySnapshot body, TechniqueFailure code, String reason) {
        // 绑定失败不能留下部分成功槽位，避免调用方误施放。
        BindingOutcome result = TechniqueBinder.bind(body, definition());
        assertFalse(result.hasBinding());
        assertEquals(code, result.getFailure());
        assertTrue(result.getReason(), result.getReason().contains(reason));
    }
}
