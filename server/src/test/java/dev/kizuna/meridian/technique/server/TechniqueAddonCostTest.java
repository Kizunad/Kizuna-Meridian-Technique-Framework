package dev.kizuna.meridian.technique.server;

import com.google.protobuf.Any;
import com.google.protobuf.Int64Value;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.AddonCost;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastOutcome;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueBinding;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueCost;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import org.junit.Test;

import java.util.List;

import static dev.kizuna.meridian.technique.server.Fixtures.*;
import static org.junit.Assert.*;

public final class TechniqueAddonCostTest {
    private static final String PAYER_KEY = "sample:gold";
    private static final String FAILURE_KEY = "sample.gold.insufficient";
    private static final double GOLD_COST = 7;
    private static final long GOLD_BALANCE = 10;
    private static final double QI_TOLERANCE = 1e-9;
    private static final double DOUBLE_COST = 2;
    private static final double UNAFFORDABLE_COST = 100;
    private static final double VANISHING_MULTIPLIER = 1e-20;

    @Test
    public void scaledQiAndGoldCommitTogetherOnce() {
        // 起手费用按环境倍增，重放同一请求不会二次收费。
        var definition = addonDefinition();
        var before = withGold(body(Shape.PAIRED), GOLD_BALANCE);
        var host = new MemoryHost(before);
        var casting = new TechniqueCasting(registry(definition, payer(DOUBLE_COST)));
        var request = request(before, "scaled_price");
        assertEquals(TechniqueFailure.TECHNIQUE_FAILURE_UNSPECIFIED, casting.cast(host, request).getFailure());
        assertTrue(casting.cast(host, request).getReplayed());
        assertEquals(1, host.activitySubmissions);
        assertEquals(DOUBLE_COST * COST_QI, before.totalQi() - host.current().totalQi(), QI_TOLERANCE);
        assertEquals(GOLD_BALANCE - (long) GOLD_COST, gold(host.current()));
    }

    @Test
    public void scaledQiShortageLeavesGoldAndBodyUntouched() {
        // 原价能付、调整后的价格不能付时，身体与附属进度均不写回。
        var before = withGold(body(Shape.PAIRED), GOLD_BALANCE);
        var host = new MemoryHost(before);
        var casting = new TechniqueCasting(registry(addonDefinition(), payer(UNAFFORDABLE_COST)));
        var outcome = casting.cast(host, request(before, "scaled_shortage"));
        assertEquals(TechniqueFailure.INSUFFICIENT_QI, outcome.getFailure());
        assertEquals(before, host.current());
        assertEquals(0, host.activitySubmissions);
    }

    @Test
    public void addonCostAndQiCommitInOneActivity() {
        // 一次功法活动同时提交附属费用进度和真元消耗。
        TechniqueDefinition definition = addonDefinition();
        BodySnapshot before = withGold(body(Shape.PAIRED), GOLD_BALANCE);
        MemoryHost host = new MemoryHost(before);
        TechniqueRegistry registry = registry(definition, payer());

        CastOutcome outcome = new TechniqueCasting(registry).cast(host, request(before, "addon_paid"));

        assertEquals(TechniqueFailure.TECHNIQUE_FAILURE_UNSPECIFIED, outcome.getFailure());
        assertEquals(before.revision() + 1, host.current().revision());
        assertEquals(1, host.activitySubmissions);
        assertEquals(COST_QI, before.totalQi() - host.current().totalQi(), QI_TOLERANCE);
        assertEquals(GOLD_BALANCE - (long) GOLD_COST, gold(host.current()));
        assertEquals(1, host.store.receipts().get(0).getCommand().getExecuteActivity().getAccountsCount());
        assertEquals(2, host.store.receipts().get(0).getCommand().getExecuteActivity().getProgressCount());
    }

    @Test
    public void insufficientAddonCostDoesNotSpendQiOrSubmitActivity() {
        // 附属费用不足时返回拒绝，宿主状态与活动提交数保持不变。
        TechniqueDefinition definition = addonDefinition();
        BodySnapshot before = withGold(body(Shape.PAIRED), (long) GOLD_COST - 1);
        MemoryHost host = new MemoryHost(before);
        TechniqueRegistry registry = registry(definition, payer());

        CastOutcome outcome = new TechniqueCasting(registry).cast(host, request(before, "addon_poor"));

        assertEquals(TechniqueFailure.INSUFFICIENT_ADDON_COST, outcome.getFailure());
        assertEquals(FAILURE_KEY, outcome.getTranslationKey());
        assertEquals("金量不足", outcome.getReason());
        assertEquals(before, host.current());
        assertEquals(0, host.activitySubmissions);
    }

    @Test
    public void catalogRejectsAddonCostWithoutRegisteredPayer() {
        // 未登记支付方的附属费用目录不能进入注册表。
        TechniqueDefinition definition = addonDefinition();
        TechniqueCatalogSource source = new TechniqueCatalogSource("sample:addon-cost", addons(), catalog(definition));

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> TechniqueRegistry.loadSources(List.of(source), TechniqueAddonCostPayers.empty()));

