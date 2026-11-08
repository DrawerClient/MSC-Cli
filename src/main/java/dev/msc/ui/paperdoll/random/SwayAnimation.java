package dev.msc.ui.paperdoll.random;

import dev.msc.ui.paperdoll.PaperDollAnimation;
import dev.msc.ui.paperdoll.PaperDollPose;

/** 左右摇摆。 */
public final class SwayAnimation implements PaperDollAnimation {
    @Override
    public String id() {
        return "sway";
    }

    @Override
    public void apply(PaperDollPose pose, double elapsed, float progress, float envelope,
                      float bodySway, int side, int direction) {
        pose.sway += bodySway * (float) Math.sin(elapsed * 1.5) * 3.5f * envelope;
        pose.bob += (float) Math.sin(elapsed * 1.5) * 0.35f * envelope;
    }
}
