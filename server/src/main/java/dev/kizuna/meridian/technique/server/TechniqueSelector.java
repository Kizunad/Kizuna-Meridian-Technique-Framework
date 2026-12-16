package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

/** 不依赖原版 Goal 或 Brain 的纯 Java 功法选择器。 */
public final class TechniqueSelector {
    private static final double DISTANCE_BONUS = 0.25;
    private static final double FLEEING_COMBAT_BONUS = 0.5;
    private static final double SECONDARY_CONTEXT_FACTOR = 0.5;
    /** 接续此刻成立的式，分数再乘的倍率；占位，config/meridian-technique-exploit-ai.toml 的 ready_weight 可改。 */
    public static final double DEFAULT_EXPLOIT_READY_WEIGHT = 2;
    /** 接续倍率最高到这么多，免得一条配置把别的式全挤出加权池。 */
    public static final double MAX_EXPLOIT_READY_WEIGHT = 10;
    private static volatile double exploitReadyWeight = DEFAULT_EXPLOIT_READY_WEIGHT;

    private TechniqueSelector() {
        // 选择过程只读取调用方提供的快照，不保存随机数或身体状态。
    }

    public enum TargetState {
        ENGAGED,
        FLEEING
    }

    public static boolean isOrdinarySupport(TechniqueDefinition definition) {
        // 独立防御角色不进入接敌准备、恢复或机动的辅助选式。
        return switch (definition.getAiHints().getSupport().getRole()) {
            case AI_ROLE_PREPARE, AI_ROLE_RECOVER, AI_ROLE_REPOSITION -> true;
            default -> false;
        };
    }

    public enum Visibility { VISIBLE, HIDDEN }

    public enum Approach { APPROACHING, NOT_APPROACHING }

    public enum Ammunition { AVAILABLE, UNAVAILABLE }

    public record TargetContext(TargetDistanceBand distanceBand, Visibility visibility,
                                double speedMetersPerSecond, Approach approach, Ammunition ammunition,
                                Set<ProjectileWeaponCategory> reserveWeapons) {
        public TargetContext {
            // 远程 AI 事实由宿主提供，速度和武器集合先固定成不可变快照。
            if (distanceBand == null || distanceBand == TargetDistanceBand.UNRECOGNIZED
                    || distanceBand == TargetDistanceBand.TARGET_DISTANCE_BAND_UNSPECIFIED
                    || visibility == null || approach == null || ammunition == null
                    || !Double.isFinite(speedMetersPerSecond) || speedMetersPerSecond < 0
                    || speedMetersPerSecond > TechniqueValues.MAX_SPEED) {
                throw new IllegalArgumentException("远程 AI 情境参数非法");
            }
            reserveWeapons = Set.copyOf(reserveWeapons);
            if (reserveWeapons.stream().anyMatch(weapon -> weapon == null
                    || weapon == ProjectileWeaponCategory.UNRECOGNIZED
                    || weapon == ProjectileWeaponCategory.PROJECTILE_WEAPON_CATEGORY_UNSPECIFIED)) {
                throw new IllegalArgumentException("备用武器类别非法");
            }
        }
    }

    /**
     * AI 情境。{@code weaponLengthMeters} 是宿主手上兵器的长度：持兵器的式实际够得着出手距离加兵器长度，
     * 选式时这类式的最远距离跟着加长；空手和不打人的式不受影响。
     */
    public record Situation(long nowMillis, double selfHpRatio, double selfQiRatio,
                            double targetDistanceMeters, TargetState targetState,
                            double effectiveLegForceNewtons, double weaponLengthMeters) {
        public Situation(long nowMillis, double selfHpRatio, double selfQiRatio,
                         double targetDistanceMeters, TargetState targetState) {
            this(nowMillis, selfHpRatio, selfQiRatio, targetDistanceMeters, targetState, 0, 0);
        }

        public Situation(long nowMillis, double selfHpRatio, double selfQiRatio,
                         double targetDistanceMeters, TargetState targetState, double effectiveLegForceNewtons) {
            this(nowMillis, selfHpRatio, selfQiRatio, targetDistanceMeters, targetState, effectiveLegForceNewtons, 0);
        }

        public Situation {
            // AI 输入来自宿主，先拒绝无界数值，避免权重计算产生 NaN。
            if (nowMillis < 0 || !ratio(selfHpRatio) || !ratio(selfQiRatio)
                    || !Double.isFinite(targetDistanceMeters) || targetDistanceMeters < 0
                    || targetState == null || !Double.isFinite(effectiveLegForceNewtons)
                    || effectiveLegForceNewtons < 0 || !Double.isFinite(weaponLengthMeters)
                    || weaponLengthMeters < 0) {
                throw new IllegalArgumentException("AI 情境参数非法");
            }
        }
    }

