package dev.kizuna.meridian.technique.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.kizuna.meridian.technique.fabric.world.LongBodies;
import dev.kizuna.meridian.technique.fabric.world.LongBodied;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 该不该发给这个玩家，按离他最近的那段身子算：头在三百格外，身子就在跟前，也要看得见。 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
abstract class LongBodyTrackingMixin {
    @WrapOperation(method = "updatePlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;position()Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 meridian$nearestPart(Entity target, Operation<Vec3> original,
                                      @Local(argsOnly = true) ServerPlayer player) {
        return LongBodies.tracked(target, player.position(), original.call(target));
    }

    @WrapOperation(method = "updatePlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;chunkPosition()Lnet/minecraft/world/level/ChunkPos;"))
    private ChunkPos meridian$nearestChunk(Entity target, Operation<ChunkPos> original,
                                           @Local(argsOnly = true) ServerPlayer player) {
        if (!(target instanceof LongBodied)) {
            return original.call(target);
        }
        return ChunkPos.containing(BlockPos.containing(
                LongBodies.tracked(target, player.position(), target.position())));
    }
}
