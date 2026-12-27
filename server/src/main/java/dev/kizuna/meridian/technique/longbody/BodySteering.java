package dev.kizuna.meridian.technique.longbody;

/** 头能拐多急。粗身子拐得太急，内侧的节会挤在一起、外侧会裂开。 */
public final class BodySteering {
    private BodySteering() {
        // 只有一条算法，不存状态。
    }

    /** 从现在的朝向往想去的方向转，走 distance 格最多转 distance ÷ tightest 弧度。 */
    public static Spot turn(Spot facing, Spot wanted, double distance, double tightest) {
        if (!(tightest > 0) || distance < 0) {
            throw new IllegalArgumentException("最小弯的半径要大于零，走的路不能是负数");
        }
        Spot from = facing.unit();
        Spot to = wanted.unit();
        double angle = Math.atan2(from.cross(to).length(), from.dot(to));
        double allowed = distance / tightest;
        if (angle <= allowed) {
            return to;
        }
        Spot side = to.minus(from.times(from.dot(to)));
        if (side.length() < 1e-9) {
            // 想掉头，往哪边都一样：优先在水平面里转。
            side = new Spot(0, 1, 0).cross(from);
            if (side.length() < 1e-9) {
                side = new Spot(1, 0, 0);
            }
        }
        return from.times(Math.cos(allowed)).plus(side.unit().times(Math.sin(allowed))).unit();
    }
}
