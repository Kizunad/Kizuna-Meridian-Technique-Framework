package dev.kizuna.meridian.technique.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalDoubleRef;
import dev.kizuna.meridian.technique.fabric.world.LongBodies;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 站在长身子的背上：每走一步先加上身子带的那一段，再按皮的高低落脚。
 * 只管实体自己走的步子；服务端复核玩家报上来的位置时不插手，免得同一段加两遍。
 */
@Mixin(Entity.class)
abstract class LongBodyStandMixin {
    @WrapOperation(method = "move", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;maybeBackOffFromEdge(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/entity/MoverType;)Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 meridian$rideAlong(Entity self, Vec3 step, MoverType type, Operation<Vec3> original,
                                    @Share("lift") LocalDoubleRef lift) {
        // 蹲着防掉的判断只认方块，在背上会一步也走不动，所以背上不用它。
        if (LongBodies.carries(self)) {
            Vec3 carried = type == MoverType.SELF ? LongBodies.carry(self) : Vec3.ZERO;
            // 往上抬的那份不算进步子里，由落脚处顶上去；算进去原版会当成在往上跳，不算着地。
            lift.set(Math.max(0, carried.y));
            return step.add(carried.x, Math.min(0, carried.y), carried.z);
        }
        return original.call(self, step, type);
    }

    @WrapOperation(method = "move", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 meridian$stand(Entity self, Vec3 step, Operation<Vec3> original,
                                @Local(argsOnly = true) MoverType type, @Share("lift") LocalDoubleRef lift) {
        Vec3 walked = original.call(self, step);
        if (type != MoverType.SELF) {
            return walked;
        }
        Vec3 stood = LongBodies.stand(self, walked, lift.get());
        // 被身子抬高或推开以后，再让方块拦一次，别挤进墙里、顶进天花板。
        return stood == walked ? walked : original.call(self, stood);
    }
}
