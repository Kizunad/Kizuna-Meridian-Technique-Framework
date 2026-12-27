package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CasterCost;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ConditionProfile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HitPresentation;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import dev.kizuna.meridian.technique.server.TechniqueConditions;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * 命中挂状态的执行，以及别的附属读、解通用状态的公开入口。
 *
 * <p>医疗附属：物品读条读满后调 {@link #cure(LivingEntity, ItemStack)}；只想先判断能不能用调 {@link #curable}。
 * 类人大脑：{@link #immobilized(LivingEntity)} 为真时不出招、不追。
 * 内伤、慢毒这类缠身伤势的读和减轻见 {@link TechniqueLingering}。
 * 出招代价（残本每出一式自己受伤）：宿主在一式到位那一刻调 {@link #backlash}。</p>
 */
public final class TechniqueAfflictions {
    private static final double CERTAIN = 1;
    private static final long MILLIS_PER_TICK = 50;
    private static final double PARTICLE_SPREAD = 0.3;
    /** 指定了高度的粒子上下只散这么开，免得头顶的落到脚边。 */
    private static final double PINNED_HEIGHT_SPREAD = 0.08;
    /** 指定了高度的粒子左右散这么开：绕着头，不飘到肩外。 */
    private static final double PINNED_SIDE_SPREAD = 0.2;
    /** 出在脸前的粒子左右只散这么开，免得散回脑后。 */
    private static final double FACING_SPREAD = 0.08;
    private static final double PARTICLE_SPEED = 0.02;
    private static final String IMMOBILIZED_REASON = "动弹不得";
    /** 满档提示同一人最多隔这么多刻发一次：30 秒。 */
    private static final long CAPPED_NOTICE_TICKS = 600;
    private static final String CAPPED_SUFFIX = ".capped";

    private TechniqueAfflictions() {
        // 状态本身是原版效果实例，这里不另存实体状态。
    }

    /** 刚打中某个目标的部位：伤害宿主在结算时记下，同一刻的挂状态读它定内伤的路。 */
    private record PartMark(String partId, int tick) { }

    private static final Map<LivingEntity, PartMark> HIT_PARTS = new WeakHashMap<>();
    /** 每个施放者最近一次已付代价的施放；同一施放多段打击只付一次。 */
    private static final Map<LivingEntity, String> PAID_CASTS = new WeakHashMap<>();
    /** 每个施放者上次收到满档提示的游戏刻。 */
    private static final Map<LivingEntity, Long> CAPPED_NOTICES = new WeakHashMap<>();

    /**
     * 一次打中的挂状态请求：谁打的、身体加成、要挂的那几条，这一下打进的原版 HP（定内伤几档，0 = 按强度），
     * 和这一式耗不耗真元（耗的内伤算经脉一路）。
     */
    public record Hit(LivingEntity caster, LivingEntity target, List<TargetStatus> statuses, double bodyScale,
                      double hitHp, boolean qiPowered) {
        public Hit(LivingEntity caster, LivingEntity target, List<TargetStatus> statuses, double bodyScale) {
            // 不带命中量的旧写法：内伤按强度定档、照部位定路。
            this(caster, target, statuses, bodyScale, 0, false /* qiPowered */);
        }
    }

    public static Hit hit(LivingEntity caster, LivingEntity target, List<TargetStatus> statuses, EffectIntent effect,
                          double hitHp) {
        // 宿主打中以后照意图拼请求：身体加成和耗不耗真元都从意图读。
        return new Hit(caster, target, statuses, bodyScale(effect), hitHp, qiPowered(effect));
    }

    public static boolean qiPowered(EffectIntent effect) {
        // 意图所属的式在目录里声明了真元费用就算真元式。
        if (!effect.hasTechnique()) {
            return false;
        }
        return TechniqueFabric.service().registry().find(effect.getTechnique())
                .map(definition -> definition.getCost().getQiCount() > 0)
                .orElse(false);
    }

    public static void recordHitPart(LivingEntity target, String partId) {
        // 伤害宿主（人体附属的伤害观察）每次结算打中部位时调；只在同一刻内有效。
        HIT_PARTS.put(target, new PartMark(partId, target.tickCount));
    }

    private static String hitPart(LivingEntity target) {
        // 本刻记下的部位；没有就是空串（照缺省路）。
        PartMark mark = HIT_PARTS.get(target);
        if (mark == null || mark.tick() != target.tickCount) {
            return "";
        }
        return mark.partId();
    }

    public static double bodyScale(EffectIntent effect) {
        // 意图没带（不声明身体加成的式、旧存档）按 1。
        if (effect.hasBodyScale()) {
            return effect.getBodyScale();
        }
        return TechniqueConditions.IDENTITY;
    }

    public static void strike(Hit hit) {
        // 只在真正打进伤害后调用；死了的不挂。每条各自掷几率、各自判凡人。
        if (hit.statuses().isEmpty() || !hit.target().isAlive()) {
            return;
        }
        for (TargetStatus status : hit.statuses()) {
            if (status.hasChance() && status.getChance().getValue() < CERTAIN
                    && hit.target().getRandom().nextDouble() >= status.getChance().getValue()) {
                continue;
            }
            if (status.getSparesMortals() && mortal(hit.target())) {
                continue;
            }
            var registered = TechniqueStatusBenefits.get(status.getStatusId());
            if (registered.benefit().getCondition().hasLingering()) {
                String part = hitPart(hit.target());
                var facts = new TechniqueConditions.RouteFacts(status.getRoute(), hit.qiPowered(), part);
                linger(hit.target(), status, hit.bodyScale(), hit.hitHp(), facts);
            } else {
                apply(hit.caster(), hit.target(), status, hit.bodyScale());
            }
            present(hit.caster(), hit.target(), registered.benefit().getCondition().getPresentation());
        }
    }

    /**
     * 出招代价：一式到位那一刻调，打没打中都算；同一次施放（castId）只付一次。每条按一档挂到施放者自己身上，
     * 身体加成固定传 1（代价不随招缩放，传 1.3 会向上取整成两档），满档就不再加档、只让静养从头算。
     * 挂完在施放者处播这个状态的命中表现，给玩家发动作栏提示。返回发出的提示语言键，没发为空。
     */
    public static Optional<String> backlash(LivingEntity caster, String castId, CasterCost cost) {
        if (cost.getStatusesCount() == 0 || castId.equals(PAID_CASTS.get(caster))) {
            return Optional.empty();
        }
        PAID_CASTS.put(caster, castId);
        Optional<String> notice = Optional.empty();
        for (TargetStatus status : cost.getStatusesList()) {
            int before = TechniqueLingering.tier(caster, status.getStatusId(), status.getRoute());
            apply(caster, status, TechniqueConditions.IDENTITY);
            int after = TechniqueLingering.tier(caster, status.getStatusId(), status.getRoute());
            present(caster, caster, TechniqueStatusBenefits.get(status.getStatusId()).benefit().getCondition()
                    .getPresentation());
            if (notice.isEmpty()) {
                notice = notice(caster, cost.getMessageKey(), before, after);
            }
        }
        if (caster instanceof ServerPlayer player && notice.isPresent()) {
            player.sendOverlayMessage(Component.translatable(notice.get()));
        }
        return notice;
    }

    private static Optional<String> notice(LivingEntity caster, String prefix, int before, int after) {
        // 升了档报升到第几档；已经满档的报满档，同一人 30 秒内只报一次，免得连出几式刷屏。
        if (after > before) {
            return Optional.of(prefix + "." + after);
        }
        long now = caster.level().getGameTime();
        Long last = CAPPED_NOTICES.get(caster);
        if (last != null && now - last < CAPPED_NOTICE_TICKS) {
            return Optional.empty();
        }
        CAPPED_NOTICES.put(caster, now);
        return Optional.of(prefix + CAPPED_SUFFIX);
    }

    private static void linger(LivingEntity target, TargetStatus status, double bodyScale, double hitHp,
                               TechniqueConditions.RouteFacts facts) {
        // 缠身伤势：按这一下的劲定几档、按部位或式定哪一路，记进实体附件。
        var lingering = TechniqueStatusBenefits.get(status.getStatusId()).benefit().getCondition().getLingering();
        double strength = TechniqueConditions.dose(status, 0, bodyScale).strength();
        int tiers = TechniqueConditions.tiers(lingering, hitHp, strength);
        TechniqueLingering.add(target, status.getStatusId(), TechniqueConditions.route(lingering, facts), tiers);
    }

    private static void present(LivingEntity caster, LivingEntity target, HitPresentation presentation) {
        // 挂上当刻在目标处播这个状态自己的声音和粒子；附近玩家都收得到，不只给出招的人看。
        TechniqueSounds.playAll(caster, target, List.of(presentation.getSound()));
        if (!(target.level() instanceof ServerLevel world)) {
            return;
        }
        var type = BuiltInRegistries.PARTICLE_TYPE.getValue(Identifier.parse(presentation.getParticleId()));
        if (type instanceof SimpleParticleType particle) {
            Vec3 at = particleOrigin(target, presentation);
            double side = PARTICLE_SPREAD;
            if (presentation.hasForward()) {
                side = FACING_SPREAD;
            } else if (presentation.hasHeight()) {
                side = PINNED_SIDE_SPREAD;
            }
            double rise = presentation.hasHeight() ? PINNED_HEIGHT_SPREAD : PARTICLE_SPREAD;
            world.sendParticles(particle, at.x, at.y, at.z, presentation.getParticleCount(), side, rise, side,
                    PARTICLE_SPEED);
        }
    }

    static Vec3 particleOrigin(LivingEntity target, HitPresentation presentation) {
        // 缺省出在身体正中；写了高度按身高取，写了往前就顺着头的朝向挪出去（只看左右转头，低头仰头不算）。
        Vec3 center = target.getBoundingBox().getCenter();
        double y = presentation.hasHeight() ? target.getY(presentation.getHeight()) : center.y;
        Vec3 facing = Vec3.directionFromRotation(0, target.getYHeadRot());
        return new Vec3(center.x, y, center.z)
                .add(facing.scale(presentation.getForward() * target.getBbWidth()));
    }

    /** 不经命中、但说得清是谁下的手：挂上以后，持续伤害算在 caster 头上。 */
    public static void apply(LivingEntity caster, LivingEntity target, TargetStatus status, double bodyScale) {
        // 自己给自己挂的不记主。
        apply(target, status, bodyScale);
        var profile = TechniqueStatusBenefits.get(status.getStatusId()).benefit().getCondition();
        if (caster != target && TechniqueDotOwners.owned(profile)) {
            TechniqueDotOwners.record(target, status.getStatusId(), caster.getUUID());
        }
    }

    public static void apply(LivingEntity target, TargetStatus status, double bodyScale) {
        // 强度、时长乘身体加成后折成原版效果等级和刻数，再和身上已有的同一状态按叠层规则合并。
        // 缠身伤势不是命中挂上的：按强度定档，路用指定的或缺省路。
        var registered = TechniqueStatusBenefits.get(status.getStatusId());
        ConditionProfile profile = registered.benefit().getCondition();
        if (profile.hasLingering()) {
            var facts = new TechniqueConditions.RouteFacts(status.getRoute(), false /* qiPowered */, "");
            linger(target, status, bodyScale, 0, facts);
            return;
        }
        var dose = TechniqueConditions.dose(status, registered.benefit().getDurationMillis(), bodyScale);
        int ticks = Math.toIntExact((dose.durationMillis() + MILLIS_PER_TICK - 1) / MILLIS_PER_TICK);
        var incoming = new TechniqueConditions.Level(TechniqueConditions.amplifier(dose.strength()), ticks);
        MobEffectInstance current = target.getEffect(registered.effect());
        TechniqueConditions.Level existing = null;
        if (current != null) {
            existing = new TechniqueConditions.Level(current.getAmplifier(), current.getDuration());
        }
        var merged = TechniqueConditions.merge(existing, incoming, profile.getMaxStacks());
        // 重挂时原版先摘掉旧的，记着的下手的人跟着忘掉；没说是谁挂的一层叠上来，原来那个人还算数。
        Optional<UUID> owner = TechniqueDotOwners.owner(target, status.getStatusId());
        put(target, registered.effect(), merged);
        owner.ifPresent(id -> TechniqueDotOwners.record(target, status.getStatusId(), id));
    }

    static void put(LivingEntity target, Holder<MobEffect> effect, TechniqueConditions.Level level) {
        // 先摘再挂，等级可以降也可以升；挂上当刻就写移速，不等第一次结算。
        target.removeEffect(effect);
        var instance = new MobEffectInstance(effect, level.ticks(), level.amplifier(),
                true /* ambient */, false /* showParticles */, true /* showIcon */);
        target.addEffect(instance);
        if (effect.value() instanceof TechniqueConditionEffect condition) {
            condition.syncSpeed(target, TechniqueConditions.strength(level.amplifier()));
            if (condition.status().getCondition().getImmobilize()) {
                halt(target);
            }
            TechniqueDazeWinding.applied(target, condition);
        }
    }

    private static void halt(LivingEntity target) {
        // 定身当刻就站住：移速归零挡不住已有的惯性，水平速度一并清掉；竖直不动，空中照常落地。玩家要标记才同步到客户端。
        Vec3 motion = target.getDeltaMovement();
        target.setDeltaMovement(0, motion.y, 0);
        target.hurtMarked = true;
    }

    public static boolean immobilized(LivingEntity entity) {
        // 身上任一定身状态还在就算。
        for (MobEffectInstance instance : entity.getActiveEffects()) {
            if (instance.getEffect().value() instanceof TechniqueConditionEffect condition
                    && condition.status().getCondition().getImmobilize()) {
                return true;
            }
        }
        return false;
    }

    public static boolean curable(LivingEntity target, ItemStack stack) {
        // 有任一有害通用状态的解法标签和这件物品对上。
        return !curableEffects(target, stack).isEmpty();
    }

    public static int cure(LivingEntity target, ItemStack stack) {
        // 整个解掉对得上的状态，返回解了几个；物品本身扣不扣由调用方管。
        List<Holder<MobEffect>> effects = curableEffects(target, stack);
        for (Holder<MobEffect> effect : effects) {
            var condition = (TechniqueConditionEffect) effect.value();
            if (condition.status().getCondition().hasLingering()) {
                TechniqueLingering.clear(target, condition.status().getId());
            } else {
                target.removeEffect(effect);
            }
        }
        return effects.size();
    }

    private static List<Holder<MobEffect>> curableEffects(LivingEntity target, ItemStack stack) {
        // 只看本库登记的有害通用状态；空手或空堆对不上任何标签。
        if (stack.isEmpty()) {
            return List.of();
        }
        return target.getActiveEffects().stream()
                .map(MobEffectInstance::getEffect)
                .filter(effect -> effect.value() instanceof TechniqueConditionEffect condition
                        && condition.status().getCondition().getHarmful()
                        && matches(condition.status().getCondition(), stack))
                .toList();
    }

    private static boolean matches(ConditionProfile profile, ItemStack stack) {
        // 解法标签任一命中。
        for (String tag : profile.getCureItemTagsList()) {
            if (stack.is(TagKey.create(Registries.ITEM, Identifier.parse(tag)))) {
                return true;
            }
        }
        return false;
    }

    static boolean mortal(LivingEntity target) {
        // 没绑身体的生物、没有已开经脉的身体都算凡人。
        var observation = TechniqueFabric.service().observe(target.getUUID());
        return observation.isEmpty() || TechniqueConditions.mortal(observation.get().body());
    }

    public static Optional<String> castRejection(MinecraftServer server, UUID entityUuid) {
        // 起手前查：被定身的不能起任何功法；只在起手请求时查一次。
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(entityUuid);
            if (entity instanceof LivingEntity living) {
                if (immobilized(living)) {
                    return Optional.of(IMMOBILIZED_REASON);
                }
                return Optional.empty();
            }
        }
        return Optional.empty();
    }
}
