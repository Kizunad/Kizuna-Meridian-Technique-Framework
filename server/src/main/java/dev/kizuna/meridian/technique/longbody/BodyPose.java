package dev.kizuna.meridian.technique.longbody;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.BiPredicate;

/**
 * 某一刻整条身子的位置。每节当一段两头圆的柱子，回答三件事：离这一点最近的身上一点、
 * 这条线先碰到哪、这里脚下踩不踩得住。先按八节一组的外球筛，三百格长也不用逐节算。
 */
public final class BodyPose {
    private static final int GROUP = 8;
    /** 表面朝上的程度低于这个就站不住，会滑下去；0.6 约等于五十三度的坡。 */
    private static final double FOOTING = 0.6;
    /** 三分二十四回，六格长的一节误差不到一毫米。 */
    private static final int BOX_ROUNDS = 24;

    /** 身上的一处：第几节、表面上的点、朝外的方向、到问的那一点的距离（在身子里面算零）。 */
    public record Touch(int section, String part, Spot surface, Spot outward, double distance) {
    }

    private record Group(int from, int to, Spot centre, double radius) {
    }

    private final BodyPlan plan;
    private final Spot[] joints;
    private final List<Group> groups;

    private BodyPose(BodyPlan plan, Spot[] joints) {
        this.plan = plan;
        this.joints = joints;
        this.groups = group();
    }

    public static BodyPose along(BodyPlan plan, BodyTrail trail) {
        return along(plan, List.of(), trail);
    }

    /**
     * 前段照给定的点摆，其余沿路：昂首、扑咬时头颈离开了走过的路。
     * front 从头往尾，是前几节各自靠头那端的位置；最后一点以后的各节照旧按离头的路程取路上的点。
     */
    public static BodyPose along(BodyPlan plan, List<Spot> front, BodyTrail trail) {
        if (front.size() > plan.sections().size()) {
            throw new IllegalArgumentException("给了 " + front.size() + " 点，身子只有 " + plan.sections().size() + " 节");
        }
        Spot[] joints = new Spot[plan.sections().size() + 1];
        double distance = 0;
        joints[0] = trail.behind(0);
        for (int i = 0; i < plan.sections().size(); i++) {
            distance += plan.sections().get(i).length();
            joints[i + 1] = trail.behind(distance);
        }
        for (int i = 0; i < front.size(); i++) {
            joints[i] = front.get(i);
        }
        return new BodyPose(plan, joints);
    }

    /** 第几节靠头那端；传节数得到尾尖。 */
    public Spot joint(int index) {
        return joints[index];
    }

    /** 离 from 最近的身上一处；within 之内没有就是空。 */
    public Optional<Touch> nearest(Spot from, double within) {
        double best = within;
        int found = -1;
        for (Group group : groups) {
            if (from.distanceTo(group.centre()) - group.radius() > best) {
                continue;
            }
            for (int i = group.from(); i < group.to(); i++) {
                double gap = Math.max(0, from.distanceTo(axisPoint(i, from)) - radius(i));
                if (found < 0 ? gap <= best : gap < best) {
                    best = gap;
                    found = i;
                }
            }
        }
        if (found < 0) {
            return Optional.empty();
        }
        Spot axis = axisPoint(found, from);
        Spot outward = outward(found, axis, from);
        return Optional.of(new Touch(found, part(found), axis.plus(outward.times(radius(found))), outward, best));
    }

    /** 从 start 到 end 的线先碰到的那一处；起点已在身子里就当场算碰到。 */
    public Optional<Touch> clip(Spot start, Spot end) {
        return clip(start, end, 0);
    }

    /** 同上，线有 margin 这么粗（箭、飞刀）；给出的点在加粗以后的表面上。 */
    public Optional<Touch> clip(Spot start, Spot end, double margin) {
        double reach = start.distanceTo(end);
        if (reach == 0) {
            return nearest(start, margin);
        }
        Spot along = end.minus(start).times(1 / reach);
        double best = reach;
        int found = -1;
        for (Group group : groups) {
            double middle = Math.clamp(group.centre().minus(start).dot(along), 0, reach);
            if (start.plus(along.times(middle)).distanceTo(group.centre()) > group.radius() + margin) {
                continue;
            }
            for (int i = group.from(); i < group.to(); i++) {
                OptionalDouble hit = enter(i, start, along, margin);
                if (hit.isPresent() && (found < 0 ? hit.getAsDouble() <= best : hit.getAsDouble() < best)) {
                    best = hit.getAsDouble();
                    found = i;
                }
            }
        }
        if (found < 0) {
            return Optional.empty();
        }
        Spot point = start.plus(along.times(best));
        Spot axis = axisPoint(found, point);
        return Optional.of(new Touch(found, part(found), point, outward(found, axis, point), best));
    }

    /** 身子有没有碰到这个箱子；low、high 是箱子最小和最大的两个角。 */
    public boolean touches(Spot low, Spot high) {
        Spot middle = low.towards(high, 0.5);
        double corner = low.distanceTo(high) / 2;
        for (Group group : groups) {
            if (middle.distanceTo(group.centre()) > group.radius() + corner) {
                continue;
            }
            for (int i = group.from(); i < group.to(); i++) {
                if (gapToBox(i, low, high) <= radius(i)) {
                    return true;
                }
            }
        }
        return false;
    }

    private double gapToBox(int i, Spot low, Spot high) {
        // 沿轴线走，到箱子的距离先减后增，没有第二个谷，三分着找最近处就行。
        double from = 0;
        double to = 1;
        for (int round = 0; round < BOX_ROUNDS; round++) {
            double third = (to - from) / 3;
            if (boxGap(joints[i].towards(joints[i + 1], from + third), low, high)
                    <= boxGap(joints[i].towards(joints[i + 1], to - third), low, high)) {
                to -= third;
            } else {
                from += third;
            }
        }
        return boxGap(joints[i].towards(joints[i + 1], (from + to) / 2), low, high);
    }

