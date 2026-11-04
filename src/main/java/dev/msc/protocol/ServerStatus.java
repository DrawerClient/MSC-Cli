package dev.msc.protocol;

import dev.msc.protocol.packet.PacketBuffer;
import dev.msc.protocol.packet.PacketChannel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * status 握手：handshake(next=1) → status request → JSON → ping/pong。
 *
 * 这一段是整个协议层里最先能钉死的部分：不需要登录、不需要压缩，status 状态里三个包号都是常量。
 * 原始 JSON 一起留着（{@code rawJson}），界面要显示 MOTD 就从这里取，不拿解析后的摘要冒充
 * 服务端说的话。
 */
public record ServerStatus(String json, byte[] rawJson, long pingMicros, String channelLabel) {

    /**
     * @param timeoutMs 连接与每个包的等待上限；服务端在同一个进程里，正常都是毫秒级
     */
    public static ServerStatus fetch(String host, int port, int protocolId, int timeoutMs) throws IOException {
        try (PacketChannel channel = PacketChannel.open(host, port, timeoutMs)) {
            PacketBuffer handshake = new PacketBuffer(64);
            handshake.writeVarInt(protocolId);
            handshake.writeString(host);
            handshake.writeShort(port);
            handshake.writeVarInt(1);
            channel.send(0x00, handshake);
            channel.send(0x00, new PacketBuffer(4));

            PacketChannel.Received response = channel.receive();
            if (response == null) {
                throw new IOException(channel.label() + " 未收到 status 回包，连接已结束");
            }
            if (response.id() != 0x00) {
                throw new IOException(channel.label() + " status 回包包号是 " + response.id() + "，预期 0");
            }
            byte[] rawJson = response.body().readBytes(response.body().readVarInt());
            String json = new String(rawJson, StandardCharsets.UTF_8);

            long marker = System.nanoTime();
            PacketBuffer ping = new PacketBuffer(8);
            ping.writeLong(marker);
            channel.send(0x01, ping);
            PacketChannel.Received pong = channel.receive();
            if (pong == null) {
                throw new IOException(channel.label() + " 未收到 pong，连接已结束");
            }
            if (pong.id() != 0x01) {
                throw new IOException(channel.label() + " pong 包号是 " + pong.id() + "，预期 1");
            }
            long echoed = pong.body().readLong();
            // 对面应当原样吐回这个 long；不一致就说明帧读错了，连时长都不必信
            if (echoed != marker) {
                throw new IOException(channel.label() + " pong 回的是 " + echoed + "，发出去的是 " + marker);
            }
            return new ServerStatus(json, rawJson, (System.nanoTime() - marker) / 1000, channel.label());
        }
    }
}
