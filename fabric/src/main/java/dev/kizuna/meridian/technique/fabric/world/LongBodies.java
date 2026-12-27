package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.technique.longbody.BodyPose;
import dev.kizuna.meridian.technique.longbody.Spot;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** 长身子的几何和名单。不是长身子的实体，每个问法都照原来的大箱和脚下那一点答。 */
public final class LongBodies {
    /** 脚离皮这么近算站在上面。 */
    private static final double STANDING_GAP = 0.3;
    /** 身子一刻最多带人走这么远，再快就算瞬移。 */
    private static final double CARRY_LIMIT = 3;
    /** 被身子挤开时一刻最多挪这么远。 */
    private static final double PUSH_LIMIT = 0.4;
    /** 离身子这么近的人才值得留住头所在的区块，约等于十个区块。 */
    private static final double HEAD_KEPT_WITHIN = 160;
    /** 攻击线从眼睛往前量多远；够长就行，够不够得着已经由出手那边判过。 */
    private static final double STRIKE_REACH = 8;
    private static final int HEAD_TICKET_EVERY = 20;
    private static final int HEAD_TICKET_LASTS = 60;
    /** 半径二，正中那个区块里的实体才会动。 */
    private static final int HEAD_TICKET_RADIUS = 2;
    private static final TicketType HEAD = new TicketType(HEAD_TICKET_LASTS,
            TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION);

    private LongBodies() {
        // 名单挂在世界上，随世界一起没。
    }

    /** 由 Level 的混入实现：这个世界里已加载的长身子。 */
    public interface Roster {
        List<Entity> meridian$longBodies();
    }

    public static void loaded(Entity entity, Level level) {
        List<Entity> roster = ((Roster) level).meridian$longBodies();
        if (entity instanceof LongBodied && !roster.contains(entity)) {
            roster.add(entity);
        }
    }

    public static void unloaded(Entity entity, Level level) {
        if (entity instanceof LongBodied) {
            ((Roster) level).meridian$longBodies().remove(entity);
        }
    }

    /** 身子伸进这个箱子的长身子，挨个交出去；大箱已经在里面的原版自己会找到，由接的一方去重。 */
    public static void eachIn(Level level, AABB box, Consumer<Entity> found) {
        List<Entity> roster = ((Roster) level).meridian$longBodies();
        if (roster.isEmpty()) {
            return;
        }
        Spot low = new Spot(box.minX, box.minY, box.minZ);
        Spot high = new Spot(box.maxX, box.maxY, box.maxZ);
        for (Entity entity : List.copyOf(roster)) {
            if (!entity.isRemoved() && ((LongBodied) entity).longBody().touches(low, high)) {
                found.accept(entity);
            }
        }
    }

    /** 从 start 到 end 的线先碰到目标哪里；margin 是线的粗细。 */
    public static Optional<Vec3> clip(Entity target, Vec3 start, Vec3 end, double margin) {
        if (target instanceof LongBodied body) {
            return body.longBody().clip(spot(start), spot(end), margin).map(BodyPose.Touch::surface)
                    .map(LongBodies::vec);
        }
        return target.getBoundingBox().inflate(margin).clip(start, end);
    }

    /** 这一下打在身上哪一处；不是冲着身上某处来的伤（摔、饿、中毒）返回空。 */
    public static Optional<BodyPose.Touch> struck(LongBodied body, DamageSource source) {
        Entity direct = source.getDirectEntity();
        if (direct instanceof Projectile projectile) {
            // 原版先把弹丸挪到落点再结算，所以从上一刻的位置往前量。
            Vec3 at = projectile.position();
            Vec3 step = projectile.getDeltaMovement();
            return Optional.of(along(body.longBody(), at.subtract(step), at.add(step), projectile.getBbWidth() / 2, at));
        }
        if (direct instanceof LivingEntity attacker) {
            Vec3 eye = attacker.getEyePosition();
            return Optional.of(along(body.longBody(), eye, eye.add(attacker.getLookAngle().scale(STRIKE_REACH)), 0, eye));
        }
        // 爆炸、落石这类有来处的，伤离来处最近的那一节。
        return Optional.ofNullable(source.getSourcePosition()).map(origin -> nearest(body.longBody(), origin));
    }

    private static BodyPose.Touch along(BodyPose body, Vec3 from, Vec3 to, double margin, Vec3 missed) {
        // 先按弹丸正中那条线量；扇形扫中而视线没对着身子的，算离得最近的那一节。
        return body.clip(spot(from), spot(to)).or(() -> body.clip(spot(from), spot(to), margin))
                .orElseGet(() -> nearest(body, missed));
    }

    private static BodyPose.Touch nearest(BodyPose body, Vec3 from) {
        return body.nearest(spot(from), Double.MAX_VALUE).orElseThrow();
    }

    /** 量距离、量角度该用目标的哪一点：长身子是离 from 最近的身上那点，别的是脚下。 */
    public static Vec3 standing(Entity target, Vec3 from) {
        return target instanceof LongBodied body ? surface(body, from) : target.position();
    }

    /** 该朝目标的哪一点看：长身子是离 from 最近的身上那点，别的是身子正中。 */
    public static Vec3 centre(Entity target, Vec3 from) {
        return target instanceof LongBodied body ? surface(body, from) : target.getBoundingBox().getCenter();
    }

    /** 服务端核对够不够得着时用的箱子：长身子缩成最近那一点，别的是原来的大箱。 */
    public static AABB reachBox(Entity target, Vec3 from, AABB box) {
        if (target instanceof LongBodied body) {
            Vec3 point = surface(body, from);
            return new AABB(point, point);
        }
        return box;
    }