        assertTrue(failure.getMessage(), failure.getMessage().contains("支付方未登记"));
    }

    @Test
    public void aiPrecheckTreatsUnexpectedPayerErrorsAsUnaffordable() {
        // AI 预检只问「付不付得起」：付款方倍率自己抛异常或给出非法值时按付不起处理，不能冲进宿主的 AI tick。
        // 附属倍率把每份压到最小转移单位以下时，费用分配已按最小单位兜底，照常算付得起，也不抛。
        TechniqueDefinition definition = addonDefinition();
        BodySnapshot body = withGold(body(Shape.PAIRED), GOLD_BALANCE);
        TechniqueBinding binding = bindingFor(body, definition);
        assertTrue(TechniqueAvailability.affordable(body, definition, binding, payer(1e-12)));
        TechniqueAddonCostPayers broken = new TechniqueAddonCostPayers();
        broken.register(new TechniqueAddonCostPayer() {
            @Override
            public String key() {
                // 与目录声明的费用键一致，才会被预检调用。
                return PAYER_KEY;
            }

            @Override
            public double qiMultiplier(BodySnapshot snapshot, TechniqueDefinition technique) {
                // AI 预检只走真元倍率，不调 pay；模拟附属内部状态损坏。
                throw new IllegalStateException("附属进度损坏");
            }

            @Override
            public Payment pay(BodySnapshot snapshot, AddonCost cost) {
                // 预检不会走到这里。
                throw new AssertionError("AI 预检不应调用 pay");
            }
        });
        assertFalse(TechniqueAvailability.affordable(body, definition, binding, broken));
        // 倍率给出非法值（NaN）时，费用缩放抛参数异常，同样按付不起处理。
        assertFalse(TechniqueAvailability.affordable(body, definition, binding, payer(Double.NaN)));
    }

    @Test
    public void vanishingMultiplierStillCastsInsteadOfReportingNothingPayable() {
        // 倍率把费用压到最小可流转单位以下时按最小单位收：经脉里有真元，不能被拒成「可付 0」。
        var before = withGold(body(Shape.PAIRED), GOLD_BALANCE);
        var host = new MemoryHost(before);
        var casting = new TechniqueCasting(registry(addonDefinition(), payer(VANISHING_MULTIPLIER)));
        var outcome = casting.cast(host, request(before, "vanishing_price"));
        assertEquals(outcome.getReason(), TechniqueFailure.TECHNIQUE_FAILURE_UNSPECIFIED, outcome.getFailure());
        assertEquals(1, host.activitySubmissions);
    }

    private static TechniqueBinding bindingFor(BodySnapshot body, TechniqueDefinition definition) {
        // 预检前提是绑定已通过。
        var outcome = TechniqueBinder.bind(body, definition);
        assertTrue(outcome.getReason(), outcome.hasBinding());
        return outcome.getBinding();
    }

    private static TechniqueDefinition addonDefinition() {
        // 构造带附属金量费用的最小功法定义。
        AddonCost addonCost = AddonCost.newBuilder()
                .setKey(PAYER_KEY)
                .setAmount(quantity(GOLD_COST, Unit.GOLD))
                .build();
        TechniqueCost cost = definition().getCost().toBuilder()
                .addAddonCosts(addonCost)
                .build();
        return definition().toBuilder()
                .setCost(cost)
                .build();
    }

    private static TechniqueAddonCostPayers payer() {
        // 原价用例与动态价格使用同一付款逻辑。
        return payer(1);
    }

    private static TechniqueAddonCostPayers payer(double multiplier) {
        // 测试支付方从身体附属进度读取并计算剩余金量。
        TechniqueAddonCostPayers payers = new TechniqueAddonCostPayers();
        payers.register(new TechniqueAddonCostPayer() {
            @Override
            public double qiMultiplier(BodySnapshot body, TechniqueDefinition technique) {
                // 由本例给出可信的环境倍率。
                return multiplier;
            }

            @Override
            public String key() {
                // 使用测试目录声明的稳定费用键。
                return PAYER_KEY;
            }

            @Override
            public Payment pay(BodySnapshot body, AddonCost cost) {
                // 金量不足时拒绝，否则返回新的候选金量进度。
                long available = gold(body);
                long requested = (long) cost.getAmount().getValue();
                if (available < requested) {
                    return Payment.rejected(FAILURE_KEY, "金量不足");
                }
                return Payment.accepted(Any.pack(Int64Value.of(available - requested)));
            }
        });
        return payers;
    }

    private static BodySnapshot withGold(BodySnapshot body, long amount) {
        // 仅在测试快照中写入支付方所需的金量进度。
        BodyMessages.BodySnapshot message = BodyProtobuf.toMessage(body).toBuilder()
                .putAddonProgress(PAYER_KEY, Any.pack(Int64Value.of(amount)))
                .build();
        return BodyProtobuf.fromMessage(message);
    }

    private static long gold(BodySnapshot body) {
        // 解码测试金量，错误载荷应让测试立即失败。
        Any encoded = BodyProtobuf.toMessage(body).getAddonProgressOrDefault(PAYER_KEY, Any.getDefaultInstance());
        try {
            return encoded.unpack(Int64Value.class).getValue();
        } catch (com.google.protobuf.InvalidProtocolBufferException failure) {
            throw new IllegalArgumentException("测试金量进度无效", failure);
        }
    }

    private static TechniqueRegistry registry(TechniqueDefinition definition, TechniqueAddonCostPayers payers) {
        // 使用测试支付方加载单个测试目录。
        TechniqueCatalogSource source = new TechniqueCatalogSource("sample:addon-cost", addons(), catalog(definition));
        return TechniqueRegistry.loadSources(List.of(source), TechniqueTemplateGroups.empty(), payers);
    }
}
