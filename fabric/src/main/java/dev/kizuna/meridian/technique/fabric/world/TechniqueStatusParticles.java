package dev.kizuna.meridian.technique.fabric.world;

import net.fabricmc.fabric.api.particle.v1.FabricParticleTypes;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

/** 通用状态自己新做的命中粒子（不借原版的）：眩晕的金星、岔气的散气。状态文件里按 ID 引用。 */
public final class TechniqueStatusParticles {
    public static final SimpleParticleType DAZE_STARS = FabricParticleTypes.simple();
    public static final SimpleParticleType WINDED_BREATH = FabricParticleTypes.simple();

    private TechniqueStatusParticles() {
        // 只有静态登记。
    }

    public static void register() {
        // 模组初始化时登记，要早于状态文件被读到、粒子被发出。
        Registry.register(BuiltInRegistries.PARTICLE_TYPE, Identifier.parse("meridian_technique:daze_stars"),
                DAZE_STARS);
        Registry.register(BuiltInRegistries.PARTICLE_TYPE, Identifier.parse("meridian_technique:winded_breath"),
                WINDED_BREATH);
    }
}
