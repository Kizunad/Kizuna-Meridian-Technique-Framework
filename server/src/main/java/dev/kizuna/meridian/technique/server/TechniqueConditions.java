package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.MeridianOpening;
import dev.kizuna.meridian.core.TissueCapabilities;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BodyAbility;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BodyScaling;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BoundSlot;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CasterCost;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ConditionProfile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Daze;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HitPresentation;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.InjuryRoute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Lingering;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ModuleKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.SoundAnchor;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.PartRoute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusAttribute;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusAttributeOperation;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Winding;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueSlot;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

import static dev.kizuna.meridian.technique.server.TechniqueValues.id;
import static dev.kizuna.meridian.technique.server.TechniqueValues.localId;
import static dev.kizuna.meridian.technique.server.TechniqueValues.positive;
import static dev.kizuna.meridian.technique.server.TechniqueValues.quantity;

/**
 * 通用状态（点穴、减速、冰冻、中毒、内伤、属性增益）、缠身伤势的分路分档、命中挂状态和身体加成的数据契约与纯计算。
 *
 * <p>强度存进原版效果等级：等级 + 1 = 强度 ÷ {@link #STRENGTH_STEP}，所以存档、同步和到期都由原版效果管。</p>
 */
public final class TechniqueConditions {
    /** 强度的最小刻度；原版效果等级是 0–255 的无符号字节，强度上限因此是 256 × 0.05 = 12.8。 */
    public static final double STRENGTH_STEP = 0.05;
    public static final int MAX_AMPLIFIER = 255;
    public static final double IDENTITY = 1;
    private static final int MAX_STACKS = 8;
    private static final int MAX_PARTICLES = 32;
    private static final double MAX_PARTICLE_FORWARD = 2;
    private static final int MAX_ATTRIBUTES = 8;
    private static final int MAX_TARGET_STATUSES = 4;
    private static final int MAX_CURE_TAGS = 8;
    private static final long MIN_INTERVAL_MILLIS = 250;
    private static final long MAX_INTERVAL_MILLIS = 60_000;
    private static final long MAX_DURATION_MILLIS = 300_000;
    private static final double MAX_DOT_HP = 1000;
    private static final double MAX_ATTRIBUTE_AMOUNT = 100;
    private static final double MAX_TARGET_STRENGTH = 4;
    private static final double MAX_BODY_SCALE = 4;
    private static final int MAX_TIER = 5;
    private static final int MAX_PART_ROUTES = 16;
    private static final long MIN_REST_MILLIS = 60_000;
    private static final long MAX_REST_MILLIS = 7_200_000;
    /** 浮点误差：恰好满一档的 HP 不该算成两档。 */
    private static final double TIER_EPSILON = 1e-9;
    private static final int MAX_SCALING_SLOTS = 8;
    /** 眩晕把出式放慢到的最低倍率：再重也还能出手。 */
    public static final double MIN_DAZE_TEMPO = 0.4;
    /** 岔气把回复压到的最低倍率：再重也还在喘。 */
    public static final double MIN_WINDED_RECOVERY = 0.2;
    private static final double MAX_AIM_SPREAD_DEGREES = 30;
    private static final double MAX_VIEW_SWAY_DEGREES = 5;

    private TechniqueConditions() {
        // 只有静态校验和换算，不保存实体或身体状态。
    }

    /** 一次挂状态最终落到目标上的强度和时长。 */
    public record Dose(double strength, long durationMillis) { }

    /** 原版效果实例的两个事实：等级和剩余刻数。 */
    public record Level(int amplifier, int ticks) { }

