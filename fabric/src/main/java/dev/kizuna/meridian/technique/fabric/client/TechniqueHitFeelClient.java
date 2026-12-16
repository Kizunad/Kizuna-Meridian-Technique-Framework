package dev.kizuna.meridian.technique.fabric.client;

import com.google.protobuf.InvalidProtocolBufferException;
import dev.kizuna.meridian.technique.fabric.world.TechniqueHitFeel;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HitFeel;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HitTier;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * 本机玩家打中时的粒子：有血肉的溅血，骨头的出骨屑，铁的出火星，木头的出木屑；量随打得多重。
 * 目标是什么料按实体类型标签认（meridian_technique:feel/bone、metal、wood），都不在的算血肉。
 * 配置关了血以后，血肉换成普通的冲击粒子。
 */
public final class TechniqueHitFeelClient {
    private enum Material { FLESH, BONE, METAL, WOOD }

    private static final TagKey<EntityType<?>> BONE = tag("bone");
    private static final TagKey<EntityType<?>> METAL = tag("metal");
    private static final TagKey<EntityType<?>> WOOD = tag("wood");
    /** 四档各出多少颗：擦到、轻、重、打死。 */
    private static final int[] COUNTS = {3, 7, 14, 24};
    /** 一份里亮色的那种占几分之一（血里的鲜红、铁屑里的火星）。 */
    private static final int ACCENT_EVERY = 3;
    private static final double SPREAD = 0.15;
    private static final double FORWARD_SPEED = 0.12;
    private static final double FORWARD_JITTER = 0.2;
    private static final double SIDE_JITTER = 0.14;
    private static final double UP_SPEED = 0.05;
    private static final double UP_JITTER = 0.2;
    private static final float SPECIAL_SOUND_VOLUME = 0.9f;
    /** 截击、加重在打中处多绕的一圈：颗数、半径、往外飘多快。 */
    private static final int MARK_COUNT = 10;
    private static final double MARK_RADIUS = 0.35;
    private static final double MARK_SPEED = 0.15;
    private static final int FLASH_COLOR = 0xFFFFFF;
    private static TechniqueFeelSettings settings;

    private TechniqueHitFeelClient() {
        // 收到就演，不保存状态。
    }