    public record Availability(Map<TechniqueReference, BindingOutcome> bindings,
                               Set<TechniqueReference> affordable,
                               Map<String, Long> cooldownEnds) {
        public Availability {
            // 绑定、费用和冷却是同一权威快照的筛选结果，构造后不再允许外部修改。
            bindings = Map.copyOf(bindings);
            affordable = Set.copyOf(affordable);
            cooldownEnds = Map.copyOf(cooldownEnds);
            for (long cooldownEnd : cooldownEnds.values()) {
                if (cooldownEnd < 0) {
                    throw new IllegalArgumentException("AI 冷却时刻不能为负");
                }
            }
        }
    }

    public enum CombatFact {
        TARGET_SHIELDING,
        SURROUNDED,
        UNDER_ATTACK,
        PURSUED,
        TARGET_BEHIND,
        TARGET_AIRBORNE,
        SELF_FLEEING,
        TARGET_CASTING,
        TARGET_DOWNED,
        TARGET_ARMORED
    }

    /**
     * 战斗情境。{@code exploitTarget} 是对手此刻身上的东西（宿主用 {@code TechniqueExploitScope.read} 读，
     * 和结算读的是同一份、同一个门槛）；没给的宿主不看接续。
     */
    public record CombatContext(Set<CombatFact> facts, TechniqueProgress progress,
                                Optional<TargetContext> target,
                                Optional<TechniqueExploits.TargetState> exploitTarget) {
        public CombatContext(Set<CombatFact> facts, TechniqueProgress progress) {
            // 近战情境没有远程观察，不为射击凭空补造目标或弹药事实。
            this(facts, progress, Optional.empty());
        }

        public CombatContext(Set<CombatFact> facts, TechniqueProgress progress, Optional<TargetContext> target) {
            // 没读对手现状的旧宿主照旧，不看接续。
            this(facts, progress, target, Optional.empty());
        }

        public CombatContext {
            // 事实由宿主观察，承接则始终读取同一身体的可信进度。
            facts = Set.copyOf(facts);
            TechniqueState.validate(progress);
            Objects.requireNonNull(target);
            Objects.requireNonNull(exploitTarget);
        }
    }

    /** 开服时按配置设接续倍率；(1, 10] 之外拒绝。 */
    public static void exploitReadyWeight(double weight) {
        if (!(weight > 1 && weight <= MAX_EXPLOIT_READY_WEIGHT)) {
            throw new IllegalArgumentException("接续倍率要大于 1、不超过 " + MAX_EXPLOIT_READY_WEIGHT + "：" + weight);
        }
        exploitReadyWeight = weight;
    }

    /** 此刻用的接续倍率。 */
    public static double exploitReadyWeight() {
        return exploitReadyWeight;
    }

    public record Context(TechniqueRegistry registry, Situation situation, Availability availability,
                          CombatContext combat) {
        public Context(TechniqueRegistry registry, Situation situation, Availability availability) {
            // 既有宿主没有战斗事实时使用空进度，不凭空制造承接机会。
            this(registry, situation, availability, new CombatContext(Set.of(), TechniqueState.empty()));
        }

        public Context {
            // 目录与可用性结果必须来自同一轮 AI 查询，避免使用过期绑定。
            Objects.requireNonNull(registry);
            Objects.requireNonNull(situation);
            Objects.requireNonNull(availability);
            Objects.requireNonNull(combat);
        }
    }

