package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;

/** 别的附属登记的「哪只手被占着」来源；任一来源说占着就算占着。 */
final class HeldHands {
    private final Map<Identifier, TechniqueWeaponBinds.HeldHandSource> sources = new LinkedHashMap<>();

    void register(Identifier id, TechniqueWeaponBinds.HeldHandSource source) {
        // 同一来源登记两次多半是初始化跑了两遍，直接报错。
        if (sources.putIfAbsent(id, source) != null) {
            throw new IllegalStateException("占手来源重复登记：" + id);
        }
    }

    boolean held(LivingEntity entity, InteractionHand hand) {
        return sources.values().stream().anyMatch(source -> source.holds(entity, hand));
    }

    Hand first(LivingEntity entity) {
        // 起手检查只收一只手：两只都占着时报主手，副手仍由 held 拦下。
        if (held(entity, InteractionHand.MAIN_HAND)) {
            return Hand.MAIN_HAND;
        }
        return held(entity, InteractionHand.OFF_HAND) ? Hand.OFF_HAND : Hand.HAND_UNSPECIFIED;
    }
}
