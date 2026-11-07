package dev.msc.bridge;

/**
 * 客户端这一侧的走动与视角数学，焦点客户端和远程客户端共用一份。
 *
 * 抽出来只有一个理由：罗盘口径必须两边一致。yaw 的符号一旦在两处各写一遍，
 * 修其中一边的时候另一边不会跟着报错，界面上就是「点右移人往左走」这种查半天的错。
 */
public final class PlayerMovement {
    private PlayerMovement() {
    }

    /**
     * 视线水平方向，照原版 {@code Entity.getLookAngle()}：{@code (-sin(yaw), 0, cos(yaw))}。
     * 罗盘是 yaw=0 面朝南（+Z）、yaw=90 面朝西（-X），所以 X 增大是东、Z 增大是南。
     */
    public static double[] forwardOffset(double yawDegrees, double blocks) {
        double radians = Math.toRadians(yawDegrees);
        return new double[] {-Math.sin(radians) * blocks, Math.cos(radians) * blocks};
    }

    /**
     * 右手方向：yaw 增大本身就是一记向右转，所以它是视线方向再 +90°，等于 {@code (-cos, -sin)}。
     * 面朝南时右移是往西（-X）—— 这行要是写成 (cos, sin) 就会左右反了，界面上点「右移」人却往左走。
     */
    public static double[] rightOffset(double yawDegrees, double blocks) {
        double radians = Math.toRadians(yawDegrees + 90.0);
        return new double[] {-Math.sin(radians) * blocks, Math.cos(radians) * blocks};
    }

    /** 水平角折回 (-180, 180]；线上发的是这个区间，界面上转多了也得折回来。 */
    public static float wrapYaw(float yaw) {
        float wrapped = yaw % 360.0F;
        return wrapped > 180.0F ? wrapped - 360.0F : wrapped < -180.0F ? wrapped + 360.0F : wrapped;
    }

    /** 俯仰角夹在 [-90, 90]：抬头过头就翻面，原版在客户端先夹住。 */
    public static float clampPitch(float pitch) {
        return Math.max(-90.0F, Math.min(90.0F, pitch));
    }
}
