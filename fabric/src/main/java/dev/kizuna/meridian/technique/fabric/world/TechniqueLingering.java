package dev.kizuna.meridian.technique.fabric.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryRoute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Lingering;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusBenefit;
import dev.kizuna.meridian.technique.server.TechniqueConditions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.resources.Identifier;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;

/**
 * 缠身伤势（内伤、慢毒）：不按时消失，分路分档，静养或医治才减。
 *
 * <p>伤势记在实体的持久附件上（哪种状态、哪一路、几档、从什么时候开始静养），原版效果只负责图标、属性和持续伤害，
 * 强度 = 这种状态各路档数之和，时长无限。档数一变就按附件重挂效果；静养减档发生在效果自己的结算里，那时不能改效果表，
 * 留到本刻末尾再挂。</p>
 *
 * <p>行医附属：把脉读 {@link #injuries(LivingEntity)}，汤药、针灸调 {@link #reduce}，通用方不知道哪一路时调
 * {@link #reduceWorst}；整个解掉仍走 {@link TechniqueAfflictions#cure}。</p>
 */
public final class TechniqueLingering {
    private static final long MILLIS_PER_TICK = 50;
    private static final AttachmentType<List<Entry>> INJURIES = AttachmentRegistry.create(
            Identifier.parse("meridian_technique:lingering"),
            builder -> builder.persistent(Entry.CODEC.listOf()));
    /** 本刻档数变了、等刻末重挂效果的实体；一般是空的。 */
    private static final Set<LivingEntity> DIRTY = Collections.newSetFromMap(new WeakHashMap<>());

    private TechniqueLingering() {
        // 状态在实体附件上，这里只有读写入口。
    }

    /** 一处伤势：哪种状态、哪一路（不分路的是 UNSPECIFIED）、几档。 */
    public record Injury(String statusId, InjuryRoute route, int tier) { }

    /** 附件里的一条：路存枚举编号，静养起点存世界的游戏刻。 */
    record Entry(String statusId, int route, int tier, long restSince) {
        static final Codec<Entry> CODEC = RecordCodecBuilder.create(builder -> builder.group(
                Codec.STRING.fieldOf("status").forGetter(Entry::statusId),
                Codec.INT.fieldOf("route").forGetter(Entry::route),
                Codec.INT.fieldOf("tier").forGetter(Entry::tier),
                Codec.LONG.fieldOf("rest_since").forGetter(Entry::restSince)
        ).apply(builder, Entry::new));
    }

    public static void init() {
        // 附件类型在模组初始化时登记；类加载即登记，这里只确保加载。
        INJURIES.identifier();
    }

    public static List<Injury> injuries(LivingEntity entity) {
        // 身上全部缠身伤势，按挂上的先后。
        return entries(entity).stream()
                .map(entry -> new Injury(entry.statusId(), InjuryRoute.forNumber(entry.route()), entry.tier()))
                .toList();
    }

    public static int tier(LivingEntity entity, String statusId, InjuryRoute route) {
        // 某一路现在几档；没有就是 0。
        return entries(entity).stream()
                .filter(entry -> entry.statusId().equals(statusId) && entry.route() == route.getNumber())
                .mapToInt(Entry::tier)
                .sum();
    }

    public static int reduce(LivingEntity entity, String statusId, InjuryRoute route, int tiers) {
        // 减这一路几档，减到 0 这一路就好了；返回剩下几档。减档不重置静养计时。
        require(tiers > 0, "减档数要大于 0");
        List<Entry> next = new ArrayList<>();
        int remaining = 0;
        for (Entry entry : entries(entity)) {
            if (entry.statusId().equals(statusId) && entry.route() == route.getNumber()) {
                remaining = Math.max(0, entry.tier() - tiers);
                entry = new Entry(entry.statusId(), entry.route(), remaining, entry.restSince());
            }
            next.add(entry);
        }
        store(entity, next);
        sync(entity);
        return remaining;
    }

    public static int reduceWorst(LivingEntity entity, String statusId, int tiers) {
        // 不知道哪一路时，从最重的那一路减；返回这种状态剩下的总档数。
        Injury worst = null;
        for (Injury injury : injuries(entity)) {
            if (injury.statusId().equals(statusId) && (worst == null || injury.tier() > worst.tier())) {
                worst = injury;
            }
        }
        if (worst != null) {
            reduce(entity, statusId, worst.route(), tiers);
        }
        return total(entity, statusId);
    }

    static void add(LivingEntity entity, String statusId, InjuryRoute route, int tiers) {
        // 同一路加档到上限；新的一路另起一条。挨了这一下，静养从现在重新算。
        Lingering lingering = TechniqueStatusBenefits.get(statusId).benefit().getCondition().getLingering();
        long now = entity.level().getGameTime();
        List<Entry> next = new ArrayList<>();
        boolean merged = false;
        for (Entry entry : entries(entity)) {
            if (entry.statusId().equals(statusId) && entry.route() == route.getNumber()) {
                entry = new Entry(statusId, entry.route(), Math.min(lingering.getMaxTier(), entry.tier() + tiers), now);
                merged = true;
            }
            next.add(entry);
        }
        if (!merged) {
            next.add(new Entry(statusId, route.getNumber(), Math.min(lingering.getMaxTier(), tiers), now));
        }
        store(entity, next);
        sync(entity);
    }

