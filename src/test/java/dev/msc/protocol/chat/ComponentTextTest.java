package dev.msc.protocol.chat;

import dev.msc.protocol.nbt.NetworkNbt;
import dev.msc.protocol.packet.PacketBuffer;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 组件摊平：一棵 NBT 树进、一行纯文本出。
 * 树直接用 {@code LinkedHashMap} 摆（和 {@link NetworkNbt} 读出来的形状一致），
 * 只有 {@code fromWire} 那条用例走真实字节，证明「读 + 摊」两段的接缝是对的。
 */
class ComponentTextTest {
    @Test
    void plainTextAndChildrenConcatenate() {
        assertEquals("Hello MSC", ComponentText.flatten(text("Hello MSC")));
        assertEquals("abc", ComponentText.flatten(map("text", "a", "extra",
                List.of(map("text", "b"), map("text", "c")))));
        // 新版字段叫 contents，旧版叫 extra，两个都接
        assertEquals("ab", ComponentText.flatten(map("text", "a", "contents", List.of(text("b")))));
    }

    /** 服务端把玩家名、坐标这类东西塞进动态字段；摊不出文字时把内容照摆出来，不编成人话。 */
    @Test
    void dynamicFieldsShowWhatTheyCarry() {
        assertEquals("[translate:multiplayer.player.joined]",
                ComponentText.flatten(map("translate", "multiplayer.player.joined")));
        assertEquals("[translate:commands.time.day|1000]",
                ComponentText.flatten(map("translate", "commands.time.day", "with", List.of(text("1000")))));
        assertEquals("[score:MscProbePlayer time]",
                ComponentText.flatten(map("score", map("name", "MscProbePlayer", "objective", "time"))));
        assertEquals("[selector:@a]", ComponentText.flatten(map("selector", "@a")));
        assertEquals("[key:key.keyboard.q]", ComponentText.flatten(map("keybind", "key.keyboard.q")));
        assertEquals("[nbt:ServerName]", ComponentText.flatten(map("nbt", "ServerName")));
    }

    /** 空组件（线上只有一个 TAG_End）摊成空串，不是 "null"。 */
    @Test
    void emptyComponentIsNoText() {
        assertEquals("", ComponentText.flatten(null));
    }

    /** {@code {"text":"MSC 探针说话"}} 的线上字节 → 文字，一条完整链路。 */
    @Test
    void readsFromTheWire() {
        PacketBuffer buffer = PacketBuffer.wrap(wireText("MSC 探针说话"));
        assertEquals("MSC 探针说话", ComponentText.read(buffer));
        assertEquals(0, buffer.readableBytes(), "组件读完不应吃掉后面的 overlay 字节");
    }

    private static Map<String, Object> text(String value) {
        return map("text", value);
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> entries = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            entries.put((String) pairs[index], pairs[index + 1]);
        }
        return entries;
    }

    /** 手写的网络 NBT：{@code 0a} 根 + 一条 text 条目（u16 名长 + u16 串长）+ {@code 00} 收尾。 */
    private static byte[] wireText(String value) {
        byte[] name = "text".getBytes(StandardCharsets.UTF_8);
        byte[] body = value.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[1 + 1 + 2 + name.length + 2 + body.length + 1];
        int at = 0;
        out[at++] = NetworkNbt.TAG_COMPOUND;
        out[at++] = NetworkNbt.TAG_STRING;
        out[at++] = (byte) (name.length >> 8);
        out[at++] = (byte) name.length;
        System.arraycopy(name, 0, out, at, name.length);
        at += name.length;
        out[at++] = (byte) (body.length >> 8);
        out[at++] = (byte) body.length;
        System.arraycopy(body, 0, out, at, body.length);
        at += body.length;
        out[at] = NetworkNbt.TAG_END;
        return out;
    }
}
