package dev.kizuna.meridian.technique.longbody;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.*;

public final class LongBodyTest {
    private static final double SPACING = 0.5;
    private static final double TIGHTEST = 12;

    /** 盘根的尺寸：全长 310，最粗处半径 3。 */
    private static BodyPlan coiled() {
        List<BodyPlan.Section> sections = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            sections.add(new BodyPlan.Section(4, i < 3 ? 2.5 : 2, i < 3 ? "head" : "neck"));
        }
        for (int i = 0; i < 40; i++) {
            sections.add(new BodyPlan.Section(6, 3, i < 20 ? "chest" : "rump"));
        }
        for (int i = 0; i < 10; i++) {
            sections.add(new BodyPlan.Section(3, Math.max(0.5, 2.5 - i * 0.2), "tail"));
        }
        return new BodyPlan(sections);
    }

    private static BodyTrail straight(BodyPlan plan) {
        return new BodyTrail(new Spot(0, 10, 0), new Spot(0, 0, 1), plan.length(), SPACING);
    }

    private static BodyTrail wound(BodyPlan plan) {
        // 绕着粗根盘三圈，一路慢慢升高。
        BodyTrail trail = new BodyTrail(new Spot(16, 0, 0), new Spot(0, 0, -1), plan.length(), SPACING);
        for (int i = 1; i <= 2000; i++) {
            double angle = i * 0.2 / 16;
            trail.advance(new Spot(16 * Math.cos(angle), i * 0.2 * 0.08, 16 * Math.sin(angle)));
        }
        return trail;
    }

    @Test
    public void planIsAsLongAsTheDesign() {
        assertEquals(310, coiled().length(), 1e-9);
    }

    @Test
    public void everySectionFollowsTheHeadsPath() {
        BodyPlan plan = coiled();
        BodyTrail trail = straight(plan);
        // 往前 100，再往右 60：身子中段应当还在拐角那条路上。
        for (int i = 1; i <= 1000; i++) {
            trail.advance(new Spot(0, 10, -i * 0.1));
        }
        for (int i = 1; i <= 600; i++) {
            trail.advance(new Spot(i * 0.1, 10, -100));
        }
        assertEquals(0, trail.behind(0).distanceTo(new Spot(60, 10, -100)), 1e-9);
        assertEquals(0, trail.behind(60).distanceTo(new Spot(0, 10, -100)), 0.3);
        assertEquals(0, trail.behind(160).distanceTo(new Spot(0, 10, 0)), 0.3);
        assertEquals(0, trail.behind(310).distanceTo(new Spot(0, 10, 150)), 0.6);
    }

    @Test
    public void oneLongStepLeavesNoGap() {
        BodyPlan plan = coiled();
        BodyTrail trail = straight(plan);
        trail.advance(new Spot(0, 10, -47.3));
        for (double d = 0; d < 309; d += 0.7) {
            assertEquals(-47.3 + d, trail.behind(d).z(), 1e-6);
        }
    }

    @Test
    public void standingStillDoesNotCreep() {
        BodyPlan plan = coiled();
        BodyTrail trail = straight(plan);
        trail.advance(new Spot(0, 10, -0.3));
        Spot tail = trail.behind(300);
        for (int i = 0; i < 500; i++) {
            trail.advance(new Spot(0, 10, -0.3));
        }
        assertEquals(0, tail.distanceTo(trail.behind(300)), 1e-9);
    }

    @Test
    public void savedTrailComesBackTheSame() {
        BodyPlan plan = coiled();
        BodyTrail trail = wound(plan);
        BodyTrail back = BodyTrail.restore(trail.head(), trail.points(), plan.length(), SPACING);
        for (double d = 0; d <= 310; d += 1.3) {
            assertEquals(0, trail.behind(d).distanceTo(back.behind(d)), 1e-9);
        }
        assertThrows(IllegalArgumentException.class,
                () -> BodyTrail.restore(trail.head(), trail.points().subList(0, 5), plan.length(), SPACING));
    }

    @Test
    public void rearedNeckIsHitWhereItIsAndTheRestStaysOnTheTrail() {
        BodyPlan plan = coiled();
        BodyTrail trail = straight(plan);
        BodyPose flat = BodyPose.along(plan, trail);
        // 头一节悬在半空，第二节的后端仍接在路上。
        List<Spot> front = List.of(flat.joint(0).plus(new Spot(0, 30, 0)), flat.joint(1).plus(new Spot(0, 15, 0)));
        BodyPose reared = BodyPose.along(plan, front, trail);
        Spot above = front.get(0).plus(new Spot(0, 1, 0));
        assertEquals("head", reared.nearest(above, 5).orElseThrow().part());
        assertTrue("平趴着时半空没有东西", flat.nearest(above, 5).isEmpty());
        assertTrue("抬起来以后原处就空了", reared.nearest(flat.joint(0), 5).isEmpty());
        for (int i = 2; i <= plan.sections().size(); i++) {
            assertEquals(0, flat.joint(i).distanceTo(reared.joint(i)), 1e-9);
        }
        var tooMany = java.util.Collections.nCopies(plan.sections().size() + 1, flat.joint(0));
        assertThrows(IllegalArgumentException.class, () -> BodyPose.along(plan, tooMany, trail));
    }

    @Test
    public void headTrunkAndTailCanAllBeHit() {
        BodyPlan plan = coiled();
        BodyPose pose = BodyPose.along(plan, straight(plan));
        assertHit(pose, 5, "head", 2.5);
        assertHit(pose, 30, "neck", 2);
        assertHit(pose, 100, "chest", 3);
        assertHit(pose, 250, "rump", 3);
        // 尾尖一节节变细，贴着上一节的地方斜着量是上一节近，取末节靠尖的一处。
        assertHit(pose, 309.5, "tail", 0.7);
        assertTrue(pose.clip(new Spot(-10, 10, 330), new Spot(10, 10, 330)).isEmpty());
        assertTrue(pose.clip(new Spot(-10, 10, 100), new Spot(-4, 10, 100)).isEmpty());
    }

    private static void assertHit(BodyPose pose, double z, String part, double radius) {
        BodyPose.Touch hit = pose.clip(new Spot(-10, 10, z), new Spot(10, 10, z)).orElseThrow();
        assertEquals(part, hit.part());
        assertEquals(10 - radius, hit.distance(), 1e-6);
        assertEquals(-1, hit.outward().x(), 1e-6);
        BodyPose.Touch near = pose.nearest(new Spot(-10, 10, z), 20).orElseThrow();
        assertEquals(part, near.part());
        assertEquals(10 - radius, near.distance(), 1e-6);
    }

    @Test
    public void groupingNeverChangesTheAnswer() {
        // 分组只为省时间：和沿线一小步一小步量出来的结果对。
        BodyPlan plan = coiled();
        BodyPose pose = BodyPose.along(plan, wound(plan));
        Random random = new Random(7);
        int hits = 0;
        for (int i = 0; i < 400; i++) {
            Spot start = new Spot(random.nextDouble(-30, 30), random.nextDouble(-5, 45), random.nextDouble(-30, 30));
            Spot end = new Spot(random.nextDouble(-30, 30), random.nextDouble(-5, 45), random.nextDouble(-30, 30));
            double brute = Double.POSITIVE_INFINITY;
            double length = start.distanceTo(end);
            for (double d = 0; d <= length; d += 0.02) {
                if (bruteGap(plan, pose, start.towards(end, d / length)) <= 0) {
                    brute = d;
                    break;
                }
            }
            var hit = pose.clip(start, end);
            if (Double.isInfinite(brute)) {
                // 步子有两分宽，擦边的那一点点可能漏量。
                hit.ifPresent(touch -> assertTrue(bruteGap(plan, pose, touch.surface()) < 1e-6));
            } else {
                hits++;
                assertEquals(brute, hit.orElseThrow().distance(), 0.03);
            }
            assertEquals(Math.max(0, bruteGap(plan, pose, start)),
                    pose.nearest(start, 1000).orElseThrow().distance(), 1e-6);
        }
        assertTrue("随机线大多该碰到，才算试过", hits > 100);
    }

    private static double bruteGap(BodyPlan plan, BodyPose pose, Spot from) {
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < plan.sections().size(); i++) {
            Spot a = pose.joint(i);
            Spot axis = pose.joint(i + 1).minus(a);
            double place = Math.clamp(from.minus(a).dot(axis) / axis.dot(axis), 0, 1);
            best = Math.min(best, from.distanceTo(a.plus(axis.times(place))) - plan.sections().get(i).radius());
        }
        return best;
    }

    @Test
    public void nearestRespectsTheReach() {
        BodyPlan plan = coiled();
        BodyPose pose = BodyPose.along(plan, straight(plan));
        assertTrue(pose.nearest(new Spot(-10, 10, 100), 6.9).isEmpty());
        assertTrue(pose.nearest(new Spot(-10, 10, 100), 7.1).isPresent());
        assertEquals(0, pose.nearest(new Spot(0, 10, 100), 0).orElseThrow().distance(), 0);
        assertEquals(1, pose.nearest(new Spot(0, 10, 100), 0).orElseThrow().outward().y(), 1e-9);
    }

    @Test
    public void theBackHoldsAPersonButTheFlankDoesNot() {
        BodyPlan plan = coiled();
        BodyPose pose = BodyPose.along(plan, straight(plan));
        BodyPose.Touch top = pose.footing(new Spot(0, 13.1, 100), 0.6, 0.5).orElseThrow();
        assertEquals(13, top.surface().y(), 1e-6);
        // 偏出中线 1.5 格还踩得住，2.8 格就滑下去。
        assertTrue(pose.footing(new Spot(1.5, 12.6, 100), 0.6, 0.5).isPresent());
        assertTrue(pose.footing(new Spot(2.8, 11.1, 100), 0.6, 0.5).isEmpty());
        assertTrue(pose.footing(new Spot(0, 16, 100), 0.6, 0.5).isEmpty());
    }

    @Test
    public void someoneSunkInTheBodyIsNotStanding() {
        BodyPlan plan = coiled();
        BodyPose pose = BodyPose.along(plan, straight(plan));
        assertTrue(pose.footing(new Spot(0, 11, 100), 0.6, 0.5).isEmpty());
    }

    @Test
    public void theSkinUnderfootMovesWithTheSection() {
        BodyPlan plan = coiled();
        BodyTrail trail = straight(plan);
        BodyPose before = BodyPose.along(plan, trail);
        Spot head = trail.head();
        Spot forward = before.joint(0).minus(before.joint(1)).unit();
        trail.advance(head.plus(forward.times(0.7)));
        BodyPose now = BodyPose.along(plan, trail);
        Spot moved = now.carried(before, new Spot(0, 13, 100), 0.3).orElseThrow();
        assertEquals(0, moved.distanceTo(forward.times(0.7)), 1e-6);
        assertTrue(now.carried(before, new Spot(0, 15, 100), 0.3).isEmpty());
    }

    @Test
    public void stretchesCoverEveryJoint() {
        BodyPlan plan = coiled();
        BodyPose pose = BodyPose.along(plan, wound(plan));
        for (int i = 0; i <= plan.sections().size(); i++) {
            Spot joint = pose.joint(i);
            assertTrue(pose.anyStretch((centre, radius) -> centre.distanceTo(joint) <= radius));
        }
        assertFalse(pose.anyStretch((centre, radius) -> centre.distanceTo(new Spot(900, 0, 0)) <= radius));
    }

    @Test
    public void thickLinesTouchSooner() {
        BodyPlan plan = coiled();
        BodyPose pose = BodyPose.along(plan, straight(plan));
        // 从身子上方三格二处掠过：细线碰不到，粗半格的碰得到。
        Spot start = new Spot(-10, 13.2, 100);
        Spot end = new Spot(10, 13.2, 100);
        assertTrue(pose.clip(start, end).isEmpty());
        assertTrue(pose.clip(start, end, 0.5).isPresent());
    }

    @Test
    public void boxesMeetTheBodyWhereSamplesSay() {
        BodyPlan plan = coiled();
        BodyPose pose = BodyPose.along(plan, wound(plan));
        Random random = new Random(11);
        int met = 0;
        for (int i = 0; i < 300; i++) {
            Spot low = new Spot(random.nextDouble(-30, 30), random.nextDouble(-5, 45), random.nextDouble(-30, 30));
            Spot high = low.plus(new Spot(random.nextDouble(0.5, 4), random.nextDouble(0.5, 4),
                    random.nextDouble(0.5, 4)));
            double gap = Double.POSITIVE_INFINITY;
            for (int a = 0; a <= 8; a++) {
                for (int b = 0; b <= 8; b++) {
                    for (int c = 0; c <= 8; c++) {
                        Spot inside = new Spot(low.x() + (high.x() - low.x()) * a / 8,
                                low.y() + (high.y() - low.y()) * b / 8, low.z() + (high.z() - low.z()) * c / 8);
                        gap = Math.min(gap, bruteGap(plan, pose, inside));
                    }
                }
            }
            boolean touched = pose.touches(low, high);
            if (gap <= 0) {
                met++;
                assertTrue(touched);
            } else if (gap > 0.45) {
                // 箱里取的点最多隔半格，离得比这近的两边都可能对。
                assertFalse(touched);
            }
        }
        assertTrue(met > 30);
    }

    @Test
    public void steeringKeepsToTheTightestTurn() {
        // 一路要求掉头，走出来的圈半径不该小于规定的。
        Spot facing = new Spot(0, 0, -1);
        Spot at = new Spot(0, 0, 0);
        double widest = 0;
        double step = 0.2;
        for (int i = 0; i < Math.PI * TIGHTEST / step; i++) {
            facing = BodySteering.turn(facing, new Spot(0, 0, 1), step, TIGHTEST);
            assertEquals(1, facing.length(), 1e-9);
            at = at.plus(facing.times(step));
            widest = Math.max(widest, Math.abs(at.x()));
        }
        assertEquals(2 * TIGHTEST, widest, 0.3);
        assertEquals(1, facing.z(), 1e-3);
        assertEquals(1, BodySteering.turn(new Spot(0, 1, 0), new Spot(0, -1, 0), 0.1, TIGHTEST).length(), 1e-9);
    }
}
