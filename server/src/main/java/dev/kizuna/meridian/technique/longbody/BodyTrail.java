package dev.kizuna.meridian.technique.longbody;

import java.util.ArrayList;
import java.util.List;

/**
 * 头走过的路。身子各节沿这条路跟着，服务端的部位和客户端的画面都从同一份路算，两边不会错开。
 * 路按固定间隔记点，存在环里，记满整条身子的长度后最旧的点被盖掉。
 */
public final class BodyTrail {
    private final double spacing;
    private final double[] ring;
    private final int capacity;
    private int newest;
    private Spot head;

    /** 从头所在处朝 backwards 方向拉直摆一条。 */
    public BodyTrail(Spot head, Spot backwards, double bodyLength, double spacing) {
        if (!(bodyLength > 0) || !(spacing > 0)) {
            throw new IllegalArgumentException("身长和记点间隔都要大于零");
        }
        this.spacing = spacing;
        this.capacity = (int) Math.ceil(bodyLength / spacing) + 2;
        this.ring = new double[capacity * 3];
        this.head = head;
        Spot step = backwards.unit().times(spacing);
        newest = capacity - 1;
        for (int back = 0; back < capacity; back++) {
            write(capacity - 1 - back, head.plus(step.times(back)));
        }
    }

    /** 照存下来的点还原，点从头往尾排；用于存档和客户端刚看见它的时候。 */
    public static BodyTrail restore(Spot head, List<Spot> fromHead, double bodyLength, double spacing) {
        BodyTrail trail = new BodyTrail(head, new Spot(0, 0, 1), bodyLength, spacing);
        if (fromHead.size() != trail.capacity) {
            throw new IllegalArgumentException("存下的路有 " + fromHead.size() + " 点，应为 " + trail.capacity);
        }
        for (int back = 0; back < trail.capacity; back++) {
            trail.write(trail.capacity - 1 - back, fromHead.get(back));
        }
        return trail;
    }

    public Spot head() {
        return head;
    }

    /** 从头往尾的全部记点。 */
    public List<Spot> points() {
        List<Spot> points = new ArrayList<>(capacity);
        for (int back = 0; back < capacity; back++) {
            points.add(point(back));
        }
        return List.copyOf(points);
    }

    /** 头挪到新的一处。一次走得远也按间隔补点，路上不留缺口。 */
    public void advance(Spot next) {
        Spot last = point(0);
        double left = last.distanceTo(next);
        while (left >= spacing) {
            last = last.towards(next, spacing / left);
            newest = (newest + 1) % capacity;
            write(newest, last);
            left = last.distanceTo(next);
        }
        head = next;
    }

    /** 沿路离头这么远的那一点。 */
    public Spot behind(double distance) {
        if (distance < 0) {
            throw new IllegalArgumentException("离头的距离不能是负数");
        }
        Spot first = point(0);
        double lead = head.distanceTo(first);
        if (distance <= lead) {
            return lead == 0 ? head : head.towards(first, distance / lead);
        }
        double steps = (distance - lead) / spacing;
        int whole = Math.min((int) steps, capacity - 2);
        return point(whole).towards(point(whole + 1), Math.min(1, steps - whole));
    }

    private Spot point(int back) {
        int at = Math.floorMod(newest - back, capacity) * 3;
        return new Spot(ring[at], ring[at + 1], ring[at + 2]);
    }

    private void write(int slot, Spot spot) {
        ring[slot * 3] = spot.x();
        ring[slot * 3 + 1] = spot.y();
        ring[slot * 3 + 2] = spot.z();
    }
}
