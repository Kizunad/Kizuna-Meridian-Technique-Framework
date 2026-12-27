package dev.kizuna.meridian.technique.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.kizuna.meridian.technique.fabric.world.LongBodies;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** 玩家挥出普通一击，服务端核对够不够得着时，长身子按离他最近的那一点量。 */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class LongBodyAttackReachMixin {
    @Shadow
    public ServerPlayer player;

    @WrapOperation(method = "handleAttack", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;getBoundingBox()Lnet/minecraft/world/phys/AABB;"))
    private AABB meridian$nearestPart(Entity target, Operation<AABB> original) {
        return LongBodies.reachBox(target, player.getEyePosition(), original.call(target));
    }
}
