package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.server.TechniquePractice;
import dev.kizuna.meridian.technique.server.TechniqueService.CastObserved;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * 纯步法的有效闪避：敌方已经起手的一击落下时，原本会打中某人起步前的位置，而他已经不在那里。
 * 宿主推步之前登记起点；兵器、拳脚执行器在每一击选完目标后核对，裁定为事实交回功法服务。
 * 起手与起步都按服务器刻记在内存里，最多留两秒；关服清空。
 */
public final class TechniqueDodges {
    /** 起步后这么多刻内落下的打击才算这一步躲开的。 */
    private static final int WINDOW_TICKS = 40;
    /** 起手记录留得比最长的一式久一些，过期就丢。 */
    private static final int CAST_MEMORY_TICKS = 600;
    private static final Map<UUID, Step> steps = new HashMap<>();
    private static final Map<String, Integer> castStarts = new HashMap<>();

    private TechniqueDodges() {
        // 只按实体身份记最近一步，按施放号记起手刻。
    }

    private record Step(String castId, Vec3 origin, int tick, ResourceKey<Level> dimension) {
    }

    public static void castObserved(MinecraftServer server, CastObserved event) {
        // 受理的新起手才记，重放的回执沿用第一次的刻。
        var outcome = event.outcome();
        if (!outcome.hasBinding() || outcome.getReplayed()) {
            return;
        }
        int now = server.getTickCount();
        castStarts.values().removeIf(tick -> now - tick > CAST_MEMORY_TICKS);
        castStarts.putIfAbsent(outcome.getCastId(), now);
    }

    public static void stepped(LivingEntity actor, EffectIntent effect) {
        // 只登记开放练级的纯步法；同一人只留最近一步。
        if (!effect.hasTechnique() || !(actor.level() instanceof ServerLevel level)) {
            return;
        }
        var definition = TechniqueFabric.service().registry().find(effect.getTechnique());
        if (definition.isEmpty() || TechniquePractice.kind(definition.get()) != TechniquePractice.Kind.STEP) {
            return;
        }
        int now = level.getServer().getTickCount();
        steps.put(actor.getUUID(), new Step(effect.getCastId(), actor.position(), now, level.dimension()));
    }

    /**
     * 一击选完目标后调用。
     *
     * @param attacker  出这一击的人
     * @param effect    这一击的意图，用施放号查他是哪一刻起手的
     * @param hostile   出击者宿主的敌我谓词，闪避者必须是他的合法敌手
     * @param wouldHit  某人若站在给定位置，这一击会不会选上他；须与这一击选人同一套规则
     * @param reached   这一击此刻实际够得着的人；还在其中的不算躲开
     */
    public static void resolve(LivingEntity attacker, EffectIntent effect, Predicate<LivingEntity> hostile,
                               BiPredicate<LivingEntity, Vec3> wouldHit, Collection<LivingEntity> reached) {
        // 起步不早于对方这次起手、落在两秒窗口内；站在起点会被这一击选上，站在现位不会。
        if (steps.isEmpty() || !(attacker.level() instanceof ServerLevel level)) {
            return;
        }
        int now = level.getServer().getTickCount();
        steps.values().removeIf(step -> now - step.tick() > WINDOW_TICKS);
        Integer castStart = castStarts.get(effect.getCastId());
        if (castStart == null) {
            return;
        }
        for (var entry : List.copyOf(steps.entrySet())) {
            Step step = entry.getValue();
            if (entry.getKey().equals(attacker.getUUID()) || step.dimension() != level.dimension()
                    || step.tick() < castStart) {
                continue;
            }
            if (level.getEntity(entry.getKey()) instanceof LivingEntity evader && evader.isAlive()
                    && hostile.test(evader) && evaded(evader, step.origin(), wouldHit, reached)) {
                var fact = new TechniquePractice.Observation(evader.getUUID(), step.castId(), attacker.getUUID(),
                        TechniquePractice.Fact.STEP_EVADED);
                TechniqueFabric.service().recordPractice(fact);
            }
        }
    }

    static boolean evaded(LivingEntity evader, Vec3 origin, BiPredicate<LivingEntity, Vec3> wouldHit,
                          Collection<LivingEntity> reached) {
        // 起点处会被这一击选上，现位不会，而且这一击确实没打到他；原地不动、换了位置仍在打击里的都不算。
        return !reached.contains(evader) && wouldHit.test(evader, origin) && !wouldHit.test(evader, evader.position());
    }

    public static void clear() {
        // 关服时清空，下次开服不认上一局的起手和起步。
        steps.clear();
        castStarts.clear();
    }
}
