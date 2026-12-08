import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * 量 {@code ItemStack} 的线上形状：拿服务端自己的 {@code ItemStack.STREAM_CODEC} 编一遍，
 * 把原始字节逐例打出来，再用同一个 codec 解回去做往返对照。
 *
 * 用法（JDK ≥ 21，和服务端 class 版本一致）：
 * <pre>
 *   D:/jdk-24.0.2/bin/java -Xmx1g -Dstdout.encoding=UTF-8 tools/ItemStackProbe.java \
 *     server/versions/1.21.11/paper-1.21.11.jar server/libraries build-out/itemstack-probe.log
 * </pre>
 *
 * 为什么不能凭记忆写：1.20.5 之后 {@code item_stack} 不是「id + 数量」两段，
 * 后面还挂一串组件补丁，每个组件的宽度由它自己的 codec 决定。MSC 要解这一串，
 * 只信服务端编出来的字节，不信 wiki。
 */
public class ItemStackProbe {

    private static ClassLoader loader;
    private static Object registryAccess;
    private static Object itemStackCodec;
    private static Object itemRegistry;
    private static int cases = 0;

    public static void main(String[] args) throws Exception {
        Path jar = Paths.get(args.length > 0 ? args[0] : "server/versions/1.21.11/paper-1.21.11.jar")
                .toAbsolutePath();
        Path libs = Paths.get(args.length > 1 ? args[1] : "server/libraries").toAbsolutePath();
        Path log = Paths.get(args.length > 2 ? args[2] : "build-out/itemstack-probe.log")
                .toAbsolutePath();
        Files.createDirectories(log.getParent());

        List<URL> urls = new ArrayList<>();
        urls.add(jar.toUri().toURL());
        try (Stream<Path> walk = Files.walk(libs)) {
            walk.filter(f -> f.toString().endsWith(".jar")).forEach(p -> {
                try {
                    urls.add(p.toUri().toURL());
                } catch (Exception ignored) {
                    // 单个依赖进不了 classpath 不影响主流程，最后照样会报造不出缓冲区
                }
            });
        }
        loader = new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getPlatformClassLoader());
        Thread.currentThread().setContextClassLoader(loader);

        Class<?> shared = Class.forName("net.minecraft.SharedConstants", true, loader);
        for (Method method : shared.getDeclaredMethods()) {
            if (method.getName().toLowerCase().contains("detectversion")) {
                method.setAccessible(true);
                method.invoke(null);
            }
        }
        Class.forName("net.minecraft.server.Bootstrap", true, loader)
                .getMethod("bootStrap").invoke(null);

        Class<?> builtIn = Class.forName("net.minecraft.core.registries.BuiltInRegistries", true, loader);
        itemRegistry = field(builtIn, "ITEM");
        Class<?> itemStack = Class.forName("net.minecraft.world.item.ItemStack", true, loader);
        itemStackCodec = field(itemStack, "STREAM_CODEC");
        registryAccess = registryAccess();

        if (itemStackCodec == null || registryAccess == null) {
            log(log, "拿不到 ItemStack.STREAM_CODEC 或 RegistryAccess，下面全部不跑（不猜形状）");
            log(log, "  STREAM_CODEC = " + itemStackCodec + "  RegistryAccess = " + registryAccess);
            Files.writeString(log, text.toString(), java.nio.charset.StandardCharsets.UTF_8);
            return;
        }

        log(log, "来源 " + jar.getFileName() + "，version " + versionName());
        log(log, "codec 实现类 = " + itemStackCodec.getClass().getName());

        // 1) 空物品栈与几种「裸」物品栈：只有 id + 数量，看有没有组件段
        probe(log, "EMPTY", itemStack.getField("EMPTY").get(null));
        for (String name : List.of("air", "stone", "granite", "diamond", "stick", "bucket",
                "water_bucket", "iron_sword", "potion", "shulker_box", "netherite_sword",
                "written_book", "enchanted_golden_apple")) {
            Object item = itemByName(name);
            if (item == null) {
                log(log, "== " + name + "：注册表里查不到这个物品，跳过");
                continue;
            }
            probe(log, name + " x1", newItemStack(item, 1));
            probe(log, name + " x64", newItemStack(item, 64));
        }

