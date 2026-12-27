package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryRoute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;

import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 毒死算谁的：下毒的人走开以后毒发身亡，记在下毒的人头上，也惹来仇恨；下毒的人先死了就是无主，不抛异常；
 * 后下毒的顶掉先下毒的，解了就忘，存档读回还在；毒发不打断静养，慢毒打不死人、不记主。
 */
public final class TechniqueDotOwnerGameTest {
    private static final String POISON = "meridian_technique:poison";
    private static final String SLOW_POISON = "meridian_technique:slow_poison";
    private static final String INTERNAL = "meridian_technique:internal_injury";
    private static final String OWNED_DEATH = "death.attack.meridian_technique.poison.by";
    private static final String UNOWNED_DEATH = "death.attack.meridian_technique.poison";
    /** 只够挨一笔毒。 */
    private static final float ONE_PULSE_HP = 0.4f;
    private static final int PULSE_WAIT_TICKS = 25;
    private static final double WALKED_AWAY = 24;
    private static final long MILLIS_PER_TICK = 50;
    /** 死亡回调里的来源和当时的死亡文案键，按死者记；测试并行跑，各查各的。 */
    private static final Map<UUID, Death> DEATHS = new ConcurrentHashMap<>();

    private record Death(DamageSource source, String messageKey) { }

