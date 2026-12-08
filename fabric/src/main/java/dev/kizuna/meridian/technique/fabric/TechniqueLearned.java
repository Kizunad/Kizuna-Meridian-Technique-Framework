package dev.kizuna.meridian.technique.fabric;

import net.minecraft.server.level.ServerPlayer;

/**
 * 玩家学会一卷之后的公共收尾，读卷轴和出身授卷都走这里（走查 D8）：
 * 第一次学会任何一卷时在聊天栏说一次「功法要放进槽位」（玩家身上记一次性标签，重生、重登都带着）；
 * 推一次研习横幅；触发 {@code meridian_technique:volume_learned}，功法谱等进度照常给。
 */
public final class TechniqueLearned {
    /** 说过槽位说明的玩家标签；{@code /tag <玩家> remove <标签>} 可以让它再说一遍。 */
    public static final String SLOT_HELP_TAG = "meridian.hint.technique.slots";

    private TechniqueLearned() {
        // 只有静态入口。
    }

    /** 学会了 volumeId 这一卷：由学习入口在身体写入成功后调用一次。 */
    public static void announce(ServerPlayer player, String volumeId) {
        if (player.addTag(SLOT_HELP_TAG)) {
            player.sendSystemMessage(TechniqueScrollItem.slotHelp());
        }
        TechniqueScrollNetworking.learned(player, volumeId);
        VolumeLearnedTrigger.TRIGGER.trigger(player, volumeId);
    }
}
