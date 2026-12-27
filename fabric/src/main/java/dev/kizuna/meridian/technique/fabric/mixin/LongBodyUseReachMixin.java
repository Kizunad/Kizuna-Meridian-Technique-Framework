package dev.kizuna.meridian.technique.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.kizuna.meridian.technique.fabric.world.LongBodies;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 玩家右键碰它（顺尾羽、递东西），够不够得着也按最近那一点量。 */
@Mixin(Player.class)
abstract class LongBodyUseReachMixin {
    @WrapOperation(method = "isWithinEntityInteractionRange(Lnet/minecraft/world/entity/Entity;D)Z",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/Entity;getBoundingBox()Lnet/minecraft/world/phys/AABB;"))
    private AABB meridian$nearestPart(Entity target, Operation<AABB> original) {
        return LongBodies.reachBox(target, ((Player) (Object) this).getEyePosition(), original.call(target));
    }
}
