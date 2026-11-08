package dev.msc.ui.paperdoll;

/** 一个 PaperDoll 动作。所有旋转都围绕原模型的肩/颈/腰根部，动作不能移动根部。 */
public interface PaperDollAnimation {
    String id();

    void apply(PaperDollPose pose, double elapsed, float progress, float envelope,
               float bodySway, int side, int direction);
}
