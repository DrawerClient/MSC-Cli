package dev.msc.protocol;

/**
 * 一个 Minecraft 版本对应的协议号。协议号决定服务端与 MSC 之间的包结构。
 *
 * @param id       版本号，如 "1.18.2"
 * @param protocol 线上协议号（handshake 里上报的那个 int）
 */
public record ProtocolVersion(String id, int protocol) {
}
