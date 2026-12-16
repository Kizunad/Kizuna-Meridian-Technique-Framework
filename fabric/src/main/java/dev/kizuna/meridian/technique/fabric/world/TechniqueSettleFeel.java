package dev.kizuna.meridian.technique.fabric.world;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * 站位和加重结算了以后，在世界里留一点看得见、听得见的痕迹：
 * 逼退、拉近、拉开在挪动的人脚下扬一小撮土、响一声；换位在两人原来站的地方各起一圈烟、响一声；
 * 加重在挨打的人身上响一声比普通命中闷一档的重击；截击在挨截的人身上响一声短促的磕碰；
 * 瞬格（守式在成架后很短的窗口里架住）在架住的人身前响一声清亮的兵刃相格，再起一小圈火星。
 *
 * <p>土和烟是人脚下真扬起来的东西，附近的人都看得到，不算只给出招者看的格斗特效（{@link FightVfx}）。
 * 声音各有自己的事件（meridian_technique:settle.*），文件在公共音效池 settle 一组，不借别的事件的声音。</p>
 */
public final class TechniqueSettleFeel {
    /** 脚下扬土：颗数、往四周散多远、往上多少。 */
    private static final int DUST_COUNT = 10;
    private static final double DUST_SPREAD = 0.25;
    private static final double DUST_RISE = 0.05;
    private static final double DUST_SPEED = 0.08;
    /** 换位的一圈烟：几颗、半径多大、离地多高。 */
    private static final int RING_COUNT = 14;
    private static final double RING_RADIUS = 0.55;
    private static final double RING_HEIGHT = 0.1;
    private static final double RING_SPEED = 0.02;
    /** 瞬格的火星：几颗、往四周散多远、离地多高（约在胸口）。 */
    private static final int SPARK_COUNT = 12;
    private static final double SPARK_SPREAD = 0.2;
    private static final double SPARK_HEIGHT = 1.2;
    private static final double SPARK_REACH = 0.5;
    private static final double SPARK_SPEED = 0.15;
    private static final float VOLUME = 0.8f;
    private static final float PUNISH_VOLUME = 1;
    private static final float PITCH = 1;
    private static final List<BiConsumer<String, Vec3>> LISTENERS = new CopyOnWriteArrayList<>();

    /** 正在听的那一路；关掉就不再听，关的时候不抛异常。 */
    @FunctionalInterface
    public interface Listening extends AutoCloseable {
        @Override
        void close();
    }

    /** 站位挪了人的三种：谁被挪、响哪一声。 */
    public enum Shift { PUSH, PULL, RETREAT }

    private TechniqueSettleFeel() {
        // 只把已经结算的事放进世界，不保存状态。
    }

    /** 听每一声结算音：事件名（push、pull、retreat、swap、punish、intercept、parry）和响的位置；关掉返回值就不再听。给测试用。 */
    public static Listening listen(BiConsumer<String, Vec3> listener) {
        LISTENERS.add(listener);
        return () -> LISTENERS.remove(listener);
    }

    /** 逼退、拉近、拉开真挪动了 moved 以后：脚下扬土、响这种站位自己的一声。声音类别跟出手的人。 */
    public static void shifted(LivingEntity caster, LivingEntity moved, Shift shift) {
        if (!(moved.level() instanceof ServerLevel level)) {
            return;
        }
        dust(level, moved);
        String name = switch (shift) {
            case PUSH -> "push";
            case PULL -> "pull";
            case RETREAT -> "retreat";
        };
        play(level, caster, moved.position(), name, VOLUME);
    }

    /** 换位换成了以后：两人原来站的地方各起一圈烟，两地中间响一声。 */
    public static void swapped(LivingEntity caster, Vec3 casterWas, Vec3 targetWas) {
        if (!(caster.level() instanceof ServerLevel level)) {
            return;
        }
        ring(level, casterWas);
        ring(level, targetWas);
        play(level, caster, casterWas.add(targetWas).scale(0.5), "swap", VOLUME);
    }

    /** 加重的一下真打掉了血：挨打的人身上响一声闷重的。声音类别跟出手的人。 */
    public static void punished(LivingEntity attacker, LivingEntity target) {
        if (target.level() instanceof ServerLevel level) {
            play(level, attacker, target.position(), "punish", PUNISH_VOLUME);
        }
    }

    /** 截击断掉了对方那一式：挨截的人身上响一声短促的磕碰。结算处拿不到出手的人，声音类别跟挨截的人。 */
    public static void intercepted(LivingEntity target) {
        // 只在服务端世界里响；客户端那边由命中提示标截击。
        if (target.level() instanceof ServerLevel level) {
            play(level, target, target.position(), "intercept", VOLUME);
        }
    }

    /** 瞬格成了：架住的人朝来人那一面起一小圈火星、响一声兵刃相格。附近的人都看得见、听得见。 */
    public static void parried(LivingEntity guarder, LivingEntity attacker) {
        // 火星落在守方身前、朝来人那一面的胸口高处；两人重叠时就落在守方身上。
        if (!(guarder.level() instanceof ServerLevel level)) {
            return;
        }
        Vec3 toward = attacker.position().subtract(guarder.position()).multiply(1, 0, 1);
        Vec3 front = toward.lengthSqr() == 0 ? Vec3.ZERO : toward.normalize().scale(SPARK_REACH);
        Vec3 at = guarder.position().add(front).add(0, SPARK_HEIGHT, 0);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, at.x, at.y, at.z, SPARK_COUNT,
                SPARK_SPREAD, SPARK_SPREAD, SPARK_SPREAD, SPARK_SPEED);
        play(level, guarder, at, "parry", PUNISH_VOLUME);
    }

    private static void dust(ServerLevel level, LivingEntity moved) {
        // 土的颜色取脚下那一块；脚下是空气、液体这类画不出碎屑的就不扬土，只响声音。
        BlockPos below = moved.getOnPos();
        BlockState ground = level.getBlockState(below);
        if (ground.isAir() || ground.getRenderShape() == RenderShape.INVISIBLE) {
            return;
        }
        var particle = new BlockParticleOption(ParticleTypes.BLOCK, ground);
        level.sendParticles(particle, moved.getX(), moved.getY() + DUST_RISE, moved.getZ(), DUST_COUNT,
                DUST_SPREAD, 0, DUST_SPREAD, DUST_SPEED);
    }

    private static void ring(ServerLevel level, Vec3 at) {
        // 一圈均匀分布的烟，每颗几乎不动，一会儿就散。
        for (int index = 0; index < RING_COUNT; index++) {
            double angle = 2 * Math.PI * index / RING_COUNT;
            level.sendParticles(ParticleTypes.POOF, at.x + Math.cos(angle) * RING_RADIUS, at.y + RING_HEIGHT,
                    at.z + Math.sin(angle) * RING_RADIUS, 1, 0, 0, 0, RING_SPEED);
        }
    }

    private static void play(ServerLevel level, LivingEntity caster, Vec3 at, String name, float volume) {
        // 资源包里登记了这几个事件，客户端按 ID 找到池里的文件；服务端不另注册，内联下发。
        Identifier id = Identifier.fromNamespaceAndPath("meridian_technique", "settle." + name);
        Holder<SoundEvent> event = Holder.direct(SoundEvent.createVariableRangeEvent(id));
        LISTENERS.forEach(listener -> listener.accept(name, at));
        level.playSeededSound(null /* except */, at.x, at.y, at.z, event, TechniqueSounds.source(caster), volume,
                PITCH, level.getRandom().nextLong());
    }
}
