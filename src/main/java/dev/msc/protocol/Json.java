package dev.msc.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 只够读 status 回包那一类 JSON 的解析器：对象进 {@link LinkedHashMap}、数组进 {@link ArrayList}、
 * 字符串按 JSON 转义解、整数变 {@link Long}、带小数或指数的变 {@link Double}。
 * 键与值之间的换行、缩进按 JSON 的规矩吃掉 —— 导出来的注册表文件就是多行带缩进的。
 *
 * 项目里没有第三方 JSON 依赖（依赖只有 asm 与 LWJGL），而 M2 的会话接口回话读的也是同一类东西，
 * 所以这一个文件承担到底。**读不懂就抛，不返回半截结构** —— 界面宁可把「解析失败」原样摆出来，
 * 也不要一个猜出来的字段冒充服务端说的话。
 */
public final class Json {
    private final String text;
    private int at;

    private Json(String text) {
        this.text = text;
    }

    /** 顶层一个值；值读完后面除了空白还有别的东西，就算整段读不懂。 */
    public static Object read(String text) {
        Json reader = new Json(text);
        Object value = reader.readValue();
        reader.skipSpace();
        if (reader.at < reader.text.length()) {
            throw reader.fail("值读完后面还有内容");
        }
        return value;
    }

    /** 顶层必须是对象：status 回包和 M2 的接口回话都是这个形状，别的形状直接算读不懂。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> readObject(String text) {
        Object value = read(text);
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("顶层不是对象，是" + describe(value));
        }
        return (Map<String, Object>) map;
    }

    /** 这个值是什么形状，出错时写给界面看（不说「null」那种看不出所以然的话）。 */
    public static String describe(Object value) {
        if (value == null) {
            return "空值";
        }
        if (value instanceof Map) {
            return "对象";
        }
        if (value instanceof List) {
            return "数组";
        }
        if (value instanceof String) {
            return "字符串";
        }
        return "数或布尔";
    }

    private Object readValue() {
        skipSpace();
        if (at >= text.length()) {
            throw fail("值还没开始就到末尾了");
        }
        char head = text.charAt(at);
        if (head == '{') {
            return readObjectBody();
        }
        if (head == '[') {
            return readArrayBody();
        }
        if (head == '"') {
            return readStringBody();
        }
        if (head == 't' || head == 'f' || head == 'n') {
            return readLiteral();
        }
        return readNumber();
    }

    private Map<String, Object> readObjectBody() {
        expect('{');
        Map<String, Object> object = new LinkedHashMap<>();
        skipSpace();
        if (peek() == '}') {
            at++;
            return object;
        }
        while (true) {
            skipSpace();
            String key = readStringBody();
            skipSpace();
            expect(':');
            object.put(key, readValue());
            skipSpace();
            char next = peek();
            if (next == ',') {
                at++;
                continue;
            }
            if (next == '}') {
                at++;
                return object;
            }
            throw fail("成员读完既没有逗号也没有右花括号");
        }
    }

    private List<Object> readArrayBody() {
        expect('[');
        List<Object> array = new ArrayList<>();
        skipSpace();
        if (peek() == ']') {
            at++;
            return array;
        }
        while (true) {
            array.add(readValue());
            skipSpace();
            char next = peek();
            if (next == ',') {
                at++;
                continue;
            }
            if (next == ']') {
                at++;
                return array;
            }
            throw fail("元素读完既没有逗号也没有右方括号");
        }
    }

    private String readStringBody() {
        expect('"');
        StringBuilder value = new StringBuilder();
        while (true) {
            if (at >= text.length()) {
                throw fail("字符串没有收尾");
            }
            char current = text.charAt(at++);
            if (current == '"') {
                return value.toString();
            }
            if (current != '\\') {
                value.append(current);
                continue;
            }
            char escaped = text.charAt(at++);
            switch (escaped) {
                case '"' -> value.append('"');
                case '\\' -> value.append('\\');
                case '/' -> value.append('/');
                case 'b' -> value.append('\b');
                case 'f' -> value.append('\f');
                case 'n' -> value.append('\n');
                case 'r' -> value.append('\r');
                case 't' -> value.append('\t');
                case 'u' -> value.append((char) Integer.parseInt(unicodeEscape(), 16));
                default -> throw fail("不认识的转义 \\" + escaped);
            }
        }
    }

    private String unicodeEscape() {
        if (at + 4 > text.length()) {
            throw fail("\\u 后面不足四位");
        }
        String hex = text.substring(at, at + 4);
        at += 4;
        return hex;
    }

    private Object readNumber() {
        int start = at;
        while (at < text.length() && "+-0123456789.eE".indexOf(text.charAt(at)) >= 0) {
            at++;
        }
        String raw = text.substring(start, at);
        if (raw.isEmpty() || raw.equals("+") || raw.equals("-")) {
            throw fail("这里读不出数");
        }
        if (raw.indexOf('.') >= 0 || raw.indexOf('e') >= 0 || raw.indexOf('E') >= 0) {
            return Double.valueOf(raw);
        }
        return Long.valueOf(raw);
    }

    private Object readLiteral() {
        if (text.startsWith("true", at)) {
            at += 4;
            return Boolean.TRUE;
        }
        if (text.startsWith("false", at)) {
            at += 5;
            return Boolean.FALSE;
        }
        if (text.startsWith("null", at)) {
            at += 4;
            return null;
        }
        throw fail("既不是 true、false 也不是 null");
    }

    private void skipSpace() {
        while (at < text.length() && Character.isWhitespace(text.charAt(at))) {
            at++;
        }
    }

    private char peek() {
        return at < text.length() ? text.charAt(at) : '\0';
    }

    private void expect(char wanted) {
        if (at >= text.length() || text.charAt(at) != wanted) {
            throw fail("这里该有 " + wanted);
        }
        at++;
    }

    private IllegalArgumentException fail(String what) {
        return new IllegalArgumentException("第 " + (at + 1) + " 个字符读不懂：" + what);
    }
}
