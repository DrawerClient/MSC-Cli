package dev.msc.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * 「服务器运行」模式的宿主：在 MSC 自己的 JVM 里用独立 classloader 驱动服务端。
 *
 * 两种驱动方式：
 * <ul>
 *   <li>直连：paperclip 已经把服务端 jar 解到 versions/ 下，MSC 自己造 classloader 装它。
 *       loader 归 MSC 所有，发现、释放、卸载测量全都干净 —— 这是首选。</li>
 *   <li>paperclip：versions/ 还没有成品时只能先驱动 paperclip。它的服务端 loader 只存在于
 *       私有 lambda 里（实测扫描线程 contextClassLoader 抓不到），只能事后找回。</li>
 * </ul>
 */
public final class EmbeddedPaperHost {
    private static final int LOG_RING_LIMIT = 500;
    private static final String CRAFTBUKKIT_MAIN = "org.bukkit.craftbukkit.Main";

    private final MscServerConfig config;
    private final LeakProbe probe;
    private final PrintStream realOut = System.out;
    private final PrintStream realErr = System.err;
    private final Deque<String> logRing = new ArrayDeque<>();

    private URLClassLoader paperclipLoader;
    private ClassLoader serverLoader;
    private PipedStreams consolePipe;
    private Thread serverThread;
    private volatile Throwable bootFailure;
    private volatile String lastReadinessFailure;
    private volatile java.util.function.Consumer<String> lineSink;
    private int deadBootPolls;
    private String mode = "未启动";

    public EmbeddedPaperHost(MscServerConfig config, LeakProbe probe) {
        this.config = config;
        this.probe = probe;
    }

    public void start() throws Exception {
        // 关掉完整终端：否则 JLine 会抢 System.in，还会把原生库绑到第一个加载它的 classloader 上
        System.setProperty("jline.terminal", "none");
        // Paper 会把 java.util.logging.manager 指到它自己的 CustomLogManager，而系统类加载器
        // 看不到服务端 loader 里的这个类；先按默认管理器初始化，之后改属性也不会再换实现。
        try {
            System.setProperty("java.util.logging.manager", "java.util.logging.LogManager");
            java.util.logging.LogManager.getLogManager();
        } catch (Throwable ignored) {
            // JUL 起不来不该挡住服务端，只是日志后端会退回去
        }

        consolePipe = new PipedStreams();
        System.setIn(consolePipe.serverSide());
        PrintStream tee = new PrintStream(new ConsoleTee(realOut), true, StandardCharsets.UTF_8);
        System.setOut(tee);
        System.setErr(tee);

        Path readyJar = findReadyServerJar();
        if (readyJar != null) {
            startDirect(readyJar);
        } else {
            startViaPaperclip();
        }
    }

    public String mode() {
        return mode;
    }

