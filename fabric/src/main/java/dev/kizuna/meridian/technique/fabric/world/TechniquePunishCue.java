package dev.kizuna.meridian.technique.fabric.world;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;

/**
 * 加重那一声：一下伤害里只响一次。
 *
 * <p>走原版受伤入口的由命中提示响；有身体的人挨直接伤害（透劲的拳脚、泼金这类）不经那里，命中提示听不到，
 * 由扣血外面的时机、接续两层在这一下收尾时补响。响之前时机、接续两层都要认领，谁先认领谁响，另一处不再响；
 * 整下被盾接住、没掉血的，命中提示那边先认领掉，收尾时也不补。</p>
 */
final class TechniquePunishCue {
    private TechniquePunishCue() {
        // 只放静态入口；认领记在时机、接续两层各自的作用域里。
    }

    /** 这一下是加重、真打中了：时机、接续两层都还没认领过才响。 */
    static void ring(LivingEntity attacker, LivingEntity target, DamageSource source) {
        // 两层都要认领（不短路），免得另一层收尾时再补一声。
        boolean timing = TechniqueTimingScope.claimPunishCue(target, source);
        boolean exploit = TechniqueExploitScope.claimPunishCue(target, source);
        if (timing && exploit) {
            TechniqueSettleFeel.punished(attacker, target);
        }
    }

    /** 这一下没掉血：两层都认领掉，收尾时不补。 */
    static void silence(LivingEntity target, DamageSource source) {
        // 只认领，不响。
        TechniqueTimingScope.claimPunishCue(target, source);
        TechniqueExploitScope.claimPunishCue(target, source);
    }

    /** 扣血那一层收尾：真扣了血、是加重，命中提示没响过（直接路）就补上；出手的人认法和命中提示同一套。 */
    static void fallback(LivingEntity target, DamageSource source) {
        // 来源里认不出出手的人（无主、爆炸、打自己）的不补，和命中提示不响的情形一致。
        if (source.getEntity() instanceof LivingEntity attacker && attacker != target
                && TechniqueHitFeel.struck(source, attacker)) {
            ring(attacker, target, source);
        }
    }
}
