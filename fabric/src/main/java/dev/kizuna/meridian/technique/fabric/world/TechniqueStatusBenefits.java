package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CasterCost;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryRoute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusBenefit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueEffect;
import dev.kizuna.meridian.technique.server.TechniqueBenefits;
import dev.kizuna.meridian.technique.server.TechniqueCatalogSource;
import dev.kizuna.meridian.technique.server.TechniqueConditions;
import dev.kizuna.meridian.technique.server.TechniqueExploits;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;

/** 初始化目录驱动原版效果注册，内容包只提供数据、语言与贴图。 */
public final class TechniqueStatusBenefits {
    private static final long MILLIS_PER_TICK = 50;
    private static final Map<String, Registered> benefits = new LinkedHashMap<>();

    public record Registered(StatusBenefit benefit, TechniqueDefinition technique, Holder<MobEffect> effect,
                             Identifier movementSpeedModifier) { }

    private TechniqueStatusBenefits() {
        // 注册表在两个逻辑端以同一目录固定，不运行时制造新身份。
    }

    public static void register(List<TechniqueCatalogSource> sources) {
        // 同一效果只能有一份权威配置，重复身份明确报错。
        for (var source : sources) {
            for (var technique : source.catalog().getDefinitionsList()) {
                for (var effect : technique.getEffectsList()) {
                    var strike = effect.getWeaponStrike();
                    if (effect.hasStatusBenefit()) {
                        register(technique, effect.getStatusBenefit());
                    } else if (effect.hasWeaponBind()) {
                        var bind = effect.getWeaponBind();
                        var caster = registerEffect(technique, bind.getCaster(), MobEffectCategory.NEUTRAL);
                        var target = registerEffect(technique, bind.getTarget(), MobEffectCategory.HARMFUL);
                        TechniqueWeaponBinds.registerEffect(caster.effect());
                        TechniqueWeaponBinds.registerEffect(target.effect());
                    } else if (strike.hasSplash()) {
                        var coating = strike.getSplash().getCoating();
                        registerEffect(technique, coating, MobEffectCategory.HARMFUL);
                    }
                }
            }
        }
    }

    public static void registerData(String source, List<StatusBenefit> statuses) {
        // 数据文件登记的通用状态，不属于任何一式；必须在目录之前登记，目录里的引用才找得到。
        for (StatusBenefit status : statuses) {
            try {
                registerEffect(TechniqueDefinition.getDefaultInstance(), status, MobEffectCategory.NEUTRAL);
            } catch (IllegalArgumentException failure) {
                throw new IllegalArgumentException(source + "：" + failure.getMessage(), failure);
            }
        }
    }

    public static void verifyReferences(List<TechniqueCatalogSource> sources) {
        // 目录里的状态引用和命中挂状态都要指向已登记的通用状态；启动时就报，不等打中才炸。
        for (var source : sources) {
            for (var technique : source.catalog().getDefinitionsList()) {
                for (var effect : technique.getEffectsList()) {
                    List<TargetStatus> targets = List.of();
                    if (effect.hasWeaponStrike()) {
                        targets = effect.getWeaponStrike().getTargetStatusesList();
                    } else if (effect.hasLimbStrike()) {
                        targets = effect.getLimbStrike().getTargetStatusesList();
                    } else if (effect.hasStatusBenefit() && TechniqueBenefits.reference(effect.getStatusBenefit())) {
                        get(effect.getStatusBenefit().getId());
                    }
                    for (TargetStatus target : targets) {
                        requireCondition(source.source() + " " + technique.getId(), target);
                    }
                    // 接续额外挂的状态和「带状态」条件里的状态，同样要已登记。
                    var exploit = TechniqueExploits.exploit(effect);
                    if (exploit.isPresent()) {
                        for (TargetStatus target : exploit.get().getTargetStatusesList()) {
                            requireCondition(source.source() + " " + technique.getId(), target);
                        }
                        for (var condition : exploit.get().getAnyList()) {
                            if (!condition.getStatusId().isEmpty()) {
                                get(condition.getStatusId());
                            }
                        }
                    }
                    for (TargetStatus cost : casterCost(effect).getStatusesList()) {
                        requireCost(source.source() + " " + technique.getId(), cost);
                    }
                }
            }
        }
    }

    private static CasterCost casterCost(TechniqueEffect effect) {
        // 兵器打击、肢击才带出招代价；别的效果当没有。
        if (effect.hasWeaponStrike()) {
            return effect.getWeaponStrike().getCasterCost();
        }
        if (effect.hasLimbStrike()) {
            return effect.getLimbStrike().getCasterCost();
        }
        return CasterCost.getDefaultInstance();
    }

