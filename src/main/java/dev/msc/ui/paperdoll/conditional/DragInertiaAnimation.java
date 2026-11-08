package dev.msc.ui.paperdoll.conditional;

import dev.msc.ui.paperdoll.PaperDollPose;

/** 拖拽/惯性条件：抬臂、后拖、披风离心。 */
public final class DragInertiaAnimation {
    private DragInertiaAnimation() {
    }

    public static void apply(PaperDollPose pose, float inertia, int spinDirection) {
        pose.rightLift -= inertia;
        pose.leftLift += inertia;
        pose.armTrail += inertia * 0.24f * spinDirection;
        // 披风只向后扬；离心越强，后摆越大
        pose.capeSwing += Math.min(55f, inertia * 0.62f);
    }
}