    /** 算哪些玩家看得见它、它在哪个区块时用的那一点：长身子是离这个玩家最近的身上那点。 */
    public static Vec3 tracked(Entity target, Vec3 from, Vec3 original) {
        return target instanceof LongBodied body ? surface(body, from) : original;
    }

    /** 每秒一次：身子附近有人，就把头所在的区块留住，免得头一停整条身子都停。 */
    public static void keepHeads(ServerLevel level) {
        if (level.getGameTime() % HEAD_TICKET_EVERY != 0) {
            return;
        }
        for (Entity entity : List.copyOf(((Roster) level).meridian$longBodies())) {
            boolean watched = level.players().stream().anyMatch(player ->
                    ((LongBodied) entity).longBody().nearest(spot(player.position()), HEAD_KEPT_WITHIN).isPresent());
            if (watched) {
                level.getChunkSource().addTicketWithRadius(HEAD, entity.chunkPosition(), HEAD_TICKET_RADIUS);
            }
        }
    }

    /** 登记给头留区块用的票；开服前调用一次。 */
    public static void initialize() {
        Registry.register(BuiltInRegistries.TICKET_TYPE,
                Identifier.fromNamespaceAndPath("meridian_technique", "long_body_head"), HEAD);
    }

    /** 这个实体是不是正站在谁的背上（或背上方一步之内）；悬空踢人的判断用。 */
    public static boolean carries(Entity rider) {
        return !(rider instanceof LongBodied) && any(rider, body -> body.longBody()
                .footing(spot(rider.position()), rider.maxUpStep(), rider.maxUpStep()).isPresent());
    }

    /** 站在背上的人这一刻被身子带着走多少；没站着就是零。 */
    public static Vec3 carry(Entity rider) {
        List<Entity> roster = ((Roster) rider.level()).meridian$longBodies();
        if (roster.isEmpty() || rider instanceof LongBodied || !rider.onGround()) {
            return Vec3.ZERO;
        }
        Spot feet = spot(rider.position());
        for (Entity entity : roster) {
            LongBodied body = (LongBodied) entity;
            BodyPose before = body.longBodyBefore();
            if (entity.isRemoved() || before.footing(feet, STANDING_GAP, STANDING_GAP).isEmpty()) {
                continue;
            }
            Vec3 moved = body.longBody().carried(before, feet, STANDING_GAP).map(LongBodies::vec).orElse(Vec3.ZERO);
            // 一刻挪出这么远是瞬移，人留在原处。
            return moved.length() > CARRY_LIMIT ? Vec3.ZERO : moved;
        }
        return Vec3.ZERO;
    }

    /**
     * 原版按方块算完这一步以后，再按身子修一遍：往下落时脚踩在背上就停在皮上，走路遇到缓坡抬上去，
     * 陡的侧面和挡在胸前的身子把人往外推。lift 是身子这一刻往上抬了多少，脚从抬过的高度往下探。
     */
    public static Vec3 stand(Entity rider, Vec3 step, double lift) {
        List<Entity> roster = ((Roster) rider.level()).meridian$longBodies();
        if (roster.isEmpty() || rider instanceof LongBodied) {
            return step;
        }
        Vec3 made = step;
        for (Entity entity : roster) {
            if (!entity.isRemoved()) {
                made = beside(rider, made, lift, ((LongBodied) entity).longBody());
            }
        }
        return made;
    }

    private static Vec3 beside(Entity rider, Vec3 step, double lift, BodyPose body) {
        Vec3 feet = rider.position();
        double half = rider.getBbWidth() / 2;
        double up = rider.onGround() ? Math.max(rider.maxUpStep(), STANDING_GAP) : STANDING_GAP;
        Vec3 made = step;
        boolean standing = false;
        if (step.y <= 0) {
            // 从这一步的横向落点往下探；往上走的是在起跳，不拦。
            var found = body.footing(new Spot(feet.x + step.x, feet.y + lift, feet.z + step.z), up,
                    lift - step.y);
            if (found.isPresent()) {
                made = new Vec3(step.x, found.get().surface().y() - feet.y, step.z);
                standing = true;
            }
        }
        if (!standing) {
            made = pushed(body, feet, made, half, half);
        }
        return pushed(body, feet, made, Math.max(half, rider.getBbHeight() - half), half);
    }

    private static Vec3 pushed(BodyPose body, Vec3 feet, Vec3 step, double height, double half) {
        // 人当成上下两个球，球碰到皮就沿朝外的方向退出来；陷得深时一刻只退一点，不弹飞。
        Spot ball = spot(feet.add(step).add(0, height, 0));
        var touch = body.nearest(ball, half);
        if (touch.isEmpty()) {
            return step;
        }
        double sunk = touch.get().distance() > 0 ? half - touch.get().distance()
                : half + ball.distanceTo(touch.get().surface());
        return step.add(vec(touch.get().outward()).scale(Math.min(sunk, PUSH_LIMIT)));
    }

    private static boolean any(Entity rider, Predicate<LongBodied> wanted) {
        for (Entity entity : ((Roster) rider.level()).meridian$longBodies()) {
            if (!entity.isRemoved() && wanted.test((LongBodied) entity)) {
                return true;
            }
        }
        return false;
    }

    private static Vec3 surface(LongBodied body, Vec3 from) {
        BodyPose.Touch touch = nearest(body.longBody(), from);
        // 人已经挤进身子里时，最近的那点就是他自己这儿，不推到背面去。
        return touch.distance() == 0 ? from : vec(touch.surface());
    }

    private static Spot spot(Vec3 point) {
        return new Spot(point.x, point.y, point.z);
    }

    private static Vec3 vec(Spot point) {
        return new Vec3(point.x(), point.y(), point.z());
    }
}