    private static void requireCost(String location, TargetStatus cost) {
        // 出招代价只挂分路的缠身伤势：固定一档、写明哪一路，按时消失的状态不能当代价。
        requireCondition(location, cost);
        var condition = benefits.get(cost.getStatusId()).benefit().getCondition();
        if (!condition.hasLingering() || !TechniqueConditions.routed(condition.getLingering())) {
            throw new IllegalArgumentException(location + "：出招代价只能是分路的缠身伤势：" + cost.getStatusId());
        }
    }

    private static void requireCondition(String location, TargetStatus target) {
        // 命中挂状态只接受通用状态，跃步、组织曲线不能挂到别人身上；指定路只给分路的缠身伤势。
        String id = target.getStatusId();
        Registered registered = benefits.get(id);
        if (registered == null || !registered.benefit().hasCondition()) {
            throw new IllegalArgumentException(location + "：命中挂状态要引用已登记的通用状态：" + id);
        }
        var condition = registered.benefit().getCondition();
        boolean routed = condition.hasLingering() && TechniqueConditions.routed(condition.getLingering());
        if (target.getRoute() != InjuryRoute.INJURY_ROUTE_UNSPECIFIED && !routed) {
            throw new IllegalArgumentException(location + "：只有分路的缠身伤势能指定路：" + id);
        }
        if (condition.hasLingering() && target.getDurationMillis() != 0) {
            throw new IllegalArgumentException(location + "：缠身伤势不按时消失，不写时长：" + id);
        }
    }

    public static List<String> lingeringIds() {
        // 带缠身伤势的通用状态 ID，按登记顺序。
        return benefits.values().stream()
                .filter(value -> value.benefit().getCondition().hasLingering())
                .map(value -> value.benefit().getId())
                .toList();
    }

    private static void register(TechniqueDefinition technique, StatusBenefit benefit) {
        // 先验证身份和范围，再注册为可被原版命令补全的有益状态；26.2 的效果实例按注册项引用效果。
        // 只写 id 的引用不另登记，指向数据文件或别处已登记的同名状态。
        TechniqueBenefits.validate(benefit);
        if (TechniqueBenefits.reference(benefit)) {
            return;
        }
        Registered status = registerEffect(technique, benefit, MobEffectCategory.BENEFICIAL);
        if (benefit.hasWeaponHeat()) {
            var cooled = benefit.getWeaponHeat().getQuenched();
            TechniqueWeaponHeat.register(status, registerEffect(technique, cooled, MobEffectCategory.HARMFUL));
        }
    }

    private static Registered registerEffect(TechniqueDefinition technique, StatusBenefit benefit,
                                             MobEffectCategory category) {
        // 淬冷和施放所得的增益各有自己的原版登记、颜色和计时。
        String id = benefit.getId();
        if (benefits.containsKey(id)) {
            throw new IllegalArgumentException("状态增益身份重复：" + id);
        }
        Identifier effectId = Identifier.parse(id);
        MobEffect created;
        if (benefit.hasCondition()) {
            created = new TechniqueConditionEffect(benefit);
        } else {
            created = new QuietBenefit(category, benefit.getColorRgb());
        }
        Holder<MobEffect> effect = Registry.registerForHolder(BuiltInRegistries.MOB_EFFECT, effectId, created);
        Identifier movementModifier = effectId.withPath(path -> path + "/movement_speed");
        Registered result = new Registered(benefit, technique, effect, movementModifier);
        benefits.put(id, result);
        return result;
    }

    public static Registered get(String id) {
        // 缺少初始化声明属于接线错误，不能静默跳过。
        Registered registered = benefits.get(id);
        if (registered == null) {
            throw new IllegalArgumentException("未注册的状态增益：" + id);
        }
        return registered;
    }

    public static Optional<Registered> active(LivingEntity actor) {
        // 旧宿主把此入口用于跃步与 AI，保留只查询跃步能力的兼容语义。
        return activeLeap(actor);
    }

    public static Optional<Registered> activeLeap(LivingEntity actor) {
        // 跃步只读取有跃步能力的状态，其他增益的注册或添加顺序不影响选择。
        return benefits.values().stream()
                .filter(value -> value.benefit().hasLeap() && actor.hasEffect(value.effect())).findFirst();
    }

    public static Optional<Registered> activePlain(LivingEntity actor) {
        // 普通效果按其注册 profile 查询，供伤害策略读取当前铜皮状态。
        return benefits.values().stream()
                .filter(value -> value.benefit().hasPlain() && value.effect().value().isBeneficial()
                        && actor.hasEffect(value.effect())).findFirst();
    }

    public static Optional<Registered> tissue(MobEffectInstance instance) {
        // 能力接线按目录描述查找，不识别内容包的具体状态 ID。
        return benefits.values().stream()
                .filter(value -> value.benefit().hasTissue() && instance.is(value.effect())).findFirst();
    }

    public static List<Registered> tissues() {
        // 重载只核对组织状态，不改变既有轻身的生命周期。
        return benefits.values().stream().filter(value -> value.benefit().hasTissue()).toList();
    }