    public static Optional<TechniqueReference> choose(Context context,
                                                       Collection<KnownTechnique> known,
                                                       Random random) {
        // 过滤完成后再按稳定顺序计算权重，确保相同种子不会受 Map 或目录加载顺序
        // 影响。
        Objects.requireNonNull(context);
        Objects.requireNonNull(known);
        Objects.requireNonNull(random);
        List<KnownTechnique> ordered = uniqueKnown(known);
        var candidates = new ArrayList<Weighted>();
        for (KnownTechnique entry : ordered) {
            addCandidate(context, entry, candidates);
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return weightedChoice(candidates, random);
    }

    public static Optional<TechniqueDefinition> chooseDefinition(Context context,
                                                                  Collection<KnownTechnique> known,
                                                                  Random random) {
        // 需要完整定义的宿主可以复用同一选择结果，不重新抽样或计算权重。
        return choose(context, known, random).flatMap(context.registry()::find);
    }

    private static List<KnownTechnique> uniqueKnown(Collection<KnownTechnique> known) {
        // 同一精确版本重复出现时保留第一条可信记录，再按身份排序。
        Map<TechniqueReference, KnownTechnique> unique = new HashMap<>();
        for (KnownTechnique entry : known) {
            if (entry.hasTechnique()) {
                unique.putIfAbsent(entry.getTechnique(), entry);
            }
        }
        return unique.values().stream()
                .sorted(Comparator.comparing((KnownTechnique item) -> item.getTechnique().getId())
                        .thenComparingInt(item -> item.getTechnique().getVersion()))
                .toList();
    }

    private static void addCandidate(Context context, KnownTechnique known,
                                     List<Weighted> candidates) {
        // 分数入口统一完成可用性筛选，抽样不重复计算承接窗口。
        TechniqueReference reference = known.getTechnique();
        double weight = score(context, known);
        if (Double.isFinite(weight) && weight > 0) {
            candidates.add(new Weighted(reference, weight));
        }
    }

    public static boolean castable(Context context, KnownTechnique known, TechniqueDefinition definition) {
        // 绑定、费用、冷却和承接窗口满足即可施放；不看距离与 AI 角色，宿主大脑
        // 筛辅助式和打断式时复用。
        TechniqueReference reference = known.getTechnique();
        BindingOutcome binding = context.availability().bindings().get(reference);
        if (binding == null || !binding.hasBinding()
                || !context.availability().affordable().contains(reference)) {
            return false;
        }
        long cooldownEnd = context.availability().cooldownEnds()
                .getOrDefault(definition.getId(), 0L);
        return context.situation().nowMillis() >= cooldownEnd && combatAvailable(context, definition);
    }

    private static boolean available(Context context, KnownTechnique known,
                                     TechniqueDefinition definition) {
        // 可施放、有 AI 提示、不是辅助式且距离落在提示区间内才允许进入加权池。
        if (!definition.hasAiHints() || !castable(context, known, definition)) {
            return false;
        }
        AiHints hints = definition.getAiHints();
        if (hints.getSupport().getRole() != AiRole.AI_ROLE_UNSPECIFIED) {
            return false;
        }
        TargetDistanceBand requiredBand = hints.getCombat().getTargetDistanceBand();
        Optional<TargetContext> target = context.combat().target();
        if (definition.hasProjectileWeapon() && target.isEmpty()) {
            return false;
        }
        if (requiredBand != TargetDistanceBand.TARGET_DISTANCE_BAND_UNSPECIFIED
                && (target.isEmpty() || requiredBand != target.orElseThrow().distanceBand())) {
            return false;
        }
        double distance = context.situation().targetDistanceMeters();
        if (distance < hints.getMinimumDistance().getValue()
                || distance > maximumDistance(context.situation(), definition, hints)) {
            return false;
        }
        return !hints.getCombat().hasMinimumLegForce()
                || context.situation().effectiveLegForceNewtons() >= hints.getCombat()
                        .getMinimumLegForce().getValue();
    }

    private static boolean combatAvailable(Context context, TechniqueDefinition definition) {
        // 有当前施放或只能承接时必须存在合法窗口，冷却和曲线限制仍然有效。
        TechniqueProgress progress = context.combat().progress();
        long now = context.situation().nowMillis();
        Optional<FollowUp> transition = TechniqueFollowUps.available(definition, progress, now);
        if ((progress.hasActiveCast() || definition.getFollowUp().getOnlyFollowUp()) && transition.isEmpty()) {
            return false;
        }
        if (now < progress.getCooldownsOrDefault(definition.getId(), 0)
                || now < progress.getCurveEndsOrDefault(definition.getId(), 0)) {
            return false;
        }
        long clipStart = transition.map(FollowUp::getStartMillis).orElse(0L);
        long warmup = definition.getPhases().getWarmupMillis() - clipStart;
        CombatAiHints hints = definition.getAiHints().getCombat();
        if (context.combat().facts().contains(CombatFact.UNDER_ATTACK)
                && hints.hasMaximumWarmupUnderAttackMillis()
                && warmup > hints.getMaximumWarmupUnderAttackMillis()) {
            return false;
        }
        return !hints.hasLongWarmupMillis() || warmup < hints.getLongWarmupMillis()
                || context.situation().targetDistanceMeters() <= hints.getMaximumLongWarmupDistance().getValue();
    }

    public static double score(Context context, KnownTechnique known) {
        // 宿主可查看单个候选分数；不可用候选固定为零，情境不会改变真实伤害或时长。
        TechniqueDefinition definition = context.registry().find(known.getTechnique()).orElse(null);
        if (definition == null || !available(context, known, definition)) {
            return 0;
        }
        double base = weight(context.situation(), definition, known);
        CombatAiHints hints = definition.getAiHints().getCombat();
        double result = base;
        for (CombatFact fact : context.combat().facts()) {
            Quantity multiplier = switch (fact) {
                case TARGET_SHIELDING -> hints.getTargetShieldingWeight();
                case SURROUNDED -> hints.getSurroundedWeight();
                case UNDER_ATTACK -> hints.getUnderAttackWeight();
                case PURSUED -> hints.getPursuedWeight();
                case TARGET_BEHIND -> hints.getTargetBehindWeight();
                case TARGET_AIRBORNE -> hints.getTargetAirborneWeight();
                case SELF_FLEEING -> hints.getSelfFleeingWeight();
                case TARGET_CASTING -> hints.getTargetCastingWeight();
                case TARGET_DOWNED -> hints.getTargetDownedWeight();
                case TARGET_ARMORED -> hints.getTargetArmoredWeight();
            };
            if (multiplier.hasValue()) {
                result *= multiplier.getValue();
            }
        }
        if (exploitReady(definition, context.combat().exploitTarget())) {
            result *= exploitReadyWeight;
        }
        double rangedWeight = contextWeight(result, context.combat().target(), hints);
        if (!Double.isFinite(rangedWeight)) {
            return 0;
        }
        return rangedWeight;
    }

    static boolean exploitReady(TechniqueDefinition definition, Optional<TechniqueExploits.TargetState> target) {
        // 这一式里有一下打击写了接续、对手此刻正好满足：只影响挑哪一式，不改伤害、时序、冷却。
        if (target.isEmpty()) {
            return false;
        }
        TechniqueExploits.TargetState state = target.orElseThrow();
        for (TechniqueEffect effect : definition.getEffectsList()) {
            if (effect.hasWeaponStrike() && effect.getWeaponStrike().hasExploit()
                    && TechniqueExploits.holds(effect.getWeaponStrike().getExploit(), state)) {
                return true;
            }
            if (effect.hasLimbStrike() && effect.getLimbStrike().hasExploit()
                    && TechniqueExploits.holds(effect.getLimbStrike().getExploit(), state)) {
                return true;
            }
        }
        return false;
    }

    private static double contextWeight(double base, Optional<TargetContext> target, CombatAiHints hints) {
        // 远程事实只影响 AI 权重，不改变功法的真实倍率、目标或时序。
        if (target.isEmpty()) {
            return base;
        }
        TargetContext facts = target.orElseThrow();
        double visibilityWeight = 1;
        if (facts.visibility() == Visibility.HIDDEN && hints.hasTargetHiddenWeight()) {
            visibilityWeight = hints.getTargetHiddenWeight().getValue();
        }
        double movementWeight = 1;
        if (facts.speedMetersPerSecond() > 0 && hints.hasTargetMovingWeight()) {
            movementWeight = hints.getTargetMovingWeight().getValue();
        }
        double approachWeight = 1;
        if (facts.approach() == Approach.APPROACHING && hints.hasSelfApproachedWeight()) {
            approachWeight = hints.getSelfApproachedWeight().getValue();
        }
        double ammunitionWeight = 1;
        if (facts.ammunition() == Ammunition.AVAILABLE && hints.hasAmmunitionWeight()) {
            ammunitionWeight = hints.getAmmunitionWeight().getValue();
        }
        double reserveWeaponWeight = 1;
        if (!facts.reserveWeapons().isEmpty() && hints.hasReserveWeaponWeight()) {
            reserveWeaponWeight = hints.getReserveWeaponWeight().getValue();
        }
        return base * visibilityWeight * movementWeight * approachWeight * ammunitionWeight * reserveWeaponWeight;
    }

    private static double weight(Situation situation, TechniqueDefinition definition,
                                KnownTechnique known) {
        // 缺省熟练度保留基础系数一，熟练度只把 AI 权重加成到一至二。
        // 费用、曲线和施放时长仍由目录决定。
        AiHints hints = definition.getAiHints();
        double categoryWeight = hints.getCategoryWeight().getValue();
        double proficiency = 0;
        if (known.getProficiency().hasValue()) {
            proficiency = known.getProficiency().getValue();
        }
        if (!Double.isFinite(proficiency) || proficiency < 0 || proficiency > 1) {
            return 0;
        }
        double proficiencyBonus = 1 + proficiency;
        return categoryWeight * proficiencyBonus * situationWeight(situation, definition, hints);
    }

    private static double situationWeight(Situation situation, TechniqueDefinition definition,
                                          AiHints hints) {
        // 阈值表达当前压力，距离越近越适合当前目标；逃跑目标提高攻击和移动倾向。
        double hpPressure = Math.max(0, hints.getMaximumHpRatio().getValue()
                - situation.selfHpRatio());
        double qiReadiness = Math.max(0, situation.selfQiRatio()
                - hints.getMinimumQiRatio().getValue());
        double maximum = maximumDistance(situation, definition, hints);
        double distanceSpan = maximum - hints.getMinimumDistance().getValue();
        double distanceFit = 1;
        if (distanceSpan > 0) {
            distanceFit += DISTANCE_BONUS * (maximum - situation.targetDistanceMeters()) / distanceSpan;
        }
        double contextFit = switch (definition.getCategory()) {
            case RECOVERY -> 1 + hpPressure;
            case CULTIVATION -> 1 + qiReadiness;
            case DEFENSE -> 1 + hpPressure * SECONDARY_CONTEXT_FACTOR;
            case BUFF -> 1 + qiReadiness * SECONDARY_CONTEXT_FACTOR;
            case ATTACK, MOVEMENT -> fleeingBonus(situation.targetState());
            default -> 1;
        };
        return Math.max(0, distanceFit * contextFit);
    }

    static double maximumDistance(Situation situation, TechniqueDefinition definition, AiHints hints) {
        // 持兵器打人的式，最远距离加上宿主手上兵器的长度，和判定的规则一致。
        double maximum = hints.getMaximumDistance().getValue();
        if (definition.getEffectsList().stream().anyMatch(TechniqueEffect::hasWeaponStrike)) {
            return maximum + situation.weaponLengthMeters();
        }
        return maximum;
    }

    private static double fleeingBonus(TargetState targetState) {
        // 目标逃跑时攻击和移动功法更值得优先考虑，其他情境保持基础权重。
        if (targetState == TargetState.FLEEING) {
            return 1 + FLEEING_COMBAT_BONUS;
        }
        return 1;
    }

    private static Optional<TechniqueReference> weightedChoice(List<Weighted> candidates,
                                                                Random random) {
        // 使用一次带种子随机数，最后一个候选吸收浮点舍入余数。
        double total = candidates.stream().mapToDouble(Weighted::weight).sum();
        if (!Double.isFinite(total) || total <= 0) {
            return Optional.empty();
        }
        double target = random.nextDouble() * total;
        double accumulated = 0;
        for (Weighted candidate : candidates) {
            accumulated += candidate.weight();
            if (target < accumulated) {
                return Optional.of(candidate.reference());
            }
        }
        return Optional.of(candidates.get(candidates.size() - 1).reference());
    }

    private static boolean ratio(double value) {
        // 比例只接受闭区间 [0, 1]，不让非法宿主输入污染所有候选权重。
        return Double.isFinite(value) && value >= 0 && value <= 1;
    }

    private record Weighted(TechniqueReference reference, double weight) { }
}
