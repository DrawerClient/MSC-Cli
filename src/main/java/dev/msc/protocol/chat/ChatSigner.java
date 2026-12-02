package dev.msc.protocol.chat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 聊天签名链：MSC 替用户签的每一条聊天消息，签的到底是哪一串字节。
 *
 * 布局全从 jar 量来（1.21.11，逐条 javap，没有一处照 wiki 猜）：
 * <ul>
 *   <li>{@code SignedMessageChain.<init>(UUID sender, UUID session)} 把链头设成
 *       {@code SignedMessageLink.root(sender, session)} —— 序号从 {@code 0} 起；</li>
 *   <li>{@code SignedMessageChain$Encoder}（{@code lambda$encoder$1}）先用**当前** link 签，
 *       再 {@code advance()}，所以第 n 条消息的序号是 n-1；</li>
 *   <li>{@code PlayerChatMessage.updateSignature} 先灌 {@code Ints.toByteArray(1)}（那条常量 4 字节），
 *       再 {@code SignedMessageLink.updateSignature}、再 {@code SignedMessageBody.updateSignature}；</li>
 *   <li>{@code SignedMessageLink.updateSignature} = {@code sender16 + sessionId16 + Ints(index)}；</li>
 *   <li>{@code SignedMessageBody.updateSignature} = {@code Longs(salt) + Longs(instant.getEpochSecond())
 *       + Ints(utf8.length) + utf8 + LastSeenMessages.updateSignature}；</li>
 *   <li>{@code LastSeenMessages.updateSignature} = {@code Ints(entries.size()) + 每条 256 字节}。</li>
 * </ul>
 *
 * **时间戳这里用「秒」，线上那一格用「毫秒」**（{@code FriendlyByteBuf.writeInstant} 是
 * {@code writeLong(toEpochMilli())}）：同一条消息在两处写法不同，照抄其中一个必被服务端判「时间戳不符」。
 *
 * {@code SignatureUpdater$Output} 的实现就是 {@code java.security.Signature} 本身
 * （{@code Signer.from} 里 {@code invokedynamic} 直接把 {@code Signature} 当 Output 用），
 * 所以「前缀」没有任何额外的长度头或盐头 —— 上面那串字节原样进摘要，一步到位。
 *
 * 已阅清单（lastSeen）暂按空签：服务端 {@code LastSeenMessages.Update} 的校验是
 * 「checksum 为 0 就放行」（{@code IGNORE_CHECKSUM}），空清单本身合法。代价是别人看不到 MSC 的
 * 「已读进度」，等 MSC 真去跟踪收到的签名消息时再把它填上——**填的时候签名必须跟着变**，
 * 因为清单在摘要里。
 */
public final class ChatSigner {
    private final UUID player;
    private final UUID sessionId;
    private final PrivateKey privateKey;
    /** 下一条消息要用的 link 序号（{@code SignedMessageLink.index}）。 */
    private int index;
    /** {@code SignedMessageChain.lastTimeStamp}：链上的时间戳不许往回走。 */
    private Instant lastTimeStamp = Instant.EPOCH;

    public ChatSigner(UUID player, ProfileKey key) {
        this.player = player;
        this.sessionId = key.sessionId();
        this.privateKey = key.privateKey();
    }

    /**
     * 一条聊天消息进摘要的那串字节。
     *
     * @param lastSeen 已阅清单里每条消息的 256 字节签名（暂为空）
     */
    public static byte[] chatPayload(UUID sender, UUID session, int index, long salt, long epochSecond,
                                     String message, List<byte[]> lastSeen) {
        byte[] content = message.getBytes(StandardCharsets.UTF_8);
        int size = 4 + 16 + 16 + 4 + 8 + 8 + 4 + content.length + 4;
        for (byte[] seen : lastSeen) {
            size += seen.length;
        }
        ByteBuffer buffer = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN);
        buffer.putInt(1);                     // PlayerChatMessage.updateSignature 那条常量
        buffer.putLong(sender.getMostSignificantBits());
        buffer.putLong(sender.getLeastSignificantBits());
        buffer.putLong(session.getMostSignificantBits());
        buffer.putLong(session.getLeastSignificantBits());
        buffer.putInt(index);
        buffer.putLong(salt);
        buffer.putLong(epochSecond);          // 秒，不是毫秒
        buffer.putInt(content.length);
        buffer.put(content);
        buffer.putInt(lastSeen.size());
        for (byte[] seen : lastSeen) {
            buffer.put(seen);
        }
        return buffer.array();
    }

    /** 签一条消息：用掉当前序号，把链往前推一格。 */
    public byte[] signChat(String message, Instant timestamp, long salt) {
        Instant stamp = timestamp.isBefore(lastTimeStamp) ? lastTimeStamp : timestamp;
        int used;
        synchronized (this) {
            used = index;
            index++;
            lastTimeStamp = stamp;
        }
        byte[] payload = chatPayload(player, sessionId, used, salt, stamp.getEpochSecond(), message, List.of());
        return sign(privateKey, payload);
    }

    /** {@code Signer.from(key, "SHA256withRSA")} 那一步。 */
    public static byte[] sign(PrivateKey privateKey, byte[] payload) {
        try {
            Signature signature = Signature.getInstance(ProfileKey.SIGNING_ALGORITHM);
            signature.initSign(privateKey);
            signature.update(payload);
            byte[] out = signature.sign();
            if (out.length != ProfileKey.SIGNATURE_BYTES) {
                throw new IllegalStateException("签名 " + out.length + " 字节，服务端只读 "
                        + ProfileKey.SIGNATURE_BYTES + " 字节");
            }
            return out;
        } catch (Exception failure) {
            throw new IllegalStateException("聊天签名失败：" + failure.getClass().getSimpleName() + ": "
                    + failure.getMessage(), failure);
        }
    }

    /** 链走到哪儿了（下一条消息的序号）：界面那一行读它。 */
    public int nextIndex() {
        synchronized (this) {
            return index;
        }
    }

    public UUID sessionId() {
        return sessionId;
    }

    public UUID player() {
        return player;
    }

    /** 最后一次签出去的时间戳（服务端不许它往回走）。 */
    public Instant lastTimeStamp() {
        synchronized (this) {
            return lastTimeStamp;
        }
    }
}
