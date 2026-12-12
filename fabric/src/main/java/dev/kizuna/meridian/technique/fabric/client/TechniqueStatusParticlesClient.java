package dev.kizuna.meridian.technique.fabric.client;

import dev.kizuna.meridian.technique.fabric.world.TechniqueStatusParticles;
import net.fabricmc.fabric.api.client.particle.v1.ParticleProviderRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/** 眩晕金星、岔气散气两种粒子的客户端画法：贴图在 textures/particle/ 下，逐帧随寿命换。 */
public final class TechniqueStatusParticlesClient {
    private TechniqueStatusParticlesClient() {
        // 只有静态登记。
    }

    static void initialize() {
        // 每种粒子配自己的贴图组和动法。
        ParticleProviderRegistry.getInstance().register(TechniqueStatusParticles.DAZE_STARS,
                sprites -> provider(sprites, Kind.STARS));
        ParticleProviderRegistry.getInstance().register(TechniqueStatusParticles.WINDED_BREATH,
                sprites -> provider(sprites, Kind.BREATH));
    }

    private static ParticleProvider<SimpleParticleType> provider(SpriteSet sprites, Kind kind) {
        // 服务端发来的位置和速度照用，动法由种类定。
        return (type, level, x, y, z, dx, dy, dz, random) -> new Mote(level, x, y, z, dx, dy, dz, sprites, kind,
                random);
    }

    /** 两种动法：金星绕着出生点打小圈往上飘，散气往外慢慢胀开、变淡。 */
    private enum Kind {
        STARS(24, 0.12f, 0.0f, 0.15f),
        BREATH(18, 0.16f, 0.008f, 0.35f);

        private final int lifetime;
        private final float size;
        private final float growth;
        private final float drag;

        Kind(int lifetime, float size, float growth, float drag) {
            this.lifetime = lifetime;
            this.size = size;
            this.growth = growth;
            this.drag = drag;
        }
    }

    private static final class Mote extends SingleQuadParticle {
        /** 金星打圈：每刻转的角度（弧度）和圈半径。 */
        private static final double ORBIT_STEP = 0.45;
        private static final double ORBIT_RADIUS = 0.04;
        private static final double STAR_RISE = 0.012;
        private static final int LIFETIME_JITTER = 6;
        /** 离镜头这么近（格）就全透明，再远到 {@link #CLEAR_DISTANCE} 才全显：本人视角不让自己的粒子糊住画面。 */
        private static final double HIDDEN_DISTANCE = 0.8;
        private static final double CLEAR_DISTANCE = 1.1;
        private final SpriteSet sprites;
        private final Kind kind;
        private double angle;

        Mote(ClientLevel level, double x, double y, double z, double dx, double dy, double dz, SpriteSet sprites,
             Kind kind, RandomSource random) {
            // 寿命各自错开一点，一团里不会同一刻全灭。原版构造会另加一股随机冲劲，这里按发来的速度重设，免得飘离头边。
            super(level, x, y, z, dx, dy, dz, sprites.first());
            setParticleSpeed(dx, dy, dz);
            this.sprites = sprites;
            this.kind = kind;
            this.lifetime = kind.lifetime + random.nextInt(LIFETIME_JITTER);
            this.quadSize = kind.size;
            this.gravity = 0;
            this.hasPhysics = false;
            this.friction = 1 - kind.drag;
            this.angle = random.nextDouble() * Math.PI * 2;
            setSpriteFromAge(sprites);
            fade();
        }

        @Override
        public void tick() {
            // 金星打圈上飘；散气胀大。两种都在后半段渐隐。
            super.tick();
            if (kind == Kind.STARS) {
                angle += ORBIT_STEP;
                xd += Math.cos(angle) * ORBIT_RADIUS * ORBIT_STEP;
                zd += Math.sin(angle) * ORBIT_RADIUS * ORBIT_STEP;
                yd = STAR_RISE;
            } else {
                quadSize += kind.growth;
            }
            fade();
            setSpriteFromAge(sprites);
        }

        private void fade() {
            // 寿命过半开始变淡；贴着镜头的再按距离压到看不见。
            float left = Math.min(1, (1 - (float) age / lifetime) * 2);
            double distance = Minecraft.getInstance().gameRenderer.mainCamera().position().distanceTo(
                    new Vec3(x, y, z));
            double near = Mth.clamp((distance - HIDDEN_DISTANCE) / (CLEAR_DISTANCE - HIDDEN_DISTANCE), 0, 1);
            setAlpha((float) (left * near));
        }

        @Override
        protected Layer getLayer() {
            return Layer.TRANSLUCENT;
        }
    }
}
