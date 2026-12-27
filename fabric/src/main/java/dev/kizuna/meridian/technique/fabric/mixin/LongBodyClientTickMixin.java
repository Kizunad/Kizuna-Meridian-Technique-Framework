package dev.kizuna.meridian.technique.fabric.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.kizuna.meridian.technique.fabric.world.LongBodied;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 客户端手里没有头所在的区块时也照样走时间，不然近处的身子会僵住。服务端照旧，由区块票管。 */
@Mixin(Entity.class)
abstract class LongBodyClientTickMixin {
    @ModifyReturnValue(method = "isAlwaysTicking", at = @At("RETURN"))
    private boolean meridian$tickFarHead(boolean original) {
        Entity self = (Entity) (Object) this;
        return original || self instanceof LongBodied && self.level().isClientSide();
    }
}
