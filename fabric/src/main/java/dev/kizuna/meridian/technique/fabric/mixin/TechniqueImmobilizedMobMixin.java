package dev.kizuna.meridian.technique.fabric.mixin;

import dev.kizuna.meridian.technique.fabric.world.TechniqueAfflictions;
import dev.kizuna.meridian.technique.fabric.world.TechniqueStaggers;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 被定身（点穴、冰冻）或倒在地上的生物原版近战出不了手；功法起手另由服务的起手检查（僵直中）拦。 */
@Mixin(Mob.class)
public abstract class TechniqueImmobilizedMobMixin {
    @Inject(method = "doHurtTarget", at = @At("HEAD"), cancellable = true)
    private void meridian$immobilized(ServerLevel level, Entity target, CallbackInfoReturnable<Boolean> result) {
        // 定身、倒地期间这一下算没打中。
        Mob self = (Mob) (Object) this;
        if (TechniqueAfflictions.immobilized(self) || TechniqueStaggers.downed(self)) {
            result.setReturnValue(false);
        }
    }
}
