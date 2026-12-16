package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.GuardReaction;
import dev.kizuna.meridian.technique.server.GuardState;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 守式架住一下以后对来人的还手（{@code Guard.reaction}）：架住就推开或绊倒来人，成架后不久就架住的（瞬格）再给来人硬直。
 *
 * <p>伤害附属在守式真挡住一下、伤害提交完以后调用 {@link #blocked}；这里只记下来，等这一刻末尾再结算，
 * 不在来人自己那一下打击的结算中途挪人、断它的式。只认近身打来的：弹丸挡住了不还手（射手离得远，推不着）。
 * 通用举盾、举兵器挡不走这里。</p>
 *
 * <p>都按守的人这次施放起手冻结的身体加成缩放；被推的一方按体型和站姿，和打击的逼退同一套公式。</p>
 */
public final class TechniqueGuardReactions {
    private static final List<Pending> PENDING = new ArrayList<>();
    private static final List<Consumer<Settled>> LISTENERS = new CopyOnWriteArrayList<>();

    /** 结算了的一次还手：谁架住了谁，推了没有（写了站位就算），瞬格成没成。给测试用。 */
    public record Settled(LivingEntity guarder, LivingEntity attacker, boolean shoved, boolean parried) { }

    private record Pending(LivingEntity guarder, LivingEntity attacker, GuardState state) { }

    private TechniqueGuardReactions() {
        // 只暂存这一刻挡住的几下，刻末清空。
    }

    /** 听每一次还手结算；关掉返回值就不再听。给测试用。 */
    public static TechniqueSettleFeel.Listening listen(Consumer<Settled> listener) {
        // 测试挂上听的人，用完关掉。
        LISTENERS.add(listener);
        return () -> LISTENERS.remove(listener);
    }

    /** 守式真挡住了 source 这一下以后调用；守式没写还手、不是近身打来的就什么也不做。 */
    public static void blocked(LivingEntity guarder, DamageSource source, GuardState state) {
        // 伤害提交里不许再进功法活动：这里只记下，刻末再推人、给硬直。箭、法术这类不是出手的人直接打来的不还。
        if (!state.guard().hasReaction() || !(source.getEntity() instanceof LivingEntity attacker)
                || source.getDirectEntity() != attacker || attacker == guarder) {
            return;
        }
        PENDING.add(new Pending(guarder, attacker, state));
    }

    /** 刻末：把这一刻记下的还手逐个结算；两人有一个已经不在、不在同一个世界的跳过。 */
    public static void flush() {
        // 先取出再清空：结算里若又挡住了一下，记到下一刻。
        if (PENDING.isEmpty()) {
            return;
        }
        List<Pending> due = List.copyOf(PENDING);
        PENDING.clear();
        due.forEach(TechniqueGuardReactions::settle);
    }

    /** 瞬格成不成：守式写了瞬格，而且这一下是在成架后窗口以内架住的。 */
    public static boolean parries(GuardReaction reaction, long heldMillis) {
        // 写了窗口、成架以后不超过窗口就架住才算瞬格；架了多久未知（旧调用）时是 Long.MAX_VALUE，永不成立。
        return reaction.getParryWindowMillis() > 0 && heldMillis <= reaction.getParryWindowMillis();
    }

    private static void settle(Pending pending) {
        // 先给瞬格的硬直再推：推开以后来人照样僵着，顺序不影响距离。
        LivingEntity guarder = pending.guarder();
        LivingEntity attacker = pending.attacker();
        if (!guarder.isAlive() || !attacker.isAlive() || guarder.level() != attacker.level()) {
            return;
        }
        GuardReaction reaction = pending.state().guard().getReaction();
        double scale = pending.state().bodyScale();
        boolean parried = parries(reaction, pending.state().heldMillis());
        if (parried) {
            TechniqueTimingScope.stagger(attacker, reaction.getStaggerMillis(), scale);
            TechniqueSettleFeel.parried(guarder, attacker);
            TechniqueHitFeel.parried(guarder, attacker);
        }
        if (reaction.hasShove()) {
            TechniqueShoveScope.settle(guarder, attacker, reaction.getShove(), scale);
        }
        var settled = new Settled(guarder, attacker, reaction.hasShove(), parried);
        LISTENERS.forEach(listener -> listener.accept(settled));
    }
}