    static {
        // 只登记一次，全部用例共用；别的测试里死的生物也会进来，不碍事。
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (source.getLocalizedDeathMessage(entity).getContents() instanceof TranslatableContents message) {
                DEATHS.put(entity.getUUID(), new Death(source, message.getKey()));
            }
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void deathByPoisonCountsForThePoisonerWhoWalkedAway(GameTestHelper context) {
        // 玩家下毒后走远：尸壳毒发身亡，来源、击杀归属都是玩家，没有直接来源；死讯点名下毒的人。
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        Mob target = husk(context);
        poison(player, target);
        target.setHealth(ONE_PULSE_HP);
        player.snapTo(player.getX(), player.getY() + WALKED_AWAY, player.getZ());
        context.runAfterDelay(PULSE_WAIT_TICKS, () -> {
            Death death = death(context, target);
            context.assertTrue(death.source().getEntity() == player, "毒死没算在下毒的人头上：" + death.source());
            context.assertTrue(death.source().getDirectEntity() == null, "毒发不该算近身打中");
            context.assertTrue(target.getKillCredit() == player, "击杀归属不是下毒的人：" + target.getKillCredit());
            context.assertTrue(target.getLastHurtByMob() == player, "毒发没惹来仇恨");
            context.assertTrue(OWNED_DEATH.equals(death.messageKey()), "死讯没点名下毒的人：" + death.messageKey());
            context.succeed();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void deathByPoisonIsNobodysAfterThePoisonerDied(GameTestHelper context) {
        // 下毒的先死，中毒的后死：照旧无主，照样毒死，不抛异常。
        Mob poisoner = husk(context);
        Mob target = husk(context);
        poison(poisoner, target);
        target.setHealth(ONE_PULSE_HP);
        poisoner.kill(context.getLevel());
        context.assertTrue(!poisoner.isAlive(), "下毒的人没死");
        context.runAfterDelay(PULSE_WAIT_TICKS, () -> {
            Death death = death(context, target);
            context.assertTrue(death.source().getEntity() == null, "死人还在认领：" + death.source());
            context.assertTrue(UNOWNED_DEATH.equals(death.messageKey()), "无主的死讯不对：" + death.messageKey());
            context.succeed();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void theLastPoisonerOwnsItUntilItIsCured(GameTestHelper context) {
        // 后下手的顶掉先下手的；没说是谁的一层叠上来不改主；存档读回还在；解药一解就忘。
        Mob first = husk(context);
        Mob second = husk(context);
        Mob target = husk(context);
        poison(first, target);
        expectOwner(context, target, Optional.of(first.getUUID()));
        poison(second, target);
        TechniqueAfflictions.apply(target, status(POISON), 1);
        expectOwner(context, target, Optional.of(second.getUUID()));
        expectOwner(context, reloaded(context, target), Optional.of(second.getUUID()));
        TechniqueAfflictions.cure(target, new ItemStack(Items.MILK_BUCKET));
        context.assertTrue(!target.hasEffect(effect(POISON)), "解药没解掉中毒");
        expectOwner(context, target, Optional.empty());
        TechniqueAfflictions.apply(target, status(POISON), 1);
        expectOwner(context, target, Optional.empty());
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void poisonPulsesDoNotRestartRestAndSlowPoisonHasNoOwner(GameTestHelper context) {
        // 带着内伤中了毒：毒发一笔之后，静养仍从挂上内伤那一刻算；慢毒是同一个人下的也不记主。
        Mob poisoner = husk(context);
        Mob target = husk(context);
        TechniqueAfflictions.apply(target, status(INTERNAL), 1);
        long hurtAt = context.getLevel().getGameTime();
        poison(poisoner, target);
        TechniqueAfflictions.strike(new TechniqueAfflictions.Hit(poisoner, target, List.of(status(SLOW_POISON)), 1));
        context.assertTrue(TechniqueDotOwners.owner(target, SLOW_POISON).isEmpty(), "慢毒不该记主");
        float before = target.getHealth();
        context.runAfterDelay(PULSE_WAIT_TICKS, () -> {
            context.assertTrue(target.getHealth() < before, "毒没有发作");
            var benefit = TechniqueStatusBenefits.get(INTERNAL).benefit();
            long rest = benefit.getCondition().getLingering().getRestMillisPerTier() / MILLIS_PER_TICK;
            TechniqueLingering.settle(target, benefit, hurtAt + rest);
            context.assertTrue(TechniqueLingering.tier(target, INTERNAL, InjuryRoute.INJURY_ROUTE_MERIDIAN) == 0,
                    "毒发把静养打断了");
            context.succeed();
        });
    }

    private static void poison(LivingEntity poisoner, LivingEntity target) {
        // 和打击执行器同一个入口：打进伤害以后调 strike。
        TechniqueAfflictions.strike(new TechniqueAfflictions.Hit(poisoner, target, List.of(status(POISON)), 1));
    }

    private static Death death(GameTestHelper context, LivingEntity target) {
        // 等过一次毒发，人必须已经死了，死亡回调也来过。
        Death death = DEATHS.remove(target.getUUID());
        context.assertTrue(!target.isAlive() && death != null, "没有毒发身亡，还剩 " + target.getHealth());
        return death;
    }

    private static void expectOwner(GameTestHelper context, LivingEntity target, Optional<UUID> expected) {
        // 读公开入口。
        Optional<UUID> actual = TechniqueDotOwners.owner(target, POISON);
        context.assertTrue(actual.equals(expected), "中毒记的主应为 " + expected + "，实为 " + actual);
    }

    private static LivingEntity reloaded(GameTestHelper context, LivingEntity saved) {
        // 存成标签再读进一个新实体，和区块卸载再载入走同一套读写；新实体不进世界。
        var access = context.getLevel().registryAccess();
        var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, access);
        saved.saveWithoutId(output);
        var loaded = EntityTypes.HUSK.create(context.getLevel(), EntitySpawnReason.LOAD);
        loaded.load(TagValueInput.create(ProblemReporter.DISCARDING, access, output.buildResult()));
        return loaded;
    }

    private static Mob husk(GameTestHelper context) {
        // 不动的尸壳：白天不着火，也没绑身体。
        Mob husk = context.spawnWithNoFreeWill(EntityTypes.HUSK, new BlockPos(1, 1, 1));
        husk.setNoAi(true /* noAi */);
        return husk;
    }

    private static Holder<MobEffect> effect(String id) {
        return TechniqueStatusBenefits.get(id).effect();
    }

    private static TargetStatus status(String id) {
        return TargetStatus.newBuilder().setStatusId(id).build();
    }
}
