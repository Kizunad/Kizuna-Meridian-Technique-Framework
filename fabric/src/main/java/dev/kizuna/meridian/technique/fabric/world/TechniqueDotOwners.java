package dev.kizuna.meridian.technique.fabric.world;

import com.mojang.serialization.Codec;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ConditionProfile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusBenefit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.core.Holder;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.LivingEntity;

/**
 * 持续伤害记在谁头上：中毒这类会打死人的状态，记下最后一个下手的人，毒发的每一笔都算他打的。
 *
 * <p>记在中招者的持久附件上（状态 → 下手的人的 UUID），存档读回、下手的人走远或换了世界都还认得。
 * 状态到时、被解、被牛奶摘掉就一起忘掉。下手的人死了、下线了、所在区块没加载，这一笔就没有主。</p>
 *
 * <p>留最后一口气的（慢毒）不记：它打不死人，记了反而每次发作都重新惹一次仇恨、惊动一次旁人。</p>
 */
public final class TechniqueDotOwners {
    private static final AttachmentType<Map<String, UUID>> OWNERS = AttachmentRegistry.create(
            Identifier.parse("meridian_technique:dot_owners"),
            builder -> builder.persistent(Codec.unboundedMap(Codec.STRING, UUIDUtil.STRING_CODEC)));

    private TechniqueDotOwners() {
        // 记录在实体附件上，这里只有读写入口。
    }

    /**
     * 有主的持续伤害：造成伤害的是下手的人，没有直接来源，所以没有来向，也不算又近身打中一下。
     * 别的附属要分清「毒发」和「又挨了一下打」时，看来源是不是这个类。
     */
    public static final class OwnedDamage extends DamageSource {
        private OwnedDamage(Holder<DamageType> type, LivingEntity owner) {
            // 直接来源留空：命中手感、守式还手、受击方向都按直接来源判。
            super(type, null, owner);
        }

        @Override
        public Component getLocalizedDeathMessage(LivingEntity victim) {
            // 原版会去找「用某某兵器」的写法；毒死和下手的人此刻手里拿什么无关，单独一句。
            return Component.translatable("death.attack." + type().msgId() + ".by", victim.getDisplayName(),
                    getEntity().getDisplayName());
        }
    }

    public static void init() {
        // 附件类型在模组初始化时登记；类加载即登记，这里只确保加载。
        OWNERS.identifier();
    }

    /** 这种状态现在记在谁头上；没记、已经解了为空。 */
    public static Optional<UUID> owner(LivingEntity target, String statusId) {
        return Optional.ofNullable(target.getAttachedOrElse(OWNERS, Map.of()).get(statusId));
    }

    static boolean owned(ConditionProfile profile) {
        // 会打死人的持续伤害才记主。
        return profile.hasDamageOverTime() && !profile.getDamageOverTime().getSparesLastHp();
    }

    static void record(LivingEntity target, String statusId, UUID owner) {
        // 后下手的顶掉先下手的；附件值不可变，换一份新的。
        Map<String, UUID> next = new HashMap<>(target.getAttachedOrElse(OWNERS, Map.of()));
        next.put(statusId, owner);
        target.setAttached(OWNERS, Map.copyOf(next));
    }

    /** 状态从身上去掉时调（到时、解药、牛奶、命令都走同一处）；没记过的不写附件。 */
    public static void forget(LivingEntity target, String statusId) {
        if (owner(target, statusId).isEmpty()) {
            return;
        }
        Map<String, UUID> next = new HashMap<>(target.getAttachedOrElse(OWNERS, Map.of()));
        next.remove(statusId);
        if (next.isEmpty()) {
            target.removeAttached(OWNERS);
        } else {
            target.setAttached(OWNERS, Map.copyOf(next));
        }
    }

    static DamageSource source(ServerLevel level, LivingEntity target, StatusBenefit status, Holder<DamageType> type) {
        // 找得到活着的下手的人就算他的，否则照旧是无主伤害。
        Optional<LivingEntity> found = owner(target, status.getId())
                .flatMap(owner -> living(level.getServer(), owner));
        if (found.isPresent()) {
            return new OwnedDamage(type, found.get());
        }
        return new DamageSource(type);
    }

    private static Optional<LivingEntity> living(MinecraftServer server, UUID id) {
        // 下手的人可能已经去了别的世界，每个世界都问一次；毒发一秒一次，问的是现成的索引。
        for (ServerLevel level : server.getAllLevels()) {
            if (level.getEntity(id) instanceof LivingEntity found && found.isAlive()) {
                return Optional.of(found);
            }
        }
        return Optional.empty();
    }
}
