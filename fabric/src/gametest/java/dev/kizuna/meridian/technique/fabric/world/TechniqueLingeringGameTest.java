package dev.kizuna.meridian.technique.fabric.world;

import com.mojang.serialization.JsonOps;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryRoute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Quantity;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.server.TechniqueConditions;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 缠身伤势（效果库第 1.5 项）：内伤按打中的部位、真元式、指定路记哪一路，按这一下的 HP 定档；不按时消失，牛奶摘不掉；
 * 减档到 0 就好；静养每过一段减一档，挨打重新计时；慢毒按间隔掉血但留最后一口气；附件能存档。
 */
public final class TechniqueLingeringGameTest {
    private static final String INTERNAL = "meridian_technique:internal_injury";
    private static final String SLOW_POISON = "meridian_technique:slow_poison";
    private static final double ONE_TIER_HP = 4;
    private static final double THREE_TIER_HP = 9;
    private static final int LONG_WAIT_TICKS = 100;
    private static final int POISON_WAIT_TICKS = 210;
    private static final int POISON_TIMEOUT = 300;
    private static final long MILLIS_PER_TICK = 50;
    private static final float LAST_BREATH = 0.2f;
    private static final float HIT_HP = 1;
    private static final double STRENGTH_TWO = 2;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void hitPartPicksTheRouteAndHitHpPicksTheTier(GameTestHelper context) {
        // 打中胸 4 HP 算胸肺一档；打中腹 9 HP 算腹中三档（封顶）；读不到部位算经脉；真元式和指定路压过部位。
        Mob chest = zombie(context);
        TechniqueAfflictions.recordHitPart(chest, "chest");
        hit(chest, status(INTERNAL), ONE_TIER_HP, false /* qiPowered */);
        expect(context, chest, InjuryRoute.INJURY_ROUTE_CHEST_LUNG, 1);
        Mob belly = zombie(context);
        TechniqueAfflictions.recordHitPart(belly, "abdomen");
        hit(belly, status(INTERNAL), THREE_TIER_HP, false /* qiPowered */);
        expect(context, belly, InjuryRoute.INJURY_ROUTE_ABDOMEN, 3);
        Mob unknown = zombie(context);
        hit(unknown, status(INTERNAL), ONE_TIER_HP, false /* qiPowered */);
        expect(context, unknown, InjuryRoute.INJURY_ROUTE_MERIDIAN, 1);
        Mob palm = zombie(context);
        TechniqueAfflictions.recordHitPart(palm, "chest");
        hit(palm, status(INTERNAL), ONE_TIER_HP, true /* qiPowered */);
        expect(context, palm, InjuryRoute.INJURY_ROUTE_MERIDIAN, 1);
        Mob pointed = zombie(context);
        TechniqueAfflictions.recordHitPart(pointed, "chest");
        var abdomen = status(INTERNAL).toBuilder().setRoute(InjuryRoute.INJURY_ROUTE_ABDOMEN).build();
        hit(pointed, abdomen, ONE_TIER_HP, false /* qiPowered */);
        expect(context, pointed, InjuryRoute.INJURY_ROUTE_ABDOMEN, 1);
        context.assertTrue(effect(belly).isInfiniteDuration(), "内伤不该有时长");
        context.assertTrue(close(strength(belly), 3), "效果强度应等于总档数");
        context.succeed();
    }

