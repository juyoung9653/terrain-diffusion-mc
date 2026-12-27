package com.terrain.chunkprofile.mixin;

import com.terrain.chunkprofile.MotionClip;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Use Camera's own setters so the position, block position and basis vectors agree. */
@Mixin(Camera.class)
public abstract class MotionCameraMixin implements MotionClip.CameraAccess {
    @Shadow protected abstract void setPosition(double x, double y, double z);
    @Shadow protected abstract void setRotation(float yaw, float pitch);

    @Override
    public void tdProfile$lockCamera(MotionClip.Pose pose) {
        setPosition(pose.x(), pose.eyeY(), pose.z());
        setRotation(pose.yaw(), pose.pitch()); // NeoForge also resets the roll to zero.
    }
}
