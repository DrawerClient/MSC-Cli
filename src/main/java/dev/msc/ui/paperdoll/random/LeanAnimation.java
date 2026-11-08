package dev.msc.ui.paperdoll.random;

import dev.msc.ui.paperdoll.PaperDollAnimation;
import dev.msc.ui.paperdoll.PaperDollPose;

/** 分腿前倾，手臂垂着随风摆。 */
public final class LeanAnimation implements PaperDollAnimation {
    @Override
    public String id() {
        return "lean";
    }

    @Override
    public void apply(PaperDollPose pose, double elapsed, float progress, float envelope,
                      float bodySway, int side, int direction) {
        pose.bodyPitch += bodySway * 12f * envelope;
        pose.legSpread += 7f * envelope;
        pose.sway += bodySway * 2f * envelope;
        pose.armSwing += (float) Math.sin(elapsed * 1.8) * 6f * envelope;
        pose.rightLift += (float) Math.sin(elapsed * 1.3) * -2f * envelope;
        pose.leftLift += (float) Math.sin(elapsed * 1.3) * 2f * envelope;
    }
}
