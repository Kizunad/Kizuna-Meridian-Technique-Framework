package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.longbody.BodyPose;
import java.util.Optional;
import net.minecraft.world.damagesource.DamageSource;

/**
 * 身子比自己的碰撞箱长得多的生物实现它，比如三百格长的地螭：实体的位置和大箱只管头，身子在哪由它说。
 * 找目标、量距离、准星和弹丸都会照身子来，见 {@link LongBodies}；打中哪一节就伤哪一节的部位。
 */
public interface LongBodied extends PartHitTarget {
    /** 这一刻整条身子的位置；同一刻里问多少次都该是同一份。 */
    BodyPose longBody();

    /** 上一刻整条身子的位置，站在背上的人照两刻之差跟着走；不会动的身子不用管。 */
    default BodyPose longBodyBefore() {
        return longBody();
    }

    /** 每节的部位名就是瞄准组名。 */
    @Override
    default Optional<String> hitGroup(DamageSource source) {
        return LongBodies.struck(this, source).map(BodyPose.Touch::part);
    }
}