    public static void validateProfile(ConditionProfile profile, long durationMillis) {
        // 各项能力各自有界；缠身伤势不按时消失，其余状态要有时长。
        String path = "status_benefit.condition";
        if (profile.hasLingering()) {
            require(durationMillis == 0, path, "缠身伤势不按时消失，状态时长写 0");
            validateLingering(profile, path + ".lingering");
        } else {
            require(durationMillis > 0 && durationMillis <= MAX_DURATION_MILLIS, path, "状态时长在 (0, 300000] 毫秒");
        }
        if (profile.hasMovementSpeedMultiplier()) {
            double multiplier = profile.getMovementSpeedMultiplier();
            require(Double.isFinite(multiplier) && multiplier >= 0 && multiplier <= 1, path,
                    "移速倍率在 [0, 1]");
        }
        require(profile.getMaxStacks() >= 1 && profile.getMaxStacks() <= MAX_STACKS, path + ".max_stacks",
                "叠层上限在 [1, 8]");
        validatePulse(profile, path);
        validateAttributes(profile.getAttributesList(), path + ".attributes");
        require(profile.getCureItemTagsCount() <= MAX_CURE_TAGS, path + ".cure_item_tags", "解法标签最多 8 个");
        for (String tag : profile.getCureItemTagsList()) {
            id(tag, path + ".cure_item_tags");
        }
        require(profile.getHarmful() || profile.getCureItemTagsCount() == 0, path + ".cure_item_tags",
                "增益状态不写解法");
        if (profile.hasDaze()) {
            validateDaze(profile, path + ".daze");
        }
        if (profile.hasWinding()) {
            validateWinding(profile, path + ".winding");
        }
        require(hasAbility(profile), path, "至少要有一种能力");
        require(!profile.getHarmful() || profile.hasPresentation(), path + ".presentation",
                "有害状态要有自己的命中粒子和声音");
        if (profile.hasPresentation()) {
            validatePresentation(profile.getPresentation(), path + ".presentation");
        }
    }

    private static void validateDaze(ConditionProfile profile, String path) {
        // 眩晕只能有害、不叠层；出式倍率在 (0, 1)，两个角度在各自封顶以内。
        require(profile.getHarmful() && profile.getMaxStacks() == 1, path, "眩晕必须有害、max_stacks 为 1");
        Daze daze = profile.getDaze();
        double tempo = daze.getTempoMultiplier();
        require(Double.isFinite(tempo) && tempo > 0 && tempo < IDENTITY, path + ".tempo_multiplier",
                "出式倍率在 (0, 1)");
        double spread = daze.getAimSpreadDegrees();
        require(Double.isFinite(spread) && spread >= 0 && spread <= MAX_AIM_SPREAD_DEGREES,
                path + ".aim_spread_degrees", "出手偏角在 [0, 30]");
        double sway = daze.getViewSwayDegrees();
        require(Double.isFinite(sway) && sway >= 0 && sway <= MAX_VIEW_SWAY_DEGREES,
                path + ".view_sway_degrees", "视角轻晃在 [0, 5]");
    }

    private static void validateWinding(ConditionProfile profile, String path) {
        // 岔气只能有害、不叠层；回复倍率在 (0, 1)。
        require(profile.getHarmful() && profile.getMaxStacks() == 1, path, "岔气必须有害、max_stacks 为 1");
        double recovery = profile.getWinding().getRecoveryMultiplier();
        require(Double.isFinite(recovery) && recovery > 0 && recovery < IDENTITY,
                path + ".recovery_multiplier", "回复倍率在 (0, 1)");
    }

    private static void validatePulse(ConditionProfile profile, String path) {
        // 持续伤害和冰冻画面靠固定间隔结算，其余能力不结算所以不许写间隔。
        boolean pulses = profile.hasDamageOverTime() || profile.getFrost();
        if (pulses) {
            long interval = profile.getIntervalMillis();
            require(interval >= MIN_INTERVAL_MILLIS && interval <= MAX_INTERVAL_MILLIS, path + ".interval_millis",
                    "带持续伤害或冰冻画面时结算间隔在 [250, 60000] 毫秒");
        } else {
            require(profile.getIntervalMillis() == 0, path + ".interval_millis", "不结算的状态不写间隔");
        }
        if (profile.hasDamageOverTime()) {
            var dot = profile.getDamageOverTime();
            id(dot.getDamageTypeId(), path + ".damage_over_time.damage_type_id");
            double hp = dot.getDamageHp();
            require(Double.isFinite(hp) && hp > 0 && hp <= MAX_DOT_HP, path + ".damage_over_time.damage_hp",
                    "每次伤害在 (0, 1000]");
        }
    }

