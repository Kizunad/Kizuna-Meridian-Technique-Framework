package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BaseDamageSource;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemCategory;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemRules;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Quantity;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StrikeShape;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrikeIntent;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 判定距离加兵器长度、玩家的辅助瞄准，都走正式的打击执行器（{@link TechniqueWorldEffects#strike}），看目标掉没掉血。
 * 打击照追风直刺：出手距离 2.9 米的窄扇形（10°），每击一个目标。
 */
public final class TechniqueWeaponReachGameTest {
    private static final double CATALOG_DISTANCE = 2.9;
    private static final double NARROW_ANGLE = 10;
    /** 出手距离外、加上剑长（1.0 米）以内。 */
    private static final double BEYOND_ARM = 3.5;
    /** 在出手距离以内，偏出 10° 扇形的半角。 */
    private static final double OFF_AIM_DISTANCE = 2.5;
    private static final double OFF_AIM_DEGREES = 10;
    private static final double WALL_DISTANCE = 1.5;
    private static final double SIDE_DISTANCE = 1.5;
    private static final double SIDE_DEGREES = 90;
    private static final double SWORD_LENGTH = 1.0;
    private static final double SPEAR_LENGTH = 1.8;
    private static final double EXACT = 1e-9;
    /** 模拟玩家永远算创造模式，两边都多 2 格：空手 5 格以外、原版矛 6.5 格以内。 */
    private static final double DRIVEN_DISTANCE = 5.5;
    private static final float FACING_SOUTH = 0;
    private static final Vec3 ORIGIN = new Vec3(1.5, 1, 1.5);

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void defaultTableGivesSwordsAndSpearsTheirLengthAndEmptyHandsNone(GameTestHelper context) {
        // 默认表随本模组的数据包加载：剑 1.0、长矛 1.8，空手和表外物品为 0。
        context.assertTrue(Math.abs(TechniqueWeaponLengths.of(new ItemStack(Items.IRON_SWORD)) - SWORD_LENGTH) < EXACT,
                "铁剑长度不是 1.0");
        context.assertTrue(Math.abs(TechniqueWeaponLengths.of(new ItemStack(Items.IRON_SPEAR)) - SPEAR_LENGTH) < EXACT,
                "铁长矛长度不是 1.8");
        context.assertTrue(TechniqueWeaponLengths.of(ItemStack.EMPTY) == 0, "空手有长度");
        context.assertTrue(TechniqueWeaponLengths.of(new ItemStack(Items.STICK)) == 0, "表外物品有长度");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void tridentReachesByItsLength(GameTestHelper context) {
        // 原版三叉戟没带攻击范围，补上的和长度表是同一个数。
        var trident = new ItemStack(Items.TRIDENT);
        context.assertTrue(TechniqueWeaponLengths.of(trident) == TechniqueWeaponReach.TRIDENT_LENGTH, "两处长度对不上");
        context.assertTrue(TechniqueWeaponReach.swing(TechniqueWeaponReach.TRIDENT_LENGTH)
                .equals(trident.get(DataComponents.ATTACK_RANGE)), "三叉戟没有按长度算的攻击范围");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void drivenPlayersReachWithTheHeldWeapon(GameTestHelper context) {
        // 替玩家出手时按手里的兵器量：空手够不着的，拿矛够得着；矛贴身也算，不然站着干挨打。
        LivingEntity far = target(context, DRIVEN_DISTANCE, 0);
        LivingEntity close = target(context, 1, 0);
        var bare = player(context, Items.AIR, Items.AIR);
        var spear = player(context, Items.IRON_SPEAR, Items.AIR);
        context.assertTrue(!TechniqueWeaponReach.reaches(bare, far), "空手够着了矛才够得着的目标");
        context.assertTrue(TechniqueWeaponReach.reaches(spear, far), "拿矛够不着");
        context.assertTrue(TechniqueWeaponReach.reaches(spear, close), "拿矛贴身不算够得着");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void swordReachesPastTheArmButAStickDoesNot(GameTestHelper context) {
        // 同一距离的目标：拿剑的够得着（2.9 + 1.0），拿木棍的够不着；关掉辅助瞄准，只看兵器长度。
        var sword = player(context, Items.IRON_SWORD, Items.AIR);
        var stick = player(context, Items.STICK, Items.AIR);
        LivingEntity first = target(context, BEYOND_ARM, 0);
        LivingEntity second = target(context, BEYOND_ARM, 0);
        strike(sword, first, Hand.MAIN_HAND);
        strike(stick, second, Hand.MAIN_HAND);
        context.assertTrue(hurt(first), "拿剑没打中出手距离外、剑长以内的目标");
        context.assertTrue(!hurt(second), "拿木棍打中了出手距离外的目标");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void lengthComesFromTheSelectedHand(GameTestHelper context) {
        // 主手木棍、副手铁剑：选副手出手时加剑长，选主手出手时不加。
        var offHand = player(context, Items.STICK, Items.IRON_SWORD);
        var mainHand = player(context, Items.STICK, Items.IRON_SWORD);
        LivingEntity first = target(context, BEYOND_ARM, 0);
        LivingEntity second = target(context, BEYOND_ARM, 0);
        strike(offHand, first, Hand.OFF_HAND);
        strike(mainHand, second, Hand.MAIN_HAND);
        context.assertTrue(hurt(first), "选副手出手没有按副手的剑算长度");
        context.assertTrue(!hurt(second), "选主手出手借了副手的剑长");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void aimAssistPullsATargetTenDegreesOffTheCrosshair(GameTestHelper context) {
        // 准星偏 10°：原规则（扇形半角 5°）打空，辅助瞄准开着（缺省）就吸过来打中。
        var player = player(context, Items.STICK, Items.AIR);
        TechniqueAimAssist.prefer(player.getUUID(), TechniqueAimAssist.Preference.ON);
        LivingEntity target = target(context, OFF_AIM_DISTANCE, OFF_AIM_DEGREES);
        strike(player, target, Hand.MAIN_HAND);
        context.assertTrue(hurt(target), "辅助瞄准开着，准星偏 10° 的目标没有被吸过来");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void aimAssistOffLeavesTheSameSwingEmpty(GameTestHelper context) {
        // 关掉以后和不加辅助完全一样：同一偏角打空。
        var player = player(context, Items.STICK, Items.AIR);
        TechniqueAimAssist.prefer(player.getUUID(), TechniqueAimAssist.Preference.OFF);
        LivingEntity target = target(context, OFF_AIM_DISTANCE, OFF_AIM_DEGREES);
        strike(player, target, Hand.MAIN_HAND);
        context.assertTrue(!hurt(target), "辅助瞄准关着仍打中了偏出扇形的目标");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void aimAssistDoesNotReachThroughAWall(GameTestHelper context) {
        // 同一偏角，中间隔两格高的石墙：看不见就不吸。
        var player = player(context, Items.STICK, Items.AIR);
        TechniqueAimAssist.prefer(player.getUUID(), TechniqueAimAssist.Preference.ON);
        LivingEntity target = target(context, OFF_AIM_DISTANCE, OFF_AIM_DEGREES);
        Vec3 wall = context.absoluteVec(ORIGIN).add(direction(OFF_AIM_DEGREES).scale(WALL_DISTANCE));
        BlockPos base = BlockPos.containing(wall);
        context.getLevel().setBlockAndUpdate(base, Blocks.STONE.defaultBlockState());
        context.getLevel().setBlockAndUpdate(base.above(), Blocks.STONE.defaultBlockState());
        strike(player, target, Hand.MAIN_HAND);
        context.assertTrue(!hurt(target), "辅助瞄准隔着墙吸到了目标");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void npcStrikesAreNeverAssisted(GameTestHelper context) {
        // 只给玩家：卫道士按同一偏角出手照样打空。
        Mob npc = context.spawnWithNoFreeWill(EntityTypes.VINDICATOR, BlockPos.containing(ORIGIN));
        npc.setNoAi(true /* noAi */);
        npc.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STICK));
        Vec3 at = context.absoluteVec(ORIGIN);
        npc.snapTo(at.x, at.y, at.z, FACING_SOUTH, 0);
        LivingEntity target = target(context, OFF_AIM_DISTANCE, OFF_AIM_DEGREES);
        strike(npc, target, Hand.MAIN_HAND);
        context.assertTrue(!hurt(target), "NPC 的打击被辅助瞄准吸到了目标");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void sideStrikesLandWhereTheClipSwings(GameTestHelper context) {
        // 向右打的式，八种情形：副手剪辑是镜像的，副手打左边；两手同向的，都打右边；惯用左手的整段镜像，再翻一次。
        for (boolean mirrored : new boolean[] {true, false}) {
            for (HumanoidArm mainArm : HumanoidArm.values()) {
                for (Hand hand : new Hand[] {Hand.MAIN_HAND, Hand.OFF_HAND}) {
                    boolean left = mainArm == HumanoidArm.LEFT;
                    if (mirrored && hand == Hand.OFF_HAND) {
                        left = !left;
                    }
                    Mob npc = context.spawnWithNoFreeWill(EntityTypes.VINDICATOR, BlockPos.containing(ORIGIN));
                    npc.setNoAi(true /* noAi */);
                    npc.setLeftHanded(mainArm == HumanoidArm.LEFT);
                    npc.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STICK));
                    npc.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.STICK));
                    Vec3 at = context.absoluteVec(ORIGIN);
                    npc.snapTo(at.x, at.y, at.z, FACING_SOUTH, 0);
                    LivingEntity right = target(context, SIDE_DISTANCE, SIDE_DEGREES);
                    LivingEntity other = target(context, SIDE_DISTANCE, -SIDE_DEGREES);
                    var effects = new TechniqueWorldEffects(npc, () -> TechniqueWorldEffects.Policy.PLAYER_NO_BREAK,
                            candidate -> candidate == right || candidate == other,
                            (striker, source, strike) -> strike.run(), "minecraft");
                    effects.strike(sideIntent(hand, mirrored));
                    String which = "惯用手 " + mainArm + "，出招手 " + hand + "，镜像 " + mirrored;
                    context.assertTrue(hurt(left ? other : right), "动作那一侧的人没挨打：" + which);
                    context.assertTrue(!hurt(left ? right : other), "伤到了另一侧的人：" + which);
                    npc.discard();
                    right.discard();
                    other.discard();
                }
            }
        }
        context.succeed();
    }

    private static EffectIntent sideIntent(Hand hand, boolean mirrored) {
        var intent = intent(hand).toBuilder();
        intent.getWeaponStrikeBuilder().getStrikeBuilder()
                .setFacingOffset(quantity(SIDE_DEGREES, Unit.DEGREE))
                .setMirrorByHand(mirrored);
        return intent.build();
    }

    private static ServerPlayer player(GameTestHelper context, Item main, Item off) {
        // 站在原点朝南平视；关辅助的用例自己再设偏好。
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        Vec3 at = context.absoluteVec(ORIGIN);
        player.snapTo(at.x, at.y, at.z, FACING_SOUTH, 0);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(main));
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(off));
        TechniqueAimAssist.prefer(player.getUUID(), TechniqueAimAssist.Preference.OFF);
        return player;
    }

    private static LivingEntity target(GameTestHelper context, double distance, double degrees) {
        // 细小的鸡：碰撞盒窄，偏 10° 时准星射线擦不到它，只能靠扇形或吸附。
        Mob chicken = context.spawnWithNoFreeWill(EntityTypes.CHICKEN, BlockPos.containing(ORIGIN));
        chicken.setNoAi(true /* noAi */);
        Vec3 at = context.absoluteVec(ORIGIN).add(direction(degrees).scale(distance));
        chicken.snapTo(at.x, at.y, at.z, 0, 0);
        return chicken;
    }

    private static Vec3 direction(double degrees) {
        // 从朝南往一侧偏 degrees 度的水平方向。
        return Vec3.directionFromRotation(0, (float) (FACING_SOUTH + degrees));
    }

    private static boolean hurt(LivingEntity target) {
        return target.getHealth() < target.getMaxHealth();
    }

    private static void strike(LivingEntity actor, LivingEntity target, Hand hand) {
        // 只认这一个目标为敌；做功直接放行，伤害类型用原版通用伤害。
        var effects = new TechniqueWorldEffects(actor, () -> TechniqueWorldEffects.Policy.PLAYER_NO_BREAK,
                candidate -> candidate == target, (striker, source, strike) -> strike.run(), "minecraft");
        effects.strike(intent(hand));
    }

    private static EffectIntent intent(Hand hand) {
        var strike = WeaponStrike.newBuilder()
                .setShape(StrikeShape.SECTOR)
                .setDistance(quantity(CATALOG_DISTANCE, Unit.METER))
                .setAngle(quantity(NARROW_ANGLE, Unit.DEGREE))
                .setFacingOffset(quantity(0, Unit.DEGREE))
                .setMultiplier(quantity(1, Unit.RATIO))
                .setKnockback(quantity(0, Unit.RATIO))
                .setTwoHandMultiplier(quantity(1, Unit.RATIO))
                .setCanTwoHand(false /* canTwoHand */)
                .setBreakShield(false /* breakShield */)
                .setLastStrike(false /* lastStrike */)
                .setDurabilityBase(1)
                .setShieldCooldownMillis(0)
                .setShieldBreakMillis(0)
                .setMaximumTargets(1)
                .setCastTargetLimit(1)
                .setDedupGroup("reach")
                .setMainHandDamageTypeId("minecraft:generic")
                .setOffHandDamageTypeId("minecraft:generic");
        var rules = HeldItemRules.newBuilder()
                .addCategories(HeldItemCategory.newBuilder()
                        .setId("any")
                        .setBaseDamageSource(BaseDamageSource.FIXED_DAMAGE)
                        .setBaseDamage(quantity(1, Unit.DAMAGE_POINT))
                        .setInjuryKind(InjuryKind.CUTTING));
        return EffectIntent.newBuilder()
                .setCastId(UUID.randomUUID().toString())
                .setEffectId("reach")
                .setSelectedHand(hand)
                .setWeaponStrike(WeaponStrikeIntent.newBuilder().setStrike(strike).setHeldItemRules(rules))
                .build();
    }

    private static Quantity quantity(double value, Unit unit) {
        return Quantity.newBuilder().setValue(value).setUnit(unit).build();
    }
}
