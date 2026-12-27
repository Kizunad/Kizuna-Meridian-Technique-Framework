package dev.kizuna.meridian.technique.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.kizuna.meridian.technique.fabric.world.LongBodied;
import dev.kizuna.meridian.technique.fabric.world.LongBodies;
import java.util.Optional;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 准星和弹丸碰到长身子时，和整条身子求交，不和头上那个大箱求交；别的生物照旧。 */
@Mixin(ProjectileUtil.class)
abstract class LongBodyClipMixin {
    private static final String CLIP =
            "Lnet/minecraft/world/phys/AABB;clip(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)Ljava/util/Optional;";

    @WrapOperation(method = {
            "getEntityHitResult(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;D)Lnet/minecraft/world/phys/EntityHitResult;",
            "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;F)Lnet/minecraft/world/phys/EntityHitResult;",
            "getManyEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;FLnet/minecraft/world/level/ClipContext$Block;Z)Ljava/util/Collection;"
    }, at = @At(value = "INVOKE", target = CLIP))
    private static Optional<Vec3> meridian$clipLongBody(AABB box, Vec3 from, Vec3 to,
                                                        Operation<Optional<Vec3>> original,
                                                        @Local(name = "entity") Entity entity) {
        if (entity instanceof LongBodied) {
            // 传进来的箱子已经按弹丸粗细放大过，放大多少从宽度差里读回来。
            double margin = Math.max(0, (box.getXsize() - entity.getBoundingBox().getXsize()) / 2);
            return LongBodies.clip(entity, from, to, margin);
        }
        return original.call(box, from, to);
    }
}
