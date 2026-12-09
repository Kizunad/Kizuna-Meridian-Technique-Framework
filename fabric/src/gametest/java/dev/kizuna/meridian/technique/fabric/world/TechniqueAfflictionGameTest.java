package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BaseDamageSource;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CasterCost;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemCategory;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemRules;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryRoute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Quantity;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusBenefit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StrikeShape;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrikeIntent;
import dev.kizuna.meridian.technique.server.TechniqueConditions;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 命中挂状态：走正式的打击执行器打中才挂、挡住不挂；到时解除；叠层规则；身体加成；对凡人无效；定身拦近战和起手；
 * 中毒按间隔掉血、解药解；数据文件登记的状态能挂、属性修正生效；出招代价每次施放给自己一档经脉内伤、满三档报满。
 */
public final class TechniqueAfflictionGameTest {
    private static final String SEAL = "meridian_technique:acupoint_seal";
    private static final String SLOW = "meridian_technique:slow";
    private static final String FREEZE = "meridian_technique:freeze";
    private static final String POISON = "meridian_technique:poison";
    private static final String INTERNAL = "meridian_technique:internal_injury";
    /** 测试模组的状态文件登记的增益：强度 1 时攻击 +2。 */
    private static final String MIGHT = "meridian_technique_test:might";
    private static final double MIGHT_ATTACK = 2;
    private static final Vec3 ORIGIN = new Vec3(1.5, 1, 1.5);
    private static final double TARGET_DISTANCE = 1.5;
    private static final float FACING_SOUTH = 0;
    private static final int SHIELD_READY_TICKS = 6;
    private static final int SHORT_MILLIS = 200;
    private static final int AFTER_SHORT_TICKS = 10;
    private static final int POISON_SECONDS_TICKS = 25;
    private static final double SCALE = 1.4;
    private static final double EXACT = 1e-6;
    private static final double TWO_STACKS = 2;
    private static final double STRONG = 2;
    private static final double POISON_STACKS = 5;
    private static final int MANY_HITS = 10;
    private static final long SHORT_SEAL_MILLIS = 1000;
    private static final long LONG_SEAL_MILLIS = 3000;
    private static final long SCALED_MILLIS = 1000;
    private static final long MILLIS_PER_TICK = 50;
    private static final double MIGHT_STRENGTH = 1.5;
    private static final Vec3 RUSH = new Vec3(0.4, -0.2, 0.3);
    private static final Vec3 WALK_GOAL = new Vec3(1.5, 1, 7.5);
    private static final double WALK_SPEED = 1;
    private static final int WALK_TICKS = 10;
    private static final int HELD_TICKS = 50;
    private static final double STILL = 0.05;
    private static final String BACKLASH = "book.meridian_technique_test.remnant.backlash";
    private static final double STRONG_BODY = 1.3;
    private static final int MAX_TIERS = 3;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void strikeAppliesStatusOnlyToTheTargetItHurt(GameTestHelper context) {
        // 扇区里只有一个敌人：打中的挂上中毒，旁边不算敌人的鸡不挂。
        ServerPlayer player = player(context);
        LivingEntity target = chicken(context, TARGET_DISTANCE);
        LivingEntity bystander = chicken(context, TARGET_DISTANCE);
        strike(player, target, List.of(status(POISON)));
        context.assertTrue(target.hasEffect(effect(POISON)), "打中的目标没挂上中毒");
        context.assertTrue(!bystander.hasEffect(effect(POISON)), "没打中的也挂上了");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void shieldBlockedStrikeAppliesNothing(GameTestHelper context) {
        // 举盾挡住的一下没打进伤害，不挂状态。
        ServerPlayer player = player(context);
        Mob target = context.spawnWithNoFreeWill(EntityTypes.VINDICATOR, BlockPos.containing(ORIGIN));
        target.setNoAi(true /* noAi */);
        Vec3 at = context.absoluteVec(ORIGIN).add(0, 0, TARGET_DISTANCE);
        target.snapTo(at.x, at.y, at.z, FACING_SOUTH + 180, 0);
        target.setYHeadRot(FACING_SOUTH + 180);
        target.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.SHIELD));
        target.startUsingItem(InteractionHand.OFF_HAND);
        context.runAfterDelay(SHIELD_READY_TICKS, () -> {
            context.assertTrue(target.isBlocking(), "原版盾没有进入格挡");
            strike(player, target, List.of(status(SEAL)));
            context.assertTrue(!target.hasEffect(effect(SEAL)), "被盾挡住还挂上了点穴");
            context.succeed();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void statusExpiresAndTakesItsSpeedModifierWithIt(GameTestHelper context) {
        // 200 毫秒的减速：挂上当刻移速就降，到时原版摘掉效果，移速回到原值。
        Mob zombie = zombie(context);
        double before = zombie.getAttributeValue(Attributes.MOVEMENT_SPEED);
        TechniqueAfflictions.apply(zombie, status(SLOW).toBuilder().setDurationMillis(SHORT_MILLIS).build(), 1);
        context.assertTrue(zombie.getAttributeValue(Attributes.MOVEMENT_SPEED) < before, "挂上减速移速没降");
        context.runAfterDelay(AFTER_SHORT_TICKS, () -> {
            context.assertTrue(!zombie.hasEffect(effect(SLOW)), "到时没有解除");
            context.assertTrue(Math.abs(zombie.getAttributeValue(Attributes.MOVEMENT_SPEED) - before) < EXACT,
                    "解除后移速没回原值");
            context.succeed();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void sealHoldsAWalkingHuskWhileItKeepsTryingToWalk(GameTestHelper context) {
        // 开着 AI 的尸壳每刻都被叫着往前走，点穴后整段时长都站住；挪了就报位移分量、移速、速度、着地、剩余时长。
        Mob husk = context.spawn(EntityTypes.HUSK, BlockPos.containing(ORIGIN));
        Vec3 goal = context.absoluteVec(WALK_GOAL);
        Vec3[] sealedAt = new Vec3[1];
        int[] tick = {0};
        context.onEachTick(() -> {
            tick[0]++;
            husk.getNavigation().stop();
            husk.getMoveControl().setWantedPosition(goal.x, goal.y, goal.z, WALK_SPEED);
            if (tick[0] == WALK_TICKS) {
                TechniqueAfflictions.apply(husk, status(SEAL), 1);
                sealedAt[0] = husk.position();
            }
            if (tick[0] == WALK_TICKS + HELD_TICKS) {
                Vec3 drift = husk.position().subtract(sealedAt[0]);
                MobEffectInstance seal = husk.getEffect(effect(SEAL));
                context.assertTrue(drift.length() < STILL, "定身期间尸壳挪了 " + drift + "；移速 "
                        + husk.getAttributeValue(Attributes.MOVEMENT_SPEED) + "，速度 " + husk.getDeltaMovement()
                        + "，着地 " + husk.onGround() + "，前进输入 " + husk.zza + "，剩余 "
                        + (seal == null ? "无" : seal.getDuration()) + " 刻");
                context.succeed();
            }
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void sealStopsMomentumButKeepsFalling(GameTestHelper context) {
        // 正在冲的僵尸被点穴：水平速度当刻清零，竖直速度不动；减速不是定身，惯性照留。
        Mob sealed = zombie(context);
        sealed.setDeltaMovement(RUSH);
        TechniqueAfflictions.apply(sealed, status(SEAL), 1);
        Vec3 after = sealed.getDeltaMovement();
        context.assertTrue(after.horizontalDistance() < EXACT, "点穴后还带着水平惯性：" + after);
        context.assertTrue(Math.abs(after.y - RUSH.y) < EXACT, "点穴把竖直速度也改了：" + after);
        Mob slowed = zombie(context);
        slowed.setDeltaMovement(RUSH);
        TechniqueAfflictions.apply(slowed, status(SLOW), 1);
        context.assertTrue(slowed.getDeltaMovement().distanceTo(RUSH) < EXACT, "减速把惯性也清了");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void stackingFollowsTheCatalogRule(GameTestHelper context) {
        // 中毒可叠五层：两下强度相加、时长刷新；点穴不叠：弱的一下不降强度，取更长的时长。
        Mob zombie = zombie(context);
        TechniqueAfflictions.apply(zombie, status(POISON), 1);
        TechniqueAfflictions.apply(zombie, status(POISON), 1);
        context.assertTrue(close(strength(zombie, POISON), TWO_STACKS), "中毒两下没有叠成强度 2：" + strength(zombie, POISON));
        var strong = status(SEAL).toBuilder().setStrength(ratio(STRONG)).setDurationMillis(SHORT_SEAL_MILLIS).build();
        var weakLong = status(SEAL).toBuilder().setDurationMillis(LONG_SEAL_MILLIS).build();
        TechniqueAfflictions.apply(zombie, strong, 1);
        TechniqueAfflictions.apply(zombie, weakLong, 1);
        MobEffectInstance seal = zombie.getEffect(effect(SEAL));
        context.assertTrue(close(strength(zombie, SEAL), STRONG), "不叠的状态被弱的一下降了强度");
        context.assertTrue(seal.getDuration() > SHORT_SEAL_MILLIS / MILLIS_PER_TICK, "不叠的状态没取更长的时长");
        for (int hit = 0; hit < MANY_HITS; hit++) {
            TechniqueAfflictions.apply(zombie, status(POISON), 1);
        }
        context.assertTrue(close(strength(zombie, POISON), POISON_STACKS), "中毒叠过了五层：" + strength(zombie, POISON));
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void bodyScaleMultipliesStrengthAndDuration(GameTestHelper context) {
        // 身体加成 1.4：强度 1.4、时长 1.4 倍。
        Mob zombie = zombie(context);
        TechniqueAfflictions.apply(zombie, status(SLOW).toBuilder().setDurationMillis(SCALED_MILLIS).build(), SCALE);
        context.assertTrue(close(strength(zombie, SLOW), SCALE), "强度没乘身体加成");
        long expectedTicks = Math.round(SCALED_MILLIS * SCALE) / MILLIS_PER_TICK;
        context.assertTrue(zombie.getEffect(effect(SLOW)).getDuration() == expectedTicks, "时长没乘身体加成");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void sparesMortalsSkipsBodilessTargets(GameTestHelper context) {
        // 没绑身体的僵尸按凡人算：写了「对凡人无效」的一条不挂，没写的照挂。
        Mob zombie = zombie(context);
        var spared = status(INTERNAL).toBuilder().setSparesMortals(true).build();
        TechniqueAfflictions.strike(new TechniqueAfflictions.Hit(zombie, zombie, List.of(spared, status(SLOW)), 1));
        context.assertTrue(!zombie.hasEffect(effect(INTERNAL)), "对凡人无效的内伤挂到了凡人身上");
        context.assertTrue(zombie.hasEffect(effect(SLOW)), "普通的一条没挂上");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void immobilizedCannotMoveJumpMeleeOrCast(GameTestHelper context) {
        // 点穴：移速、跳跃都为 0，原版近战不出手，起手检查拒绝；冰冻同样定身并结霜。
        Mob zombie = zombie(context);
        LivingEntity victim = chicken(context, TARGET_DISTANCE);
        TechniqueAfflictions.apply(zombie, status(SEAL), 1);
        context.assertTrue(zombie.getAttributeValue(Attributes.MOVEMENT_SPEED) == 0, "点穴后还能走");
        context.assertTrue(zombie.getAttributeValue(Attributes.JUMP_STRENGTH) == 0, "点穴后还能跳");
        context.assertTrue(!zombie.doHurtTarget(context.getLevel(), victim), "点穴后原版近战还出手");
        context.assertTrue(TechniqueAfflictions.castRejection(context.getLevel().getServer(), zombie.getUUID())
                .isPresent(), "点穴后起手没被拒绝");
        Mob frozen = zombie(context);
        TechniqueAfflictions.apply(frozen, status(FREEZE), 1);
        context.assertTrue(TechniqueAfflictions.immobilized(frozen), "冰冻不算定身");
        context.runAfterDelay(AFTER_SHORT_TICKS + AFTER_SHORT_TICKS, () -> {
            context.assertTrue(frozen.getTicksFrozen() > 0, "冰冻没有结霜");
            context.succeed();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void poisonTicksDamageAndAntidoteCuresIt(GameTestHelper context) {
        // 中毒每秒掉一次血；解药标签的物品能解，别的物品解不了。
        Mob zombie = zombie(context);
        float before = zombie.getHealth();
        TechniqueAfflictions.apply(zombie, status(POISON), 1);
        context.runAfterDelay(POISON_SECONDS_TICKS, () -> {
            context.assertTrue(zombie.getHealth() < before, "中毒一秒多没掉血");
            context.assertTrue(!TechniqueAfflictions.curable(zombie, new ItemStack(Items.BREAD)), "面包能解毒");
            context.assertTrue(TechniqueAfflictions.curable(zombie, new ItemStack(Items.MILK_BUCKET)), "解药解不了");
            context.assertTrue(TechniqueAfflictions.cure(zombie, new ItemStack(Items.MILK_BUCKET)) == 1, "没解掉一个");
            context.assertTrue(!zombie.hasEffect(effect(POISON)), "解了还在");
            context.succeed();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void dataRegisteredStatusAppliesItsAttributes(GameTestHelper context) {
        // 测试模组状态文件里的「力」：攻击按强度加，摘掉复原；目录里只写 id 的引用也能挂。
        Mob zombie = zombie(context);
        double before = zombie.getAttributeValue(Attributes.ATTACK_DAMAGE);
        TechniqueAfflictions.apply(zombie, status(MIGHT).toBuilder().setStrength(ratio(MIGHT_STRENGTH)).build(), 1);
        double raised = zombie.getAttributeValue(Attributes.ATTACK_DAMAGE) - before;
        context.assertTrue(close(raised, MIGHT_ATTACK * MIGHT_STRENGTH), "属性修正没按强度：" + raised);
        zombie.removeEffect(effect(MIGHT));
        context.assertTrue(Math.abs(zombie.getAttributeValue(Attributes.ATTACK_DAMAGE) - before) < EXACT, "摘掉没复原");
        var reference = StatusBenefit.newBuilder()
                .setId(MIGHT).setReference(true).build();
        TechniqueStatusBenefits.apply(zombie, reference);
        context.assertTrue(zombie.hasEffect(effect(MIGHT)), "只写 id 的引用没挂上");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void casterCostChargesOneMeridianTierPerCastEvenOnAMiss(GameTestHelper context) {
        // 对空出一式：经脉一档；同一施放的第二击不再付；换一次施放再付一档。
        ServerPlayer player = player(context);
        EffectIntent cast = costly(TechniqueConditions.IDENTITY);
        swingAtNothing(player, cast);
        swingAtNothing(player, cast);
        context.assertTrue(meridian(player) == 1, "对空一式两击应只受一档经脉内伤：" + meridian(player));
        swingAtNothing(player, costly(TechniqueConditions.IDENTITY));
        context.assertTrue(meridian(player) == 2, "另一次施放应再受一档：" + meridian(player));
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void casterCostCapsAtThreeTiersAndSaysSo(GameTestHelper context) {
        // 连出四式：提示依次是一、二、三档和满档，经脉停在三档；紧接着再出一式，满档提示不重复发。
        ServerPlayer player = player(context);
        for (String suffix : List.of(".1", ".2", ".3", ".capped")) {
            var notice = TechniqueAfflictions.backlash(player, UUID.randomUUID().toString(), cost());
            context.assertTrue(notice.equals(Optional.of(BACKLASH + suffix)), "提示应为 " + suffix + "：" + notice);
        }
        context.assertTrue(meridian(player) == MAX_TIERS, "经脉应停在三档：" + meridian(player));
        var again = TechniqueAfflictions.backlash(player, UUID.randomUUID().toString(), cost());
        context.assertTrue(again.isEmpty(), "30 秒内满档提示只发一次：" + again);
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void casterCostIgnoresBodyScale(GameTestHelper context) {
        // 身体加成 1.3 的一式，代价仍是一档，不向上取整成两档。
        ServerPlayer player = player(context);
        swingAtNothing(player, costly(STRONG_BODY));
        context.assertTrue(meridian(player) == 1, "身体加成不该放大代价：" + meridian(player));
        context.succeed();
    }

    private static CasterCost cost() {
        // 残本那样的代价：经脉一路一档。
        var meridian = TargetStatus.newBuilder().setStatusId(INTERNAL).setRoute(InjuryRoute.INJURY_ROUTE_MERIDIAN);
        return CasterCost.newBuilder().addStatuses(meridian).setMessageKey(BACKLASH).build();
    }

    private static EffectIntent costly(double bodyScale) {
        // 一次新施放：带代价、不挂状态的那一击，身体加成冻结为 bodyScale。
        var effect = intent(List.of()).toBuilder().setBodyScale(bodyScale);
        effect.getWeaponStrikeBuilder().getStrikeBuilder().setCasterCost(cost());
        return effect.build();
    }

    private static void swingAtNothing(LivingEntity actor, EffectIntent intent) {
        // 谁都不认作敌人，这一击必然挥空。
        var effects = new TechniqueWorldEffects(actor, () -> TechniqueWorldEffects.Policy.PLAYER_NO_BREAK,
                candidate -> false, (striker, source, strike) -> strike.run(), "minecraft");
        effects.strike(intent);
    }

    private static int meridian(LivingEntity entity) {
        // 经脉一路的内伤档数。
        return TechniqueLingering.tier(entity, INTERNAL, InjuryRoute.INJURY_ROUTE_MERIDIAN);
    }

    private static boolean close(double actual, double expected) {
        return Math.abs(actual - expected) < EXACT;
    }

    private static double strength(LivingEntity entity, String id) {
        // 原版效果等级反算的强度。
        return TechniqueConditions.strength(entity.getEffect(effect(id)).getAmplifier());
    }

    private static Holder<MobEffect> effect(String id) {
        return TechniqueStatusBenefits.get(id).effect();
    }

    private static TargetStatus status(String id) {
        return TargetStatus.newBuilder().setStatusId(id).build();
    }

    private static Quantity ratio(double value) {
        return quantity(value, Unit.RATIO);
    }

    private static Mob zombie(GameTestHelper context) {
        // 没绑身体的普通僵尸，关掉 AI，免得自己走开或打人。用尸壳：白天不着火，火会化霜、把残血的烧死。
        Mob zombie = context.spawnWithNoFreeWill(EntityTypes.HUSK, BlockPos.containing(ORIGIN));
        zombie.setNoAi(true /* noAi */);
        return zombie;
    }

    private static ServerPlayer player(GameTestHelper context) {
        // 站在原点朝南，拿木棍；关辅助瞄准，只看扇区。
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        Vec3 at = context.absoluteVec(ORIGIN);
        player.snapTo(at.x, at.y, at.z, FACING_SOUTH, 0);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STICK));
        TechniqueAimAssist.prefer(player.getUUID(), TechniqueAimAssist.Preference.OFF);
        return player;
    }

    private static LivingEntity chicken(GameTestHelper context, double distance) {
        // 正南方 distance 处的鸡。
        Mob chicken = context.spawnWithNoFreeWill(EntityTypes.CHICKEN, BlockPos.containing(ORIGIN));
        chicken.setNoAi(true /* noAi */);
        Vec3 at = context.absoluteVec(ORIGIN).add(0, 0, distance);
        chicken.snapTo(at.x, at.y, at.z, 0, 0);
        return chicken;
    }

    private static void strike(LivingEntity actor, LivingEntity target, List<TargetStatus> statuses) {
        // 只认这一个目标为敌；做功直接放行，伤害类型用原版通用伤害。
        var effects = new TechniqueWorldEffects(actor, () -> TechniqueWorldEffects.Policy.PLAYER_NO_BREAK,
                candidate -> candidate == target, (striker, source, strike) -> strike.run(), "minecraft");
        effects.strike(intent(statuses));
    }

    private static EffectIntent intent(List<TargetStatus> statuses) {
        // 宽扇区、两个目标预算，挂状态写在打击上。
        var strike = WeaponStrike.newBuilder()
                .setShape(StrikeShape.SECTOR)
                .setDistance(quantity(2, Unit.METER))
                .setAngle(quantity(90, Unit.DEGREE))
                .setFacingOffset(quantity(0, Unit.DEGREE))
                .setMultiplier(quantity(1, Unit.RATIO))
                .setKnockback(quantity(0, Unit.RATIO))
                .setTwoHandMultiplier(quantity(1, Unit.RATIO))
                .setDurabilityBase(1)
                .setCanTwoHand(false)
                .setBreakShield(false)
                .setLastStrike(false)
                .setShieldCooldownMillis(0)
                .setShieldBreakMillis(0)
                .setMaximumTargets(2)
                .setCastTargetLimit(2)
                .setDedupGroup("affliction")
                .setMainHandDamageTypeId("minecraft:generic")
                .setOffHandDamageTypeId("minecraft:generic")
                .addAllTargetStatuses(statuses);
        var rules = HeldItemRules.newBuilder()
                .addCategories(HeldItemCategory.newBuilder()
                        .setId("any")
                        .setBaseDamageSource(BaseDamageSource.FIXED_DAMAGE)
                        .setBaseDamage(quantity(1, Unit.DAMAGE_POINT))
                        .setInjuryKind(InjuryKind.BLUNT));
        return EffectIntent.newBuilder()
                .setCastId(UUID.randomUUID().toString())
                .setEffectId("affliction")
                .setSelectedHand(Hand.MAIN_HAND)
                .setWeaponStrike(WeaponStrikeIntent.newBuilder().setStrike(strike).setHeldItemRules(rules))
                .build();
    }

    private static Quantity quantity(double value, Unit unit) {
        return Quantity.newBuilder().setValue(value).setUnit(unit).build();
    }
}