    private static void validateLingering(ConditionProfile profile, String path) {
        // 只能是有害、不叠层（档数自己累加）、不定身不结霜；分路时部位不重复、缺省路要写。
        Lingering lingering = profile.getLingering();
        require(profile.getHarmful() && profile.getMaxStacks() == 1, path, "缠身伤势必须有害、max_stacks 为 1");
        require(!profile.getImmobilize() && !profile.getFrost(), path, "缠身伤势不能定身或结霜");
        require(lingering.getMaxTier() >= 1 && lingering.getMaxTier() <= MAX_TIER, path + ".max_tier", "档数在 [1, 5]");
        long rest = lingering.getRestMillisPerTier();
        require(rest >= MIN_REST_MILLIS && rest <= MAX_REST_MILLIS, path + ".rest_millis_per_tier",
                "静养减一档的时间在 [60000, 7200000] 毫秒");
        double hp = lingering.getHpPerTier();
        require(Double.isFinite(hp) && hp > 0 && hp <= MAX_DOT_HP, path + ".hp_per_tier", "每档 HP 在 (0, 1000]");
        require(lingering.getPartRoutesCount() <= MAX_PART_ROUTES, path + ".part_routes", "部位最多 16 条");
        var parts = new HashSet<String>();
        for (PartRoute route : lingering.getPartRoutesList()) {
            localId(route.getPartId(), path + ".part_routes.part_id");
            require(parts.add(route.getPartId()), path + ".part_routes", "部位重复：" + route.getPartId());
            require(known(route.getRoute()), path + ".part_routes.route", "部位要指到一路");
        }
        if (routed(lingering)) {
            require(known(lingering.getDefaultRoute()), path + ".default_route", "分路的伤势要写缺省路");
        } else {
            require(lingering.getDefaultRoute() == InjuryRoute.INJURY_ROUTE_UNSPECIFIED
                    && lingering.getQiRoute() == InjuryRoute.INJURY_ROUTE_UNSPECIFIED, path, "不分路的伤势不写路");
        }
    }

    public static boolean routed(Lingering lingering) {
        // 写了部位表就分路；慢毒这类不分。
        return lingering.getPartRoutesCount() > 0;
    }

    private static boolean known(InjuryRoute route) {
        return route != InjuryRoute.INJURY_ROUTE_UNSPECIFIED && route != InjuryRoute.UNRECOGNIZED;
    }

    /** 一次命中落到哪一路：目录指定 > 耗真元的式 > 打中的部位 > 缺省路；不分路的伤势一律 UNSPECIFIED。 */
    public record RouteFacts(InjuryRoute explicit, boolean qiPowered, String partId) { }

    public static InjuryRoute route(Lingering lingering, RouteFacts facts) {
        // 部位读不到时 partId 为空串。
        if (!routed(lingering)) {
            return InjuryRoute.INJURY_ROUTE_UNSPECIFIED;
        }
        if (known(facts.explicit())) {
            return facts.explicit();
        }
        if (facts.qiPowered() && known(lingering.getQiRoute())) {
            return lingering.getQiRoute();
        }
        for (PartRoute route : lingering.getPartRoutesList()) {
            if (route.getPartId().equals(facts.partId())) {
                return route.getRoute();
            }
        }
        return lingering.getDefaultRoute();
    }

    public static int tiers(Lingering lingering, double hitHp, double strength) {
        // 打进的 HP × 强度，每满一档的 HP 算一档；不是命中（直接挂）时按强度取整。至少一档，最多到上限。
        double amount = strength;
        if (hitHp > 0) {
            amount = hitHp * strength / lingering.getHpPerTier();
        }
        int tiers = (int) Math.ceil(amount - TIER_EPSILON);
        return Math.max(1, Math.min(lingering.getMaxTier(), tiers));
    }

