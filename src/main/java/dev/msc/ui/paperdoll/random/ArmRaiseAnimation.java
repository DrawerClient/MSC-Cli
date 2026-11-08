package dev.msc.ui.paperdoll.random;

import dev.msc.ui.paperdoll.PaperDollAnimation;
import dev.msc.ui.paperdoll.PaperDollPose;

/** 随机一侧抬手约 40°，放下阶段按自由落体加速。 */
public final class ArmRaiseAnimation implements PaperDollAnimation {
    @Override
    public String id() {
        return "arm_raise";
    }

    @Override
    public void apply(PaperDollPose pose, double elapsed, float progress, float envelope,
                      float bodySway, int side, int direction) {
        float raise;
        if (progress < 0.3f) {
            float x = progress / 0.3f;
            raise = x * x * (3f - 2f * x);
        } else if (progress < 0.55f) {
            raise = 1f;
        } else {
            float fall = (progress - 0.55f) / 0.45f;
            raise = 1f - fall * fall;
        }
        float angle = (40f + (float) Math.sin(elapsed * 7.0) * 3f) * raise;
        if (side < 0) {
            pose.leftLift += angle;
        } else {
            pose.rightLift -= angle;
        }
    }
}
