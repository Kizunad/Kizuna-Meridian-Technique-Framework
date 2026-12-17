package dev.kizuna.meridian.technique.fabric.mixin;

import dev.kizuna.meridian.technique.fabric.world.TechniqueShoveScope;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 写了站位的那一下，原版受伤顺带的击退不推：人由站位结算挪，两样叠上去拉近的会反被推开。
 * 原版所有击退都走这个六参数的入口（五参数的转到这里），玩家、生物都没有覆盖它。
 */
@Mixin(LivingEntity.class)
public abstract class TechniqueShoveKnockbackMixin {
    @Inject(method = "knockback(DDDLnet/minecraft/world/damagesource/DamageSource;FZ)V", at = @At("HEAD"),
            cancellable = true)
    private void meridian$shoveTakesOver(double power, double xd, double zd, DamageSource source, float damage,
                                         boolean comesFromEffect, CallbackInfo info) {
        // 只认站位作用域里同一个目标、同一个来源对象；别的击退照原版。
        if (TechniqueShoveScope.quieted((LivingEntity) (Object) this, source)) {
            info.cancel();
        }
    }
}
