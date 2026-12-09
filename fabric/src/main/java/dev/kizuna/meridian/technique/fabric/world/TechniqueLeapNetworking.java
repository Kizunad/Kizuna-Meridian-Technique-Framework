package dev.kizuna.meridian.technique.fabric.world;

import com.google.protobuf.InvalidProtocolBufferException;
import dev.kizuna.meridian.fabric.ProtobufChannel;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LeapMotion;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import java.util.HashSet;
import java.util.Map;
import java.util.WeakHashMap;

/** 有界 Protobuf 请求只携带按键意图，客户端不能指定落点或速度。 */
public final class TechniqueLeapNetworking {
    private static final int MAX_PACKET_BYTES = 1024;
    /** 体力不够被拒后这么多个 tick 内不再重走付费，直接按普通跳回复。 */
    static final int REJECT_COOLDOWN_TICKS = 10;
    /** 弱引用键：玩家下线或重生换了实体对象后自动释放。只在服务端主线程读写。 */
    private static final Map<ServerPlayer, Long> LAST_REQUEST_TICK = new WeakHashMap<>();
    private static final Map<ServerPlayer, Long> REJECTED_UNTIL = new WeakHashMap<>();
    public static final ProtobufChannel CHANNEL =
            new ProtobufChannel(Identifier.fromNamespaceAndPath("meridian_technique", "leap"), MAX_PACKET_BYTES);

    private TechniqueLeapNetworking() {
        // 所有世界访问调度回服务端主线程。
    }

    public static void initialize() {
        // 原版玩家位置包不驱动权威飞行，每 tick 独立推进一次并保留原版碰撞；挂起的请求到时再决策。
        // 两个方向都在公共初始化里登记，服务端和客户端用同一份通道定义编解码。
        CHANNEL.registerServerbound();
        CHANNEL.registerClientbound();
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                TechniqueLeaps.travel(player);
                resume(player);
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(CHANNEL.type(), (payload, context) -> {
            LeapMotion message;
            try {
                message = LeapMotion.parseFrom(payload.bytes());
            } catch (InvalidProtocolBufferException invalid) {
                return;
            }
            if (!message.equals(LeapMotion.newBuilder().setAction(LeapMotion.Action.REQUEST).build())) {
                return;
            }
            // 26.2 的收包回调已经在服务端主线程上，直接决策。
            if (admit(context.player())) {
                request(context.player());
            }
        });
    }

    static boolean admit(ServerPlayer player) {
        // 每名玩家每 tick 最多处理一个请求包，多发的直接丢；体力被拒后的冷却期内也丢，不再重走付费和活动提交。
        long now = player.level().getGameTime();
        Long rejectedUntil = REJECTED_UNTIL.get(player);
        if (rejectedUntil != null && now < rejectedUntil) {
            return false;
        }
        Long last = LAST_REQUEST_TICK.put(player, now);
        return last == null || last != now;
    }

    static void noteRejected(ServerPlayer player) {
        // 体力不够被拒后短冷却；冷却内客户端仍按普通跳自己落地。
        REJECTED_UNTIL.put(player, player.level().getGameTime() + REJECT_COOLDOWN_TICKS);
    }

    private static void request(ServerPlayer player) {
        // 只有地面新起跳能够收费；重复请求不会重新决策或重扣体力。
        TechniqueLeaps.Jump result = TechniqueLeaps.jump(player);
        if (result == TechniqueLeaps.Jump.ORDINARY) {
            var message = LeapMotion.newBuilder()
                    .setAction(LeapMotion.Action.ORDINARY_JUMP)
                    .setEntityId(player.getId())
                    .setX(player.getX())
                    .setY(player.getY())
                    .setZ(player.getZ())
                    .build();
            sendTo(player, message);
        } else if (result == TechniqueLeaps.Jump.WAIT) {
            var access = (TechniqueLeapAccess) player;
            TechniqueLeapFlight flight = access.meridian$getLeap();
            if (flight != null) {
                // 观察者起跳时已经收到过 START；重发只是补给本人迟到的预测。
                sendTo(player, message(player, LeapMotion.Action.START, flight));
            } else if (early(player)) {
                access.meridian$markLeapPending();
            } else {
                correctGrounded(player);
            }
        }
    }

    private static boolean early(ServerPlayer player) {
        // 客户端世界时间在服务端变慢时会超前；站在地上只差落地间隔的请求挂起到时刻，不回拉预测。
        long readyTick = ((TechniqueLeapAccess) player).meridian$getLeapReadyTick();
        return TechniqueLeaps.grounded(player) && player.level().getGameTime() < readyTick;
    }

    private static void resume(ServerPlayer player) {
        // 挂起期间位置和视线包都不被采纳，到时按请求那一刻的状态起跳，与客户端预测一致。
        var access = (TechniqueLeapAccess) player;
        if (access.meridian$getLeapPending()
                && player.level().getGameTime() >= access.meridian$getLeapReadyTick()) {
            access.meridian$clearLeapPending();
            request(player);
        }
    }

    private static void correctGrounded(ServerPlayer player) {
        // 落地间隔内拒绝预测时，回传当前位置、速度和可起跳时刻，避免客户端残留飞行状态。
        var velocity = player.getDeltaMovement();
        var correction = LeapMotion.newBuilder()
                .setAction(LeapMotion.Action.FINISH)
                .setEntityId(player.getId())
                .setX(player.getX())
                .setY(player.getY())
                .setZ(player.getZ())
                .setVelocityX(velocity.x)
                .setVelocityY(velocity.y)
                .setVelocityZ(velocity.z)
                .setReadyTick(((TechniqueLeapAccess) player).meridian$getLeapReadyTick())
                .build();
        sendTo(player, correction);
    }

    public static void send(LivingEntity actor, LeapMotion.Action action, TechniqueLeapFlight flight) {
        // 起点、速度和可起跳时刻来自当前服务端实体，观察者和本人收到同一权威结果。
        var message = message(actor, action, flight);
        var recipients = new HashSet<>(PlayerLookup.tracking(actor));
        if (actor instanceof ServerPlayer player) {
            recipients.add(player);
        }
        for (ServerPlayer player : recipients) {
            sendTo(player, message);
        }
    }

    private static LeapMotion message(LivingEntity actor, LeapMotion.Action action, TechniqueLeapFlight flight) {
        // 当前服务端实体的权威飞行快照。
        var position = actor.position();
        var velocity = actor.getDeltaMovement();
        var message = LeapMotion.newBuilder()
                .setAction(action)
                .setEntityId(actor.getId())
                .setEffectId(flight.effectId)
                .setX(position.x)
                .setY(position.y)
                .setZ(position.z)
                .setVelocityX(velocity.x)
                .setVelocityY(velocity.y)
                .setVelocityZ(velocity.z)
                .setLandingY(flight.landingY)
                .setReadyTick(((TechniqueLeapAccess) actor).meridian$getLeapReadyTick())
                .build();
        return message;
    }

    private static void sendTo(ServerPlayer player, LeapMotion message) {
        // 消息大小由本地有限字段固定，每个接收者一份新载荷。
        ServerPlayNetworking.send(player, CHANNEL.payload(message.toByteArray()));
    }
}