        // 2) 超上限的数量：编解码到底写不写数量，写的是几
        Object stone = itemByName("stone");
        if (stone != null) {
            probe(log, "stone x67（超上限）", newItemStack(stone, 67));
            probe(log, "stone x0", newItemStack(stone, 0));
        }

        // 3) 手工挂组件：伤害、自定义名字、附魔 —— 组件段的真实宽度只有编过才知道
        Object sword = itemByName("iron_sword");
        if (sword != null) {
            Object stack = newItemStack(sword, 1);
            if (setComponent(stack, "DAMAGE", 3)) {
                probe(log, "iron_sword x1 + DAMAGE=3", stack);
            }
            Object stack2 = newItemStack(sword, 5);
            if (setComponent(stack2, "MAX_DAMAGE", 100)) {
                probe(log, "iron_sword x5 + MAX_DAMAGE=100", stack2);
            }
        }
        Object diamond = itemByName("diamond");
        if (diamond != null) {
            Object stack = newItemStack(diamond, 2);
            if (setComponent(stack, "CUSTOM_NAME", textComponent("探测名字"))) {
                probe(log, "diamond x2 + CUSTOM_NAME", stack);
            }
        }

        // 4) 组件号表：MSC 解出来的每个 varint 要能翻回名字
        dumpComponentIds(log);