    public static void initialize() {
        // 进世界时读一次配置；收包回调已在客户端主线程上。
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> settings = TechniqueFeelSettings.load());
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.level != null && !client.isPaused()) {
                TechniqueImpactFeel.tick();
                TechniquePartFlash.tick();
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(TechniqueHitFeel.CHANNEL.type(), (payload, context) -> {
            try {
                HitFeel hit = HitFeel.parseFrom(payload.bytes());
                if (hit.getParried()) {
                    // 瞬格那条只补一个标记：普通「架住」的手感伤害附属已经另发过一条，这里不再抖一次镜头。
                    parried(hit);
                    return;
                }
                if (settings != null) {
                    TechniqueImpactFeel.hit(hit, settings);
                }
                show(hit);
                flash(hit);
                playSpecialSound(hit);
            } catch (InvalidProtocolBufferException invalid) {
                throw new IllegalArgumentException("打击提示消息非法", invalid);
            }
        });
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("meridian_technique", "impact_flash"),
                (graphics, deltaTracker) -> {
                    float partial = deltaTracker.getGameTimeDeltaPartialTick(false /* runsNormally */);
                    float alpha = TechniqueImpactFeel.flashAlpha(partial);
                    if (alpha > 0) {
                        graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), argb(alpha));
                    }
                });
    }

    private static void show(HitFeel hit) {
        ClientLevel level = Minecraft.getInstance().level;
        boolean enabled = settings != null && settings.hitParticles();
        if (level == null || !enabled || hit.getBlocked() || hit.getTier() == HitTier.HIT_TIER_UNSPECIFIED
                || !FightVfxClient.shows(hit.getAttackerEntityId())) {
            return;
        }
        Entity target = level.getEntity(hit.getTargetEntityId());
        if (target == null) {
            return;
        }
        Material material = material(target);
        ParticleOptions chunk = chunk(material);
        ParticleOptions accent = accent(material);
        RandomSource random = level.getRandom();
        int count = COUNTS[hit.getTier().getNumber() - 1];
        for (int index = 0; index < count; index++) {
            // 顺着打过来的方向往外溅，带一点向上和向两边的散开。
            double forward = FORWARD_SPEED + random.nextDouble() * FORWARD_JITTER;
            double side = (random.nextDouble() * 2 - 1) * SIDE_JITTER;
            level.addParticle(index % ACCENT_EVERY == 0 ? accent : chunk,
                    hit.getX() + (random.nextDouble() * 2 - 1) * SPREAD,
                    hit.getY() + (random.nextDouble() * 2 - 1) * SPREAD,
                    hit.getZ() + (random.nextDouble() * 2 - 1) * SPREAD,
                    hit.getDirectionX() * forward - hit.getDirectionZ() * side,
                    UP_SPEED + random.nextDouble() * UP_JITTER,
                    hit.getDirectionZ() * forward + hit.getDirectionX() * side);
        }
        if (hit.getPunished()) {
            mark(level, hit, ParticleTypes.CRIT);
        }
        if (hit.getIntercepted()) {
            mark(level, hit, ParticleTypes.ENCHANTED_HIT);
        }
    }

    private static void parried(HitFeel hit) {
        // 瞬格：在架住处转一圈烟花白星，和截击的附魔星、加重的暴击星分得开；同打中粒子一个开关。
        // 这一下的「出招的人」是架住的那个（消息里的目标），格斗特效给他本人看。
        ClientLevel level = Minecraft.getInstance().level;
        if (level != null && settings != null && settings.hitParticles()
                && FightVfxClient.shows(hit.getTargetEntityId())) {
            mark(level, hit, ParticleTypes.FIREWORK);
        }
    }

    private static void mark(ClientLevel level, HitFeel hit, ParticleOptions particle) {
        // 截击、加重、瞬格不出字：在打中处绕目标竖着转一圈往外迸，加重暴击星、截击附魔星、瞬格烟花白星，一眼分得开。
        double sideX = -hit.getDirectionZ();
        double sideZ = hit.getDirectionX();
        for (int index = 0; index < MARK_COUNT; index++) {
            double angle = 2 * Math.PI * index / MARK_COUNT;
            double across = Math.cos(angle);
            double up = Math.sin(angle);
            level.addParticle(particle,
                    hit.getX() + sideX * across * MARK_RADIUS, hit.getY() + up * MARK_RADIUS,
                    hit.getZ() + sideZ * across * MARK_RADIUS,
                    sideX * across * MARK_SPEED, up * MARK_SPEED, sideZ * across * MARK_SPEED);
        }
    }

    private static void flash(HitFeel hit) {
        // 部位闪跟打中粒子同一个开关，也只给看得见这场打斗的人。
        if (settings != null && settings.hitParticles() && FightVfxClient.shows(hit.getAttackerEntityId())) {
            TechniquePartFlash.hit(hit);
        }
    }

    private static Material material(Entity target) {
        // 26.2 的实体类型没有直接查标签的方法，经注册表里的持有者查。
        var type = target.getType().builtInRegistryHolder();
        if (type.is(BONE)) {
            return Material.BONE;
        }
        if (type.is(METAL)) {
            return Material.METAL;
        }
        return type.is(WOOD) ? Material.WOOD : Material.FLESH;
    }

    private static ParticleOptions chunk(Material material) {
        // 碎块用原版的方块碎屑粒子：会飞出去、会落地，颜色取对应方块的贴图。
        return switch (material) {
            case FLESH -> settings.blood() ? block(Blocks.NETHER_WART_BLOCK) : ParticleTypes.CRIT;
            case BONE -> block(Blocks.BONE_BLOCK);
            case METAL -> block(Blocks.IRON_BLOCK);
            case WOOD -> block(Blocks.OAK_PLANKS);
        };
    }

    private static ParticleOptions accent(Material material) {
        return switch (material) {
            // 关了血：暴击星点里夹几团白烟，看得出打中了，没有红的。
            case FLESH -> settings.blood() ? block(Blocks.REDSTONE_BLOCK) : ParticleTypes.POOF;
            case BONE -> ParticleTypes.WHITE_ASH;
            case METAL -> ParticleTypes.ELECTRIC_SPARK;
            case WOOD -> block(Blocks.STRIPPED_OAK_LOG);
        };
    }

    private static ParticleOptions block(Block block) {
        return new BlockParticleOption(ParticleTypes.BLOCK, block.defaultBlockState());
    }

    private static TagKey<EntityType<?>> tag(String name) {
        Identifier id = Identifier.fromNamespaceAndPath("meridian_technique", "feel/" + name);
        return TagKey.create(Registries.ENTITY_TYPE, id);
    }

    private static void playSpecialSound(HitFeel hit) {
        // 被挡和破架的两种重音只在目录声明了音效组时播放。
        // 普通命中仍由目标锚点声音负责。
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || hit.getFeel().getSoundGroup().isEmpty()) {
            return;
        }
        String suffix;
        if (hit.getBlocked()) {
            suffix = "_blocked";
        } else if (hit.getTier() == HitTier.BREAK) {
            suffix = "_break";
        } else {
            return;
        }
        Identifier id = Identifier.parse(hit.getFeel().getSoundGroup() + suffix);
        client.level.playLocalSound(hit.getX(), hit.getY(), hit.getZ(),
                SoundEvent.createVariableRangeEvent(id), SoundSource.PLAYERS,
                SPECIAL_SOUND_VOLUME, 1, false /* distanceDelay */);
    }

    private static int argb(float alpha) {
        int opacity = Math.round(Math.clamp(alpha, 0, 1) * 255);
        return (opacity << 24) | FLASH_COLOR;
    }
}
