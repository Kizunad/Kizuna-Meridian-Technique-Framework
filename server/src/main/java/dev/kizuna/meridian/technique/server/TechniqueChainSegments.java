package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.BodyActivity;
import dev.kizuna.meridian.server.AddonRegistry;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static dev.kizuna.meridian.technique.server.TechniqueValues.*;

/**
 * 整套连招（真炁功法）的后续各段：到段起点另扣本段真元，付不起整套断开；段起势里受僵直整套断开。
 * 段可另带属性真元：付得起本段的附行才生效，付不起本段照出、不附行。
 * 时刻和做功、打击用同一投影：起手时刻加（目录偏移减剪辑起点）按起手速度缩放。
 */
final class TechniqueChainSegments {
    static final int MAX_SEGMENTS = 16;

    private TechniqueChainSegments() {
        // 已付段数随施放保存在身体里，这里不另存游标。
    }

    /** 一次推进到段起点的结果：身体（可能已扣费）和整套是否在此断开。 */
    record Payment(BodySnapshot body, boolean broken) { }

    static void validate(AddonRegistry addons, Map<String, TechniqueSlot> slots, TechniqueDefinition definition) {
        // 段只用于有限施放；段起点落在起手之后、收势之前，严格递增，首击不早于段起点。
        List<ChainSegment> segments = definition.getSegmentsList();
        if (segments.isEmpty()) {
            return;
        }
        if (segments.size() > MAX_SEGMENTS) {
            throw TechniqueErrors.invalid("segments", "连招段数超限");
        }
        if (TechniqueSustained.enabled(definition) || definition.hasMaintainedBreathing()) {
            throw TechniqueErrors.invalid("segments", "持续式和运功式不能分段");
        }
        CastPhases phases = definition.getPhases();
        long warmup = phases.getWarmupMillis();
        long duration = TechniqueDefinitions.durationMillis(phases);
        long previous = warmup;
        for (int index = 0; index < segments.size(); index++) {
            ChainSegment segment = segments.get(index);
            String path = "segments[" + index + "]";
            long start = segment.getStartMillis();
            long strike = segment.getStrikeMillis();
            if (start <= previous || start >= duration) {
                throw TechniqueErrors.invalid(path + ".start_millis", "段起点须晚于起手结束和上一段、早于收势结束");
            }
            if (strike < start || strike > duration) {
                throw TechniqueErrors.invalid(path + ".strike_millis", "段首击须在段起点到收势结束之间");
            }
            if (segment.getQiCount() > MAX_COSTS) {
                throw TechniqueErrors.invalid(path + ".qi", "费用条数超限");
            }
            TechniqueDefinitions.validateQi(addons, slots, segment.getQiList(), path + ".qi");
            validateInfusionQi(addons, slots, definition, index);
            previous = start;
        }
    }

    private static void validateInfusionQi(AddonRegistry addons, Map<String, TechniqueSlot> slots,
                                           TechniqueDefinition definition, int index) {
        // 属性真元只认按属性扣；本式唯一的附行须落在本段且属性一致，否则付了也没有东西可附。
        ChainSegment segment = definition.getSegments(index);
        if (segment.getInfusionQiCount() == 0) {
            return;
        }
        String path = "segments[" + index + "].infusion_qi";
        if (segment.getInfusionQiCount() > MAX_COSTS) {
            throw TechniqueErrors.invalid(path, "费用条数超限");
        }
        TechniqueDefinitions.validateQi(addons, slots, segment.getInfusionQiList(), path);
        Optional<TechniqueEffect> infusion = definition.getEffectsList().stream()
                .filter(TechniqueEffect::hasElementalInfusion)
                .findFirst();
        if (infusion.isEmpty() || segmentAt(definition, infusion.get().getAtMillis()) != index) {
            throw TechniqueErrors.invalid(path, "填了属性真元的段里须有本式的附行");
        }
        String attribute = infusion.get().getElementalInfusion().getAttribute();
        for (QiCost qi : segment.getInfusionQiList()) {
            boolean anyAttribute = qi.getMatching() == QiCostMatching.ANY_ATTRIBUTE_AT_LEAST_PHASE;
            if (anyAttribute || !qi.getAttribute().equals(attribute)) {
                throw TechniqueErrors.invalid(path + ".attribute", "属性真元须按附行的属性扣");
            }
        }
    }

