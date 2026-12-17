package dev.kizuna.meridian.technique.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.kizuna.meridian.technique.fabric.client.TechniqueFovSpeed;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(AbstractClientPlayer.class)
public abstract class TechniqueFovSpeedMixin {
    private static final String ATTRIBUTE_VALUE =
            "Lnet/minecraft/client/player/AbstractClientPlayer;getAttributeValue(Lnet/minecraft/core/Holder;)D";

    @WrapOperation(method = "getFieldOfViewModifier", at = @At(value = "INVOKE", target = ATTRIBUTE_VALUE))
    private double meridian$fovSpeed(AbstractClientPlayer player, Holder<Attribute> attribute,
            Operation<Double> original) {
        // 视野只认原版和其他模组的移速修正；Meridian 自家的减速、定身、加速不让视野收缩或放大。
        double vanilla = original.call(player, attribute);
        if (!attribute.equals(Attributes.MOVEMENT_SPEED)) {
            return vanilla;
        }
        return TechniqueFovSpeed.value(player.getAttribute(Attributes.MOVEMENT_SPEED), vanilla);
    }
}
