package dev.msc.ui.paperdoll.random;

import dev.msc.ui.paperdoll.PaperDollAnimation;
import dev.msc.ui.paperdoll.PaperDollPose;

/** 非匀速甩手，配合身体前倾。 */
public final class ArmSwingAnimation implements PaperDollAnimation {
    @Override
    public String id() {
        return "arm_swing";
    }

    @Override
    public void apply(PaperDollPose pose, double elapsed, float progress, float envelope,
                      float bodySway, int side, int direction) {
        double phase = elapsed * 5.0 + Math.sin(elapsed * 1.7) * 0.8;
        pose.armSwing += (float) Math.sin(phase) * 25f * envelope;
        float arc = Math.abs((float) Math.sin(phase)) * 7f * envelope;
        pose.rightLift -= arc;
        pose.leftLift += arc;
        pose.bodyPitch += 7f * envelope;
    }
}
