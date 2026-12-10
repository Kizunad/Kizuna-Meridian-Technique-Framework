package dev.kizuna.meridian.technique.server;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Placement;

import java.util.Set;

import static dev.kizuna.meridian.technique.server.TechniqueValues.localId;

/** 落点的纯规则：给出俯仰差和目标是否倒地，选这一下落在哪个部位组。不读世界，俯仰由宿主量。 */
public final class TechniquePlacements {
    /** 躺着的人只扫得到身子：这两组在目标倒地时落到躯干。 */
    private static final Set<String> STANDING_ONLY = Set.of("head", "arms");
    private static final String TORSO = "torso";
    private static final double MAX_THRESHOLD_DEGREES = 90;

    private TechniquePlacements() {
        // 只有静态规则。
    }

    /** 低头、抬头各要偏过多少度才换组；度数都在 (0, 90) 里。 */
    public record Thresholds(double lowDegrees, double highDegrees) {
        public static final Thresholds DEFAULT = new Thresholds(20, 15);

        public Thresholds {
            // 0 会让平视也落到偏移组，90 以上永远到不了，两头都拒绝。
            if (!inRange(lowDegrees) || !inRange(highDegrees)) {
                throw new IllegalArgumentException("落点门槛要在 0 到 90 度之间（不含两端）：low="
                        + lowDegrees + " high=" + highDegrees);
            }
        }

        private static boolean inRange(double degrees) {
            // 门槛只接受开区间里的有限数。
            return degrees > 0 && degrees < MAX_THRESHOLD_DEGREES;
        }
    }

    /** 宿主量出来的出手姿态：比看向目标躯干中心低了多少度（往下为正），目标此刻是否倒地。 */
    public record Aim(double pitchBelowLine, boolean targetDown) { }

    public static void validate(Placement placement, String path) {
        // 主组必填；低头、抬头组可缺省，写了就要是合法的局部标识。
        localId(placement.getMain(), path + ".main");
        if (!placement.getLow().isEmpty()) {
            localId(placement.getLow(), path + ".low");
        }
        if (!placement.getHigh().isEmpty()) {
            localId(placement.getHigh(), path + ".high");
        }
    }

    public static String choose(Placement placement, Aim aim, Thresholds thresholds) {
        // 先按俯仰挑组，缺省的偏移组用主组；目标倒地时头和臂落到躯干。
        String group = placement.getMain();
        if (aim.pitchBelowLine() > thresholds.lowDegrees() && !placement.getLow().isEmpty()) {
            group = placement.getLow();
        } else if (-aim.pitchBelowLine() > thresholds.highDegrees() && !placement.getHigh().isEmpty()) {
            group = placement.getHigh();
        }
        if (aim.targetDown() && STANDING_ONLY.contains(group)) {
            return TORSO;
        }
        return group;
    }
}
