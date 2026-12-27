package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ConditionProfile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.DamageOverTime;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusAttribute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusBenefit;
import dev.kizuna.meridian.technique.server.TechniqueConditions;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

/**
 * 通用状态的原版效果：点穴、减速、冰冻、中毒、内伤和属性增益都是它的数据。
 *
 * <p>强度存在效果等级里（{@link TechniqueConditions#amplifier}）。属性修正和跳跃封锁交给原版按等级放大、随效果摘掉；
 * 移速因为怪物和玩家换算不同（{@link TechniqueMovementSpeed}），登记一条 0 量的修正，在挂上和每次结算时写真值。
 * 持续伤害、冰冻画面按目录的间隔结算；没有这两样的状态每秒对一次移速，不逐刻读任何东西。
 * 缠身伤势（内伤、慢毒）时长无限，原版改按实体刻数对齐间隔；每次结算顺带算静养减档（{@link TechniqueLingering}）。</p>
 */
public final class TechniqueConditionEffect extends TechniqueQuietEffect {
    private static final long MILLIS_PER_TICK = 50;
    /** 只有移速、定身、属性的状态多久对一次移速；挂上时已经写过，这里只防存档读回后修正丢失。 */
    private static final int RESYNC_TICKS = 20;
    /** 冰冻画面：冻结刻写到差一刻满，原版的结霜遮罩几乎满格，但不会因为「冻透」再掉血。 */
    private static final int FROST_MARGIN_TICKS = 1;
    private final StatusBenefit status;
    private final Identifier speedModifierId;
    private final int intervalTicks;

    public TechniqueConditionEffect(StatusBenefit status) {
        // 原版按等级放大的那部分在构造时登记；数值按强度刻度折算，等级 + 1 份刚好是声明值 × 强度。
        super(category(status.getCondition()), status.getColorRgb());
        this.status = status;
        ConditionProfile profile = status.getCondition();
        Identifier id = Identifier.parse(status.getId());
        this.speedModifierId = id.withPath(path -> path + "/movement_speed");
        this.intervalTicks = intervalTicks(profile);
        if (slows(profile)) {
            addAttributeModifier(Attributes.MOVEMENT_SPEED, speedModifierId, 0,
                    AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
        }
        if (profile.getImmobilize()) {
            // 每份 −1、总值相乘：一级起就压到 0 以下，原版按属性下限夹成 0，跳不起来。
            addAttributeModifier(Attributes.JUMP_STRENGTH, id.withPath(path -> path + "/jump"), -1,
                    AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
        }
        for (StatusAttribute attribute : profile.getAttributesList()) {
            Holder<Attribute> holder = BuiltInRegistries.ATTRIBUTE.get(Identifier.parse(attribute.getAttributeId()))
                    .orElseThrow(() -> new IllegalArgumentException("未知属性：" + attribute.getAttributeId()));
            Identifier modifierId = id.withPath(path -> path + "/" + Identifier.parse(attribute.getAttributeId())
                    .getPath());
            addAttributeModifier(holder, modifierId, attribute.getAmount() * TechniqueConditions.STRENGTH_STEP,
                    operation(attribute));
        }
    }

    private static MobEffectCategory category(ConditionProfile profile) {
        // 有害的才能被解，也决定原版图标的红框。
        if (profile.getHarmful()) {
            return MobEffectCategory.HARMFUL;
        }
        return MobEffectCategory.BENEFICIAL;
    }

    private static int intervalTicks(ConditionProfile profile) {
        // 目录写的毫秒换成刻；不结算的状态用对账间隔。
        if (profile.getIntervalMillis() == 0) {
            return RESYNC_TICKS;
        }
        return (int) Math.max(1, profile.getIntervalMillis() / MILLIS_PER_TICK);
    }

    private static boolean slows(ConditionProfile profile) {
        // 声明了移速倍率或定身才要移速修正。
        return profile.hasMovementSpeedMultiplier() || profile.getImmobilize();
    }

    private static AttributeModifier.Operation operation(StatusAttribute attribute) {
        // 目录枚举一一对应原版三种运算。
        return switch (attribute.getOperation()) {
            case ADD_VALUE -> AttributeModifier.Operation.ADD_VALUE;
            case ADD_MULTIPLIED_BASE -> AttributeModifier.Operation.ADD_MULTIPLIED_BASE;
            case ADD_MULTIPLIED_TOTAL -> AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL;
            default -> throw new IllegalArgumentException("属性运算未声明");
        };
    }

    public StatusBenefit status() {
        return status;
    }

    @Override
    public boolean shouldApplyEffectTickThisTick(int duration, int amplifier) {
        // 按剩余刻数取整间隔结算：刷新时长会把节拍重新对齐，所以叠层刷不出额外的伤害。
        return duration % intervalTicks == 0;
    }

    @Override
    public boolean applyEffectTick(ServerLevel level, LivingEntity entity, int amplifier) {
        // 一次结算：对移速、冰冻画面、持续伤害。
        double strength = TechniqueConditions.strength(amplifier);
        ConditionProfile profile = status.getCondition();
        syncSpeed(entity, strength);
        if (profile.getFrost()) {
            entity.setTicksFrozen(Math.max(entity.getTicksFrozen(),
                    entity.getTicksRequiredToFreeze() - FROST_MARGIN_TICKS));
        }
        if (profile.hasDamageOverTime()) {
            hurt(level, entity, strength);
        }
        if (profile.hasLingering()) {
            TechniqueLingering.settle(entity, status, level.getGameTime());
        }
        return true;
    }

    private void hurt(ServerLevel level, LivingEntity entity, double strength) {
        // 持续伤害一笔，算在下手的人头上；慢毒这类声明了留最后一口气的，这一笔会打死就不打。
        DamageOverTime dot = status.getCondition().getDamageOverTime();
        float amount = (float) (dot.getDamageHp() * strength);
        if (dot.getSparesLastHp() && entity.getHealth() <= amount) {
            return;
        }
        var key = ResourceKey.create(Registries.DAMAGE_TYPE, Identifier.parse(dot.getDamageTypeId()));
        Holder<DamageType> type = level.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE).getOrThrow(key);
        entity.hurtServer(level, TechniqueDotOwners.source(level, entity, status, type), amount);
    }

    void syncSpeed(LivingEntity entity, double strength) {
        // 移速按实体类型换算后写进同一身份的修正；效果摘掉时原版按身份连它一起摘。
        ConditionProfile profile = status.getCondition();
        if (!slows(profile)) {
            return;
        }
        AttributeInstance speed = entity.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed == null) {
            return;
        }
        double multiplier = TechniqueConditions.movementMultiplier(profile, strength);
        speed.addOrUpdateTransientModifier(TechniqueMovementSpeed.modifier(entity, speedModifierId, multiplier));
    }
}
