package dev.kizuna.meridian.technique.fabric.world;

import net.fabricmc.fabric.api.item.v1.DefaultItemComponentEvents;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.AttackRange;

/**
 * 平砍够得着多远：空手的 3 格，加上兵器长度折算的一截。长度和招式用的是同一个数（{@link TechniqueWeaponLengths}），
 * 登记物品时把算好的范围写进原版的攻击范围组件，玩家和 NPC 都认它：各从自己空手的距离起，加同样长的一截。
 */
public final class TechniqueWeaponReach {
    /** 原版空手的距离，不改。 */
    public static final double BARE_HANDS = 3;
    /** 每长一米多够几格。握着兵器伸不到空手那么直，所以不到 1。 */
    public static final double PER_METER = 0.8;
    /** 枪矛贴身使不开：近于这个距离打不着，同原版矛。 */
    public static final double THRUST_MINIMUM = 2;
    /** 创造模式多出来的距离，同原版。 */
    private static final double CREATIVE_BONUS = 2;
    /** 枪矛刺出去的那条线有多粗，同原版矛。 */
    private static final double THRUST_MARGIN = 0.125;
    /** 原版怪物空手的距离，从身子外沿量起：{@code Mob} 里写的是 √2.04 − 0.6。玩家的 3 格是放宽过的，怪物没有。 */
    private static final double MOB_BARE_HANDS = Math.sqrt(2.04) - 0.6;

    /** 原版三叉戟的长度，和 meridian_weapon_length 里的一致；它没有原版的攻击范围，不补就和空手一样近。 */
    static final double TRIDENT_LENGTH = 1.6;

    private TechniqueWeaponReach() {
        // 纯换算，不留状态。
    }

    /** 原版三叉戟补上攻击范围；七种矛原版自带，不动。 */
    public static void register() {
        DefaultItemComponentEvents.MODIFY.register(context -> context.modify(Items.TRIDENT,
                builder -> builder.set(DataComponents.ATTACK_RANGE, swing(TRIDENT_LENGTH))));
    }

    /** 替玩家出手时用：主手这把兵器够不够得着这个人。只看最远，枪矛贴身也算够得着，免得站着不动干挨打。 */
    public static boolean reaches(Player player, LivingEntity target) {
        double reach = player.getAttackRangeWith(player.getMainHandItem()).effectiveMaxRange(player);
        return !target.isRemoved() && target.getBoundingBox().distanceToSqr(player.getEyePosition()) < reach * reach;
    }

    /** 这么长的兵器，玩家平砍够得着的最远距离（格）。 */
    public static double blocks(double length) {
        if (!(length > 0 && length <= WeaponLengthTable.MAX_LENGTH)) {
            throw new IllegalArgumentException("兵器长度 " + length + " 不在 (0, " + WeaponLengthTable.MAX_LENGTH + "] 米");
        }
        return BARE_HANDS + PER_METER * length;
    }

    /** 这么长的兵器，NPC 平砍从身子外沿起够得着的最远距离（格）；加的那一截和玩家一样长。 */
    public static double mobBlocks(double length) {
        return blocks(length) - BARE_HANDS + MOB_BARE_HANDS;
    }

    /** 挥砍的兵器：贴身也打得着。 */
    public static AttackRange swing(double length) {
        return range(length, 0, 0);
    }

    /** 直刺的枪矛：贴身打不着。 */
    public static AttackRange thrust(double length) {
        return range(length, THRUST_MINIMUM, THRUST_MARGIN);
    }

    private static AttackRange range(double length, double minimum, double margin) {
        double maximum = blocks(length);
        double mobFactor = mobBlocks(length) / maximum;
        return new AttackRange((float) minimum, (float) maximum, (float) minimum, (float) (maximum + CREATIVE_BONUS),
                (float) margin, (float) mobFactor);
    }
}
