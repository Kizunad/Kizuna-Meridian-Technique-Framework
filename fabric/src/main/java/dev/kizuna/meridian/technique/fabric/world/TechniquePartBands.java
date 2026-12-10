package dev.kizuna.meridian.technique.fabric.world;

import java.util.Map;
import java.util.Optional;

/**
 * 四个部位组在目标碰撞箱上的大致位置：从脚底算起的高度比例，加上描边的宽度比例。
 * 服务端用它把打中的高度挪到落中那一组，客户端用它描出那一组；只管演出，不参与判定。
 */
public final class TechniquePartBands {
    /** 一组占的高度区间（碰撞箱高度的比例）和描边宽度（碰撞箱宽度的倍数）。 */
    public record Band(double low, double high, double widthScale) {
        /** 区间中点，打中的高度取这里。 */
        public double middle() {
            return (low + high) / 2;
        }
    }

    private static final double LEG_TOP = 0.45;
    private static final double SHOULDER = 0.8;
    private static final double CROWN = 1.0;
    private static final double FOOT = 0.0;
    /** 躯干收在碰撞箱里面，两臂描在外面，才看得出是哪一组。 */
    private static final double TORSO_WIDTH = 0.8;
    private static final double ARMS_WIDTH = 1.3;
    private static final double HEAD_WIDTH = 0.6;
    private static final double LEGS_WIDTH = 0.9;
    private static final Map<String, Band> BANDS = Map.of(
            "head", new Band(SHOULDER, CROWN, HEAD_WIDTH),
            "torso", new Band(LEG_TOP, SHOULDER, TORSO_WIDTH),
            "arms", new Band(LEG_TOP, SHOULDER, ARMS_WIDTH),
            "legs", new Band(FOOT, LEG_TOP, LEGS_WIDTH));

    private TechniquePartBands() {
        // 只查表。
    }

    /** 查一组的位置；不认识的组（别的附属自己加的）不描。 */
    public static Optional<Band> band(String group) {
        return Optional.ofNullable(BANDS.get(group));
    }
}
