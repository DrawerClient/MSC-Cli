package dev.msc.protocol.chat;

import dev.msc.protocol.nbt.NetworkNbt;
import dev.msc.protocol.packet.PacketBuffer;

import java.util.List;
import java.util.Map;

/**
 * 组件 → 一行纯文本。MSC 的控制台、日志和（以后的）聊天框都要的是文字，颜色与样式留给渲染层。
 *
 * 规则照 {@code ComponentSerialization} 的字段：{@code text} 原样、{@code extra}（新版叫
 * {@code contents}）依次接上、{@code translate} 带 {@code with} 参数、{@code score}/
 * {@code selector}/{@code keybind}/{@code nbt} 各是一种动态内容。
 *
 * **翻不出人话时不编**：MSC 手上没有原版语言表（{@code en_us.json} 在服务端 jar 的 assets 里，
 * 那是给客户端的资源），所以 {@code translate} 解不出文案时把 key 和参数原样摆出来，
 * 例如 {@code [translate:commands.time.day|1000]} —— 看着丑，但它是服务端真发过来的东西。
 */
public final class ComponentText {
    private ComponentText() {
    }

    /** 从包体里读一个组件并立刻摊成文字；空组件（只有一个 TAG_End）就是空串。 */
    public static String read(PacketBuffer buffer) {
        return flatten(NetworkNbt.read(buffer));
    }

    public static String flatten(Object component) {
        StringBuilder text = new StringBuilder();
        append(text, component);
        return text.toString();
    }

    private static void append(StringBuilder text, Object node) {
        if (node == null) {
            return;
        }
        if (node instanceof String literal) {
            text.append(literal);
            return;
        }
        if (node instanceof List<?> list) {
            for (Object item : list) {
                append(text, item);
            }
            return;
        }
        if (!(node instanceof Map<?, ?> map)) {
            text.append(node);
            return;
        }
        Object translate = map.get("translate");
        if (translate instanceof String key) {
            Object with = map.get("with");
            if (with == null) {
                text.append("[translate:").append(key).append(']');
                return;
            }
            StringBuilder args = new StringBuilder();
            append(args, with);
            text.append("[translate:").append(key).append('|').append(args).append(']');
            return;
        }
        Object literal = map.get("text");
        if (literal instanceof String value) {
            text.append(value);
        } else if (map.get("score") instanceof Map<?, ?> score) {
            text.append("[score:").append(score.get("name")).append(' ').append(score.get("objective")).append(']');
        } else if (map.get("selector") != null) {
            text.append("[selector:").append(map.get("selector")).append(']');
        } else if (map.get("keybind") instanceof String key) {
            text.append("[key:").append(key).append(']');
        } else if (map.get("nbt") != null) {
            text.append("[nbt:").append(map.get("nbt")).append(']');
        }
        // 动态内容摊不出文字时（例如只有 translate 却没给 with），至少把这一层的尾巴接上
        Object children = map.containsKey("contents") ? map.get("contents") : map.get("extra");
        if (children != null) {
            append(text, children);
        }
    }
}
