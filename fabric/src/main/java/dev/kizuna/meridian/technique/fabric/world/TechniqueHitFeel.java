package dev.kizuna.meridian.technique.fabric.world;

import dev.kizuna.meridian.fabric.ProtobufChannel;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BlockedAttackSource;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.FeelHint;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HitFeel;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HitTier;
import dev.kizuna.meridian.technique.fabric.world.TechniqueStrikeScope.Strike;
import dev.kizuna.meridian.technique.fabric.world.TechniqueTimingScope.Judgement;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import java.util.HashSet;
import java.util.Set;

/**
 * 打中时给客户端的表现提示：谁打中了谁、打在哪、多重。
 * 客户端据此放溅血和本地手感一类的粒子。
 *
 * <p>挂在原版「受伤以后」和「死亡以后」两个事件上，所以功法的兵器和拳脚、生物的招式、原版的普通攻击和箭，
 * 都走同一条路。
 * 只认有出手者、而且是直接打中或射中的伤害；爆炸、火、摔落这些不算。
 * 完全挡住的攻击由伤害附属另行转发。</p>
 */
public final class TechniqueHitFeel {
    private static final int MAX_PACKET_BYTES = 192;
    public static final ProtobufChannel CHANNEL =
            new ProtobufChannel(Identifier.fromNamespaceAndPath("meridian_technique", "hit_feel"), MAX_PACKET_BYTES);
    /** 掉的血占血量上限不到这么多算擦到，到下一条算重。 */
    private static final double LIGHT_RATIO = 0.05;
    private static final double HEAVY_RATIO = 0.15;
    /** 打中的高度取出手者眼睛的高度，但不出目标身高的这个范围。 */
    private static final double LOWEST_HIT = 0.25;
    private static final double HIGHEST_HIT = 0.85;
    private static final double HALF = 0.5;
    private static final int BREAK_PAUSE_TICKS = 4;
    private static final float BREAK_SHAKE_STRENGTH = 1.5f;
    private static final float BREAK_VIEW_PUNCH = 0.17f;

    private TechniqueHitFeel() {
        // 只转述已经发生的伤害，不保存状态。
    }

    public static void initialize() {
        // 服务端发往客户端的通道在公共初始化里登记，客户端才能解码。
        CHANNEL.registerClientbound();
        ServerLivingEntityEvents.AFTER_DAMAGE.register((target, source, dealt, taken, blocked) -> {
            if (!blocked && taken > 0) {
                send(target, source, tier(taken / target.getMaxHealth()), false,
                        BlockedAttackSource.BLOCKED_ATTACK_SOURCE_UNSPECIFIED);
            } else {
                // 整下被盾接住或没掉血：不算加重，扣血那层收尾时也别补那一声。
                TechniquePunishCue.silence(target, source);
            }
        });
        // 打死的那一下不走「受伤以后」，单独报成最重一档。
        ServerLivingEntityEvents.AFTER_DEATH.register((target, source) -> send(target, source, HitTier.BREAK,
                false, BlockedAttackSource.BLOCKED_ATTACK_SOURCE_UNSPECIFIED));
    }

    static HitTier tier(double ratio) {
        if (ratio < LIGHT_RATIO) {
            return HitTier.GRAZE;
        }
        return ratio < HEAVY_RATIO ? HitTier.LIGHT : HitTier.HEAVY;
    }

    /** 由伤害附属转发完全挡住的一击；只生成手感消息，不生成伤害粒子。 */
    public static void blocked(LivingEntity target, LivingEntity attacker, DamageSource source,
                               BlockedAttackSource blockedSource) {
        // 盾挡和守式都复用同一条客户端通道，来源标记只用于选择声音与测试断言。
        if (target == null || attacker == null || attacker == target) {
            return;
        }
        send(target, attacker, source, HitTier.LIGHT, true, blockedSource);
    }

    /** 破架事实由内容连招确认后调用；它不改服务端伤害，只触发本地慢动作和重音。 */
    public static void breakFeel(LivingEntity attacker, LivingEntity target) {
        // 末拍仍在打击作用域内时沿用该式的音效组和拖尾颜色，否则使用通用破架参数。
        FeelHint feel = TechniqueStrikeScope.current()
                .map(Strike::effect)
                .map(effect -> effect.getFeel())
                .filter(value -> !value.equals(FeelHint.getDefaultInstance()))
                .orElseGet(TechniqueHitFeel::defaultBreakFeel);
        send(attacker, target, feel);
    }

    private static void send(LivingEntity target, DamageSource source, HitTier tier, boolean blocked,
                             BlockedAttackSource blockedSource) {
        if (!(source.getEntity() instanceof LivingEntity attacker)) {
            return;
        }
        send(target, attacker, source, tier, blocked, blockedSource);
    }

    private static void send(LivingEntity target, LivingEntity attacker, DamageSource source, HitTier tier,
                             boolean blocked, BlockedAttackSource blockedSource) {
        // 命中坐标与方向只从服务端实体计算；客户端不能上报或改写这些事实。
        if (attacker == target) {
            return;
        }
        if (!blocked && (source == null || source.getEntity() != attacker || !struck(source, attacker))) {
            return;
        }
        FeelHint hint = source == null ? FeelHint.getDefaultInstance() : feel(source);
        // 落点作用域还在（受伤和死亡事件都在那一下伤害里触发），问得到这一击落在哪一组。
        String group = source == null ? "" : TechniquePlacementScope.aimedGroup(target, source).orElse("");
        // 时机同理；挡住的一下没打中人，不算截击也不加重。接续加了剂量也算加重。
        Judgement judgement = source == null || blocked ? Judgement.NONE
                : TechniqueTimingScope.current(target, source);
        boolean punished = judgement.punished()
                || source != null && !blocked && TechniqueExploitScope.dosed(target, source);
        HitTier shown = punished ? heavier(tier) : tier;
        if (punished) {
            // 加重那一声谁都听得见，不归只给出手者看的格斗特效管；一下只响一次。
            TechniquePunishCue.ring(attacker, target, source);
        }
        send(target, attacker, new Look(hint, shown, blocked, blockedSource, group, judgement.intercepted(),
                punished, false /* parried */));
    }