    public static void addPlainMovementSpeed(LivingEntity actor, MobEffectInstance instance) {
        // 原版效果到期和移除由效果集合管理，这里只建立实体类型对应的短时属性修饰。
        Registered registered = plain(instance).orElse(null);
        if (registered == null || !registered.benefit().getPlain().hasMovementSpeedMultiplier()) {
            return;
        }
        AttributeInstance speed = actor.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed == null) {
            return;
        }
        if (speed.getModifier(registered.movementSpeedModifier()) != null) {
            return;
        }
        var modifier = TechniqueMovementSpeed.modifier(actor, registered.movementSpeedModifier(),
                registered.benefit().getPlain().getMovementSpeedMultiplier());
        speed.addTransientModifier(modifier);
    }

    public static void reconcilePlainMovementSpeed(LivingEntity actor) {
        // 原版效果实例是持续时间唯一来源，属性修饰在每次实体 tick 对账恢复。
        for (Registered registered : benefits.values()) {
            if (!registered.benefit().hasPlain()) {
                continue;
            }
            MobEffectInstance instance = actor.getEffect(registered.effect());
            if (instance == null) {
                removePlainMovementSpeed(actor, registered);
            } else {
                addPlainMovementSpeed(actor, instance);
            }
        }
    }

    public static void clearPlainMovementSpeed(LivingEntity actor) {
        // 实体卸载或死亡时效果实例可能仍在集合中，直接撤销全部普通状态修饰。
        for (Registered registered : benefits.values()) {
            if (registered.benefit().hasPlain()) {
                removePlainMovementSpeed(actor, registered);
            }
        }
    }

    private static void removePlainMovementSpeed(LivingEntity actor, Registered registered) {
        AttributeInstance speed = actor.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed != null) {
            speed.removeModifier(registered.movementSpeedModifier());
        }
    }

    private static Optional<Registered> plain(MobEffectInstance instance) {
        // 由效果 holder 查找数据，不解析或硬编码内容包身份。
        return benefits.values().stream()
                .filter(value -> value.benefit().hasPlain() && instance.is(value.effect())).findFirst();
    }

    public static boolean quiet(MobEffect effect) {
        // 命令给予同种效果也保持无粒子；附行图标和伤害附属的灼伤、寒侵也算。
        return effect instanceof TechniqueQuietEffect;
    }

    public static void apply(LivingEntity actor, StatusBenefit benefit) {
        // 引用按登记的状态挂；通用状态走挂状态的叠层规则，强度 1。
        if (TechniqueBenefits.reference(benefit) || benefit.hasCondition()) {
            applyCondition(actor, benefit, 1);
            return;
        }
        applyRegistered(actor, benefit);
    }

    public static void apply(LivingEntity actor, StatusBenefit benefit, double bodyScale) {
        // 施放意图带了身体加成的，增益式的强度和时长也乘它。
        if (TechniqueBenefits.reference(benefit) || benefit.hasCondition()) {
            applyCondition(actor, benefit, bodyScale);
            return;
        }
        applyRegistered(actor, benefit);
    }

    private static void applyCondition(LivingEntity actor, StatusBenefit benefit, double bodyScale) {
        // 自身增益也是一次「挂状态」：时长取引用写的覆盖值，没写就用登记的时长。
        Registered registered = get(benefit.getId());
        if (!registered.benefit().hasCondition()) {
            throw new IllegalArgumentException("状态引用只能指向通用状态：" + benefit.getId());
        }
        var status = TargetStatus.newBuilder()
                .setStatusId(benefit.getId())
                .setDurationMillis(benefit.getDurationMillis())
                .build();
        TechniqueAfflictions.apply(actor, status, bodyScale);
    }

    private static void applyRegistered(LivingEntity actor, StatusBenefit benefit) {
        // 直接替换同身份状态，使重复施放只刷新持续时间且不保留高等级。
        Registered registered = get(benefit.getId());
        if (!registered.benefit().equals(benefit)) {
            throw new IllegalArgumentException("状态增益与初始化配置不一致");
        }
        int ticks = Math.toIntExact((benefit.getDurationMillis() + MILLIS_PER_TICK - 1) / MILLIS_PER_TICK);
        MobEffectInstance instance = new MobEffectInstance(registered.effect(), ticks, 0,
                true /* ambient */, false /* showParticles */, true /* showIcon */);
        if (benefit.hasTissue()) {
            TechniqueTissueEffects.of(actor).apply(instance);
        } else {
            actor.removeEffect(registered.effect());
            actor.addEffect(instance);
            addPlainMovementSpeed(actor, instance);
        }
    }

    private static final class QuietBenefit extends TechniqueQuietEffect {
        private QuietBenefit(MobEffectCategory category, int color) {
            // 图标和颜色来自内容，行为由共享跃步宿主执行。
            super(category, color);
        }
    }
}
