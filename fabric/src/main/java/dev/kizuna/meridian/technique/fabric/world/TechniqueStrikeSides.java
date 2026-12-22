package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;

/**
 * 这一击实际的判定：距离加上选定手上兵器的长度，扇区偏向动作挥过去的那一侧。
 * 目录里的 {@code facing_offset} 按右手持兵器写。动画仓对惯用左手的人把整段剪辑左右镜像，扇区跟着翻；
 * 写了 {@code mirror_by_hand} 的式，副手剪辑本身就是主手的镜像，副手出招再翻一次。
 * 打击执行器和预判对方出招的一方都从这里取，不各自换算。
 */
public final class TechniqueStrikeSides {
    private TechniqueStrikeSides() {
        // 纯换算，不留状态。
    }

    /** 施放者用这只手打出这一击时的判定。 */
    public static WeaponStrike resolve(WeaponStrike strike, LivingEntity actor, InteractionHand hand) {
        WeaponStrike extended = TechniqueWeaponLengths.extend(strike, actor.getItemInHand(hand));
        double offset = strike.getFacingOffset().getValue();
        boolean flipped = actor.getMainArm() == HumanoidArm.LEFT;
        if (strike.getMirrorByHand() && hand == InteractionHand.OFF_HAND) {
            flipped = !flipped;
        }
        if (!flipped || offset == 0) {
            return extended;
        }
        return extended.toBuilder()
                .setFacingOffset(strike.getFacingOffset().toBuilder().setValue(-offset))
                .build();
    }
}
