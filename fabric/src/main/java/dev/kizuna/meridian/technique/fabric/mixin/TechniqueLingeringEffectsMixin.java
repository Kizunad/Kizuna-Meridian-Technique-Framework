package dev.kizuna.meridian.technique.fabric.mixin;

import dev.kizuna.meridian.technique.fabric.world.TechniqueConditionEffect;
import dev.kizuna.meridian.technique.fabric.world.TechniqueDotOwners;
import dev.kizuna.meridian.technique.fabric.world.TechniqueLingering;
import java.util.Collection;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 状态从身上去掉时的收尾：内伤、慢毒这类缠身伤势还记在附件上，刻末照附件挂回去，只能静养或医治；
 * 中毒记着的下手的人跟着忘掉。
 */
@Mixin(LivingEntity.class)
public abstract class TechniqueLingeringEffectsMixin {
    @Inject(method = "onEffectsRemoved", at = @At("RETURN"))
    private void meridian$lingering(Collection<MobEffectInstance> removed, CallbackInfo callback) {
        // 只在服务端；没有缠身伤势的实体什么都不做。
        LivingEntity entity = (LivingEntity) (Object) this;
        if (!entity.level().isClientSide()) {
            TechniqueLingering.effectsCleared(entity);
            for (MobEffectInstance instance : removed) {
                if (instance.getEffect().value() instanceof TechniqueConditionEffect condition) {
                    TechniqueDotOwners.forget(entity, condition.status().getId());
                }
            }
        }
    }
}