    static void clear(LivingEntity entity, String statusId) {
        // 解药、cure：这种状态各路一起去掉。
        store(entity, entries(entity).stream().filter(entry -> !entry.statusId().equals(statusId)).toList());
        sync(entity);
    }

    static void settle(LivingEntity entity, StatusBenefit status, long now) {
        // 效果按间隔结算时调：这种状态的每一路，静养每满一段减一档，起点往后挪同样一段。
        long restTicks = status.getCondition().getLingering().getRestMillisPerTier() / MILLIS_PER_TICK;
        List<Entry> next = new ArrayList<>();
        boolean changed = false;
        for (Entry entry : entries(entity)) {
            if (entry.statusId().equals(status.getId()) && now - entry.restSince() >= restTicks) {
                long periods = (now - entry.restSince()) / restTicks;
                int tier = (int) Math.max(0, entry.tier() - periods);
                entry = new Entry(entry.statusId(), entry.route(), tier, entry.restSince() + periods * restTicks);
                changed = true;
            }
            next.add(entry);
        }
        if (changed) {
            // 正在效果自己的结算里，不能改效果表：刻末再重挂。
            store(entity, next);
            DIRTY.add(entity);
        }
    }

    public static void disturbed(LivingEntity target, DamageSource source) {
        // 被生物打、或者自己出手打了别人，身上的缠身伤势都从现在重新静养；环境伤害和伤势自己的持续伤害不算。
        // 有主的毒发也是持续伤害，不是又挨了一下，中毒的和下毒的都不重新计时。
        if (source.getEntity() == null || source instanceof TechniqueDotOwners.OwnedDamage) {
            return;
        }
        restart(target);
        if (source.getEntity() instanceof LivingEntity attacker) {
            restart(attacker);
        }
    }

    private static void restart(LivingEntity entity) {
        // 没有伤势的实体不写附件。
        if (!entity.hasAttached(INJURIES)) {
            return;
        }
        long now = entity.level().getGameTime();
        entity.setAttached(INJURIES, entries(entity).stream()
                .map(entry -> new Entry(entry.statusId(), entry.route(), entry.tier(), now))
                .toList());
    }

    public static void effectsCleared(LivingEntity entity) {
        // 牛奶、/effect clear 一次摘掉全部效果时：缠身伤势还在，刻末照附件挂回去。
        if (entity.hasAttached(INJURIES)) {
            DIRTY.add(entity);
        }
    }

    public static void flush() {
        // 每刻末：把档数变过的实体按附件重挂效果；档数归零的摘掉效果。
        if (DIRTY.isEmpty()) {
            return;
        }
        List<LivingEntity> pending = List.copyOf(DIRTY);
        DIRTY.clear();
        for (LivingEntity entity : pending) {
            if (entity.isAlive() && !entity.isRemoved()) {
                sync(entity);
            }
        }
    }

    static void sync(LivingEntity entity) {
        // 每种缠身状态：总档数 > 0 挂无限时长、强度 = 总档数的效果；= 0 摘掉。
        for (String statusId : TechniqueStatusBenefits.lingeringIds()) {
            var registered = TechniqueStatusBenefits.get(statusId);
            int total = total(entity, statusId);
            MobEffectInstance current = entity.getEffect(registered.effect());
            if (total == 0) {
                if (current != null) {
                    entity.removeEffect(registered.effect());
                }
                continue;
            }
            int amplifier = TechniqueConditions.amplifier(total);
            if (current == null || current.getAmplifier() != amplifier || !current.isInfiniteDuration()) {
                var level = new TechniqueConditions.Level(amplifier, MobEffectInstance.INFINITE_DURATION);
                TechniqueAfflictions.put(entity, registered.effect(), level);
            }
        }
    }

    private static int total(LivingEntity entity, String statusId) {
        return entries(entity).stream().filter(entry -> entry.statusId().equals(statusId)).mapToInt(Entry::tier).sum();
    }

    private static List<Entry> entries(LivingEntity entity) {
        return entity.getAttachedOrElse(INJURIES, List.of());
    }

    private static void store(LivingEntity entity, List<Entry> entries) {
        // 档数为 0 的条目不留；全空就摘掉附件。效果由调用方当场或刻末重挂。
        List<Entry> kept = entries.stream().filter(entry -> entry.tier() > 0).toList();
        if (kept.isEmpty()) {
            entity.removeAttached(INJURIES);
        } else {
            entity.setAttached(INJURIES, kept);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