    private static double boxGap(Spot from, Spot low, Spot high) {
        return from.distanceTo(new Spot(Math.clamp(from.x(), low.x(), high.x()),
                Math.clamp(from.y(), low.y(), high.y()), Math.clamp(from.z(), low.z(), high.z())));
    }

    /** 有没有哪一段的外球（球心、半径）让 seen 点头；画面按段判断看不看得见用。 */
    public boolean anyStretch(BiPredicate<Spot, Double> seen) {
        return groups.stream().anyMatch(group -> seen.test(group.centre(), group.radius()));
    }

    /**
     * 从 before 到这一刻，身上贴着 point 的那块皮挪了多少；离皮超过 within 就没有。
     * 身子沿路滑，同一节同一处就是同一块皮。
     */
    public Optional<Spot> carried(BodyPose before, Spot point, double within) {
        return before.nearest(point, within).map(touch -> {
            int i = touch.section();
            double place = before.place(i, point);
            return joints[i].towards(joints[i + 1], place)
                    .minus(before.joints[i].towards(before.joints[i + 1], place));
        });
    }

    /** 脚从 feet 抬高 step 再往下探 drop，踩得住就给出落脚处；太陡的侧面不算，已经陷在身子里也不算。 */
    public Optional<Touch> footing(Spot feet, double step, double drop) {
        return clip(feet.plus(new Spot(0, step, 0)), feet.minus(new Spot(0, drop, 0)))
                .filter(touch -> touch.distance() > 0 && touch.outward().y() >= FOOTING);
    }

    private OptionalDouble enter(int i, Spot start, Spot along, double margin) {
        double radius = radius(i) + margin;
        if (start.distanceTo(axisPoint(i, start)) <= radius) {
            return OptionalDouble.of(0);
        }
        Spot head = joints[i];
        Spot axis = joints[i + 1].minus(head);
        Spot offset = start.minus(head);
        double axisSquared = axis.dot(axis);
        double best = Double.POSITIVE_INFINITY;
        if (axisSquared > 0) {
            // 柱面：把线和起点里沿轴的那部分去掉，剩下的是圆和直线求交。
            Spot across = along.minus(axis.times(along.dot(axis) / axisSquared));
            Spot apart = offset.minus(axis.times(offset.dot(axis) / axisSquared));
            double hit = firstRoot(across.dot(across), across.dot(apart), apart.dot(apart) - radius * radius);
            double place = offset.plus(along.times(hit)).dot(axis) / axisSquared;
            if (hit >= 0 && place >= 0 && place <= 1) {
                best = hit;
            }
        }
        best = Math.min(best, ball(offset, along, radius));
        best = Math.min(best, ball(start.minus(joints[i + 1]), along, radius));
        return Double.isInfinite(best) ? OptionalDouble.empty() : OptionalDouble.of(best);
    }

    private static double ball(Spot offset, Spot along, double radius) {
        double hit = firstRoot(1, along.dot(offset), offset.dot(offset) - radius * radius);
        return hit >= 0 ? hit : Double.POSITIVE_INFINITY;
    }

    /** a·t² + 2·b·t + c = 0 较小的根；没有就给负数。 */
    private static double firstRoot(double a, double halfB, double c) {
        double under = halfB * halfB - a * c;
        return a < 1e-12 || under < 0 ? -1 : (-halfB - Math.sqrt(under)) / a;
    }

    private Spot axisPoint(int i, Spot from) {
        return joints[i].towards(joints[i + 1], place(i, from));
    }

    /** 离 from 最近的那点在这一节的几成处，靠头那端是零。 */
    private double place(int i, Spot from) {
        Spot axis = joints[i + 1].minus(joints[i]);
        double squared = axis.dot(axis);
        return squared == 0 ? 0 : Math.clamp(from.minus(joints[i]).dot(axis) / squared, 0, 1);
    }

    private Spot outward(int i, Spot axis, Spot from) {
        Spot out = from.minus(axis);
        if (out.length() > 1e-9) {
            return out.unit();
        }
        // 正好问在轴线上：取和这一节垂直、尽量朝上的方向。
        Spot along = joints[i + 1].minus(joints[i]);
        Spot up = new Spot(0, 1, 0);
        if (along.length() == 0) {
            return up;
        }
        Spot unit = along.unit();
        Spot raised = up.minus(unit.times(up.dot(unit)));
        return raised.length() > 1e-6 ? raised.unit() : new Spot(1, 0, 0);
    }

    private double radius(int i) {
        return plan.sections().get(i).radius();
    }

    private String part(int i) {
        return plan.sections().get(i).part();
    }

    private List<Group> group() {
        List<Group> made = new ArrayList<>();
        int count = plan.sections().size();
        for (int from = 0; from < count; from += GROUP) {
            int to = Math.min(count, from + GROUP);
            Spot sum = new Spot(0, 0, 0);
            for (int i = from; i <= to; i++) {
                sum = sum.plus(joints[i]);
            }
            Spot centre = sum.times(1.0 / (to - from + 1));
            double radius = 0;
            for (int i = from; i < to; i++) {
                double farther = Math.max(centre.distanceTo(joints[i]), centre.distanceTo(joints[i + 1]));
                radius = Math.max(radius, farther + radius(i));
            }
            made.add(new Group(from, to, centre, radius));
        }
        return List.copyOf(made);
    }
}
