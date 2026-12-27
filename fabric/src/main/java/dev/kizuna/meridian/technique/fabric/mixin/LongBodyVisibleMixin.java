package dev.kizuna.meridian.technique.fabric.mixin;

import dev.kizuna.meridian.technique.fabric.world.LongBodied;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 画不画长身子看它有没有哪一段在镜头里；原版只看头的箱子和头所在的区块。 */
@Mixin(LevelExtractor.class)
abstract class LongBodyVisibleMixin {
    @Inject(method = "isEntityVisible", at = @At("HEAD"), cancellable = true)
    private void meridian$anyStretchInView(Entity entity, Frustum frustum, double x, double y, double z,
                                           CallbackInfoReturnable<Boolean> callback) {
        if (entity instanceof LongBodied body) {
            callback.setReturnValue(body.longBody().anyStretch((centre, radius) -> frustum.isVisible(new AABB(
                    centre.x() - radius, centre.y() - radius, centre.z() - radius,
                    centre.x() + radius, centre.y() + radius, centre.z() + radius))));
        }
    }
}
