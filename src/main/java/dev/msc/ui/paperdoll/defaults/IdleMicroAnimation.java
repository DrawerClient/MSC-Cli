package dev.msc.ui.paperdoll.defaults;

import dev.msc.ui.paperdoll.PaperDollAnimation;
import dev.msc.ui.paperdoll.PaperDollPose;

/** 静息基线：极轻的呼吸、手臂摆动、歪头和披风后飘。 */
public final class IdleMicroAnimation implements PaperDollAnimation {
    @Override
    public String id() {
        return "idle_micro";
    }

    @Override
    public void apply(PaperDollPose pose, double elapsed, float progress, float envelope,
                      float bodySway, int side, int direction) {
        pose.sway += Math.sin(elapsed * 0.7) * 0.6f;
        pose.bob += Math.sin(elapsed * 1.3) * 0.15f;
        pose.armSwing += Math.sin(elapsed * 1.1) * 1.5f;
        pose.rightLift -= Math.abs((float) Math.sin(elapsed * 1.2)) * 0.8f;
        pose.leftLift += Math.abs((float) Math.sin(elapsed * 1.2)) * 0.8f;
        pose.headTilt += Math.sin(elapsed * 0.8) * 1.5f;
        pose.capeSwing += 2.5f + Math.sin(elapsed * 0.9) * 1.5f;
    }
}