    private static int segmentAt(TechniqueDefinition definition, long atMillis) {
        // 目录时刻落在哪一段（从 0 起的下标）：段起点到下一段起点；首段起点之前属于起手那一段，记 -1。
        int found = -1;
        List<ChainSegment> segments = definition.getSegmentsList();
        for (int index = 0; index < segments.size(); index++) {
            if (atMillis >= segments.get(index).getStartMillis()) {
                found = index;
            }
        }
        return found;
    }

    static boolean withholdsInfusion(TechniqueDefinition definition, ActiveCast active, long atMillis) {
        // 附行所在的段要属性真元、本次施放那一段却没付上时，这一次不附行；其余情况照常附。
        int index = segmentAt(definition, atMillis);
        if (index < 0 || definition.getSegments(index).getInfusionQiCount() == 0) {
            return false;
        }
        return !active.getInfusedSegmentsList().contains(index + 1);
    }

    static long scheduled(ActiveCast active, long offsetMillis) {
        // 剪辑起点前的段（承接跳过的部分）按起手时刻计，起手时不补收也不会被当成未到。
        long relative = Math.max(0, offsetMillis - active.getClipStartMillis());
        return active.getStartedMillis() + TechniqueTempo.scale(relative, TechniqueTempo.multiplier(active));
    }

    static long boundary(TechniqueDefinition definition, ActiveCast active, long previousMillis, long nowMillis) {
        // 逐个段起点推进，保证前段效果先发、本段先扣费再出手。
        if (previousMillis < active.getStartedMillis()) {
            return nowMillis;
        }
        for (ChainSegment segment : definition.getSegmentsList()) {
            long at = scheduled(active, segment.getStartMillis());
            if (at > previousMillis && at <= nowMillis) {
                return at;
            }
        }
        return nowMillis;
    }

    static boolean startsAt(TechniqueDefinition definition, ActiveCast active, long millis) {
        // 本次推进的边界是否恰好是一个尚未付费的段起点。
        List<ChainSegment> segments = definition.getSegmentsList();
        for (int index = active.getPaidSegments(); index < segments.size(); index++) {
            if (scheduled(active, segments.get(index).getStartMillis()) == millis) {
                return true;
            }
        }
        return false;
    }

    static Payment payDue(TechniqueHost host, TechniqueDefinition definition, TechniqueAddonCostPayers payers,
                          BodySnapshot body, long boundaryMillis) {
        // 到点的段逐段扣费；付不起的那一段不写费用，整套在此断开，已付的不退。
        List<ChainSegment> segments = definition.getSegmentsList();
        TechniqueProgress progress = TechniqueState.read(body);
        ActiveCast active = progress.getActiveCast();
        int paid = active.getPaidSegments();
        BodySnapshot current = body;
        while (paid < segments.size() && scheduled(active, segments.get(paid).getStartMillis()) <= boundaryMillis) {
            Optional<BodyActivity> activity = TechniqueActivities.segmentPayment(
                    current, definition, segments.get(paid), paid + 1, payers);
            if (activity.isEmpty()) {
                return new Payment(current, true);
            }
            String requestId = "technique_segment_" + active.getRequest().getCastId() + "_" + (paid + 1);
            long revision = current.revision();
            TechniqueHost.Commit commit = host.submit(new TechniqueHost.Submission(requestId, revision,
                    activity.get()));
            if (commit.revision() != revision + 1 || !commit.activity().equals(activity.get())) {
                throw new IllegalStateException("宿主返回的连招段费回执与计划不一致");
            }
            current = host.inspect().body();
            active = TechniqueState.read(current).getActiveCast();
            paid = active.getPaidSegments();
        }
        return new Payment(current, false);
    }

    static boolean staggerable(TechniqueDefinition definition, ActiveCast active, long nowMillis) {
        // 现在是否落在一个可打断段的起势里：[段起点, 段首击)。
        for (ChainSegment segment : definition.getSegmentsList()) {
            if (!segment.getInterruptibleByDamage()) {
                continue;
            }
            long start = scheduled(active, segment.getStartMillis());
            long strike = scheduled(active, segment.getStrikeMillis());
            if (nowMillis >= start && nowMillis < strike) {
                return true;
            }
        }
        return false;
    }

    static long nextWindupEnd(TechniqueDefinition definition, ActiveCast active, long nowMillis) {
        // 预报用：当前可打断段起势还剩多久结束；不在可打断起势里时为 0。
        for (ChainSegment segment : definition.getSegmentsList()) {
            long start = scheduled(active, segment.getStartMillis());
            long strike = scheduled(active, segment.getStrikeMillis());
            if (segment.getInterruptibleByDamage() && nowMillis >= start && nowMillis < strike) {
                return strike - nowMillis;
            }
        }
        return 0;
    }
}
