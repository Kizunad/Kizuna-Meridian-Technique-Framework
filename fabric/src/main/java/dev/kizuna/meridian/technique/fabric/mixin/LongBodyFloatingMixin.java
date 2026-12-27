package dev.kizuna.meridian.technique.fabric.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.kizuna.meridian.technique.fabric.world.LongBodies;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 站在长身子背上不算悬空，不会因为「飞行」被踢下线。 */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class LongBodyFloatingMixin {
    @ModifyReturnValue(method = "noBlocksAround", at = @At("RETURN"))
    private boolean meridian$backCountsAsGround(boolean floating, Entity entity) {
        return floating && !LongBodies.carries(entity);
    }
}
