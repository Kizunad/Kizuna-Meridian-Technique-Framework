package dev.kizuna.meridian.technique.fabric.mixin;

import dev.kizuna.meridian.technique.fabric.world.LongBodies;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 按箱子找实体时把长身子也算上：头在百格以外、身子就在跟前的也找得到。末影龙的分段原版也是在这两处补的。 */
@Mixin(Level.class)
abstract class LongBodyLevelMixin implements LongBodies.Roster {
    @Unique
    private final List<Entity> meridian$longBodies = new ArrayList<>();

    @Override
    public List<Entity> meridian$longBodies() {
        return meridian$longBodies;
    }

    @Inject(method = "getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;",
            at = @At("RETURN"))
    private void meridian$addLongBodies(Entity except, AABB box, Predicate<? super Entity> wanted,
                                        CallbackInfoReturnable<List<Entity>> callback) {
        List<Entity> found = callback.getReturnValue();
        LongBodies.eachIn((Level) (Object) this, box, entity -> {
            if (entity != except && wanted.test(entity) && !found.contains(entity)) {
                found.add(entity);
            }
        });
    }

    @Inject(method = "getEntities(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;Ljava/util/List;I)V",
            at = @At("TAIL"))
    private <T extends Entity> void meridian$addLongBodies(EntityTypeTest<Entity, T> type, AABB box,
                                                           Predicate<? super T> wanted, List<? super T> found,
                                                           int most, CallbackInfo callback) {
        LongBodies.eachIn((Level) (Object) this, box, entity -> {
            T cast = type.tryCast(entity);
            if (cast != null && found.size() < most && wanted.test(cast) && !found.contains(cast)) {
                found.add(cast);
            }
        });
    }
}
