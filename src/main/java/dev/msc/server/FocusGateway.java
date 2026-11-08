package dev.msc.server;

import java.util.List;

/**
 * 焦点客户端的接入缝。
 *
 * 服务端模块只负责两件事：把服起好、在就绪之后把 {@link FocusTarget} 交出去；
 * 怎么把「焦点玩家」变成一个真玩家（走 127.0.0.1 的自建协议客户端，还是直接经 NMS 造
 * ServerPlayer）由实现方决定，服务端模块不过问。将来 dev.msc.client 里的
 * LocalPlayerBridge 实现这个接口，在 {@code ServerInstance#setFocusGateway} 注册即可，
 * 不需要改这里，也不需要改起停服流程。
 *
 * 返回值原样进界面日志，所以要说清做到了哪一步 —— 不许返回 null、不许静默失败。
 */
public interface FocusGateway {

    /** 服务端就绪后调用。实现必须自己判断能不能连，并把原因写进返回值。 */
    String attach(FocusTarget target);

    /** 停服前调用；没连上过也要能安全返回。 */
    String detach();

    /** 界面上显示「现在接的是哪个焦点客户端」。 */
    default String name() {
        return getClass().getSimpleName();
    }

    /** 焦点玩家此刻的状态一行，运行台「焦点视角」那一面显示它。 */
    default String describe() {
        return "未接入";
    }

    /** 焦点客户端自己那几行日志（连服过程、收到的聊天）；界面只显示最后这些，全量在日志文件里。 */
    default List<String> recentLog() {
        return List.of();
    }

    /** 以焦点玩家的身份发一条命令（不带前导斜杠）。没接入的照实说发不出去。 */
    default String sendCommand(String command) {
        return "焦点客户端未接入，命令无法发送；接入点是 ServerInstance.setFocusGateway(FocusGateway)";
    }

    /** 以焦点玩家的身份发一条聊天。同上：没接就不假装发过。 */
    default String sendChat(String message) {
        return "焦点客户端未接入，聊天无法发送；接入点是 ServerInstance.setFocusGateway(FocusGateway)";
    }

    /** 焦点客户端收到的服务器聊天/命令反馈。 */
    default List<String> recentChat() {
        return List.of();
    }

    /** 向前走这么多格（负数后退）。没接入的照实说没接。 */
    default String moveForward(double blocks) {
        return notAttached("走动");
    }

    /** 横向平移这么多格（正数向右）。 */
    default String strafe(double blocks) {
        return notAttached("侧移");
    }

    /** 竖直移动这么多格（正数上升）。 */
    default String rise(double blocks) {
        return notAttached("升降");
    }

    /** 转视角：水平角与俯仰角各转这么多度。 */
    default String turn(double yawDegrees, double pitchDegrees) {
        return notAttached("转视角");
    }

    /** 破坏一格方块。 */
    default String breakBlock(int x, int y, int z) {
        return notAttached("破坏方块");
    }

    /** 在指定格放置一块方块。 */
    default String placeBlock(int x, int y, int z) {
        return notAttached("放置方块");
    }

    /** 请求起飞。服务端没允许飞行时这条只会换来一句实话。 */
    default String startFlying() {
        return notAttached("起飞");
    }

    /** 焦点玩家现在在不在里面。世界画面靠它决定按不按键发移动包。 */
    default boolean attached() {
        return false;
    }

    /** 服务端的游戏模式：0 生存、1 创造、2 冒险、3 旁观；未知 -1。 */
    default int gameMode() {
        return -1;
    }

    /** 焦点玩家的生命/饱食/护甲（0..20），读不到返回 null。 */
    default int[] playerStatus() {
        return null;
    }

    /** 客户端自己报的位置与视角 {x,y,z,yaw,pitch}；没有坐标基准就 null。 */
    default double[] playerState() {
        return null;
    }

    /** 服务端最后一次钉下来的位置与视角 {x,y,z,yaw,pitch}；没有就 null。 */
    default double[] serverState() {
        return null;
    }

    /** 把玩家报到一个绝对位置与视角（世界画面每 tick 用）。没接入的照实说。 */
    default String moveTo(double x, double y, double z, float yaw, float pitch) {
        return notAttached("移动");
    }

    /** 服务端对象上记的焦点玩家位置 —— 走动包发完，界面要显示的是这一句而不是客户端自己报的数。 */
    default String serverPosition() {
        return "焦点客户端未接入，无服务端读数";
    }

    /** 没接入时统一的一句话，免得每种动作各写一套说法。 */
    private static String notAttached(String what) {
        return "焦点客户端未接入，" + what + "无法发送；接入点是 ServerInstance.setFocusGateway(FocusGateway)";
    }

    /** 焦点客户端还没接上时的占位：把缝在哪儿、缺什么说得明明白白，而不是装作已经加入。 */
    static FocusGateway unattached() {
        return new FocusGateway() {
            @Override
            public String attach(FocusTarget target) {
                return "焦点客户端未接入（缝已备好）：目标 " + target.describe()
                        + "；接入点是 ServerInstance.setFocusGateway(FocusGateway)";
            }

            @Override
            public String detach() {
                return "焦点客户端未接入";
            }

            @Override
            public String name() {
                return "未接入";
            }
        };
    }
}
