package dev.msc.ui.paperdoll.trigger;

import dev.msc.ui.paperdoll.PaperDollAnimation;
import dev.msc.ui.paperdoll.PaperDollPose;

/** 长时间高速旋转后松手的抽动；根部仍围绕肩/颈/腰，不脱节。 */
public final class SpinTwitchAnimation implements PaperDollAnimation {
    @Override
    public String id() {
        return "spin_twitch";
    }

    @Override
    public void apply(PaperDollPose pose, double elapsed, float progress, float taper,
                      float bodySway, int side, int direction) {
        pose.armSwing = (float) Math.sin(elapsed * 31.0) * 10f * taper;
        pose.rightLift = (-90f + (float) Math.sin(elapsed * 47.0) * 12f) * taper;
        pose.leftLift = (90f + (float) Math.sin(elapsed * 43.0 + 0.7) * 12f) * taper;
        pose.headTilt = (float) Math.sin(elapsed * 29.0) * 10f * taper;
        pose.headYawOffset = (float) Math.sin(elapsed * 33.0) * 8f * taper;
        pose.headPitchOffset = (float) Math.sin(elapsed * 23.0 + 0.4) * 6f * taper;
        pose.sway = (float) Math.sin(elapsed * 41.0) * 2f * taper;
        pose.bodyPitch = (float) Math.sin(elapsed * 37.0) * 2f * taper;
        pose.capeSwing = (10f + (float) Math.sin(elapsed * 25.0) * 5f) * taper;
    }
}
