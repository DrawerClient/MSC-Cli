import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 注册表导出器：把原版服务端 jar 里的静态注册表**真的跑起来**读，不靠记忆写 id。
 *
 * 用法（JDK 要 ≥ 服务端 class 版本，1.21.x 得 21+）：
 * <pre>
 *   D:/jdk-24.0.2/bin/java -Xmx1g -Dfile.encoding=UTF-8 tools/RegistryDump.java \
 *     server/versions/1.21.11/paper-1.21.11.jar server/libraries build-out/registry
 * </pre>
 * 输出 {@code <outDir>/<registry>.json}：首行是来源（jar 名 + 版本 + 协议号 + 数据版本），
 * 之后每行一条 {@code {"id":..,"name":"..","maxStack":..}}，按 id 升序。
 *
 * 为什么这么干：MSC 上线要写的是**网络 id**（varint），而静态注册表的网络 id 就是
 * {@code BuiltInRegistries} 里的注册序号 —— 只有让 jar 自己把表填出来才拿得到真序号。
 * 顺带把 {@code creative_mode_tab}（若已初始化）的展示清单也倒出来，供物品栏分页。
 */
public class RegistryDump {

    /** {@code net.minecraft.world.item.BlockItem}，从同一个 classloader 取，取不到就留 null。 */
    private static Class<?> blockItemType;

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.out.println("用法：RegistryDump <serverJar> <librariesDir> <outDir> [registry字段名...]");
            return;
        }
        Path jar = Paths.get(args[0]).toAbsolutePath();
        Path libs = Paths.get(args[1]).toAbsolutePath();
        Path out = Paths.get(args[2]).toAbsolutePath();
        Files.createDirectories(out);

        List<URL> urls = new ArrayList<>();
        urls.add(jar.toUri().toURL());
        int libCount = 0;
        try (Stream<Path> walk = Files.walk(libs)) {
            for (Path p : walk.filter(f -> f.toString().endsWith(".jar")).toList()) {
                urls.add(p.toUri().toURL());
                libCount++;
            }
        }
        System.out.println("classpath: " + jar.getFileName() + " + " + libCount + " 个依赖 jar");

        ClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]),
                ClassLoader.getPlatformClassLoader());
        Thread.currentThread().setContextClassLoader(loader);

        Class<?> shared = Class.forName("net.minecraft.SharedConstants", true, loader);
        // 版本没设进 SharedConstants 时 Bootstrap 会半路炸（"Game version not set"），
        // 原版启动器是先读 jar 根的 version.json 再 bootStrap，这里照做。
        Method detect = null;
        for (Method method : shared.getDeclaredMethods()) {
            if (method.getName().toLowerCase().contains("detectversion")) {
                detect = method;
            }
        }
        if (detect == null) {
            System.out.println("没找到 tryDetectVersion，交给 bootStrap 自己探测");
        } else {
            detect.setAccessible(true);
            detect.invoke(null);
            System.out.println("已调用 " + detect.getName() + "（返回 void 属正常）");
        }

        Class<?> bootstrap = Class.forName("net.minecraft.server.Bootstrap", true, loader);
        long started = System.nanoTime();
        bootstrap.getMethod("bootStrap").invoke(null);
        System.out.printf("Bootstrap.bootStrap() 跑完，耗时 %dms%n",
                (System.nanoTime() - started) / 1_000_000L);
        try {
            blockItemType = Class.forName("net.minecraft.world.item.BlockItem", false, loader);
        } catch (ClassNotFoundException absent) {
            System.out.println("这个版本没有 BlockItem 类，blockItem 标记全部省略：" + absent.getMessage());
        }

        String header = header(loader);
        System.out.println(header);

        Class<?> builtIn = Class.forName("net.minecraft.core.registries.BuiltInRegistries", true, loader);
        List<String> wanted = args.length > 3
                ? Arrays.asList(Arrays.copyOfRange(args, 3, args.length))
                : List.of();
        List<Field> fields = new ArrayList<>();
        Class<?> registryIface = Class.forName("net.minecraft.core.Registry", true, loader);
        for (Field field : builtIn.getDeclaredFields()) {
            if (!registryIface.isAssignableFrom(field.getType())) {
                continue;
            }
            field.setAccessible(true);
            if (field.get(null) == null) {
                System.out.println("跳过未初始化的注册表字段 " + field.getName());
                continue;
            }
            fields.add(field);
        }
        fields.sort(Comparator.comparing(Field::getName));
        System.out.println("BuiltInRegistries 里可用的 Registry 字段：" + fields.stream()
                .map(Field::getName).toList());

        for (Field field : fields) {
            String name = field.getName().toLowerCase();
            if (!wanted.isEmpty() && !wanted.contains(name)) {
                continue;
            }
            Object registry = field.get(null);
            dumpOne(loader, registry, name, out, header);
        }
        dumpCreativeTabs(loader, out, header);
    }

    /** 表头写成 JSON 字段，加载方要拿 protocol 判断这张表能不能用。 */
    private static String header(ClassLoader loader) {
        List<String> meta = new ArrayList<>();
        try {
            Class<?> shared = Class.forName("net.minecraft.SharedConstants", true, loader);
            Object version = null;
            for (String getter : List.of("getCurrentVersion", "getVersion", "version")) {
                version = tryCallStatic(shared, getter);
                if (version != null) {
                    break;
                }
            }
            Object name = tryCall(version, "name");
            Object protocol = tryCall(version, "protocolVersion");
            Object dataVersion = tryCall(version, "dataVersion");
            if (dataVersion != null) {
                Object inner = tryCall(dataVersion, "version");
                if (inner != null) {
                    dataVersion = inner;
                }
            }
            if (name != null) {
                meta.add("\"minecraft\": \"" + name + "\"");
            }
            if (protocol != null) {
                meta.add("\"protocol\": " + protocol);
            }
            if (dataVersion != null) {
                meta.add("\"dataVersion\": " + dataVersion);
            }
        } catch (Throwable failure) {
            System.out.println("版本头没拿到：" + failure);
        }
        meta.add("\"dumpedAt\": \"" + java.time.Instant.now() + "\"");
        return String.join(", ", meta);
    }

    private static Object tryCallStatic(Class<?> owner, String name) {
        for (Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == 0) {
                try {
                    method.setAccessible(true);
                    return method.invoke(null);
                } catch (Exception ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    /** Registry 按名字取值：getValue / get / getHolder 都试，Optional 与 Holder 都剥掉。 */
    private static Object registryGet(Object registry, Object key) {
        for (String getter : List.of("getValue", "get", "getHolder")) {
            Object value = tryCall(registry, getter, key);
            if (value instanceof java.util.Optional<?> optional) {
                value = optional.orElse(null);
            }
            if (value == null) {
                continue;
            }
            Object unwrapped = tryCall(value, "value");
            return unwrapped != null ? unwrapped : value;
        }
        return null;
    }

    private static void dumpOne(ClassLoader loader, Object registry, String name, Path out, String header)
            throws Exception {
        Class<?> registryIface = Class.forName("net.minecraft.core.Registry", true, loader);
        Method entrySet = find(registryIface, "entrySet");
        Method iterator = find(registryIface, "iterator");
        Method getId = find(registryIface, "getId");
        Method getKey = find(registryIface, "getKey", "getResourceKey");
        if (getId == null || (entrySet == null && iterator == null)) {
            System.out.println(name + "：拿不到 getId/entrySet，跳过（不猜 id）");
            return;
        }
        List<Object> values = new ArrayList<>();
        if (entrySet != null) {
            for (java.util.Map.Entry<?, ?> entry : (java.util.Collection<? extends java.util.Map.Entry<?, ?>>)
                    entrySet.invoke(registry)) {
                values.add(entry.getValue());
            }
        } else {
            java.util.Iterator<?> it = (java.util.Iterator<?>) iterator.invoke(registry);
            while (it.hasNext()) {
                values.add(it.next());
            }
        }
        List<Entry> rows = new ArrayList<>();
        int unnamed = 0;
        for (Object value : values) {
            Object key = getKey == null ? null : getKey.invoke(registry, value);
            String location = location(key);
            if (location == null) {
                unnamed++;
                continue;
            }
            Integer id = (Integer) getId.invoke(registry, value);
            rows.add(new Entry(id == null ? -1 : id, location, extra(value)));
        }
        if (rows.isEmpty()) {
            System.out.println(name + "：一条名字都没解出来，不落盘（避免写出半张假表）");
            return;
        }
        rows.sort(Comparator.comparingInt(e -> e.id));
        Path file = out.resolve(name + ".json");
        try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8))) {
            writer.println("{");
            writer.println("  \"registry\": \"" + name + "\",");
            writer.println("  " + header + ",");
            writer.println("  \"count\": " + rows.size() + ",");
            writer.println("  \"entries\": [");
            for (int i = 0; i < rows.size(); i++) {
                Entry e = rows.get(i);
                writer.print("    {\"id\": " + e.id + ", \"name\": \"" + e.name + "\"");
                if (e.extra != null) {
                    writer.print(", " + e.extra);
                }
                writer.println(i + 1 == rows.size() ? "}" : "},");
            }
            writer.println("  ]");
            writer.println("}");
        }
        System.out.printf("%-16s %5d 条（无名 %d）-> %s%n", name, rows.size(), unnamed, file.getFileName());
    }

    /** 接口方法拿去调包私有实现，必须先 setAccessible。 */
    private static Method callable(Class<?> iface, String name) throws NoSuchMethodException {
        Method method = iface.getMethod(name);
        method.setAccessible(true);
        return method;
    }

    private record Entry(int id, String name, String extra) {
    }

    /** ResourceKey → "namespace:path"。1.21.11 起注册表直接发 Identifier，老版本叫 ResourceKey#location()。 */
    private static String location(Object key) {
        if (key == null) {
            return null;
        }
        Object identifier = isIdentifier(key) ? key : null;
        if (identifier == null) {
            for (String getter : List.of("identifier", "location")) {
                identifier = tryCall(key, getter);
                if (identifier != null) {
                    break;
                }
            }
        }
        if (identifier == null) {
            return null;
        }
        Object namespace = tryCall(identifier, "getNamespace");
        Object path = tryCall(identifier, "getPath");
        // 不用 toString()：它对 minecraft 命名空间会省掉前缀，导出来的表就得自己再补一遍
        return namespace != null && path != null ? namespace + ":" + path : identifier.toString();
    }

    private static boolean isIdentifier(Object value) {
        String className = value.getClass().getName();
        return className.endsWith(".Identifier") || className.endsWith(".ResourceLocation");
    }

    /**
     * 物品多带三项实测数据：堆叠上限（1.20.5 起在 Item#getDefaultMaxStackSize）、
     * 实现类的简单名（区分 SwordItem / SpawnEggItem / BlockItem...，不靠名字猜）、
     * 是不是方块物品（{@code instanceof BlockItem}，实测）。
     */
    private static String extra(Object value) {
        List<String> fields = new ArrayList<>();
        Object maxStack = tryCall(value, "getDefaultMaxStackSize");
        if (maxStack == null) {
            maxStack = tryCall(value, "getMaxStackSize");
        }
        if (maxStack instanceof Integer n) {
            fields.add("\"maxStack\": " + n);
        }
        fields.add("\"itemClass\": \"" + value.getClass().getSimpleName() + "\"");
        if (blockItemType != null && blockItemType.isInstance(value)) {
            fields.add("\"blockItem\": true");
        }
        return fields.isEmpty() ? null : String.join(", ", fields);
    }

    private static void dumpCreativeTabs(ClassLoader loader, Path out, String header) {
        try {
            Class<?> registryIface = Class.forName("net.minecraft.core.Registry", true, loader);
            Object target = null;
            Class<?> builtIn = Class.forName("net.minecraft.core.registries.BuiltInRegistries", true, loader);
            for (Field field : builtIn.getDeclaredFields()) {
                if (!field.getName().toUpperCase().contains("CREATIVE")
                        || !registryIface.isAssignableFrom(field.getType())) {
                    continue;
                }
                field.setAccessible(true);
                if (field.get(null) != null) {
                    target = field.get(null);
                    System.out.println("找到创造分页注册表字段 " + field.getName());
                }
            }
            if (target == null) {
                System.out.println("creative_mode_tab 注册表没找到，分页只能按 id 顺序");
                return;
            }
            Object itemRegistry = builtIn.getField("ITEM").get(null);
            @SuppressWarnings("unchecked")
            java.util.Collection<Object> keySet = (java.util.Collection<Object>) callable(
                    registryIface, "keySet").invoke(target);
            List<String> lines = new ArrayList<>();
            int total = 0;
            for (Object tabKey : keySet) {
                Object tab = registryGet(target, tabKey);
                Object items = tab == null ? null : tryCall(tab, "getDisplayItems");
                List<String> names = new ArrayList<>();
                if (items instanceof java.util.Collection<?> list) {
                    for (Object stack : list) {
                        Object item = tryCall(stack, "getItem");
                        if (item == null) {
                            continue;
                        }
                        String located = location(tryCall(itemRegistry, "getKey", item));
                        if (located != null) {
                            names.add("\"" + located + "\"");
                        }
                    }
                }
                total += names.size();
                lines.add("    {\"tab\": \"" + location(tabKey) + "\", \"items\": ["
                        + String.join(", ", names) + "]}");
            }
            if (total == 0) {
                System.out.println("creative_mode_tab：" + keySet.size()
                        + " 个分页都空 —— 分页内容要等配方/标签重算，裸 Bootstrap 拿不到，"
                        + "所以不落盘（物品栏分页只能按注册表 id 顺序铺）");
                return;
            }
            try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(
                    out.resolve("creative_tabs.json"), StandardCharsets.UTF_8))) {
                writer.println("{");
                writer.println("  \"registry\": \"creative_tab\",");
                writer.println("  " + header + ",");
                writer.println("  \"tabs\": [");
                writer.println(String.join(",\n", lines));
                writer.println("  ]");
                writer.println("}");
            }
            System.out.println("creative_mode_tab " + keySet.size() + " 页 / " + total
                    + " 条 -> creative_tabs.json");
        } catch (Throwable failure) {
            System.out.println("creative_mode_tab 导出失败（不影响主表）：" + failure);
        }
    }

    /** 实现类可能是包私有的，接口上的 default 方法也不在 getDeclaredMethods 里，所以两边都收。 */
    private static List<Method> candidates(Class<?> owner) {
        List<Method> methods = new ArrayList<>(Arrays.asList(owner.getDeclaredMethods()));
        for (Class<?> iface : owner.getInterfaces()) {
            methods.addAll(Arrays.asList(iface.getDeclaredMethods()));
        }
        return methods;
    }

    private static Method find(Class<?> iface, String... names) {
        for (String name : names) {
            for (Method method : candidates(iface)) {
                if (method.getName().equals(name) && !method.isSynthetic()) {
                    return method;
                }
            }
        }
        return null;
    }

    /** 沿继承链找方法（含非 public），参数类型对不上的重载就继续找下一个。 */
    private static Object tryCall(Object target, String name, Object... args) {
        if (target == null) {
            return null;
        }
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            for (Method method : candidates(c)) {
                if (!method.getName().equals(name) || method.getParameterCount() != args.length
                        || method.isSynthetic()) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                    return method.invoke(target, args);
                } catch (IllegalArgumentException wrongOverload) {
                    continue;
                } catch (Exception failure) {
                    return null;
                }
            }
        }
        return null;
    }
}