        log(log, "合计 " + cases + " 例");
        Files.writeString(log, text.toString(), java.nio.charset.StandardCharsets.UTF_8);
        System.out.println("写了 " + cases + " 例 -> " + log);
    }

    private static final StringBuilder text = new StringBuilder();

    private static void log(java.nio.file.Path log, String line) throws Exception {
        text.append(line).append('\n');
        Files.writeString(log, text.toString(), java.nio.charset.StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ 单例

    private static void probe(java.nio.file.Path log, String label, Object stack) throws Exception {
        cases++;
        Object buf = newBuffer();
        String encodeError = "";
        try {
            encode(buf, stack);
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            log(log, "== " + label + "：服务端自己的 codec 编不出来 = "
                    + cause.getClass().getName() + ": " + cause.getMessage());
            return;
        }
        byte[] bytes = readAll(buf);
        StringBuilder out = new StringBuilder("== " + label + "  " + bytes.length + " 字节\n");
        out.append("   hex   ").append(hex(bytes)).append('\n');
        out.append("   分段  ").append(fields(bytes)).append('\n');
        Object decoded = decode(buf);
        out.append("   解回  ").append(describe(decoded)).append('\n');
        out.append("   原样  ").append(describe(stack)).append('\n');
        log(log, out.toString().stripTrailing());
    }

    /** 手工按 varint 走一遍，把「数量 / 物品号 / 组件增删计数 / 每个组件号」摊开摆出来。 */
    private static String fields(byte[] bytes) {
        if (bytes.length == 0) {
            return "空帧";
        }
        int[] cursor = {0};
        StringBuilder out = new StringBuilder();
        long count = readVarInt(bytes, cursor);
        out.append("count=").append(count);
        if (count == 0) {
            long absent = readVarInt(bytes, cursor);
            out.append(" 缺席物品号=").append(absent);
            out.append(" 剩余=").append(bytes.length - cursor[0]);
            return out.toString();
        }
        long itemId = readVarInt(bytes, cursor);
        out.append(" itemId=").append(itemId);
        long toAdd = readVarInt(bytes, cursor);
        long toRemove = readVarInt(bytes, cursor);
        out.append(" 组件+=").append(toAdd).append(" 组件-=").append(toRemove);
        for (long i = 0; i < toAdd; i++) {
            long componentId = readVarInt(bytes, cursor);
            out.append(" [加 #").append(componentId).append(" @").append(cursor[0]).append(']');
        }
        for (long i = 0; i < toRemove; i++) {
            long componentId = readVarInt(bytes, cursor);
            out.append(" [删 #").append(componentId).append(']');
        }
        out.append(" 读完停在 ").append(cursor[0]).append('/').append(bytes.length);
        return out.toString();
    }

    private static long readVarInt(byte[] bytes, int[] cursor) {
        long value = 0;
        int shift = 0;
        while (cursor[0] < bytes.length && shift < 35) {
            int b = bytes[cursor[0]++] & 0xFF;
            value |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
        }
        return -1;
    }

    private static String describe(Object stack) {
        if (stack == null) {
            return "null";
        }
        if (stack instanceof String failure) {
            return failure;
        }
        Object item = call(stack, "getItem");
        Object itemName = item == null ? "?" : location(call(itemRegistry, "getKey", item));
        Object count = call(stack, "getCount");
        Object patch = call(stack, "getComponentsPatch");
        String patchText = patch == null ? "无补丁" : patch.getClass().getSimpleName()
                + " size=" + sizeOf(patch);
        return "item=" + itemName + " count=" + count + " 补丁=" + patchText
                + " isEmpty=" + call(stack, "isEmpty");
    }

    private static int sizeOf(Object patch) {
        if (patch instanceof java.util.Collection<?> c) {
            return c.size();
        }
        if (patch instanceof java.util.Map<?, ?> m) {
            return m.size();
        }
        Object size = call(patch, "size");
        return size instanceof Integer n ? n : -1;
    }

    // ------------------------------------------------------------------ 组件表

    private static void dumpComponentIds(java.nio.file.Path log) throws Exception {
        Class<?> builtIn = Class.forName("net.minecraft.core.registries.BuiltInRegistries", true, loader);
        Object registry = field(builtIn, "DATA_COMPONENT_TYPE");
        if (registry == null) {
            log(log, "DATA_COMPONENT_TYPE 字段没找到，组件号翻不回名字");
            return;
        }
        Object entries = call(registry, "entrySet");
        if (!(entries instanceof java.util.Collection<?> list)) {
            log(log, "entrySet 不返回集合，组件号翻不回名字");
            return;
        }
        StringBuilder out = new StringBuilder("DATA_COMPONENT_TYPE（" + list.size() + " 条，按网络序号）\n");
        int index = 0;
        for (Object element : list) {
            if (!(element instanceof java.util.Map.Entry<?, ?> entry)) {
                continue;
            }
            Object id = call(registry, "getId", entry.getKey());
            out.append("   #").append(id).append(' ').append(location(entry.getKey()));
            if (++index % 4 == 0) {
                out.append('\n');
            } else {
                out.append("  |");
            }
        }
        log(log, out.toString().stripTrailing());
    }

    // ------------------------------------------------------------------ 反射缝

    private static Object registryAccess() {
        try {
            Class<?> access = Class.forName("net.minecraft.core.RegistryAccess", true, loader);
            Object value = field(access, "REGISTRY_ACCESS");
            if (value != null) {
                return value;
            }
            Object empty = field(access, "EMPTY");
            if (empty != null) {
                return empty;
            }
            for (Method method : access.getDeclaredMethods()) {
                if (method.getParameterCount() == 0 && method.getName().toLowerCase().contains("empty")) {
                    method.setAccessible(true);
                    return method.invoke(null);
                }
            }
        } catch (Throwable failure) {
            System.out.println("RegistryAccess 造不出：" + failure);
        }
        return null;
    }

    private static Object newBuffer() throws Exception {
        Class<?> unpooled = Class.forName("io.netty.buffer.Unpooled", true, loader);
        Object byteBuf = unpooled.getMethod("buffer").invoke(null);
        Class<?> target = Class.forName("net.minecraft.network.RegistryFriendlyByteBuf", true, loader);
        for (java.lang.reflect.Constructor<?> constructor : target.getConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            try {
                if (types.length == 2 && isByteBuf(types[0])) {
                    return constructor.newInstance(byteBuf, registryAccess);
                }
                if (types.length == 3 && isByteBuf(types[0])) {
                    Object provider = registryProvider();
                    if (provider != null) {
                        return constructor.newInstance(byteBuf, registryAccess, provider);
                    }
                }
            } catch (Throwable ignored) {
                // 换下一个构造器
            }
        }
        throw new IllegalStateException("RegistryFriendlyByteBuf 没有可用的构造器");
    }

    private static boolean isByteBuf(Class<?> type) {
        return type.getName().equals("io.netty.buffer.ByteBuf")
                || type.getName().startsWith("io.netty.buffer.");
    }

    private static Object registryProvider() {
        try {
            Class<?> holder = Class.forName("net.minecraft.core.HolderLookup", true, loader);
            for (Method method : holder.getDeclaredMethods()) {
                if (method.getParameterCount() == 1 && method.getName().toLowerCase().contains("create")) {
                    method.setAccessible(true);
                    return method.invoke(null, registryAccess);
                }
            }
        } catch (Throwable failure) {
            System.out.println("HolderLookup.Provider 造不出：" + failure);
        }
        return null;
    }

    private static void encode(Object buf, Object stack) throws Exception {
        Method encode = pick(itemStackCodec, "encode", 2);
        encode.setAccessible(true);
        encode.invoke(itemStackCodec, buf, stack);
    }

    private static Object decode(Object buf) {
        try {
            Method decode = pick(itemStackCodec, "decode", 1);
            decode.setAccessible(true);
            Object raw = decode.invoke(itemStackCodec, buf);
            if (raw instanceof java.util.Optional<?> optional) {
                return optional.orElse(null);
            }
            return raw;
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            return "解码失败 " + cause.getClass().getName() + ": " + cause.getMessage();
        }
    }

    private static Method pick(Object target, String name, int params) throws NoSuchMethodException {
        for (Method method : target.getClass().getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == params) {
                return method;
            }
        }
        throw new NoSuchMethodException(name + "/" + params + " 不在 " + target.getClass().getName());
    }

    private static byte[] readAll(Object buf) throws Exception {
        Method readable = buf.getClass().getMethod("readableBytes");
        int n = (Integer) readable.invoke(buf);
        byte[] out = new byte[n];
        Method getBytes = buf.getClass().getMethod("getBytes", int.class, byte[].class, int.class, int.class);
        getBytes.invoke(buf, 0, out, 0, n);
        return out;
    }

    /** 1.21.11 的构造器是 {@code (ItemLike, int)} 与 {@code (Holder<Item>, int)}，没有 (Item, int)。 */
    private static Object newItemStack(Object item, int count) throws Exception {
        Class<?> itemStack = Class.forName("net.minecraft.world.item.ItemStack", true, loader);
        for (java.lang.reflect.Constructor<?> constructor : itemStack.getConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            if (types.length == 2 && types[1] == int.class && types[0].isInstance(item)) {
                return constructor.newInstance(item, count);
            }
        }
        throw new IllegalStateException("ItemStack 没有能吃 " + item.getClass().getName() + " 的两参构造器");
    }

    private static Object itemByName(String name) {
        Object key = identifier("minecraft:" + name);
        if (key == null) {
            return null;
        }
        for (String getter : List.of("getValue", "get", "getHolder")) {
            Object value = call(itemRegistry, getter, key);
            if (value instanceof java.util.Optional<?> optional) {
                value = optional.orElse(null);
            }
            if (value == null) {
                continue;
            }
            Object unwrapped = call(value, "value");
            return unwrapped != null ? unwrapped : value;
        }
        return null;
    }

    private static Object identifier(String text) {
        try {
            Class<?> type = null;
            for (String name : List.of("net.minecraft.resources.Identifier",
                    "net.minecraft.resources.ResourceLocation")) {
                try {
                    type = Class.forName(name, true, loader);
                    break;
                } catch (ClassNotFoundException ignored) {
                    // 换下一个名字
                }
            }
            if (type == null) {
                return null;
            }
            for (Method method : type.getDeclaredMethods()) {
                if (method.getParameterCount() == 1 && method.getName().equals("parse")
                        && !method.getReturnType().isPrimitive()) {
                    method.setAccessible(true);
                    return method.invoke(null, text);
                }
            }
            for (Method method : type.getDeclaredMethods()) {
                if (method.getParameterCount() == 2 && method.getName().equalsIgnoreCase("withDefaultNamespace")) {
                    method.setAccessible(true);
                    String[] parts = text.split(":", 2);
                    return method.invoke(null, parts[0], parts[1]);
                }
            }
        } catch (Throwable failure) {
            System.out.println("identifier(" + text + ") 造不出：" + failure);
        }
        return null;
    }

    /** {@code DataComponents.X} 上的静态字段，拿去喂 {@code ItemStack#set(DataComponentType, Object)}。 */
    private static boolean setComponent(Object stack, String componentName, Object value) {
        if (value == null) {
            return false;
        }
        try {
            Class<?> dataComponents = Class.forName("net.minecraft.core.component.DataComponents", true, loader);
            Object type = field(dataComponents, componentName);
            if (type == null) {
                System.out.println("DataComponents." + componentName + " 不存在");
                return false;
            }
            for (Method method : stack.getClass().getMethods()) {
                if (method.getName().equals("set") && method.getParameterCount() == 2) {
                    method.setAccessible(true);
                    method.invoke(stack, type, value);
                    return true;
                }
            }
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            System.out.println("set " + componentName + " 失败：" + cause);
        }
        return false;
    }

    /** 组件值要的是 Chat Component：拿 {@code Component.literal(String)} 造一枚，名字随版本可能不同。 */
    private static Object textComponent(String value) {
        try {
            Class<?> component = Class.forName("net.minecraft.network.chat.Component", true, loader);
            for (String name : List.of("literal", "plain")) {
                for (Method method : component.getDeclaredMethods()) {
                    if (method.getName().equals(name) && method.getParameterCount() == 1
                            && method.getParameterTypes()[0] == String.class) {
                        method.setAccessible(true);
                        return method.invoke(null, value);
                    }
                }
            }
            System.out.println("Component.literal/plain 都没找到，CUSTOM_NAME 这一例跳过");
        } catch (Throwable failure) {
            System.out.println("CUSTOM_NAME 的组件值造不出（跳过这一例）："
                    + failure.getClass().getSimpleName());
        }
        return null;
    }

    private static Object field(Class<?> owner, String name) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object call(Object target, String name, Object... args) {
        if (target == null) {
            return null;
        }
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                if (!method.getName().equals(name) || method.getParameterCount() != args.length) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                    return method.invoke(target, args);
                } catch (IllegalArgumentException wrongOverload) {
                    continue;
                } catch (Throwable failure) {
                    return null;
                }
            }
        }
        return null;
    }

    private static String location(Object key) {
        if (key == null) {
            return "?";
        }
        Object identifier = key;
        if (!key.getClass().getName().endsWith("Identifier")
                && !key.getClass().getName().endsWith("ResourceLocation")) {
            Object inner = call(key, "identifier");
            if (inner == null) {
                inner = call(key, "location");
            }
            identifier = inner;
        }
        if (identifier == null) {
            return key.toString();
        }
        Object namespace = call(identifier, "getNamespace");
        Object path = call(identifier, "getPath");
        return namespace == null || path == null ? identifier.toString() : namespace + ":" + path;
    }

    private static String versionName() {
        try {
            Class<?> shared = Class.forName("net.minecraft.SharedConstants", true, loader);
            Object version = null;
            for (String getter : List.of("getCurrentVersion", "getVersion")) {
                for (Method method : shared.getDeclaredMethods()) {
                    if (method.getName().equals(getter) && method.getParameterCount() == 0) {
                        method.setAccessible(true);
                        version = method.invoke(null);
                    }
                }
                if (version != null) {
                    break;
                }
            }
            Object name = call(version, "name");
            return name == null ? "未知" : name.toString();
        } catch (Throwable failure) {
            return "未知";
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) {
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(String.format("%02x", b & 0xFF));
        }
        return out.toString();
    }
}
