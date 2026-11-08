package dev.msc.ui.paperdoll;

/** PaperDoll 一帧的完整姿态；动作只往里累加，渲染层只读。 */
public final class PaperDollPose {
    public float headYawOffset;
    public float headPitchOffset;
    public float headTilt;
    public float armSwing;
    public float rightArmSwing;
    public float leftArmSwing;
    public float armTrail;
    public float rightLift;
    public float leftLift;
    public float capeSwing;
    public float sway;
    public float bob;
    public float bodyPitch;
    public float legSpread;
}