    /**
     * paperclip 解出来的成品：jar 里带 org.bukkit.craftbukkit.Main 才能直连，
     * 只按文件名猜会把原版 jar 或半截补丁当成服务端。
     */
    private Path findReadyServerJar() {
        Path versions = config.serverDir().resolve("versions");
        if (!Files.isDirectory(versions)) {
            return null;
        }
        List<Path> candidates = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(versions)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                try (Stream<Path> jars = Files.list(dir)) {
                    jars.filter(path -> path.getFileName().toString().endsWith(".jar"))
                            .forEach(candidates::add);
                }
            }
        } catch (IOException unreadable) {
            note("[MSC] versions/ 扫描失败: " + unreadable);
            return null;
        }
        for (Path candidate : candidates) {
            if (hasCraftbukkitMain(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean hasCraftbukkitMain(Path jar) {
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            Object mainClass = jarFile.getManifest().getMainAttributes().getValue(Attributes.Name.MAIN_CLASS);
            return CRAFTBUKKIT_MAIN.equals(mainClass);
        } catch (IOException notAReadableJar) {
            return false;
        }
    }

    /** MSC 拥有服务端 loader：jar 本身 + paperclip 已经解到 libraries/ 下的全部依赖。 */
    private void startDirect(Path serverJar) throws Exception {
        List<URL> urls = new ArrayList<>();
        urls.add(serverJar.toUri().toURL());
        Path libraries = config.serverDir().resolve("libraries");
        if (Files.isDirectory(libraries)) {
            try (Stream<Path> walk = Files.walk(libraries)) {
                for (Path jar : walk.filter(path -> path.getFileName().toString().endsWith(".jar")).toList()) {
                    urls.add(jar.toUri().toURL());
                }
            }
        }
        serverLoader = new URLClassLoader("msc-server", urls.toArray(URL[]::new), getClass().getClassLoader());
        mode = "直连（MSC 自建 loader）| " + serverJar.getFileName() + " + " + (urls.size() - 1) + " 个依赖";
        serverThread = new Thread(() -> runMain(CRAFTBUKKIT_MAIN, serverLoader), "Server thread");
        serverThread.setContextClassLoader(serverLoader);
        serverThread.start();
    }

    private void startViaPaperclip() throws Exception {
        paperclipLoader = new URLClassLoader("msc-paperclip",
                new URL[]{config.bundleJar().toUri().toURL()},
                EmbeddedPaperHost.class.getClassLoader());
        probe.track("paperclip", paperclipLoader);
        mode = "paperclip（服务端 loader 不归 MSC，只能事后找回）";
        serverThread = new Thread(() -> runMain("io.papermc.paperclip.Main", paperclipLoader), "Server thread");
        serverThread.setContextClassLoader(paperclipLoader);
        serverThread.start();
    }

    private void runMain(String mainClassName, ClassLoader loader) {
        try {
            Class<?> mainClass = Class.forName(mainClassName, true, loader);
            mainClass.getMethod("main", String[].class).invoke(null, (Object) new String[]{"--nogui"});
        } catch (Throwable failure) {
            bootFailure = failure;
            note("[MSC] " + mainClassName + " 线程异常终止: " + failure);
            failure.printStackTrace(realErr);
        }
    }

    /**
     * 宿主自己的诊断行。走 realOut 是因为 System.out 此刻可能已经是 tee ——
     * 从 tee 里再回调订阅者会绕回这里，形成自我刷屏；所以这两条路必须分开。
     */
    private void note(String line) {
        realOut.println(line);
        java.util.function.Consumer<String> sink = lineSink;
        if (sink != null) {
            try {
                sink.accept(line);
            } catch (RuntimeException subscriberBroke) {
                realErr.println("[MSC] 日志订阅者异常: " + subscriberBroke);
            }
        }
    }

    /**
     * 直连模式下 loader 已经在手里，这里只是等它真的把服起完；
     * paperclip 模式下它会在自己之上再造一层 loader，只能从线程的 contextClassLoader 里找。
     */
    public ClassLoader awaitServerLoader(long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        int poll = 0;
        while (System.currentTimeMillis() < deadline) {
            if (bootFailure != null) {
                note("[MSC] 服务端线程已异常终止: " + bootFailure);
                return null;
            }
            ClassLoader candidate = serverLoader != null ? serverLoader : serverLoaderOnThreadContext();
            String notReady = readinessFailure(candidate);
            if (notReady == null) {
                serverLoader = candidate;
                probe.track("server", candidate);
                return candidate;
            }
            lastReadinessFailure = notReady;
            if (poll % 20 == 0) {
                note("[MSC] 等待就绪 (" + poll / 2 + "s): " + notReady);
            }
            // 启动线程返回不等于开服失败：spin 把 tick 循环交给了自己的 TickThread("Server thread")，
            // 调用它的那个线程很快就返回。所以只有"启动线程返回了 + tick 线程不在 + 也没有服务端实例"
            // 连续几轮成立，才判开服失败 —— 少给一轮宽限就会把正常启动误判成失败（已实测）
            if (!serverThread.isAlive() && tickThread() == null && bukkitServerOrNull() == null) {
                if (++deadBootPolls >= 6) {
                    note("[MSC] 启动线程已返回、tick 线程与服务端实例都不存在 —— 服务器启动失败，"
                            + "判据停在: " + notReady + "；原因见日志尾部");
                    return null;
                }
            } else {
                deadBootPolls = 0;
            }
            poll++;
            Thread.sleep(500);
        }
        note("[MSC] 等到超时仍未就绪，最后一次原因: " + lastReadinessFailure);
        // 超时但 tick 线程还活着：把 loader 交出去，别把「慢」误判成「起不来」
        return serverLoader != null ? serverLoader
                : (tickThread() != null ? serverLoaderOnThreadContext() : null);
    }

    private ClassLoader serverLoaderOnThreadContext() {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            ClassLoader candidate = thread.getContextClassLoader();
            if (candidate != null && candidate != paperclipLoader) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 就绪判据是"开服流程走完了"，不是"能加载 org.bukkit.Bukkit"：
     * Bukkit.getServer() 在 world 还没加载时就已非 null，抓早了后面每一步都是假数据（已实测）。
     * 真信号在 NMS 对象上：MinecraftServer.isReady()（javap 确认 1.21.11 存在）。
     * 不满足时把原因原样交出去，不许静默 false —— 上一版问了个不存在的方法名，白等 240 秒。
     */
    private static String readinessFailure(ClassLoader loader) {
        if (loader == null) {
            return "服务端 loader 未出现";
        }
        Object server;
        try {
            Class<?> bukkit = Class.forName("org.bukkit.Bukkit", true, loader);
            server = bukkit.getMethod("getServer").invoke(null);
        } catch (Throwable failure) {
            return rootOf(failure);
        }
        if (server == null) {
            return "Bukkit.getServer() 仍是 null";
        }
        try {
            Object nms = findNmsServer(server, loader);
            if (nms == null) {
                return "从 " + server.getClass().getName() + " 取不到 MinecraftServer 实例";
            }
            boolean ready = (boolean) nms.getClass().getMethod("isReady").invoke(nms);
            return ready ? null : nms.getClass().getName() + ".isReady() = false（服务器仍在启动）";
        } catch (Throwable failure) {
            return rootOf(failure);
        }
    }

    private static String rootOf(Throwable failure) {
        Throwable root = failure;
        while (root.getCause() != null && root != root.getCause()) {
            root = root.getCause();
        }
        return root.getClass().getName() + ": " + root.getMessage();
    }

    /** 跨 classloader 只能反射：Bukkit 的类型属于服务端 loader，MSC 编译期看不见。 */
    public String describeServer() {
        if (serverLoader == null) {
            return "服务端 loader 未发现或未起完，bootFailure=" + bootFailure
                    + " 就绪判据最后一次失败于: " + lastReadinessFailure;
        }
        try {
            Class<?> bukkit = Class.forName("org.bukkit.Bukkit", true, serverLoader);
            String version = (String) bukkit.getMethod("getVersion").invoke(null);
            String apiVersion = (String) bukkit.getMethod("getBukkitVersion").invoke(null);
            Object server = bukkit.getMethod("getServer").invoke(null);
            int players = ((java.util.Collection<?>) bukkit.getMethod("getOnlinePlayers").invoke(null)).size();
            Thread tick = tickThread();
            return "跨 loader 取到服务端实例：version=" + version
                    + " api=" + apiVersion
                    + " 在线=" + players
                    + " | MinecraftServer 实现类=" + server.getClass().getName()
                    + " 其 loader=" + System.identityHashCode(server.getClass().getClassLoader())
                    + " | tick 线程=" + (tick == null ? "无"
                    : tick.getClass().getName() + "(" + tick.getName() + "#" + tick.getId()
                    + ") alive=" + tick.isAlive() + " daemon=" + tick.isDaemon());
        } catch (ReflectiveOperationException failure) {
            Throwable cause = failure instanceof java.lang.reflect.InvocationTargetException wrapped
                    ? wrapped.getCause()
                    : failure;
            return "反射调用 Bukkit 失败: " + failure + "；真实原因: " + cause;
        }
    }

    public void sendConsoleCommand(String line) throws IOException {
        consolePipe.commandSide().write((line + "\n").getBytes(StandardCharsets.UTF_8));
        consolePipe.commandSide().flush();
    }

    /**
     * 停服走 API 而不是控制台文本：内嵌时 `/stop` 在 handleConsoleInputs 里因
     * CommandSourceStack.getLevel() 为 null 抛 NPE（已实测），而控制台本来也不该是宿主的控制面。
     * 唯一的宿主入口是 MinecraftServer.halt(false)：它经 safeShutdown 把停服排给 tick 线程再 join，
     * 可以在 MSC 线程上调。另外两条都实测过是陷阱 ——
     * Bukkit.shutdown() 在非 tick 线程按设计抛 IllegalStateException（"No main thread"），
     * 直接反射 stopServer() 更糟：PlayerList.saveAll 走 MCUtil.ensureMain 等一个不会来的 tick 任务，
     * 永久死锁并触发 Watchdog 崩溃转储。
     */
    public String stopViaApi() {
        if (serverLoader == null) {
            return "无服务端 loader，无法通过 API 停止服务器";
        }
        String notReady = readinessFailure(serverLoader);
        if (notReady != null) {
            return "服务端未启动完成（" + notReady + "），拒绝停止：中途停止会在 MCUtil.ensureMain 死等（已实测）";
        }
        List<String> attempts = new ArrayList<>();
        try {
            Class<?> bukkit = Class.forName("org.bukkit.Bukkit", true, serverLoader);
            Object nms = findNmsServer(bukkit.getMethod("getServer").invoke(null), serverLoader);
            if (nms == null) {
                return "API 停止服务器未成功: " + List.of("找不到 MinecraftServer 实例");
            }
            attempts.add("停止前 " + serverFlags(nms));
            call(bukkit, "shutdown", attempts, NO_ARGS);
            if (!Boolean.TRUE.equals(serverFlag(nms, "isShutdown"))) {
                call(nms, "halt", attempts, BOOLEAN_ARG, false);
            }
            attempts.add("停止后 " + serverFlags(nms));
        } catch (Throwable failure) {
            attempts.add("Bukkit 路径失败: " + rootOf(failure));
        }
        return "服务器停止结果: " + attempts;
    }

    private static String serverFlags(Object nms) {
        return "isShutdown()=" + serverFlag(nms, "isShutdown")
                + " hasStopped()=" + serverFlag(nms, "hasStopped")
                + " isRunning()=" + serverFlag(nms, "isRunning");
    }

    private static Object serverFlag(Object nms, String name) {
        try {
            return nms.getClass().getMethod(name).invoke(nms);
        } catch (Throwable absent) {
            return "无此方法(" + absent.getClass().getSimpleName() + ")";
        }
    }

    private static final Class<?>[] NO_ARGS = new Class<?>[0];
    private static final Class<?>[] BOOLEAN_ARG = {boolean.class};

    /** receiver 传 Class 就是静态调用、传实例就是实例调用；每次尝试的结果都留在 attempts 里，不静默失败。 */
    private static void call(Object receiver, String name, List<String> attempts,
                             Class<?>[] parameterTypes, Object... arguments) {
        Class<?> owner = receiver instanceof Class<?> clazz ? clazz : receiver.getClass();
        Object target = receiver instanceof Class<?> ? null : receiver;
        try {
            owner.getMethod(name, parameterTypes).invoke(target, arguments);
            attempts.add(owner.getName() + "." + name + " 调用成功");
        } catch (NoSuchMethodException absent) {
            attempts.add(owner.getName() + "." + name + " 不存在");
        } catch (Throwable failure) {
            attempts.add(owner.getName() + "." + name + " 调用失败: " + rootOf(failure));
        }
    }

    private static Object findNmsServer(Object craftServer, ClassLoader loader) throws Exception {
        Class<?> nmsClass = Class.forName("net.minecraft.server.MinecraftServer", true, loader);
        for (java.lang.reflect.Method method : craftServer.getClass().getMethods()) {
            if (method.getParameterCount() == 0 && nmsClass.isAssignableFrom(method.getReturnType())) {
                method.setAccessible(true);
                return method.invoke(craftServer);
            }
        }
        for (java.lang.reflect.Field field : craftServer.getClass().getDeclaredFields()) {
            if (nmsClass.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                return field.get(craftServer);
            }
        }
        return null;
    }

    /** 供普查使用：release 之后这两个引用就没了，要在释放前取。 */
    public ClassLoader serverLoader() {
        return serverLoader;
    }

    public ClassLoader paperclipLoader() {
        return paperclipLoader;
    }

    /** 就绪判据最后一次失败的原因，用来区分"没起来"和"判据问错了"。 */
    public String readinessFailure() {
        return lastReadinessFailure;
    }

    /**
     * 摘掉服务端自己注册的 shutdown hook。
     * 这些 hook 既是 System.exit 的陷阱（Paper 的 ServerShutdownThread 只睡循环等服务器停，
     * 服务端还活着时退出就永久卡住），也是 loader 的钉子。
     */
    public List<String> dropHooksOwnedByServer() {
        return ThreadCensus.removeHooksFor(serverLoader, paperclipLoader);
    }

    /**
     * 收掉日志后端。
     * 停服之后 loader 里的钉子主要两类：还活着的线程池，和 log4j —— AsyncAppender 的分发线程
     * 与 LogManager 上下文都直接引用服务端的类，不收掉就别谈卸载。
     */
    public String closeLoggingBackend() {
        if (serverLoader == null) {
            return "无服务端 loader，日志后端不用收";
        }
        List<String> attempts = new ArrayList<>();
        try {
            Class<?> logManager = Class.forName("org.apache.logging.log4j.LogManager", true, serverLoader);
            call(logManager, "shutdown", attempts, NO_ARGS);
        } catch (Throwable failure) {
            attempts.add("log4j LogManager 路径失败: " + rootOf(failure));
        }
        return "日志后端: " + attempts;
    }

    /** Bukkit 实例，取不到就返回 null —— 用来区分"还在起"和"根本没起"。 */
    private Object bukkitServerOrNull() {
        if (serverLoader == null) {
            return null;
        }
        try {
            return Class.forName("org.bukkit.Bukkit", true, serverLoader).getMethod("getServer").invoke(null);
        } catch (Throwable failure) {
            return null;
        }
    }

    /**
     * 真正的服务端生命周期线程。
     * MinecraftServer.spin 自己 new 了 ca.spottedleaf.moonrise.common.util.TickThread("Server thread")
     * 就把 tick 循环交出去，调用 spin 的那个线程随即返回（javap 反汇编确认）。
     * 权威句柄在 MinecraftServer.serverThread 这个 public final 字段上，比按名字扫描可靠。
     */
    public Thread tickThread() {
        Object server = bukkitServerOrNull();
        if (server != null) {
            try {
                Object nms = findNmsServer(server, serverLoader);
                if (nms != null) {
                    Thread fromField = (Thread) nms.getClass().getField("serverThread").get(nms);
                    if (fromField != null) {
                        return fromField;
                    }
                }
            } catch (Throwable fallback) {
                note("[MSC] 读 MinecraftServer.serverThread 失败，退回按名字扫描: " + fallback);
            }
        }
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().equals("Server thread") && thread != serverThread) {
                return thread;
            }
        }
        return null;
    }

    /** 等的是 tick 线程，不是 MSC 启动的那个调用线程；返回一句话说清等了谁、等到什么状态。 */
    public String awaitTermination(long timeoutMs) throws InterruptedException {
        Thread tick = tickThread();
        Thread wait = tick != null ? tick : serverThread;
        if (wait == null) {
            return "无可等待的线程";
        }
        wait.join(timeoutMs);
        return "等待 " + wait.getName() + (tick != null ? "（tick 线程）" : "（启动线程，tick 线程已找不到）")
                + " 结束 = " + !wait.isAlive();
    }

    public List<String> recentLog() {
        synchronized (logRing) {
            return new ArrayList<>(logRing);
        }
    }

    /**
     * 服务端日志的一行行出口。UI 要把 MSC 自己的步骤和服务端输出按时间顺序排在同一块里，
     * 靠 recentLog() 的两段拼接做不到，所以在这里把每一行也交给宿主。
     */
    public void onLogLine(java.util.function.Consumer<String> sink) {
        lineSink = sink;
    }

    /** 焦点客户端走对象通道要的那个 MinecraftServer 实例；服务端没在跑就返回 null。 */
    public Object nmsServerOrNull() {
        Object server = bukkitServerOrNull();
        if (server == null || serverLoader == null) {
            return null;
        }
        try {
            return findNmsServer(server, serverLoader);
        } catch (Exception failure) {
            realErr.println("[MSC] 取 MinecraftServer 实例失败: " + rootOf(failure));
            return null;
        }
    }

    /** Bukkit.getVersion() 的原话，例如 "git-Paper-132 (MC: 1.21.11)"；拿不到就 null。 */
    public String serverVersion() {
        if (serverLoader == null) {
            return null;
        }
        try {
            return (String) Class.forName("org.bukkit.Bukkit", true, serverLoader)
                    .getMethod("getVersion").invoke(null);
        } catch (Throwable failure) {
            return null;
        }
    }

    /**
     * 服务端自己报的构建：牌子 + Minecraft 版本 + 构建号，三格都从 {@code ServerBuildInfo} 读，
     * 不从 {@code Bukkit.getVersion()} 那种给人看的整串里猜。loader 还没就位时回 null，
     * 调用方照实说「未取到」，别拿条目里的目标版本冒充跑起来的东西。
     */
    public String publishedBuild() {
        if (serverLoader == null) {
            return null;
        }
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try {
            // Paper 的 ServerBuildInfo 用 ServiceLoader 找实现，看的是线程上下文 loader；
            // 界面线程直接问会拿应用 loader，找不到实现还会把类初始化失败钉死。
            thread.setContextClassLoader(serverLoader);
            Class<?> api = Class.forName("io.papermc.paper.ServerBuildInfo", true, serverLoader);
            Object info = api.getMethod("buildInfo").invoke(null);
            String brand = (String) api.getMethod("brandName").invoke(info);
            String minecraft = (String) api.getMethod("minecraftVersionName").invoke(info);
            Object rawBuild = api.getMethod("buildNumber").invoke(info);
            String build = rawBuild instanceof java.util.OptionalInt number && number.isPresent()
                    ? " build " + number.getAsInt()
                    : " 构建号未公布";
            return brand + " " + minecraft + build;
        } catch (Throwable failure) {
            return null;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /** 焦点服务端对外公布的牌子：status 回包里 version.name 以它开头，ping 回来能认出这是 MSC 自己起的这台。 */
    public static final String FOCUS_BRAND_NAME = "PaperFocus";

    /**
     * 把服务端自己报的牌子改成 {@value #FOCUS_BRAND_NAME}。
     *
     * <p>status 里那行名字是 Paper 现场拼的（{@code getServerModName() + " " + getServerVersion()}，
     * javap 确认），前一半只读 {@code ServerBuildInfo.brandName()}，而那个实例被
     * {@code ServerBuildInfo$1Holder.INSTANCE} 这个 static final Optional 缓存着。三条更体面的路都堵死：
     * 记录的分量反射写不进去（实测 IllegalAccessException: Can not set final ... field）、
     * {@code java.util} 没开给反射（实测 InaccessibleObjectException，动不了 Optional 里面那格）、
     * 改 jar 里的 manifest 等于动别人下载的成品。剩下的只有一条：直接写那个静态字段，用 Unsafe 越过 final。
     * 换出去的实例只改 brandName，brandId 和其余分量原样交给构造器 —— Paper 内部认自己还是 Paper，
     * 变的只有对外报出去的那个词。改不动就照实说没改成，不假装生效。</p>
     */
    public String publishFocusBrand() {
        if (serverLoader == null) {
            return "服务端 loader 未发现，公布的牌子未改";
        }
        try {
            Class<?> api = Class.forName("io.papermc.paper.ServerBuildInfo", true, serverLoader);
            Object published = api.getMethod("buildInfo").invoke(null);
            String before = (String) api.getMethod("brandName").invoke(published);
            if (FOCUS_BRAND_NAME.equals(before)) {
                return "服务端公布的牌子已是 " + FOCUS_BRAND_NAME + "（同一进程里起第二台时不重复改）";
            }
            java.lang.reflect.Field cache = brandCache(api, published);
            sun.misc.Unsafe unsafe = unsafe();
            unsafe.putObject(unsafe.staticFieldBase(cache), unsafe.staticFieldOffset(cache),
                    java.util.Optional.of(withBrandName(published)));
            String after = (String) api.getMethod("brandName")
                    .invoke(api.getMethod("buildInfo").invoke(null));
            return "服务端公布的牌子: " + before + " -> " + after
                    + "（实例 " + published.getClass().getName() + "，缓存字段 "
                    + cache.getDeclaringClass().getSimpleName() + "." + cache.getName() + "）";
        } catch (Throwable failure) {
            return "牌子未改，服务端仍报原来的名字：" + rootOf(failure);
        }
    }

    /**
     * 找到缓存牌子的那个静态字段。先扫接口自己声明的嵌套类，扫不到再按 javap 读出来的名字点名；
     * 每一次尝试都留在话里，失败时能看见它问过谁。
     */
    private static java.lang.reflect.Field brandCache(Class<?> api, Object published) throws Exception {
        List<String> tried = new ArrayList<>();
        for (Class<?> nested : api.getDeclaredClasses()) {
            java.lang.reflect.Field found = optionalCacheHolding(nested, published, tried);
            if (found != null) {
                return found;
            }
        }
        String holder = api.getName() + "$1Holder";
        try {
            java.lang.reflect.Field found = optionalCacheHolding(
                    Class.forName(holder, true, api.getClassLoader()), published, tried);
            if (found != null) {
                return found;
            }
        } catch (ClassNotFoundException absent) {
            tried.add(holder + " 不存在");
        }
        throw new IllegalStateException("没找到缓存牌子的静态字段，试过 " + tried);
    }

    private static java.lang.reflect.Field optionalCacheHolding(Class<?> owner, Object published,
                                                                List<String> tried) {
        for (java.lang.reflect.Field field : owner.getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())
                    || field.getType() != java.util.Optional.class) {
                continue;
            }
            tried.add(owner.getSimpleName() + "." + field.getName());
            try {
                field.setAccessible(true);
                if (field.get(null) instanceof java.util.Optional<?> box && box.isPresent()
                        && published.getClass().isAssignableFrom(box.get().getClass())) {
                    return field;
                }
            } catch (Throwable blocked) {
                tried.add(owner.getSimpleName() + "." + field.getName() + " 问不到: " + blocked.getClass().getSimpleName());
            }
        }
        return null;
    }

    /** 照记录分量原样重建一份，只把 brandName 换掉；分量顺序按 getRecordComponents，不靠猜。 */
    private static Object withBrandName(Object published) throws Exception {
        Class<?> impl = published.getClass();
        if (!impl.isRecord()) {
            throw new IllegalStateException(impl.getName() + " 不是记录，没法只换 brandName");
        }
        java.lang.reflect.RecordComponent[] components = impl.getRecordComponents();
        Class<?>[] types = new Class<?>[components.length];
        Object[] values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            types[i] = components[i].getType();
            java.lang.reflect.Method accessor = components[i].getAccessor();
            accessor.setAccessible(true);
            values[i] = "brandName".equals(components[i].getName())
                    ? FOCUS_BRAND_NAME
                    : accessor.invoke(published);
        }
        java.lang.reflect.Constructor<?> constructor = impl.getDeclaredConstructor(types);
        constructor.setAccessible(true);
        return constructor.newInstance(values);
    }

    private static sun.misc.Unsafe unsafe() throws Exception {
        java.lang.reflect.Field theUnsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        return (sun.misc.Unsafe) theUnsafe.get(null);
    }

    /**
     * MSC 自己握着 loader 引用时，仪表读到的"泄漏"是我们造成的假象。
     * 测量卸载前必须先把这些引用交出去。
     * close() 还会释放 jar 的文件句柄 —— Windows 上不关就锁着文件，下次重启解不了补丁。
     */
    public void release() {
        closeQuietly(serverLoader);
        closeQuietly(paperclipLoader);
        serverLoader = null;
        paperclipLoader = null;
        serverThread = null;
        if (consolePipe != null) {
            consolePipe.closeQuietly();
            consolePipe = null;
        }
    }

    private static void closeQuietly(ClassLoader loader) {
        if (loader instanceof URLClassLoader urlLoader) {
            try {
                urlLoader.close();
            } catch (IOException ignored) {
                // 关不掉只是句柄晚点释放，不影响卸载测量
            }
        }
    }

    public void restoreConsole() {
        System.setOut(realOut);
        System.setErr(realErr);
    }

    private static final class PipedStreams {
        private final PipedInputStream serverSide;
        private final PipedOutputStream commandSide;

        PipedStreams() throws IOException {
            commandSide = new PipedOutputStream();
            serverSide = new PipedInputStream(commandSide, 64 * 1024);
        }

        InputStream serverSide() {
            return serverSide;
        }

        OutputStream commandSide() {
            return commandSide;
        }

        void closeQuietly() {
            try {
                commandSide.close();
            } catch (IOException ignored) {
                // 对端已经先关闭，无需处理
            }
        }
    }

    private final class ConsoleTee extends OutputStream {
        private final PrintStream sink;
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();

        ConsoleTee(PrintStream sink) {
            this.sink = sink;
        }

        @Override
        public void write(int byteValue) throws IOException {
            sink.write(byteValue);
            if (byteValue == '\n') {
                publishLine();
            } else if (byteValue != '\r') {
                pending.write(byteValue);
            }
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            for (int index = 0; index < length; index++) {
                write(bytes[offset + index]);
            }
        }

        @Override
        public void flush() {
            sink.flush();
        }

        private void publishLine() {
            String line = pending.toString(StandardCharsets.UTF_8);
            pending.reset();
            synchronized (logRing) {
                logRing.addLast(line);
                while (logRing.size() > LOG_RING_LIMIT) {
                    logRing.removeFirst();
                }
            }
            java.util.function.Consumer<String> sink = lineSink;
            if (sink != null && !line.isBlank()) {
                try {
                    sink.accept(line);
                } catch (RuntimeException subscriberBroke) {
                    // 日志订阅者不能把服务端的主循环带下水
                    realErr.println("[MSC] 日志订阅者异常: " + subscriberBroke);
                }
            }
        }
    }
}
