package dev.msc.block;

import dev.msc.protocol.packet.PacketBuffer;

/**
 * 一次方块变更 = {@code minecraft:block_update} 里那两个字段。
 *
 * 线上格式（{@code ClientboundBlockUpdatePacket.STREAM_CODEC}，javap 确认）：
 * 先 8 字节的 {@code BlockPos} long，再一枚 varint 的状态 id。就这两个，没有别的。
 *
 * 这里只存「收到的」：坐标是原样拆出来的，状态 id 是原样的数字。要不要有名字是
 * {@link BlockStates} 的事，所以 {@link #describe(BlockStates)} 才把表当参数传进来 ——
 * 一条变更记录自己不该假装知道任何名字。
 */
public record BlockChange(PacketBuffer.BlockPosition pos, int stateId) {
    public BlockState state(BlockStates states) {
        return states.lookup(stateId);
    }

    /** 日志与界面共用的一行：坐标带括号，状态认不出就报数字。 */
    public String describe(BlockStates states) {
        return "(" + pos.x() + ", " + pos.y() + ", " + pos.z() + ") -> " + states.describe(stateId);
    }
}