    private static void send(LivingEntity attacker, LivingEntity target, FeelHint feel) {
        send(target, attacker, new Look(feel, HitTier.BREAK, false,
                BlockedAttackSource.BLOCKED_ATTACK_SOURCE_UNSPECIFIED, "", false /* intercepted */,
                false /* punished */, false /* parried */));
    }

    /** 守式瞬格成了：报成一下被守式架住、标上瞬格，架住的人和来人都收得到，好和普通架住分开。 */
    public static void parried(LivingEntity guarder, LivingEntity attacker) {
        // 自己打自己不报；挡住提示走守式那一路，另标瞬格，不算截击也不算加重。
        if (guarder == attacker) {
            return;
        }
        send(guarder, attacker, new Look(FeelHint.getDefaultInstance(), HitTier.LIGHT, true, BlockedAttackSource.GUARD,
                "", false /* intercepted */, false /* punished */, true /* parried */));
    }

    static HitTier heavier(HitTier tier) {
        // 加重往上跳一档，最多到重；「打死」那一档只给真打死的。
        return switch (tier) {
            case GRAZE -> HitTier.LIGHT;
            case LIGHT -> HitTier.HEAVY;
            default -> tier;
        };
    }

    /** 一条提示里除坐标外的内容；部位组为空表示没走落点，intercepted 表示截击，punished 表示加重，parried 表示瞬格。 */
    private record Look(FeelHint feel, HitTier tier, boolean blocked, BlockedAttackSource blockedSource,
                        String group, boolean intercepted, boolean punished, boolean parried) { }

    private static void send(LivingEntity target, LivingEntity attacker, Look look) {
        // 组好消息发给看得见两边的人；坐标全由服务端实体算出。
        Vec3 struck = LongBodies.standing(target, attacker.position());
        Vec3 toward = struck.subtract(attacker.position()).multiply(1, 0, 1);
        Vec3 direction = Vec3.directionFromRotation(0, attacker.getYRot());
        if (toward.lengthSqr() > 0) {
            direction = toward.normalize();
        }
        double height = height(target, attacker, look.group());
        // 位置取目标朝出手者那一面的表面。
        Vec3 surface = target instanceof LongBodied ? struck
                : target.position().subtract(direction.scale(target.getBbWidth() * HALF));
        var message = HitFeel.newBuilder()
                .setTargetEntityId(target.getId())
                .setAttackerEntityId(attacker.getId())
                .setX(surface.x)
                .setY(target instanceof LongBodied ? struck.y : target.getY() + height)
                .setZ(surface.z)
                .setDirectionX(direction.x)
                .setDirectionZ(direction.z)
                .setTier(look.tier())
                .setBlocked(look.blocked())
                .setBlockedSource(look.blockedSource())
                .setFeel(look.feel())
                .setPartGroup(look.group())
                .setIntercepted(look.intercepted())
                .setPunished(look.punished())
                .setParried(look.parried())
                .build();
        for (ServerPlayer player : recipients(target, attacker)) {
            ServerPlayNetworking.send(player, CHANNEL.payload(message.toByteArray()));
        }
    }

    private static double height(LivingEntity target, LivingEntity attacker, String group) {
        // 走了落点就打在那一组的中间；否则取出手者眼睛的高度，夹在目标身高的范围里。
        double bodyHeight = target.getBbHeight();
        return TechniquePartBands.band(group)
                .map(band -> bodyHeight * band.middle())
                .orElseGet(() -> Math.clamp(attacker.getEyeY() - target.getY(),
                        bodyHeight * LOWEST_HIT, bodyHeight * HIGHEST_HIT));
    }

    static Set<ServerPlayer> recipients(LivingEntity target, LivingEntity attacker) {
        // 看得见两边的人，加上挨打的和出手的本人：客户端按「打出」和「挨上」分别给镜头，出手者自己也要收到。
        var recipients = new HashSet<>(PlayerLookup.tracking(target));
        recipients.addAll(PlayerLookup.tracking(attacker));
        if (target instanceof ServerPlayer player) {
            recipients.add(player);
        }
        if (attacker instanceof ServerPlayer player) {
            recipients.add(player);
        }
        return recipients;
    }

    private static FeelHint feel(DamageSource source) {
        // 当前打击作用域带着调度器从目录冻结的提示；普通攻击沿用空消息。
        return TechniqueStrikeScope.current(source)
                .map(Strike::effect)
                .map(effect -> effect.getFeel())
                .orElseGet(FeelHint::getDefaultInstance);
    }

    private static FeelHint defaultBreakFeel() {
        // 没有内容式作用域的破架仍保持可辨认的本地反馈。
        return FeelHint.newBuilder()
                .setHitPauseTicks(BREAK_PAUSE_TICKS)
                .setShakeStrength(BREAK_SHAKE_STRENGTH)
                .setViewPunchRatio(BREAK_VIEW_PUNCH)
                .build();
    }

    static boolean struck(DamageSource source, LivingEntity attacker) {
        // 近身直接打中（直接来源就是出手者）或射中；爆炸即便有主也不算。
        if (source.is(DamageTypeTags.IS_EXPLOSION)) {
            return false;
        }
        return source.getDirectEntity() == attacker || source.is(DamageTypeTags.IS_PROJECTILE);
    }
}
