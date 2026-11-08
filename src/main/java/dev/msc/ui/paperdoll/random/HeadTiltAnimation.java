package dev.msc.ui.paperdoll.random;

import dev.msc.ui.paperdoll.PaperDollAnimation;
import dev.msc.ui.paperdoll.PaperDollPose;

/** 歪头。 */
public final class HeadTiltAnimation implements PaperDollAnimation {
    @Override
    public String id() {
        return "head_tilt";
    }

    @Override
    public void apply(PaperDollPose pose, double elapsed, float progress, float envelope,
                      float bodySway, int side, int direction) {
        pose.headTilt += direction * 18f * envelope;
    }
}
