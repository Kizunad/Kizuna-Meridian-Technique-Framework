package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.longbody.BodyPlan;
import dev.kizuna.meridian.technique.longbody.BodyPose;
import dev.kizuna.meridian.technique.longbody.BodyTrail;
import dev.kizuna.meridian.technique.longbody.Spot;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Quantity;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StrikeShape;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import static dev.kizuna.meridian.technique.server.TechniqueGameTestTicks.DEFAULT_TIMEOUT;

/** 头在六十格外、身子从跟前过的活物，找目标、准星、出手距离都要认得它的身子。 */
public final class LongBodyGameTest {
    private static final double HEAD_ABOVE = 60;
    private static final double RADIUS = 1;
    /** 身子的中线离出手的人这么远，表面就在两格处。 */
    private static final double AXIS_AWAY = 3;
    private static final double REACH = 3;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void theWorldFindsTheTrunkFarFromTheHead(GameTestHelper context) {
        Scene scene = scene(context);
        AABB near = scene.actor().getBoundingBox().inflate(REACH);
        List<Entity> found = context.getLevel().getEntities(scene.actor(), near, entity -> true);
        context.assertTrue(Collections.frequency(found, scene.body()) == 1, "按箱子找实体，长身子应当正好出现一次");
        List<Zombie> typed = context.getLevel().getEntitiesOfClass(Zombie.class, near);
        context.assertTrue(Collections.frequency(typed, scene.body()) == 1, "按类别找实体，长身子应当正好出现一次");
        AABB beside = scene.actor().getBoundingBox().move(0, 0, -2);
        context.assertTrue(!context.getLevel().getEntities(scene.actor(), beside, entity -> true)
                .contains(scene.body()), "身子没伸进来的箱子也找到了它");
        AABB head = scene.body().getBoundingBox().inflate(1);
        context.assertTrue(Collections.frequency(context.getLevel().getEntities((Entity) null, head,
                entity -> true), scene.body()) == 1, "头那边原版已经找到，不该再添一遍");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void bothStrikeShapesLandOnTheTrunk(GameTestHelper context) {
        Scene scene = scene(context);
        for (StrikeShape shape : List.of(StrikeShape.SINGLE_TARGET, StrikeShape.SECTOR)) {
            context.assertTrue(TechniqueWorldTargets.candidates(scene.actor(), strike(shape, REACH, 60),
                    entity -> entity == scene.body()).equals(List.of(scene.body())), shape + " 没打中跟前的身子");
            context.assertTrue(TechniqueWorldTargets.candidates(scene.actor(), strike(shape, 1.5, 60),
                    entity -> entity == scene.body()).isEmpty(), shape + " 够不着的也打中了");
        }
        scene.actor().setYRot(180);
        scene.actor().setYHeadRot(180);
        context.assertTrue(TechniqueWorldTargets.candidates(scene.actor(), strike(StrikeShape.SECTOR, REACH, 60),
                entity -> entity == scene.body()).isEmpty(), "背对着身子也打中了");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void aWallBetweenStopsTheStrike(GameTestHelper context) {
        Scene scene = scene(context);
        var level = context.getLevel();
        var wall = BlockPos.containing(scene.actor().getEyePosition().add(0, 0, 1));
        for (int x = -2; x <= 2; x++) {
            for (int y = -1; y <= 1; y++) {
                level.setBlockAndUpdate(wall.offset(x, y, 0), Blocks.STONE.defaultBlockState());
            }
        }
        context.assertTrue(TechniqueWorldTargets.candidates(scene.actor(), strike(StrikeShape.SECTOR, REACH, 60),
                entity -> entity == scene.body()).isEmpty(), "隔着墙打中了身子");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void crosshairAndProjectileStopAtTheSkin(GameTestHelper context) {
        Scene scene = scene(context);
        Vec3 eye = scene.actor().getEyePosition();
        Vec3 end = eye.add(0, 0, 8);
        AABB sweep = scene.actor().getBoundingBox().expandTowards(0, 0, 8).inflate(1);
        var aimed = ProjectileUtil.getEntityHitResult(scene.actor(), eye, end, sweep, entity -> true, 64);
        context.assertTrue(aimed != null && aimed.getEntity() == scene.body(), "准星对着身子却没选上");
        context.assertTrue(Math.abs(aimed.getLocation().z - eye.z - (AXIS_AWAY - RADIUS)) < 0.05,
                "准星应停在身子表面，离眼睛两格");
        var shot = ProjectileUtil.getEntityHitResult(context.getLevel(), scene.actor(), eye, end, sweep,
                entity -> true, 0.3F);
        context.assertTrue(shot != null && shot.getEntity() == scene.body(), "弹丸穿过了身子");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void reachIsMeasuredToTheNearestPart(GameTestHelper context) {
        Scene scene = scene(context);
        Vec3 eye = scene.actor().getEyePosition();
        AABB box = LongBodies.reachBox(scene.body(), eye, scene.body().getBoundingBox());
        context.assertTrue(Math.abs(Math.sqrt(box.distanceToSqr(eye)) - (AXIS_AWAY - RADIUS)) < 0.05,
                "出手距离应按最近那一段量");
        AABB own = scene.actor().getBoundingBox();
        context.assertTrue(LongBodies.reachBox(scene.actor(), eye, own) == own, "寻常生物的箱子不该变");
        var player = context.makeMockServerPlayerInLevel();
        player.setPos(scene.actor().position());
        context.assertTrue(player.isWithinEntityInteractionRange(scene.body(), 0), "右键够不着跟前的身子");
        player.setPos(scene.actor().position().add(0, 0, -6));
        context.assertTrue(!player.isWithinEntityInteractionRange(scene.body(), 0), "八格外不该够得着");
        player.discard();
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void aHitCountsAgainstTheSectionItLandsOn(GameTestHelper context) {
        // 每节六格、头在上方六十格：人眼前是第九节，脚下往下是第十节。
        Scene scene = scene(context);
        LivingEntity actor = scene.actor();
        DamageSource melee = actor.damageSources().mobAttack(actor);
        assertHit(context, scene, melee, "section_9", "平视出手");
        actor.setXRot(60);
        assertHit(context, scene, melee, "section_10", "低头出手");
        actor.setXRot(0);
        actor.setYRot(180);
        actor.setYHeadRot(180);
        assertHit(context, scene, melee, "section_9", "没对着身子的一下该算最近的那节");
        var arrow = EntityTypes.ARROW.create(context.getLevel(), EntitySpawnReason.COMMAND);
        arrow.setPos(actor.position().add(0, -1, AXIS_AWAY - RADIUS));
        arrow.setDeltaMovement(0, 0, 1);
        assertHit(context, scene, actor.damageSources().arrow(arrow, actor), "section_10", "箭");
        context.assertTrue(TechniquePlacementScope.aimedGroup(scene.body(), actor.damageSources().fall()).isEmpty(),
                "摔伤不该算在哪一节上");
        context.succeed();
    }

    private static void assertHit(GameTestHelper context, Scene scene, DamageSource source, String part, String what) {
        Optional<String> found = TechniquePlacementScope.aimedGroup(scene.body(), source);
        context.assertTrue(found.equals(Optional.of(part)), what + "应打在 " + part + "，实际 " + found);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void aRemovedBodyLeavesTheRoster(GameTestHelper context) {
        Scene scene = scene(context);
        var roster = ((LongBodies.Roster) context.getLevel()).meridian$longBodies();
        context.assertTrue(roster.contains(scene.body()), "进了世界的长身子没登记");
        scene.body().discard();
        context.runAfterDelay(2, () -> {
            context.assertTrue(!roster.contains(scene.body()), "没了的长身子还留在名单里");
            context.succeed();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void theBackHoldsARiderAndTheFlankDoesNot(GameTestHelper context) {
        Ride ride = ride(context);
        ride.rider().move(MoverType.SELF, new Vec3(0, -0.5, 0));
        context.assertTrue(Math.abs(ride.rider().getY() - ride.top()) < 1e-3, "没落在背上");
        context.assertTrue(ride.rider().onGround(), "站在背上却不算着地");
        context.assertTrue(LongBodies.carries(ride.rider()), "站在背上却算悬空");
        ride.rider().move(MoverType.SELF, new Vec3(0, -0.08, 0.3));
        context.assertTrue(ride.rider().onGround() && ride.rider().getY() < ride.top(), "往边上走一步应还踩得住，略低一点");
        for (int i = 0; i < 12; i++) {
            ride.rider().move(MoverType.SELF, new Vec3(0, -0.2, 0.1));
        }
        context.assertTrue(ride.rider().getY() < ride.top() - 1, "走到侧面还没滑下去");
        done(context, ride);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void theRiderGoesWhereTheBackGoes(GameTestHelper context) {
        Ride ride = ride(context);
        ride.rider().move(MoverType.SELF, new Vec3(0, -0.5, 0));
        Vec3 before = ride.rider().position();
        ride.body().shift(new Spot(0.4, 0.2, 0));
        ride.rider().move(MoverType.SELF, new Vec3(0, -0.08, 0));
        context.assertTrue(ride.rider().position().distanceTo(before.add(0.4, 0.2, 0)) < 1e-3, "身子抬着走，背上的人没跟上");
        context.assertTrue(ride.rider().onGround(), "被抬着走时应仍算着地");
        ride.body().shift(new Spot(0, -0.3, 0));
        ride.rider().move(MoverType.SELF, new Vec3(0, -0.08, 0));
        context.assertTrue(Math.abs(ride.rider().getY() - before.y + 0.1) < 1e-3, "身子沉下去，人留在半空");
        // 客户端报上来的那一步已经带着身子走的份，服务端复核时不能再加一遍。
        ride.body().shift(new Spot(0.4, 0, 0));
        Vec3 reported = ride.rider().position();
        ride.rider().move(MoverType.PLAYER, new Vec3(0.1, 0, 0));
        context.assertTrue(ride.rider().position().distanceTo(reported.add(0.1, 0, 0)) < 1e-3, "复核时又带了一遍");
        done(context, ride);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void theTrunkBlocksTheWay(GameTestHelper context) {
        Ride ride = ride(context);
        // 站在身子旁边、和中线一样高，朝它走。
        ride.rider().setPos(ride.rider().getX(), ride.top() - RADIUS - 0.9, ride.axisZ() - 3);
        for (int i = 0; i < 30; i++) {
            ride.rider().move(MoverType.SELF, new Vec3(0, 0, 0.2));
        }
        context.assertTrue(ride.rider().getZ() < ride.axisZ() - RADIUS, "从身子里穿过去了");
        done(context, ride);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void theFarHeadKeepsTickingWhileSomeoneIsNearTheTail(GameTestHelper context) {
        // 头在三百格外没加载的地方，尾巴拖到人跟前。
        Vec3 tail = context.absoluteVec(new Vec3(1, 1, 1));
        Vec3 head = tail.add(-300, 0, 0);
        var body = new Hanging(context.getLevel(), head, new Spot(1, 0, 0), 50);
        var roster = ((LongBodies.Roster) context.getLevel()).meridian$longBodies();
        var player = context.makeMockServerPlayerInLevel();
        player.setPos(tail);
        BlockPos at = BlockPos.containing(head);
        context.assertTrue(!context.getLevel().isPositionEntityTicking(at), "头那边本来就加载着，这条测不出东西");
        roster.add(body);
        context.onEachTick(() -> {
            if (context.getLevel().isPositionEntityTicking(at)) {
                roster.remove(body);
                player.discard();
                context.succeed();
            }
        });
    }

    private static Ride ride(GameTestHelper context) {
        // 身子平躺着从人脚下过，中线在人下方；人在背上方一点。
        var rider = context.spawn(EntityTypes.VINDICATOR, 3, 4, 3);
        rider.setNoAi(true);
        rider.setNoGravity(true);
        Vec3 feet = rider.position();
        double top = feet.y - 0.2;
        var body = new Hanging(context.getLevel(), new Vec3(feet.x - 30, top - RADIUS, feet.z), new Spot(1, 0, 0), 12);
        // 只挂名单不进世界：头落在别的测试的地里，免得被清场。
        ((LongBodies.Roster) context.getLevel()).meridian$longBodies().add(body);
        return new Ride(rider, body, top, feet.z);
    }

    private static void done(GameTestHelper context, Ride ride) {
        ((LongBodies.Roster) context.getLevel()).meridian$longBodies().remove(ride.body());
        context.succeed();
    }

    private record Ride(LivingEntity rider, Hanging body, double top, double axisZ) {
    }

    private static Scene scene(GameTestHelper context) {
        // 人朝 +z 平视；活物的头在正上方六十格，身子直着垂下来，从人面前三格处穿到地下。
        var actor = context.spawn(EntityTypes.VINDICATOR, 1, 1, 1);
        actor.setNoAi(true);
        actor.setNoGravity(true);
        actor.setYRot(0);
        actor.setYHeadRot(0);
        actor.setXRot(0);
        Vec3 head = actor.position().add(0, HEAD_ABOVE, AXIS_AWAY);
        var body = new Hanging(context.getLevel(), head);
        context.getLevel().addFreshEntity(body);
        return new Scene(actor, body);
    }

    private static WeaponStrike strike(StrikeShape shape, double reach, double angle) {
        return WeaponStrike.newBuilder().setShape(shape).setDistance(quantity(reach, Unit.METER))
                .setAngle(quantity(angle, Unit.DEGREE)).setFacingOffset(quantity(0, Unit.DEGREE)).build();
    }

    private static Quantity quantity(double value, Unit unit) {
        return Quantity.newBuilder().setValue(value).setUnit(unit).build();
    }

    private record Scene(LivingEntity actor, Hanging body) {
    }

    /** 只有位置的长身子：借僵尸的实体类型，不用另外登记。 */
    private static final class Hanging extends Zombie implements LongBodied {
        private final BodyPlan plan;
        private final Spot backwards;
        private BodyPose pose;
        private BodyPose before;

        private Hanging(Level level, Vec3 head) {
            this(level, head, new Spot(0, -1, 0), 12);
        }

        private Hanging(Level level, Vec3 head, Spot backwards, int sections) {
            super(EntityTypes.ZOMBIE, level);
            setPos(head);
            setNoAi(true);
            setNoGravity(true);
            this.plan = new BodyPlan(IntStream.range(0, sections)
                    .mapToObj(index -> new BodyPlan.Section(6, RADIUS, "section_" + index)).toList());
            this.backwards = backwards;
            pose = straight();
            before = pose;
        }

        private BodyPose straight() {
            return BodyPose.along(plan, new BodyTrail(new Spot(getX(), getY(), getZ()), backwards, plan.length(), 0.5));
        }

        /** 整条平移，当作过了一刻。 */
        private void shift(Spot by) {
            before = pose;
            setPos(getX() + by.x(), getY() + by.y(), getZ() + by.z());
            pose = straight();
        }

        @Override
        public BodyPose longBodyBefore() {
            return before;
        }

        @Override
        public BodyPose longBody() {
            return pose;
        }
    }
}
