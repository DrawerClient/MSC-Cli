import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/**
 * 量 {@code HashOps}（CRC32C）与 {@code HashedStack}：服务端给组件打的哈希到底是什么数。
 *
 * 用法（JDK ≥ 21，和服务端 class 版本一致）：
 * <pre>
 *   D:/jdk-24.0.2/bin/java -Xmx1g -Dstdout.encoding=UTF-8 tools/HashOpsProbe.java \
 *     server/versions/1.21.11/paper-1.21.11.jar server/libraries build-out/hashops-probe.log
 * </pre>
 *
 * 为什么要现量：{@code container_click} 的改动表里每个组件写的是 4 字节整数哈希，
 * 服务端拿自己算的同一份数比对。这数不是对象哈希、MSC 猜不出来 ——
 * 只认服务端 {@code HashOps.CRC32C_INSTANCE} 亲口给的整数。
 *
 * 摆出来的五段：
 * 1) 每种 tag（byte/short/int/long/float/double/string/bool/empty/list/map/数组）的整数与字节序；
 * 2) 复合结构的哈希（条目顺序打乱，验证排序规则）；
 * 3) 真实物品栈里每个组件的整数哈希 + 它的 JSON 序列化形式（哈希就是对这形式跑的）；
 * 4) {@code HashedStack} 的线上原始字节；
 * 5) {@code ServerboundContainerClickPacket} 的线上原始字节。
 */
public class HashOpsProbe {

    private static ClassLoader loader;
    private static Object registryAccess;
    private static Object itemRegistry;
    private static Object componentRegistry;
    private static Object hashOps;
    /** {@code registryAccess.createSerializationContext(HashOps.CRC32C_INSTANCE)}，就是生成器用的那一份。 */
    private static Object hashContext;
    private static Object jsonContext;
    private static final StringBuilder text = new StringBuilder();
    private static Path logPath;
    private static int cases = 0;
    private static int hashFailures = 0;