    public static boolean mortal(BodySnapshot body) {
        // 凡人：一条已开的经脉都没有。没绑身体的生物由宿主直接按凡人算。
        return body.meridianStates().stream()
                .noneMatch(state -> state.opening().stage() == MeridianOpening.Stage.OPENED);
    }

    private static void validatePresentation(HitPresentation presentation, String path) {
        // 粒子、声音都必填；声音锚在目标处，和命中声同一处响。
        id(presentation.getParticleId(), path + ".particle_id");
        int count = presentation.getParticleCount();
        require(count >= 1 && count <= MAX_PARTICLES, path + ".particle_count", "粒子数在 [1, 32]");
        require(!presentation.hasHeight() || presentation.getHeight() >= 0 && presentation.getHeight() <= 1,
                path + ".height", "粒子高度是身高的几成，在 [0, 1]");
        require(!presentation.hasForward() || presentation.getForward() >= 0
                        && presentation.getForward() <= MAX_PARTICLE_FORWARD,
                path + ".forward", "粒子往前出的距离是身宽的几倍，在 [0, " + MAX_PARTICLE_FORWARD + "]");
        require(presentation.hasSound(), path + ".sound", "命中声音必填");
        TechniqueSoundCues.validate(presentation.getSound(), path + ".sound");
        require(presentation.getSound().getAnchor() == SoundAnchor.TARGET, path + ".sound.anchor",
                "命中声音锚在目标处（TARGET）");
    }

    private static boolean hasAbility(ConditionProfile profile) {
        // 一个什么都不做的状态多半是写漏了字段。
        return profile.hasMovementSpeedMultiplier() || profile.getImmobilize() || profile.getFrost()
                || profile.hasDamageOverTime() || profile.getAttributesCount() > 0
                || profile.hasDaze() || profile.hasWinding();
    }

    private static void validateAttributes(List<StatusAttribute> attributes, String path) {
        // 同一属性只许一条，免得内容里两条互相抵消看不出来。
        require(attributes.size() <= MAX_ATTRIBUTES, path, "属性修正最多 8 条");
        var seen = new HashSet<String>();
        for (StatusAttribute attribute : attributes) {
            id(attribute.getAttributeId(), path + ".attribute_id");
            require(seen.add(attribute.getAttributeId()), path, "同一属性只能一条：" + attribute.getAttributeId());
            double amount = attribute.getAmount();
            require(Double.isFinite(amount) && amount != 0 && Math.abs(amount) <= MAX_ATTRIBUTE_AMOUNT, path,
                    "属性数值在 [-100, 100] 且不为 0");
            require(attribute.getOperation() != StatusAttributeOperation.STATUS_ATTRIBUTE_OPERATION_UNSPECIFIED
                    && attribute.getOperation() != StatusAttributeOperation.UNRECOGNIZED, path, "属性运算未声明");
        }
    }

    public static void validateTargets(List<TargetStatus> statuses, String path) {
        // 每击最多四条，同一状态不重复；状态 ID 是否已注册由宿主在初始化时核对。
        require(statuses.size() <= MAX_TARGET_STATUSES, path, "命中挂状态最多 4 条");
        var seen = new HashSet<String>();
        for (TargetStatus status : statuses) {
            id(status.getStatusId(), path + ".status_id");
            require(seen.add(status.getStatusId()), path, "同一状态只能一条：" + status.getStatusId());
            long duration = status.getDurationMillis();
            require(duration >= 0 && duration <= MAX_DURATION_MILLIS, path + ".duration_millis",
                    "时长在 [0, 300000] 毫秒");
            if (status.hasStrength()) {
                positive(status.getStrength(), Unit.RATIO, MAX_TARGET_STRENGTH, path + ".strength");
            }
            if (status.hasChance()) {
                positive(status.getChance(), Unit.RATIO, 1, path + ".chance");
            }
            require(status.getRoute() != InjuryRoute.UNRECOGNIZED, path + ".route", "路不认得");
        }
    }

