package dev.msc.ui.paperdoll.random;

import dev.msc.ui.paperdoll.PaperDollAnimation;
import dev.msc.ui.paperdoll.PaperDollPose;

/** 呼吸起伏。 */
public final class BreatheAnimation implements PaperDollAnimation {
    @Override
    public String id() {
        return "breathe";
    }

    @Override
    public void apply(PaperDollPose pose, double elapsed, float progress, float envelope,
                      float bodySway, int side, int direction) {
        pose.armSwing += (float) Math.sin(elapsed * 2.0) * 3f * envelope;
        pose.bob += (float) Math.sin(elapsed * 2.0) * 0.8f * envelope;
    }
}
