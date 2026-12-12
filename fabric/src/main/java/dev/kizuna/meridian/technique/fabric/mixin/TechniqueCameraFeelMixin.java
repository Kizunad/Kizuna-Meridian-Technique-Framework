package dev.kizuna.meridian.technique.fabric.mixin;

import dev.kizuna.meridian.technique.fabric.client.TechniqueDazeSwayClient;
import dev.kizuna.meridian.technique.fabric.client.TechniqueImpactFeel;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
public abstract class TechniqueCameraFeelMixin {
    @Shadow protected abstract void setRotation(float yRot, float xRot);

    @Shadow public abstract float xRot();

    @Shadow public abstract float yRot();

    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void meridian$shake(float partialTicks, CallbackInfo callback) {
        // 镜头已经按实体摆好位置，这里只在朝向上叠一小段衰减的摆动。
        float yaw = TechniqueImpactFeel.yawOffset(partialTicks) + TechniqueDazeSwayClient.yawOffset(partialTicks);
        float pitch = TechniqueImpactFeel.pitchOffset(partialTicks) + TechniqueDazeSwayClient.pitchOffset(partialTicks);
        if (yaw != 0 || pitch != 0) {
            setRotation(yRot() + yaw, xRot() + pitch);
        }
    }

    @Inject(method = "calculateFov", at = @At("RETURN"), cancellable = true)
    private void meridian$punch(float partialTicks, CallbackInfoReturnable<Float> callback) {
        // 视角冲击按比例乘在原版算好的视角上，原版的奔跑、药水缩放照常生效。
        float scale = TechniqueImpactFeel.fovScale(partialTicks);
        if (scale != 1) {
            callback.setReturnValue(callback.getReturnValue() * scale);
        }
    }
}