    public static void validateCasterCost(CasterCost cost, String path) {
        // 出招代价：一到四条，每条写明伤在哪一路；固定一档必中，不写强度、几率、时长、饶凡人。
        String at = path + ".statuses";
        require(cost.getStatusesCount() > 0, at, "出招代价至少一条");
        validateTargets(cost.getStatusesList(), at);
        for (TargetStatus status : cost.getStatusesList()) {
            require(known(status.getRoute()), at + ".route", "出招代价要写伤在哪一路");
            require(!status.hasStrength() && !status.hasChance(), at, "出招代价固定一档、必定挂上");
            require(status.getDurationMillis() == 0, at + ".duration_millis", "出招代价是缠身伤势，不写时长");
            require(!status.getSparesMortals(), at + ".spares_mortals", "出招代价挂在施放者自己身上，不分凡人");
        }
        localId(cost.getMessageKey(), path + ".message_key");
    }

    public static void validateScaling(BodyScaling scaling, Map<String, TechniqueSlot> slots) {
        // 只读组织槽：器官和经脉没有力量、爆发、耐力这三项能力。
        String path = "body_scaling";
        int count = scaling.getSlotIdsCount();
        require(count >= 1 && count <= MAX_SCALING_SLOTS && Set.copyOf(scaling.getSlotIdsList()).size() == count,
                path + ".slot_ids", "1–8 个不重复的槽");
        for (String id : scaling.getSlotIdsList()) {
            localId(id, path + ".slot_ids");
            TechniqueSlot slot = slots.get(id);
            require(slot != null && slot.getModule() == ModuleKind.TISSUE, path + ".slot_ids", "要指向本式的组织槽");
        }
        require(scaling.getAbility() != BodyAbility.BODY_ABILITY_UNSPECIFIED
                && scaling.getAbility() != BodyAbility.UNRECOGNIZED, path + ".ability", "能力未声明");
        double minimum = positive(scaling.getMinimum(), Unit.RATIO, 1, path + ".minimum");
        double maximum = quantity(scaling.getMaximum(), Unit.RATIO, 1, MAX_BODY_SCALE, path + ".maximum");
        require(minimum <= maximum, path, "下限不能大于上限");
    }

    public static double bodyScale(BodySnapshot body, BodyScaling scaling, Iterable<BoundSlot> binding) {
        // 只算声明的那几个槽，再夹到上下限。
        var slots = new ArrayList<BoundSlot>();
        for (BoundSlot slot : binding) {
            if (scaling.getSlotIdsList().contains(slot.getSlotId())) {
                slots.add(slot);
            }
        }
        OptionalDouble ratio = abilityRatio(body, scaling.getAbility(), slots);
        if (ratio.isEmpty()) {
            return IDENTITY;
        }
        double capped = Math.min(scaling.getMaximum().getValue(), ratio.getAsDouble());
        return Math.max(scaling.getMinimum().getValue(), capped);
    }

    static OptionalDouble abilityRatio(BodySnapshot body, BodyAbility ability, Iterable<BoundSlot> slots) {
        // 和伤害附属的肌力系数同一读法：这些槽里的肌肉当下可用能力之和 ÷ 模板基础能力之和；没有肌肉就没有比值。
        double available = 0;
        double base = 0;
        for (BoundSlot slot : slots) {
            if (slot.getModule() != ModuleKind.TISSUE) {
                continue;
            }
            for (String tissueId : slot.getModuleIdsList()) {
                var id = new Anatomy.TissueId(tissueId);
                available += ability(TissueCapabilities.available(body, id), ability);
                base += ability(baseCapacity(body, id), ability);
            }
        }
        if (!(base > 0) || !Double.isFinite(available)) {
            return OptionalDouble.empty();
        }
        return OptionalDouble.of(available / base);
    }

    private static Anatomy.TissueCapacity baseCapacity(BodySnapshot body, Anatomy.TissueId id) {
        // 模板定义的基础能力，不含伤势、疲劳和修正。
        return body.structure().tissues().stream()
                .filter(tissue -> tissue.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("绑定的组织不在身体里：" + id.value()))
                .capacity();
    }