    @GameTest(maxTicks = POISON_TIMEOUT)
    public void lingeringOutlastsTimeAndMilkButNotItsCure(GameTestHelper context) {
        // 过五秒还在；牛奶摘掉全部效果后刻末挂回去；内伤药标签的物品整个解掉。
        Mob zombie = zombie(context);
        TechniqueAfflictions.apply(zombie, status(INTERNAL), 1);
        context.runAfterDelay(LONG_WAIT_TICKS, () -> {
            context.assertTrue(zombie.hasEffect(registered(INTERNAL)), "内伤到时自己没了");
            zombie.removeAllEffects();
            context.assertTrue(!zombie.hasEffect(registered(INTERNAL)), "牛奶当刻应先摘掉");
        });
        context.runAfterDelay(LONG_WAIT_TICKS + 2, () -> {
            context.assertTrue(zombie.hasEffect(registered(INTERNAL)), "牛奶之后内伤没挂回来");
            expect(context, zombie, InjuryRoute.INJURY_ROUTE_MERIDIAN, 1);
            context.assertTrue(TechniqueAfflictions.cure(zombie, new ItemStack(Items.HONEY_BOTTLE)) == 1,
                    "内伤药没解掉内伤");
            context.assertTrue(TechniqueLingering.injuries(zombie).isEmpty(), "解了附件还留着");
            context.assertTrue(!zombie.hasEffect(registered(INTERNAL)), "解了效果还在");
            context.succeed();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void reduceLowersTiersAndZeroHeals(GameTestHelper context) {
        // 胸肺三档、经脉一档：减胸肺一档剩两档，强度跟着变；不知哪一路从最重的减；减到零那一路就好了。
        Mob zombie = zombie(context);
        TechniqueAfflictions.recordHitPart(zombie, "chest");
        hit(zombie, status(INTERNAL), THREE_TIER_HP, false /* qiPowered */);
        TechniqueAfflictions.apply(zombie, status(INTERNAL), 1);
        context.assertTrue(TechniqueLingering.reduce(zombie, INTERNAL, InjuryRoute.INJURY_ROUTE_CHEST_LUNG, 1) == 2,
                "没减一档");
        context.assertTrue(close(strength(zombie), 3), "减档后强度没跟着变");
        context.assertTrue(TechniqueLingering.reduceWorst(zombie, INTERNAL, 1) == 2, "通用减档没从最重的减");
        context.assertTrue(TechniqueLingering.tier(zombie, INTERNAL, InjuryRoute.INJURY_ROUTE_CHEST_LUNG) == 1,
                "最重的一路没减");
        TechniqueLingering.reduce(zombie, INTERNAL, InjuryRoute.INJURY_ROUTE_CHEST_LUNG, 3);
        TechniqueLingering.reduce(zombie, INTERNAL, InjuryRoute.INJURY_ROUTE_MERIDIAN, 1);
        context.assertTrue(TechniqueLingering.injuries(zombie).isEmpty(), "减到零还留着");
        context.assertTrue(!zombie.hasEffect(registered(INTERNAL)), "好了效果还在");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void restHealsOneTierPerPeriodAndAHitRestartsIt(GameTestHelper context) {
        // 两档：静养满一段减一档；挨生物打一下，从这一刻重新计，差一刻满一段不减。
        Mob zombie = zombie(context);
        Mob attacker = zombie(context);
        var benefit = TechniqueStatusBenefits.get(INTERNAL).benefit();
        long rest = benefit.getCondition().getLingering().getRestMillisPerTier() / MILLIS_PER_TICK;
        TechniqueAfflictions.apply(zombie, status(INTERNAL).toBuilder()
                .setStrength(Quantity.newBuilder().setValue(STRENGTH_TWO).setUnit(Unit.RATIO)).build(), 1);
        long now = zombie.level().getGameTime();
        TechniqueLingering.settle(zombie, benefit, now + rest);
        expect(context, zombie, InjuryRoute.INJURY_ROUTE_MERIDIAN, 1);
        zombie.hurtServer(context.getLevel(), zombie.damageSources().mobAttack(attacker), HIT_HP);
        long hitAt = zombie.level().getGameTime();
        TechniqueLingering.settle(zombie, benefit, hitAt + rest - 1);
        expect(context, zombie, InjuryRoute.INJURY_ROUTE_MERIDIAN, 1);
        TechniqueLingering.settle(zombie, benefit, hitAt + rest);
        context.assertTrue(TechniqueLingering.injuries(zombie).isEmpty(), "静养满一段没好");
        context.runAfterDelay(1, () -> {
            context.assertTrue(!zombie.hasEffect(registered(INTERNAL)), "静养好了刻末没摘效果");
            context.succeed();
        });
    }

    @GameTest(maxTicks = POISON_TIMEOUT)
    public void slowPoisonTicksButSparesTheLastHp(GameTestHelper context) {
        // 慢毒每十秒一笔：满血的掉血；只剩一口气的不被毒死。
        Mob healthy = zombie(context);
        Mob dying = zombie(context);
        dying.setHealth(LAST_BREATH);
        float before = healthy.getHealth();
        TechniqueAfflictions.apply(healthy, status(SLOW_POISON), 1);
        TechniqueAfflictions.apply(dying, status(SLOW_POISON), 1);
        context.runAfterDelay(POISON_WAIT_TICKS, () -> {
            context.assertTrue(healthy.getHealth() < before, "慢毒没掉血");
            context.assertTrue(dying.isAlive(), "慢毒把人毒死了");
            context.assertTrue(effect(healthy).isInfiniteDuration(), "慢毒不该有时长");
            context.succeed();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void lingeringRecordSurvivesSaving(GameTestHelper context) {
        // 附件编码再解码一模一样：存档读回后路、档数、静养起点都在。
        int abdomen = InjuryRoute.INJURY_ROUTE_ABDOMEN.getNumber();
        var entries = List.of(new TechniqueLingering.Entry(INTERNAL, abdomen, 2, 1234L));
        var codec = TechniqueLingering.Entry.CODEC.listOf();
        var encoded = codec.encodeStart(JsonOps.INSTANCE, entries).getOrThrow();
        context.assertTrue(codec.parse(JsonOps.INSTANCE, encoded).getOrThrow().equals(entries), "附件存档读回不一致");
        context.succeed();
    }

    private static void hit(LivingEntity target, TargetStatus status, double hitHp, boolean qiPowered) {
        // 和打击执行器同一个入口：真正打进伤害以后调 strike。
        var hit = new TechniqueAfflictions.Hit(target, target, List.of(status), 1, hitHp, qiPowered);
        TechniqueAfflictions.strike(hit);
    }

    private static void expect(GameTestHelper context, LivingEntity entity, InjuryRoute route, int tier) {
        // 读详情入口：这一路恰好这么多档。
        int actual = TechniqueLingering.tier(entity, INTERNAL, route);
        context.assertTrue(actual == tier, "内伤 " + route + " 应为 " + tier + " 档，实为 " + actual);
    }

    private static MobEffectInstance effect(LivingEntity entity) {
        var instance = entity.getEffect(registered(INTERNAL));
        if (instance == null) {
            instance = entity.getEffect(registered(SLOW_POISON));
        }
        return instance;
    }

    private static double strength(LivingEntity entity) {
        return TechniqueConditions.strength(entity.getEffect(registered(INTERNAL)).getAmplifier());
    }

    private static boolean close(double actual, double expected) {
        return Math.abs(actual - expected) < TechniqueConditions.STRENGTH_STEP / 2;
    }

    private static Holder<MobEffect> registered(String id) {
        return TechniqueStatusBenefits.get(id).effect();
    }

    private static TargetStatus status(String id) {
        return TargetStatus.newBuilder().setStatusId(id).build();
    }

    private static Mob zombie(GameTestHelper context) {
        // 不动的僵尸：没绑身体，部位只能靠测试里手动登记。用尸壳：白天不着火，火会化霜、把残血的烧死。
        Mob zombie = context.spawnWithNoFreeWill(EntityTypes.HUSK, new BlockPos(1, 1, 1));
        zombie.setNoAi(true /* noAi */);
        return zombie;
    }
}
