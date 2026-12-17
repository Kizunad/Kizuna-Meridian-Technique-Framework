package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniqueSettleFeel;
import dev.kizuna.meridian.technique.fabric.world.TechniqueShoveScope;
import dev.kizuna.meridian.technique.fabric.world.TechniqueStaggers;
import dev.kizuna.meridian.technique.fabric.world.TechniqueWorldEffects;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BaseDamageSource;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemCategory;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItemRules;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Shove;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ShoveKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrikeIntent;
import dev.kizuna.meridian.technique.server.TechniqueService.StaggerKind;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static dev.kizuna.meridian.technique.server.CombatTechniqueFixtures.Hit;
import static dev.kizuna.meridian.technique.server.Fixtures.Shape;
import static dev.kizuna.meridian.technique.server.Fixtures.body;
import static dev.kizuna.meridian.technique.server.Fixtures.quantity;
import static dev.kizuna.meridian.technique.server.Fixtures.withProgress;
import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 站位：逼退的距离随施放者身体加成变；拉近停在贴身前；拉开挪的是施放者自己；绊倒只把站不稳的人放倒；
 * 换位两人对调；正式打击执行器打中以后真的推人。
 */
public final class TechniqueShoveGameTest {
    private static final Vec3 ORIGIN = new Vec3(2.5, 1, 1.5);
    private static final double APART = 1.5;
    /** 原版带击退的伤害类型（generic 在 no_knockback 里）。 */
    private static final String KNOCKING_DAMAGE = "minecraft:mob_attack";
    private static final double FAR_APART = 4;
    /** 贴墙时后背离墙面留的缝，小于结算认作挪动的最小距离。 */
    private static final double FLUSH_GAP = 0.01;
    private static final double LANE = 3;
    private static final double PUSH_METERS = 1;
    private static final double PULL_METERS = 6;
    private static final double WEAK = 1;
    private static final double STRONG = 2;
    /** 强的那一下至少推出弱的这么多倍；理论上两倍，留出地面摩擦和碰撞箱取整的余量。 */
    private static final double FARTHER = 1.6;
    /** 推出去至少是基准的这么多；初速度折算按普通地面，留余量。 */
    private static final double MOVED_SHARE = 0.6;
    private static final double TOUCHING = 0.7;
    private static final double LOOSE = 0.3;
    /** 功法库默认拉近留的间隙，和两人半宽之和的折算；余量给碰撞箱推挤和逐刻衰减的尾差。 */
    private static final double PULL_GAP = 0.4;
    private static final double GAP_SLACK = 0.15;
    private static final double HALF = 0.5;
    /** 挪不到这么远算没动。 */
    private static final double STILL = 0.1;
    private static final double WEAK_LEGS = 0.3;
    private static final long DOWN_MILLIS = 1200;
    private static final double BASE_DAMAGE = 1;
    private static final int SETTLE_TICKS = 30;
    /** 铺满结构底层的石头地面，被推的人在地上滑，不在空中飘。 */
    private static final int FLOOR_SIZE = 8;
    /** 测试里谁的腿是伤的；监听只登记一次，按 UUID 查。 */
    private static final Set<UUID> LAME = ConcurrentHashMap.newKeySet();
    private static boolean listening;
    /** 声音落在被挪的人脚下，容这么多格的偏差。 */
    private static final double HEARD_NEAR = 0.3;
    /** 倒地的减速修饰随僵直事件挂上，等两刻再看。 */
    private static final int DOWN_SETTLE_TICKS = 2;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pushGoesFartherForAStrongerCaster(GameTestHelper context) {
        // 两对人并排，同一式逼退，一个施放者身体加成 1、一个 2：后者把人推得远得多。
        Pair weak = pair(context, 0, APART);
        Pair strong = pair(context, LANE, APART);
        Vec3 weakStart = weak.target().position();
        Vec3 strongStart = strong.target().position();
        TechniqueShoveScope.settle(weak.caster(), weak.target(), push(), WEAK);
        TechniqueShoveScope.settle(strong.caster(), strong.target(), push(), STRONG);
        context.runAfterDelay(SETTLE_TICKS, () -> {
            double near = flat(weak.target().position().subtract(weakStart));
            double far = flat(strong.target().position().subtract(strongStart));
            context.assertTrue(near > PUSH_METERS * MOVED_SHARE, "身体加成 1 的逼退几乎没推动：" + near);
            context.assertTrue(far > near * FARTHER, "身体加成翻倍，逼退没跟着变远：" + near + " → " + far);
            context.assertTrue(weak.target().getZ() > weakStart.z, "逼退把人往施放者那边推了");
            finish(context, weak, strong);
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pullStopsShortOfTheCaster(GameTestHelper context) {
        // 隔四格拉近六格：人到跟前就停，不穿进施放者身体，也不越过去。
        Pair pair = pair(context, 0, FAR_APART);
        double before = flat(pair.target().position().subtract(pair.caster().position()));
        TechniqueShoveScope.settle(pair.caster(), pair.target(), pull(), WEAK);
        context.runAfterDelay(SETTLE_TICKS, () -> {
            double after = flat(pair.target().position().subtract(pair.caster().position()));
            context.assertTrue(after < before - PUSH_METERS, "拉近没把人拉过来：" + before + " → " + after);
            context.assertTrue(after > TOUCHING, "拉近拉进了施放者身体里：" + after);
            context.assertTrue(pair.target().getZ() > pair.caster().getZ(), "拉近把人拉过了头");
            finish(context, pair);
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pullAfterAHitStillStopsAtTheGap(GameTestHelper context) {
        // 真打中时原版受伤先给一记击退、把人往上抛；拉近接管位移，照样贴地停在留的间隙外，不冲到施放者跟前。
        Pair pair = pair(context, 0, FAR_APART);
        LivingEntity target = pair.target();
        target.hurtServer(context.getLevel(), context.getLevel().damageSources().mobAttack(pair.caster()),
                (float) BASE_DAMAGE);
        TechniqueShoveScope.settle(pair.caster(), target, pull(), WEAK);
        context.runAfterDelay(SETTLE_TICKS, () -> {
            double after = flat(target.position().subtract(pair.caster().position()));
            double gap = after - (pair.caster().getBbWidth() + target.getBbWidth()) * HALF;
            context.assertTrue(gap > PULL_GAP - GAP_SLACK, "挨了一下再拉近，冲过了留的间隙：" + gap);
            finish(context, pair);
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void retreatMovesTheCasterNotTheTarget(GameTestHelper context) {
        // 拉开：施放者自己往后退，目标原地不动。
        Pair pair = pair(context, 0, APART);
        Vec3 casterStart = pair.caster().position();
        Vec3 targetStart = pair.target().position();
        TechniqueShoveScope.settle(pair.caster(), pair.target(), retreat(), WEAK);
        context.runAfterDelay(SETTLE_TICKS, () -> {
            context.assertTrue(pair.caster().getZ() < casterStart.z - PUSH_METERS * MOVED_SHARE,
                    "拉开没让施放者往后退");
            context.assertTrue(flat(pair.target().position().subtract(targetStart)) < LOOSE, "拉开挪了目标");
            finish(context, pair);
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void tripDownsOnlyATargetWithWeakLegs(GameTestHelper context) {
        // 同一下绊：腿伤过门槛的倒地，两腿好好的只踉跄（受击硬直），不倒。
        listen();
        Pair lame = pair(context, 0, APART);
        Pair sound = pair(context, LANE, APART);
        LAME.add(lame.target().getUUID());
        TechniqueShoveScope.settle(lame.caster(), lame.target(), trip(), WEAK);
        TechniqueShoveScope.settle(sound.caster(), sound.target(), trip(), WEAK);
        TechniqueService service = TechniqueFabric.service();
        context.assertTrue(service.staggerRemainingMillis(lame.target().getUUID(), StaggerKind.DOWN) > 0,
                "腿伤了的人挨绊没倒");
        context.assertTrue(service.staggerRemainingMillis(sound.target().getUUID(), StaggerKind.DOWN) == 0,
                "腿好好的人挨绊也倒了");
        context.assertTrue(service.staggerRemainingMillis(sound.target().getUUID(), StaggerKind.HIT) > 0,
                "腿好好的人挨绊连踉跄都没有");
        LAME.remove(lame.target().getUUID());
        finish(context, lame, sound);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void swapTradesPlaces(GameTestHelper context) {
        // 换位：两人对调。
        Pair pair = pair(context, 0, APART);
        Vec3 casterStart = pair.caster().position();
        Vec3 targetStart = pair.target().position();
        TechniqueShoveScope.settle(pair.caster(), pair.target(), Shove.newBuilder()
                .setKind(ShoveKind.SHOVE_SWAP).build(), WEAK);
        context.assertTrue(flat(pair.caster().position().subtract(targetStart)) < LOOSE, "施放者没换到对方的位置");
        context.assertTrue(flat(pair.target().position().subtract(casterStart)) < LOOSE, "目标没换到施放者的位置");
        finish(context, pair);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void weaponStrikeWithPushShovesTheTarget(GameTestHelper context) {
        // 正式打击执行器：写了逼退的兵器击真打中以后，目标被推开。
        Pair pair = pair(context, 0, APART);
        pair.caster().setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STICK));
        Vec3 start = pair.target().position();
        LivingEntity target = pair.target();
        var effects = new TechniqueWorldEffects(pair.caster(), () -> TechniqueWorldEffects.Policy.MOB,
                candidate -> candidate == target, (striker, source, strike) -> strike.run(), "minecraft");
        effects.strike(intent(push()));
        context.runAfterDelay(SETTLE_TICKS, () -> {
            context.assertTrue(target.getZ() - start.z > PUSH_METERS * MOVED_SHARE, "兵器击打中了却没逼退");
            finish(context, pair);
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pushSoundsItsOwnCueWhereTheTargetStood(GameTestHelper context) {
        // 逼退真推动了人：在被推的人脚下响「逼退」那一声，只响一声。
        Pair pair = pair(context, 0, APART);
        Vec3 stood = pair.target().position();
        List<Cue> heard = heard(() -> TechniqueShoveScope.settle(pair.caster(), pair.target(), push(), WEAK));
        assertHeardOnce(context, heard, "push", stood);
        finish(context, pair);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pullSoundsItsOwnCueWhereTheTargetStood(GameTestHelper context) {
        // 拉近真拽动了人：在被拽的人脚下响「拉近」那一声。
        Pair pair = pair(context, 0, FAR_APART);
        Vec3 stood = pair.target().position();
        List<Cue> heard = heard(() -> TechniqueShoveScope.settle(pair.caster(), pair.target(), pull(), WEAK));
        assertHeardOnce(context, heard, "pull", stood);
        finish(context, pair);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void retreatSoundsItsOwnCueWhereTheCasterStood(GameTestHelper context) {
        // 拉开挪的是施放者：在施放者脚下响「拉开」那一声。
        Pair pair = pair(context, 0, APART);
        Vec3 stood = pair.caster().position();
        List<Cue> heard = heard(() -> TechniqueShoveScope.settle(pair.caster(), pair.target(), retreat(), WEAK));
        assertHeardOnce(context, heard, "retreat", stood);
        finish(context, pair);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pushIntoAWallMovesNobodyAndStaysSilent(GameTestHelper context) {
        // 背后贴墙推不动：人没挪就不扬土、不出声。目标挪到后背紧挨墙面，一点余地都不留。
        Pair pair = pair(context, 0, APART);
        BlockPos behind = BlockPos.containing(pair.target().position()).south();
        context.getLevel().setBlockAndUpdate(behind, Blocks.STONE.defaultBlockState());
        context.getLevel().setBlockAndUpdate(behind.above(), Blocks.STONE.defaultBlockState());
        // 按碰撞箱的实际南沿贴墙，不按 getBbWidth 推算：两者对不上时目标会离墙多出一截、真被推动。
        Vec3 at = pair.target().position();
        double gap = behind.getZ() - FLUSH_GAP - pair.target().getBoundingBox().maxZ;
        pair.target().snapTo(at.x, at.y, at.z + gap, 0, 0);
        AABB box = pair.target().getBoundingBox();
        List<Cue> heard = heard(() -> TechniqueShoveScope.settle(pair.caster(), pair.target(), push(), WEAK));
        context.assertTrue(heard.isEmpty(), "贴墙没推动也出了声：" + heard + "，碰撞箱 " + box + "，墙面 z=" + behind.getZ());
        finish(context, pair);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void plainStrikeIsKnockedBackByVanilla(GameTestHelper context) {
        // 对照：同样一下不写站位，目标照原版受击被推开，证明这种伤害类型本来带击退。
        // 原版通用伤害（generic）在 no_knockback 里、本来就不击退，这两条换成生物近战（mob_attack）。
        // 单独一条用例、场上只打这一下，不和写了站位的那一下挤在同一刻。
        Pair plain = pair(context, 0, APART);
        Vec3 start = plain.target().position();
        float health = plain.target().getHealth();
        EffectIntent unshoved = knocking(intent(retreat()));
        strike(plain, unshoved.toBuilder().setWeaponStrike(unshoved.getWeaponStrike().toBuilder()
                .setStrike(unshoved.getWeaponStrike().getStrike().toBuilder().clearShove())).build());
        // 打完这一刻的速度进日志：没推动时看是没挨打、没给速度，还是给了速度没走。
        System.out.println("[twist] 不写站位打完速度 " + plain.target().getDeltaMovement());
        context.assertTrue(plain.target().getHealth() < health, "不写站位的那一下没打中目标");
        context.runAfterDelay(SETTLE_TICKS, () -> {
            double knocked = flat(plain.target().position().subtract(start));
            context.assertTrue(knocked > STILL, "不写站位的那一下也没被原版击退，测不出差别：" + knocked);
            finish(context, plain);
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void shovingStrikeTakesOverFromVanillaKnockback(GameTestHelper context) {
        // 伤害类型换成原版生物近战（不在 no_knockback，对照见上一条）：写了拉开的那一下只挪施放者，
        // 目标确实挨了打，却不被原版受击击退推走。
        Pair shoving = pair(context, 0, APART);
        Vec3 start = shoving.target().position();
        float health = shoving.target().getHealth();
        strike(shoving, knocking(intent(retreat())));
        System.out.println("[twist] 写了站位打完速度 " + shoving.target().getDeltaMovement());
        context.assertTrue(shoving.target().getHealth() < health, "写了站位的那一下没打中目标");
        context.runAfterDelay(SETTLE_TICKS, () -> {
            double held = flat(shoving.target().position().subtract(start));
            context.assertTrue(held < STILL, "写了站位的那一下目标还被原版击退推了 " + held + " 格");
            finish(context, shoving);
        });
    }

    private static void strike(Pair pair, EffectIntent intent) {
        // 正式打击执行器，拿木棍打这一对里的目标。
        pair.caster().setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STICK));
        LivingEntity target = pair.target();
        var effects = new TechniqueWorldEffects(pair.caster(), () -> TechniqueWorldEffects.Policy.MOB,
                candidate -> candidate == target, (striker, source, strike) -> strike.run(), "minecraft");
        effects.strike(intent);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void swapSoundsOnceBetweenTheTwoSpots(GameTestHelper context) {
        // 换位换成了：两地中间响一声「换位」。
        Pair pair = pair(context, 0, APART);
        Vec3 middle = pair.caster().position().add(pair.target().position()).scale(HALF);
        List<Cue> heard = heard(() -> TechniqueShoveScope.settle(pair.caster(), pair.target(),
                Shove.newBuilder().setKind(ShoveKind.SHOVE_SWAP).build(), WEAK));
        assertHeardOnce(context, heard, "swap", middle);
        finish(context, pair);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void downedMobStopsCastingStrikingAndSlowsDown(GameTestHelper context) {
        // 被绊倒在地的生物：起式被拦（僵直中）、原版近战打不出、移速降下来；同样站着的那个照常能打。
        listen();
        Pair lame = pair(context, 0, APART);
        Pair upright = pair(context, LANE, APART);
        double speed = lame.target().getAttributeValue(Attributes.MOVEMENT_SPEED);
        LAME.add(lame.target().getUUID());
        TechniqueShoveScope.settle(lame.caster(), lame.target(), trip(), WEAK);
        LAME.remove(lame.target().getUUID());
        Mob downed = lame.target();
        context.runAfterDelay(DOWN_SETTLE_TICKS, () -> {
            context.assertTrue(TechniqueStaggers.downed(downed), "绊倒了却没挂倒地减速");
            context.assertTrue(TechniqueFabric.service().staggerRemainingMillis(downed.getUUID()) > 0,
                    "倒地了起式还不拦（僵直中）");
            context.assertTrue(downed.getAttributeValue(Attributes.MOVEMENT_SPEED) < speed, "倒地了移速没降");
            context.assertTrue(!downed.doHurtTarget(context.getLevel(), lame.caster()), "倒地了原版近战还出手");
            context.assertTrue(upright.target().doHurtTarget(context.getLevel(), upright.caster()),
                    "站着的生物原版近战也打不出，测不出倒地的差别");
            finish(context, lame, upright);
        });
    }

    /** 一声结算音：事件名和响的位置。 */
    private record Cue(String name, Vec3 at) { }

    private static List<Cue> heard(Runnable settle) {
        // 只在这一次结算期间听。
        List<Cue> heard = new CopyOnWriteArrayList<>();
        try (TechniqueSettleFeel.Listening listening =
                     TechniqueSettleFeel.listen((name, at) -> heard.add(new Cue(name, at)))) {
            settle.run();
        }
        return heard;
    }

    private static void assertHeardOnce(GameTestHelper context, List<Cue> heard, String name, Vec3 near) {
        // 正好一声、是这种站位的、响在该响的地方。
        context.assertTrue(heard.size() == 1, "该只响一声「" + name + "」，实际：" + heard);
        context.assertTrue(heard.getFirst().name().equals(name), "响错了声：" + heard);
        context.assertTrue(flat(heard.getFirst().at().subtract(near)) < HEARD_NEAR, "声音没响在该响的地方：" + heard);
    }

    private static Shove push() {
        return Shove.newBuilder().setKind(ShoveKind.SHOVE_PUSH)
                .setDistance(quantity(PUSH_METERS, Unit.METER)).build();
    }

    private static Shove pull() {
        return Shove.newBuilder().setKind(ShoveKind.SHOVE_PULL)
                .setDistance(quantity(PULL_METERS, Unit.METER)).build();
    }

    private static Shove retreat() {
        return Shove.newBuilder().setKind(ShoveKind.SHOVE_RETREAT)
                .setDistance(quantity(PUSH_METERS, Unit.METER)).build();
    }

    private static Shove trip() {
        return Shove.newBuilder().setKind(ShoveKind.SHOVE_TRIP).setDownMillis(DOWN_MILLIS).build();
    }

    private static void listen() {
        // 只登记一次；名单外的身体不报，按两腿完好算。
        if (!listening) {
            listening = true;
            TechniqueShoveScope.LEG_CAPABILITY.register(entity -> LAME.contains(entity.getUUID())
                    ? OptionalDouble.of(WEAK_LEGS) : OptionalDouble.empty());
        }
    }

    private static Pair pair(GameTestHelper context, double east, double apart) {
        // 卫道士朝南站，目标在它南边；目标绑一个内存身体，才能挨硬直和倒地。
        floor(context);
        Mob caster = stand(context, EntityTypes.VINDICATOR, east, 0);
        Mob target = stand(context, EntityTypes.VINDICATOR, east, apart);
        TechniqueGameTestHost.bind(target.getUUID(),
                new MemoryHost(withProgress(body(Shape.TENDRIL), TechniqueState.empty())));
        return new Pair(caster, target);
    }

    private static void floor(GameTestHelper context) {
        // 结构底层铺石头；重复铺不影响。
        for (int x = 0; x < FLOOR_SIZE; x++) {
            for (int z = 0; z < FLOOR_SIZE; z++) {
                context.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
            }
        }
    }

    private static Mob stand(GameTestHelper context, EntityType<? extends Mob> type, double east, double south) {
        // 不自己走动的 NPC，朝南平视。不设 NoAi：NoAi 的生物不按速度移动，逼退就推不动。
        Mob mob = context.spawnWithNoFreeWill(type, BlockPos.containing(ORIGIN));
        Vec3 at = context.absoluteVec(ORIGIN).add(east, 0, south);
        mob.snapTo(at.x, at.y, at.z, 0, 0);
        mob.setDeltaMovement(Vec3.ZERO);
        // 刚生成的这一刻还没落地判定；人就站在石板上，按站稳算，免得按腾空折算挪动。
        mob.setOnGround(true /* onGround */);
        return mob;
    }

    private static double flat(Vec3 delta) {
        // 水平距离。
        return Math.sqrt(delta.x * delta.x + delta.z * delta.z);
    }

    private static EffectIntent knocking(EffectIntent intent) {
        // 同一下改用原版带击退的伤害类型：生物近战。
        var strike = intent.getWeaponStrike().getStrike().toBuilder()
                .setMainHandDamageTypeId(KNOCKING_DAMAGE)
                .setOffHandDamageTypeId(KNOCKING_DAMAGE);
        return intent.toBuilder().setWeaponStrike(intent.getWeaponStrike().toBuilder().setStrike(strike)).build();
    }

    private static EffectIntent intent(Shove shove) {
        // 单体一下，固定伤害、不击退，伤害类型用无视护甲的原版通用伤害。
        WeaponStrike strike = CombatTechniqueFixtures.strike(Hit.INTERMEDIATE).toBuilder()
                .setMultiplier(quantity(1, Unit.RATIO))
                .setTwoHandMultiplier(quantity(1, Unit.RATIO))
                .setCanTwoHand(false /* canTwoHand */)
                .setBreakShield(false /* breakShield */)
                .setShieldCooldownMillis(0)
                .setShieldBreakMillis(0)
                .setKnockback(quantity(0, Unit.RATIO))
                .setMainHandDamageTypeId("minecraft:generic")
                .setOffHandDamageTypeId("minecraft:generic")
                .setShove(shove)
                .build();
        HeldItemRules rules = HeldItemRules.newBuilder()
                .addCategories(HeldItemCategory.newBuilder()
                        .setId("any")
                        .setBaseDamageSource(BaseDamageSource.FIXED_DAMAGE)
                        .setBaseDamage(quantity(BASE_DAMAGE, Unit.DAMAGE_POINT))
                        .setInjuryKind(InjuryKind.BLUNT))
                .build();
        return EffectIntent.newBuilder()
                .setCastId(UUID.randomUUID().toString())
                .setEffectId("shove")
                .setSelectedHand(Hand.MAIN_HAND)
                .setWeaponStrike(WeaponStrikeIntent.newBuilder().setStrike(strike).setHeldItemRules(rules))
                .build();
    }

    private static void finish(GameTestHelper context, Pair... pairs) {
        // 先走卸载路径再撤销宿主认领。
        for (Pair pair : pairs) {
            pair.target().discard();
            pair.caster().discard();
            TechniqueGameTestHost.unbind(pair.target().getUUID());
        }
        context.succeed();
    }

    private record Pair(Mob caster, Mob target) { }
}
