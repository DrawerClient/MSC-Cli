package dev.msc.ui.paperdoll.random;

import dev.msc.ui.paperdoll.PaperDollAnimation;
import dev.msc.ui.paperdoll.PaperDollPose;

/** 伸懒腰。 */
public final class StretchAnimation implements PaperDollAnimation {
    @Override
    public String id() {
        return "stretch";
    }

    @Override
    public void apply(PaperDollPose pose, double elapsed, float progress, float envelope,
                      float bodySway, int side, int direction) {
        pose.rightLift -= 155f * envelope;
        pose.leftLift += 155f * envelope;
        pose.sway += bodySway * (float) Math.sin(elapsed * 1.2) * 2f * envelope;
        pose.bob += 0.6f * envelope;
    }
}