    private static double ability(Anatomy.TissueCapacity capacity, BodyAbility ability) {
        // 三项能力各取对应的量纲。
        return switch (ability) {
            case STRENGTH -> capacity.strengthNewtons();
            case BURST -> capacity.burstWatts();
            case ENDURANCE -> capacity.enduranceJoules();
            default -> throw new IllegalArgumentException("身体加成能力未声明");
        };
    }

    public static Dose dose(TargetStatus status, long defaultDurationMillis, double bodyScale) {
        // 强度和时长都乘身体加成；时长仍不超过状态时长上限。
        double strength = IDENTITY;
        if (status.hasStrength()) {
            strength = status.getStrength().getValue();
        }
        long duration = status.getDurationMillis();
        if (duration == 0) {
            duration = defaultDurationMillis;
        }
        long scaled = Math.min(MAX_DURATION_MILLIS, Math.round(duration * bodyScale));
        return new Dose(strength * bodyScale, Math.max(1, scaled));
    }

    public static int amplifier(double strength) {
        // 至少一档；超过上限的强度封顶。
        long steps = Math.round(strength / STRENGTH_STEP);
        long clamped = Math.max(1, Math.min(MAX_AMPLIFIER + 1L, steps));
        return (int) (clamped - 1);
    }

    public static double strength(int amplifier) {
        // amplifier 的反算。
        return (amplifier + 1) * STRENGTH_STEP;
    }

    public static Level merge(Level existing, Level incoming, int maxStacks) {
        // 不叠：强度取大、时长取长；可叠：强度累加到单次的 maxStacks 倍为止、时长刷新为新的一次。
        if (existing == null) {
            return incoming;
        }
        if (maxStacks <= 1) {
            int amplifier = Math.max(existing.amplifier(), incoming.amplifier());
            return new Level(amplifier, Math.max(existing.ticks(), incoming.ticks()));
        }
        double cap = strength(incoming.amplifier()) * maxStacks;
        double total = Math.min(cap, strength(existing.amplifier()) + strength(incoming.amplifier()));
        int amplifier = Math.max(existing.amplifier(), amplifier(total));
        return new Level(amplifier, incoming.ticks());
    }

    public static double movementMultiplier(ConditionProfile profile, double strength) {
        // 强度 1 时取声明的倍率；强度越高减速越多，0 到 1 之间夹住。定身直接为 0。
        if (profile.getImmobilize()) {
            return 0;
        }
        if (!profile.hasMovementSpeedMultiplier()) {
            return IDENTITY;
        }
        double slowdown = (IDENTITY - profile.getMovementSpeedMultiplier()) * strength;
        return Math.max(0, Math.min(IDENTITY, IDENTITY - slowdown));
    }

    public static double dazeTempo(Daze daze, double strength) {
        // 强度 1 取声明倍率，越重越慢，最慢到 MIN_DAZE_TEMPO。
        return Math.max(MIN_DAZE_TEMPO, IDENTITY - (IDENTITY - daze.getTempoMultiplier()) * strength);
    }

    public static double aimSpreadDegrees(Daze daze, double strength) {
        // 按强度线性放大，封顶 30 度。
        return Math.min(MAX_AIM_SPREAD_DEGREES, daze.getAimSpreadDegrees() * strength);
    }

    public static double viewSwayDegrees(Daze daze, double strength) {
        // 按强度线性放大，封顶 5 度。
        return Math.min(MAX_VIEW_SWAY_DEGREES, daze.getViewSwayDegrees() * strength);
    }

    public static double windedRecovery(Winding winding, double strength) {
        // 强度 1 取声明倍率，越重回得越慢，最低到 MIN_WINDED_RECOVERY。
        return Math.max(MIN_WINDED_RECOVERY, IDENTITY - (IDENTITY - winding.getRecoveryMultiplier()) * strength);
    }

    private static void require(boolean satisfied, String path, String message) {
        // 条件不成立时按目录校验错误抛出。
        if (!satisfied) {
            throw TechniqueErrors.invalid(path, message);
        }
    }
}