    public static void main(String[] args) throws Exception {
        Path jar = Paths.get(args.length > 0 ? args[0] : "server/versions/1.21.11/paper-1.21.11.jar")
                .toAbsolutePath();
        Path libs = Paths.get(args.length > 1 ? args[1] : "server/libraries").toAbsolutePath();
        logPath = Paths.get(args.length > 2 ? args[2] : "build-out/hashops-probe.log").toAbsolutePath();
        Files.createDirectories(logPath.getParent());

        List<URL> urls = new ArrayList<>();
        urls.add(jar.toUri().toURL());
        try (var walk = Files.walk(libs)) {
            walk.filter(f -> f.toString().endsWith(".jar")).forEach(p -> {
                try {
                    urls.add(p.toUri().toURL());
                } catch (Exception ignored) {
                    // 单个依赖进不了 classpath 不影响主流程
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
        Class.forName("net.minecraft.server.Bootstrap", true, loader).getMethod("bootStrap").invoke(null);

        Class<?> builtIn = Class.forName("net.minecraft.core.registries.BuiltInRegistries", true, loader);
        itemRegistry = field(builtIn, "ITEM");
        componentRegistry = field(builtIn, "DATA_COMPONENT_TYPE");
        registryAccess = registryAccess();

        Class<?> hashOpsClass = Class.forName("net.minecraft.util.HashOps", true, loader);
        hashOps = field(hashOpsClass, "CRC32C_INSTANCE");
        if (hashOps == null || registryAccess == null || itemRegistry == null
                || componentRegistry == null) {
            log("拿不到 HashOps.CRC32C_INSTANCE / RegistryAccess / 注册表，下面全部不跑（不猜哈希）");
            log("  HashOps = " + hashOps + " RegistryAccess = " + registryAccess
                    + " ITEM = " + itemRegistry + " DATA_COMPONENT_TYPE = " + componentRegistry);
            flush();
            return;
        }
        hashContext = call(registryAccess, "createSerializationContext", hashOps);
        Class<?> jsonOps = Class.forName("com.mojang.serialization.JsonOps", true, loader);
        jsonContext = call(registryAccess, "createSerializationContext", field(jsonOps, "INSTANCE"));

        log("来源 " + jar.getFileName());
        log("HashOps 实例 = " + hashOps.getClass().getName());
        log("哈希上下文 = " + name(hashContext) + "  JSON 上下文 = " + name(jsonContext));
        log("tag 常量（字节值）");
        dumpTags(hashOpsClass);

        primitives();
        composites();
        componentHashes();
        hashedStackWire();
        clickPacketWire();

        log("合计 " + cases + " 例，哈希取不到 " + hashFailures + " 处");
        flush();
        System.out.println("写了 " + cases + " 例（失败 " + hashFailures + "）-> " + logPath);
    }

    private static String name(Object value) {
        return value == null ? "拿不到" : value.getClass().getName();
    }

    // ------------------------------------------------------------------ tag 常量

    private static void dumpTags(Class<?> owner) throws Exception {
        for (Field f : owner.getDeclaredFields()) {
            if (!f.getName().startsWith("TAG_")) {
                continue;
            }
            f.setAccessible(true);
            log("   " + f.getName() + " = " + (f.getByte(null) & 0xFF));
        }
    }

    // ------------------------------------------------------------------ 1) 基元

    private static void primitives() throws Exception {
        log("");
        log("== 第一段：基元 tag 的整数哈希（MSC 要逐位复算的就是这些）");
        for (byte v : new byte[] {0, 1, -1, 7, 127, -128}) {
            emit("byte " + v, hashOpsCall("createByte", v));
        }
        for (short v : new short[] {0, 1, -1, 255, 32767, -32768}) {
            emit("short " + v, hashOpsCall("createShort", v));
        }
        for (int v : new int[] {0, 1, -1, 255, 65535, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            emit("int " + v, hashOpsCall("createInt", v));
        }
        for (long v : new long[] {0L, 1L, -1L, 4294967296L, Long.MAX_VALUE, Long.MIN_VALUE}) {
            emit("long " + v, hashOpsCall("createLong", v));
        }
        for (float v : new float[] {0.0f, 1.0f, -1.5f, Float.MAX_VALUE}) {
            emit("float " + v, hashOpsCall("createFloat", v));
        }
        for (double v : new double[] {0.0d, 1.0d, -1.5d, Double.MAX_VALUE}) {
            emit("double " + v, hashOpsCall("createDouble", v));
        }
        for (String v : List.of("", "a", "ab", "abc", "A", "aA", "中文", "é", "\n")) {
            emit("string " + visible(v), hashOpsCall("createString", v));
        }
        emit("boolean true", hashOpsCall("createBoolean", Boolean.TRUE));
        emit("boolean false", hashOpsCall("createBoolean", Boolean.FALSE));
        emit("empty()", hashOpsCall("empty"));
        emit("emptyMap()", hashOpsCall("emptyMap"));
        emit("emptyList()", hashOpsCall("emptyList"));
        // createNumeric 按 Number 的具体类分派，摆出来才知道 Byte/Short 会不会被当成 int
        emit("numeric(Byte 7)", hashOpsCall("createNumeric", Byte.valueOf((byte) 7)));
        emit("numeric(Short 7)", hashOpsCall("createNumeric", Short.valueOf((short) 7)));
        emit("numeric(Integer 7)", hashOpsCall("createNumeric", Integer.valueOf(7)));
        emit("numeric(Long 7)", hashOpsCall("createNumeric", Long.valueOf(7L)));
        emit("numeric(Float 7)", hashOpsCall("createNumeric", Float.valueOf(7.0f)));
        emit("numeric(Double 7)", hashOpsCall("createNumeric", Double.valueOf(7.0d)));
        // 与第三段对表：这些整数/字符串就是组件哈希应当复算出的值
        for (int v : new int[] {3, 5, 16, 64, 200}) {
            emit("对照 int " + v, hashOpsCall("createInt", v));
        }
        for (String v : List.of("common", "minecraft:stone", "minecraft:stick",
                "minecraft:entity.item.break", "探测名字")) {
            emit("对照 string \"" + v + "\"", hashOpsCall("createString", v));
        }
    }

    // ------------------------------------------------------------------ 2) 复合

    private static void composites() throws Exception {
        log("");
        log("== 第二段：list / map / 数组的哈希（条目顺序打乱，验证排序）");
        Object one = hashOpsCall("createInt", 1);
        Object two = hashOpsCall("createInt", 2);
        Object three = hashOpsCall("createInt", 3);
        emit("list [1]", hashOpsCall("createList", Stream.of(one)));
        emit("list [1,2]", hashOpsCall("createList", Stream.of(one, two)));
        emit("list [2,1]", hashOpsCall("createList", Stream.of(two, one)));
        emit("list []", hashOpsCall("createList", Stream.empty()));
        emit("list [1,[2,3]]", hashOpsCall("createList",
                Stream.of(one, hashOpsCall("createList", Stream.of(two, three)))));
        emit("list [str a, str b]", hashOpsCall("createList",
                Stream.of(hashOpsCall("createString", "a"), hashOpsCall("createString", "b"))));

        Object sa = hashOpsCall("createString", "a");
        Object sb = hashOpsCall("createString", "b");
        Object keyA = hashOpsCall("createString", "k_a");
        Object keyB = hashOpsCall("createString", "k_b");
        java.util.Map<Object, Object> map = new java.util.LinkedHashMap<>();
        map.put(keyA, sa);
        map.put(keyB, sb);
        emit("map {k_a:a,k_b:b} 插入序 a 先", hashOpsCall("createMap", map));
        java.util.Map<Object, Object> flipped = new java.util.LinkedHashMap<>();
        flipped.put(keyB, sb);
        flipped.put(keyA, sa);
        emit("map {k_a:a,k_b:b} 插入序 b 先", hashOpsCall("createMap", flipped));
        emit("map {} (Map)", hashOpsCall("createMap", new java.util.LinkedHashMap<>()));

        Class<?> pair = Class.forName("com.mojang.datafixers.util.Pair", true, loader);
        Object p1 = pair.getMethod("of", Object.class, Object.class).invoke(null, keyA, sa);
        Object p2 = pair.getMethod("of", Object.class, Object.class).invoke(null, keyB, sb);
        emit("maplike {a,b} p1 先", hashOpsCallStreamPair(Stream.of(p1, p2)));
        emit("maplike {a,b} p2 先", hashOpsCallStreamPair(Stream.of(p2, p1)));
        emit("maplike {} (Stream)", hashOpsCallStreamPair(Stream.empty()));

        emit("byteList [01 02 03]", hashOpsCall("createByteList",
                ByteBuffer.wrap(new byte[] {1, 2, 3})));
        emit("byteList []", hashOpsCall("createByteList", ByteBuffer.allocate(0)));
        emit("intList [1,2]", hashOpsCall("createIntList", IntStream.of(1, 2)));
        emit("intList [2,1]", hashOpsCall("createIntList", IntStream.of(2, 1)));
        emit("intList []", hashOpsCall("createIntList", IntStream.empty()));
        emit("longList [1,2]", hashOpsCall("createLongList", LongStream.of(1L, 2L)));
        emit("longList []", hashOpsCall("createLongList", LongStream.empty()));

        // remove：HashOps 上按 key 删字段是空操作（直接返回传入的哈希），摆出来坐实
        emit("remove(int 1, \"x\")", hashOpsCall("remove", one, "x"));
        // mapBuilder()/listBuilder() 不再跑反射：读 HashOps$MapHashBuilder.build / $ListHashBuilder.build
        // 的字节码已是同一条路——前者把条目交给 HashOps.hashMap(hasher, stream)（照旧排序），
        // 后者 append 直接 putBytes(child.asBytes())、build 收尾 putByte(5)。与 createMap/createList 同码。
        log("NOTE RecordBuilder/ListBuilder 与 createMap/createList 同一条码（读的是 "
                + "HashOps$MapHashBuilder.build / HashOps$ListHashBuilder.build 的字节码）");
    }

    /** createMap 有两个重载（Map / Stream&lt;Pair&gt;），按 Pair 的实际类挑 Stream 那条。 */
    private static Object hashOpsCallStreamPair(Stream<?> stream) {
        try {
            for (Method method : hashOps.getClass().getMethods()) {
                if (method.getName().equals("createMap") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == Stream.class) {
                    method.setAccessible(true);
                    return method.invoke(hashOps, stream);
                }
            }
        } catch (Throwable failure) {
            System.out.println("createMap(Stream) 失败：" + failure);
        }
        return null;
    }

    // ------------------------------------------------------------------ 3) 真组件哈希

    private static void componentHashes() throws Exception {
        log("");
        log("== 第三段：真实物品栈的组件哈希（服务端生成器的整数 + JSON 序列化形式）");
        log("   先看补丁与全量组件表的差别：默认组件到底进不进 getComponentsPatch");
        for (String name : List.of("stone", "stick", "diamond_sword", "diamond_axe", "bow", "apple",
                "golden_apple", "enchanted_golden_apple", "bread", "water_bucket", "bucket", "shears",
                "flint_and_steel", "potion", "ender_pearl", "oak_boat", "shulker_box", "chest",
                "netherite_sword", "iron_boots", "written_book", "knowledge_book", "totem_of_undying",
                "trident", "crossbow", "shield", "minecraft:goat_horn", "slime_ball", "egg", "snowball",
                "ender_eye", "brush", "amethyst_shard", "honey_bottle", "milk_bucket", "lava_bucket")) {
            String plain = name.contains(":") ? name.substring(name.indexOf(':') + 1) : name;
            Object item = itemByName(plain);
            if (item == null) {
                log("   " + name + "：注册表里没有这个物品，跳过");
                continue;
            }
            dumpComponents("默认 " + plain, call(newItemStack(item, 1), "getComponents"));
            dumpStack("裸栈 " + plain, newItemStack(item, 1));
        }

        Object sword = itemByName("diamond_sword");
        if (sword != null) {
            Object s1 = newItemStack(sword, 1);
            setComponent(s1, "DAMAGE", Integer.valueOf(3));
            dumpStack("diamond_sword x1 +DAMAGE=3", s1);
            Object s2 = newItemStack(sword, 2);
            setComponent(s2, "UNBREAKABLE", Boolean.TRUE);
            setComponent(s2, "CUSTOM_NAME", textComponent("探测名字"));
            dumpStack("diamond_sword x2 +UNBREAKABLE +CUSTOM_NAME", s2);
            Object s3 = newItemStack(sword, 1);
            setComponent(s3, "MAX_DAMAGE", Integer.valueOf(200));
            setComponent(s3, "REPAIR_COST", Integer.valueOf(5));
            dumpStack("diamond_sword x1 +MAX_DAMAGE=200 +REPAIR_COST=5", s3);
            Object s4 = newItemStack(sword, 1);
            setComponent(s4, "DAMAGE", Integer.valueOf(0));
            dumpStack("diamond_sword x1 +DAMAGE=0（显式覆盖默认值）", s4);
        }
        Object stone = itemByName("stone");
        if (stone != null) {
            Object s = newItemStack(stone, 64);
            setComponent(s, "CUSTOM_NAME", textComponent("abc"));
            dumpStack("stone x64 +CUSTOM_NAME=abc", s);
            Object t = newItemStack(stone, 64);
            setComponent(t, "CUSTOM_NAME", textComponent("abd"));
            dumpStack("stone x64 +CUSTOM_NAME=abd（只差一个字符）", t);
            Object u = newItemStack(stone, 1);
            setComponent(u, "MAX_STACK_SIZE", Integer.valueOf(16));
            dumpStack("stone x1 +MAX_STACK_SIZE=16", u);
        }
    }

    private static void dumpStack(String label, Object stack) throws Exception {
        cases++;
        Object patch = call(stack, "getComponentsPatch");
        List<String> lines = new ArrayList<>();
        lines.add("== " + label);
        if (patch == null) {
            lines.add("   getComponentsPatch 拿不到，跳过");
            log(join(lines));
            return;
        }
        // 服务端就是走 split() 把补丁拆成「加了哪些组件 / 删了哪些组件」再哈希的
        Object split = call(patch, "split");
        Object added = split == null ? null : call(split, "added");
        Object removed = split == null ? null : call(split, "removed");
        lines.addAll(componentLines("补丁加", added));
        lines.add("   补丁 size=" + call(patch, "size") + " 加="
                + (added == null ? "?" : call(added, "size")) + " 删="
                + (removed instanceof java.util.Collection<?> c ? c.size() : "?"));
        if (removed instanceof java.util.Collection<?> c && !c.isEmpty()) {
            lines.add("   删除集组件号 " + c.stream().map(t -> String.valueOf(
                    call(componentRegistry, "getId", t))).collect(Collectors.joining(",")));
        }
        log(join(lines));
    }

    private static void dumpComponents(String label, Object map) throws Exception {
        if (map == null) {
            return;
        }
        cases++;
        List<String> lines = new ArrayList<>();
        lines.add("== " + label);
        lines.addAll(componentLines("全量", map));
        log(join(lines));
    }

    private static List<String> componentLines(String tag, Object components) {
        List<String> lines = new ArrayList<>();
        int[] n = {0};
        forEachComponent(components, typed -> {
            n[0]++;
            Object type = call(typed, "type");
            Object id = call(componentRegistry, "getId", type);
            Object value = call(typed, "value");
            Integer hash = hashOf(typed);
            String bytes = hash == null ? "?" : hex(hashBytes(typed));
            lines.add(String.format("   %s #%s %s = %s | hash=%s | bytes=%s | json=%s",
                    tag, id, location(call(componentRegistry, "getKey", type)),
                    value == null ? "?" : value.getClass().getSimpleName(),
                    hash == null ? "<取不到>" : String.format("0x%08x (%d)", hash, hash),
                    bytes, jsonOf(typed)));
        });
        if (n[0] == 0) {
            lines.add("   （空）");
        }
        return lines;
    }

    /** 与服务端 {@code ServerPlayer$1$1.load} 同一条路：encodeValue(RegistryOps(HashOps)) → asInt。 */
    private static Integer hashOf(Object typed) {
        Object code = encodeValue(typed, hashContext);
        if (code == null) {
            hashFailures++;
            return null;
        }
        Object v = call(code, "asInt");
        return v instanceof Integer i ? i : null;
    }

    private static byte[] hashBytes(Object typed) {
        Object code = encodeValue(typed, hashContext);
        Object bytes = code == null ? null : call(code, "asBytes");
        return bytes instanceof byte[] b ? b : new byte[0];
    }

    private static String jsonOf(Object typed) {
        Object code = encodeValue(typed, jsonContext);
        if (code == null) {
            return "<编码失败>";
        }
        return String.valueOf(code);
    }

    private static Object encodeValue(Object typed, Object ops) {
        if (typed == null || ops == null) {
            return null;
        }
        for (Method method : typed.getClass().getMethods()) {
            if (method.getName().equals("encodeValue") && method.getParameterCount() == 1) {
                try {
                    method.setAccessible(true);
                    return unwrapResult(method.invoke(typed, ops));
                } catch (Throwable failure) {
                    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                    System.out.println("encodeValue 失败：" + cause);
                    return null;
                }
            }
        }
        return null;
    }

    /** {@code DataResult} 有两种取法（{@code result()} 与 {@code getOrThrow}），逐一试，不猜版本。 */
    private static Object unwrapResult(Object result) {
        if (result == null) {
            return null;
        }
        Object direct = call(result, "result");
        if (direct instanceof java.util.Optional<?> optional && optional.isPresent()) {
            return optional.get();
        }
        try {
            Method getOrThrow = null;
            for (Method method : result.getClass().getMethods()) {
                if (method.getName().equals("getOrThrow") && method.getParameterCount() == 1) {
                    getOrThrow = method;
                }
            }
            if (getOrThrow != null) {
                getOrThrow.setAccessible(true);
                return getOrThrow.invoke(result, (Function<String, Throwable>) RuntimeException::new);
            }
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            System.out.println("DataResult 取不出值：" + cause);
        }
        return null;
    }

    // ------------------------------------------------------------------ 4) 线上字节

    private static void hashedStackWire() throws Exception {
        log("");
        log("== 第四段：HashedStack 的线上原始字节（存在位 + 物品号 + 数量 + 哈希补丁）");
        Class<?> hashedStack = Class.forName("net.minecraft.network.HashedStack", true, loader);
        Object codec = field(hashedStack, "STREAM_CODEC");
        Object generator = hashGenerator();

        emitWire("HashedStack.EMPTY", codec, field(hashedStack, "EMPTY"));
        for (String name : List.of("air", "stone", "diamond_sword", "water_bucket", "apple")) {
            Object item = itemByName(name);
            if (item == null) {
                continue;
            }
            Object stack = newItemStack(item, name.equals("stone") ? 64 : 1);
            if (name.equals("diamond_sword")) {
                setComponent(stack, "DAMAGE", Integer.valueOf(3));
                setComponent(stack, "UNBREAKABLE", Boolean.TRUE);
            }
            Object hashed = callStatic(hashedStack, "create", stack, generator);
            log("   原栈 " + name + " 补丁条目数 = " + patchSize(stack));
            emitWire("HashedStack(" + name + ")", codec, hashed);
        }
    }

    private static String patchSize(Object stack) {
        Object patch = call(stack, "getComponentsPatch");
        Object size = patch == null ? null : call(patch, "size");
        return String.valueOf(size);
    }

    private static void emitWire(String label, Object codec, Object value) throws Exception {
        cases++;
        if (value == null) {
            log("== " + label + "：值为空，跳过");
            return;
        }
        Object buf = newBuffer();
        Method encode = pick(codec, "encode", 2);
        encode.setAccessible(true);
        try {
            encode.invoke(codec, buf, value);
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            log("== " + label + "：服务端自己的 codec 编不出来 = "
                    + cause.getClass().getName() + ": " + cause.getMessage());
            return;
        }
        byte[] bytes = readAll(buf);
        log("== " + label + "  " + bytes.length + " 字节\n   hex    " + hex(bytes)
                + "\n   varint " + varints(bytes));
    }

    private static String varints(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        int cursor = 0;
        int step = 0;
        while (cursor < bytes.length && step < 32) {
            long value = 0;
            int shift = 0;
            int mark = cursor;
            while (cursor < bytes.length && shift < 35) {
                int b = bytes[cursor++] & 0xFF;
                value |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    break;
                }
                shift += 7;
            }
            out.append('@').append(mark).append('=').append(value)
                    .append(mark == cursor - 1 ? "" : "(" + (cursor - mark) + "B) ");
            step++;
        }
        out.append("按 varint 走完停在 ").append(cursor).append('/').append(bytes.length);
        return out.toString().strip();
    }

    private static void clickPacketWire() throws Exception {
        log("");
        log("== 第五段：ServerboundContainerClickPacket 的线上原始字节");
        Class<?> packet = Class.forName(
                "net.minecraft.network.protocol.game.ServerboundContainerClickPacket", true, loader);
        Object codec = field(packet, "STREAM_CODEC");
        Class<?> clickType = Class.forName("net.minecraft.world.inventory.ClickType", true, loader);
        Object generator = hashGenerator();
        Class<?> hashedStack = Class.forName("net.minecraft.network.HashedStack", true, loader);
        log("   ClickType 常量顺序 " + java.util.Arrays.toString(clickType.getEnumConstants()));

        Object stone = itemByName("stone");
        if (stone != null) {
            Object changes = intMap(5, callStatic(hashedStack, "create",
                    newItemStack(stone, 10), generator));
            emitWire("click PICKUP container=0 state=1 slot=5 button=0 改动表{5:stone x10} 手持 stone x1",
                    codec, newPacket(packet, 0, 1, (short) 5, (byte) 0,
                            enumValue(clickType, "PICKUP"), changes,
                            callStatic(hashedStack, "create", newItemStack(stone, 1), generator)));
        }
        emitWire("click QUICK_MOVE container=0 state=2 slot=9 button=0 改动表空 手持空",
                codec, newPacket(packet, 0, 2, (short) 9, (byte) 0,
                        enumValue(clickType, "QUICK_MOVE"), emptyIntMap(),
                        field(hashedStack, "EMPTY")));
        emitWire("click SWAP container=0 state=3 slot=-2 button=40 改动表空 手持空",
                codec, newPacket(packet, 0, 3, (short) -2, (byte) 40,
                        enumValue(clickType, "SWAP"), emptyIntMap(),
                        field(hashedStack, "EMPTY")));
        log("   MAX_SLOT_COUNT = " + field(packet, "MAX_SLOT_COUNT"));
    }

    private static Object newPacket(Class<?> packet, int containerId, int stateId, short slot,
            byte button, Object clickType, Object changes, Object carried) throws Exception {
        for (Constructor<?> constructor : packet.getDeclaredConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            if (types.length == 7 && types[0] == int.class && types[2] == short.class
                    && types[3] == byte.class) {
                constructor.setAccessible(true);
                return constructor.newInstance(containerId, stateId, slot, button, clickType,
                        changes, carried);
            }
        }
        throw new IllegalStateException("ServerboundContainerClickPacket 没有七参构造器");
    }

    private static Object emptyIntMap() throws Exception {
        Class<?> type = Class.forName("it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap", true, loader);
        return type.getDeclaredConstructor().newInstance();
    }

    private static Object intMap(int key, Object value) throws Exception {
        Object map = emptyIntMap();
        if (value != null) {
            map.getClass().getMethod("put", int.class, Object.class).invoke(map, key, value);
        }
        return map;
    }

    /** 与服务端 {@code ServerPlayer$1$1} 同一条缝的 {@code HashedPatchMap$HashGenerator} 代理。 */
    private static Object hashGenerator() throws Exception {
        Class<?> face = Class.forName("net.minecraft.network.HashedPatchMap$HashGenerator", true, loader);
        return Proxy.newProxyInstance(loader, new Class<?>[] {face}, (proxy, method, argv) -> {
            if (method.getName().equals("apply")) {
                return hashOf(argv[0]);
            }
            if (method.getName().equals("toString")) {
                return "probeHashGenerator";
            }
            if (method.getName().equals("hashCode")) {
                return System.identityHashCode(proxy);
            }
            if (method.getName().equals("equals")) {
                return proxy == argv[0];
            }
            return null;
        });
    }

    // ------------------------------------------------------------------ 输出

    private static void emit(String label, Object hashCode) {
        cases++;
        if (hashCode == null) {
            log("HASH " + label + " | 取不到哈希");
            hashFailures++;
            return;
        }
        Object asInt = call(hashCode, "asInt");
        Object padLong = call(hashCode, "padToLong");
        byte[] bytes = callBytes(hashCode, "asBytes");
        log(String.format("HASH %s | int=%s | bytes=%s | padLong=%s | impl=%s",
                label, asInt instanceof Integer i ? String.format("0x%08x (%d)", i, i) : String.valueOf(asInt),
                hex(bytes), padLong, hashCode.getClass().getSimpleName()));
    }

    private static byte[] callBytes(Object target, String methodName) {
        Object v = call(target, methodName);
        return v instanceof byte[] b ? b : new byte[0];
    }

    private static Object hashOpsCall(String methodName, Object... args) {
        try {
            for (Method method : hashOps.getClass().getMethods()) {
                if (!method.getName().equals(methodName)
                        || method.getParameterCount() != args.length) {
                    continue;
                }
                boolean ok = true;
                for (int i = 0; i < args.length; i++) {
                    if (!accepts(method.getParameterTypes()[i], args[i])) {
                        ok = false;
                        break;
                    }
                }
                if (ok) {
                    method.setAccessible(true);
                    return method.invoke(hashOps, args);
                }
            }
            log("   " + methodName + "/" + args.length + " 没有可用重载");
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            log("   " + methodName + " 调用失败：" + cause.getClass().getName() + " " + cause.getMessage());
        }
        return null;
    }

    /** 形参是原始类型时 {@code isInstance} 永远为假，得按装箱类比。 */
    private static boolean accepts(Class<?> parameter, Object arg) {
        if (arg == null) {
            return !parameter.isPrimitive();
        }
        if (parameter.isPrimitive()) {
            return boxed(parameter) == arg.getClass();
        }
        return parameter.isInstance(arg);
    }

    private static Class<?> boxed(Class<?> primitive) {
        if (primitive == int.class) {
            return Integer.class;
        }
        if (primitive == boolean.class) {
            return Boolean.class;
        }
        if (primitive == long.class) {
            return Long.class;
        }
        if (primitive == double.class) {
            return Double.class;
        }
        if (primitive == float.class) {
            return Float.class;
        }
        if (primitive == short.class) {
            return Short.class;
        }
        if (primitive == byte.class) {
            return Byte.class;
        }
        return primitive;
    }

    private static String visible(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 0x20 && c < 0x7F) {
                out.append(c);
            } else {
                out.append(String.format("\\u%04x", (int) c));
            }
        }
        return out.append('"').toString();
    }

    private static String join(List<String> lines) {
        return String.join("\n", lines);
    }

    /** 每写一行就落一次盘：中途崩了前面的量值也还在。 */
    private static void log(String line) {
        text.append(line).append('\n');
        try {
            Files.writeString(logPath, text.toString(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("写 " + logPath + " 失败：" + failure.getMessage(), failure);
        }
    }

    private static void flush() throws Exception {
        Files.writeString(logPath, text.toString(), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ 反射缝（与 ItemStackProbe 同一套）

    /** {@code DataComponentMap.forEach(Consumer)} 的缝，元素类型只在运行时才知道。 */
    private static void forEachComponent(Object components, Consumer<Object> body) {
        for (Method method : components.getClass().getMethods()) {
            if (method.getName().equals("forEach") && method.getParameterCount() == 1
                    && method.getParameterTypes()[0] == Consumer.class) {
                try {
                    method.setAccessible(true);
                    method.invoke(components, body);
                } catch (Throwable failure) {
                    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                    System.out.println("forEach 失败：" + cause);
                }
                return;
            }
        }
        System.out.println(components.getClass().getName() + " 没有 forEach(Consumer)");
    }

    private static Object registryAccess() {
        try {
            Class<?> access = Class.forName("net.minecraft.core.RegistryAccess", true, loader);
            Class<?> builtIn = Class.forName("net.minecraft.core.registries.BuiltInRegistries", true, loader);
            Object root = field(builtIn, "REGISTRY");
            Object full = root == null ? null : callStatic(access, "fromRegistryOfRegistries", root);
            if (full != null) {
                return full;
            }
            System.out.println("只能用 RegistryAccess.EMPTY —— 注册表不全，编码那几段必然报 Missing registry");
            return field(access, "EMPTY");
        } catch (Throwable failure) {
            System.out.println("RegistryAccess 造不出：" + failure);
            return null;
        }
    }

    private static Object newBuffer() throws Exception {
        Class<?> unpooled = Class.forName("io.netty.buffer.Unpooled", true, loader);
        Object byteBuf = unpooled.getMethod("buffer").invoke(null);
        Class<?> target = Class.forName("net.minecraft.network.RegistryFriendlyByteBuf", true, loader);
        Class<?> accessType = Class.forName("net.minecraft.core.RegistryAccess", true, loader);
        for (Constructor<?> constructor : target.getConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            try {
                if (types.length == 2 && isByteBuf(types[0]) && types[1] == accessType) {
                    return constructor.newInstance(byteBuf, registryAccess);
                }
            } catch (Throwable ignored) {
                // 换下一个构造器
            }
        }
        throw new IllegalStateException("RegistryFriendlyByteBuf 没有 (ByteBuf, RegistryAccess) 构造器");
    }

    private static boolean isByteBuf(Class<?> type) {
        return type.getName().startsWith("io.netty.buffer.");
    }

    private static byte[] readAll(Object buf) throws Exception {
        int n = (Integer) buf.getClass().getMethod("readableBytes").invoke(buf);
        byte[] out = new byte[n];
        buf.getClass().getMethod("getBytes", int.class, byte[].class, int.class, int.class)
                .invoke(buf, 0, out, 0, n);
        return out;
    }

    private static Method pick(Object target, String methodName, int params) throws NoSuchMethodException {
        for (Method method : target.getClass().getMethods()) {
            if (method.getName().equals(methodName) && method.getParameterCount() == params) {
                return method;
            }
        }
        throw new NoSuchMethodException(methodName + "/" + params + " 不在 " + target.getClass().getName());
    }

    private static Object newItemStack(Object item, int count) throws Exception {
        Class<?> itemStack = Class.forName("net.minecraft.world.item.ItemStack", true, loader);
        for (Constructor<?> constructor : itemStack.getConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            if (types.length == 2 && types[1] == int.class && types[0].isInstance(item)) {
                return constructor.newInstance(item, count);
            }
        }
        throw new IllegalStateException("ItemStack 没有能吃 " + item.getClass().getName() + " 的两参构造器");
    }

    private static Object itemByName(String itemName) {
        Object key = identifier("minecraft:" + itemName);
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

    private static Object enumValue(Class<?> type, String constant) {
        return Enum.valueOf(type.asSubclass(Enum.class), constant);
    }

    private static Object identifier(String value) {
        try {
            Class<?> type = null;
            for (String candidate : List.of("net.minecraft.resources.ResourceLocation",
                    "net.minecraft.resources.Identifier")) {
                try {
                    type = Class.forName(candidate, true, loader);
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
                    return method.invoke(null, value);
                }
            }
        } catch (Throwable failure) {
            System.out.println("identifier(" + value + ") 造不出：" + failure);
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
                if (method.getName().equals("set") && method.getParameterCount() == 2
                        && method.getParameterTypes()[1].isInstance(value)) {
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

    /** 组件值要的是 Chat Component：拿 {@code Component.literal(String)} 造一枚。 */
    private static Object textComponent(String value) {
        try {
            Class<?> component = Class.forName("net.minecraft.network.chat.Component", true, loader);
            for (String methodName : List.of("literal", "plain")) {
                for (Method method : component.getDeclaredMethods()) {
                    if (method.getName().equals(methodName) && method.getParameterCount() == 1
                            && method.getParameterTypes()[0] == String.class) {
                        method.setAccessible(true);
                        return method.invoke(null, value);
                    }
                }
            }
        } catch (Throwable failure) {
            System.out.println("Component 造不出：" + failure);
        }
        return null;
    }

    private static Object field(Class<?> owner, String fieldName) {
        try {
            Field f = owner.getDeclaredField(fieldName);
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object call(Object target, String methodName, Object... argv) {
        if (target == null) {
            return null;
        }
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                if (!method.getName().equals(methodName) || method.getParameterCount() != argv.length) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                    return method.invoke(target, argv);
                } catch (IllegalArgumentException wrongOverload) {
                    continue;
                } catch (Throwable failure) {
                    continue;
                }
            }
        }
        // 接口上的 default 方法不在实现类的声明方法里（RegistryAccess.createSerializationContext 就是这种）
        for (Method method : target.getClass().getMethods()) {
            if (!method.getName().equals(methodName) || method.getParameterCount() != argv.length) {
                continue;
            }
            boolean ok = true;
            for (int i = 0; i < argv.length; i++) {
                if (argv[i] != null && !acceptsLoose(method.getParameterTypes()[i], argv[i])) {
                    ok = false;
                    break;
                }
            }
            if (!ok) {
                continue;
            }
            try {
                method.setAccessible(true);
                return method.invoke(target, argv);
            } catch (Throwable failure) {
                return null;
            }
        }
        return null;
    }

    private static boolean acceptsLoose(Class<?> parameter, Object arg) {
        return parameter.isPrimitive() ? boxed(parameter) == arg.getClass() : parameter.isInstance(arg);
    }

    /** 静态方法的缝：{@code call} 拿的是实例的 class，对 {@code Class<?>} 目标无效。 */
    private static Object callStatic(Class<?> owner, String methodName, Object... argv) {
        for (Method method : owner.getDeclaredMethods()) {
            if (!method.getName().equals(methodName) || method.getParameterCount() != argv.length) {
                continue;
            }
            boolean ok = true;
            for (int i = 0; i < argv.length; i++) {
                if (argv[i] != null && !acceptsLoose(method.getParameterTypes()[i], argv[i])) {
                    ok = false;
                    break;
                }
            }
            if (!ok) {
                continue;
            }
            try {
                method.setAccessible(true);
                return method.invoke(null, argv);
            } catch (Throwable failure) {
                Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                System.out.println(owner.getSimpleName() + "." + methodName + " 失败：" + cause);
                return null;
            }
        }
        return null;
    }

    private static String location(Object key) {
        if (key == null) {
            return "?";
        }
        Object path = call(key, "getPath");
        Object namespace = call(key, "getNamespace");
        return namespace == null ? String.valueOf(path) : namespace + ":" + path;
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
