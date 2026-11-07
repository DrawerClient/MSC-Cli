package dev.msc.server;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 运行中服务端的插件控制面：跨 classloader 反射 org.bukkit.plugin.PluginManager。
 *
 * 两条实测出来的规矩：
 * <ul>
 *   <li>1.21.11 的 JavaPluginLoader 已经没有 reloadPlugin(s) 了（javap 确认），
 *       所以「重载」只能是停用+启用，不是免费热更。</li>
 *   <li>启用/停用/载入都会发 Paper 的插件生命周期事件，事件要求主线程 —— 在 MSC 线程上直接调
 *       就是 IllegalStateException。全部经 MinecraftServer.executeIfPossible 排给 tick 线程，
 *       再等结果；等不到就把「排了但没跑完」原样报出来，不假装成功。</li>
 * </ul>
 */
public final class PluginControl {
    private static final long TICK_TIMEOUT_MS = 15_000;

    /**
     * 一次读取的结果：列表 + 「加载器到底连上没有」+ 一句实话。
     * connected=false 时 plugins 里可能还有上一次读到的东西，但不能再拿它当现状态。
     */
    public record View(List<LivePlugin> plugins, boolean connected, String note) {
        public static View unavailable(String note) {
            return new View(List.of(), false, note);
        }
    }

    /** 服务端里真实装载着的插件。jar 路径从 JavaPlugin.getFile() 取，取不到就留 null 而不是猜。 */
    public record LivePlugin(String name, String version, String mainClass, boolean enabled,
                             Path file, String note) {
    }

    /**
     * @param serverLoader 服务端自己的 classloader（MSC 编译期看不见 Bukkit，只能反射）
     * @param nmsServer    MinecraftServer 实例，用来把动作排给 tick 线程；null 表示服务端没在跑
     */
    public static View read(ClassLoader serverLoader) {
        if (serverLoader == null) {
            return View.unavailable("服务端 loader 未取到，插件列表需等服务端就绪");
        }
        Object manager;
        try {
            manager = pluginManager(serverLoader);
        } catch (Throwable failure) {
            return View.unavailable("取 Bukkit.getPluginManager() 失败: " + rootOf(failure));
        }
        List<LivePlugin> plugins = new ArrayList<>();
        try {
            Object[] loaded = (Object[]) manager.getClass().getMethod("getPlugins").invoke(manager);
            for (Object plugin : loaded) {
                plugins.add(describe(plugin));
            }
        } catch (Throwable failure) {
            return new View(plugins, false, "getPlugins() 失败: " + rootOf(failure));
        }
        plugins.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        return new View(plugins, true, plugins.isEmpty() ? "服务端未装载任何插件（plugins/ 空或全被依赖挡住）"
                : "反射读到 " + plugins.size() + " 个已装载插件");
    }

    private static Object pluginManager(ClassLoader loader) throws Exception {
        Class<?> bukkit = Class.forName("org.bukkit.Bukkit", true, loader);
        return bukkit.getMethod("getPluginManager").invoke(null);
    }

    private static LivePlugin describe(Object plugin) {
        String name = string(plugin, "getName", "?");
        String version = null;
        String mainClass = null;
        try {
            Object description = plugin.getClass().getMethod("getDescription").invoke(plugin);
            version = string(description, "getVersion", null);
            mainClass = string(description, "getMain", null);
        } catch (Throwable absent) {
            // 有些 Paper 插件不继承 JavaPlugin，getDescription() 会抛；这不算读不出名字
        }
        Path file = null;
        String note = null;
        try {
            Method getFile = findDeclared(plugin.getClass(), "getFile");
            if (getFile != null) {
                getFile.setAccessible(true);
                file = Path.of(((File) getFile.invoke(plugin)).toURI());
            } else {
                note = "拿不到 jar 路径（不是 JavaPlugin？）";
            }
        } catch (Throwable failure) {
            note = "jar 路径读失败: " + rootOf(failure);
        }
        boolean enabled;
        try {
            enabled = Boolean.TRUE.equals(plugin.getClass().getMethod("isEnabled").invoke(plugin));
        } catch (Throwable failure) {
            enabled = false;
            note = (note == null ? "" : note + " ") + "isEnabled() 读失败: " + rootOf(failure);
        }
        return new LivePlugin(name, version, mainClass, enabled, file, note);
    }

    /** 停用 → 启用。没有热重载 API，这就是唯一的「重载」，所以名字如实写成「重启」。 */
    public static String restart(ClassLoader loader, Object nms, String name) {
        return onTick(loader, nms, name, "重启", () -> {
            Object manager = pluginManager(loader);
            Object plugin = require(manager, name);
            call(manager, "disablePlugin", plugin);
            call(manager, "enablePlugin", plugin);
            return "已停用并重新启用 " + name + "（Paper 1.21.11 无 reload API，靠 disable+enable）";
        });
    }

    public static String enable(ClassLoader loader, Object nms, String name) {
        return onTick(loader, nms, name, "启用", () -> {
            Object manager = pluginManager(loader);
            call(manager, "enablePlugin", require(manager, name));
            return "已请求启用 " + name + "，实际状态看列表下一行";
        });
    }

    public static String disable(ClassLoader loader, Object nms, String name) {
        return onTick(loader, nms, name, "停用", () -> {
            Object manager = pluginManager(loader);
            call(manager, "disablePlugin", require(manager, name));
            return "已请求停用 " + name + "，实际状态看列表下一行";
        });
    }

    /**
     * 把磁盘上未装载的 jar 交给服务端装载并启用。
     *
     * expectedName 是磁盘描述符里的 name：Paper 开服时就会扫 plugins/ 并把 jar 装进
     * plugins/.paper-remapped/，所以界面上的「载入并启用」对这类 jar 一定不是「新载入」，
     * 硬调 loadPlugin 只会换来一句 InvalidPluginException。先按名字问过再决定说什么。
     */
    public static String load(ClassLoader loader, Object nms, Path jar, String expectedName) {
        return onTick(loader, nms, jar.getFileName().toString(), "载入", () -> {
            Object manager = pluginManager(loader);
            if (expectedName != null && !expectedName.isBlank()) {
                Object already = manager.getClass().getMethod("getPlugin", String.class)
                        .invoke(manager, expectedName);
                if (already != null) {
                    String file = jarOf(already);
                    if (!Boolean.TRUE.equals(already.getClass().getMethod("isEnabled").invoke(already))) {
                        call(manager, "enablePlugin", already);
                        return expectedName + " 服务端已装载（服务器启动时扫描 plugins/ 装入），本次仅启用"
                                + "（运行中的是 " + file + "）";
                    }
                    return expectedName + " 服务端已装载且在运行，无需「载入」——"
                            + "Paper 在服务器启动时已扫描过 plugins/（运行中的是 " + file + "）；"
                            + "更换 jar 后要生效请点「重启」，重启只重跑 disable+enable，不会重读磁盘上的新 jar";
                }
            }
            Object plugin = manager.getClass().getMethod("loadPlugin", File.class)
                    .invoke(manager, jar.toFile());
            String loadedName = plugin == null ? "?" : string(plugin, "getName", "?");
            call(manager, "enablePlugin", plugin);
            return "已载入并启用 " + loadedName + "（" + jar.getFileName() + "）";
        });
    }

    /** 运行中那份 jar 的路径，用来把「你以为载入的是它，其实跑的是 remapped 副本」说清楚。 */
    private static String jarOf(Object plugin) {
        try {
            Method getFile = findDeclared(plugin.getClass(), "getFile");
            if (getFile != null) {
                getFile.setAccessible(true);
                return String.valueOf(((File) getFile.invoke(plugin)).getPath());
            }
        } catch (Throwable absent) {
            // 拿不到路径不影响操作本身，少说一半句总比抛错好
        }
        return "路径读不出";
    }

    /** 卸掉运行中的插件 + 删文件只能删磁盘：Paper 没有卸载 loader 的 API，这里不假装能做到。 */
    public static String unload(ClassLoader loader, Object nms, String name) {
        return onTick(loader, nms, name, "停用", () -> {
            Object manager = pluginManager(loader);
            call(manager, "disablePlugin", require(manager, name));
            return "已停用 " + name
                    + "；jar 仍被服务端 loader 占用，删除文件要等服务器停止（Paper 未提供插件卸载 API）";
        });
    }

    private static Object require(Object manager, String name) throws Exception {
        Object plugin = manager.getClass().getMethod("getPlugin", String.class).invoke(manager, name);
        if (plugin == null) {
            throw new IllegalStateException("服务端内未注册名为 " + name + " 的插件（名字取自 plugin.yml 的 name）");
        }
        return plugin;
    }

    /**
     * Plugin 的类型属于服务端 loader，MSC 编译期根本看不见，所以按「单参数 + 实参能塞进去」找方法，
     * 而不是硬写 getMethod(name, Plugin.class)。
     */
    private static void call(Object receiver, String methodName, Object argument) throws Exception {
        for (Method method : receiver.getClass().getMethods()) {
            if (method.getName().equals(methodName) && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].isInstance(argument)) {
                method.invoke(receiver, argument);
                return;
            }
        }
        throw new NoSuchMethodException(receiver.getClass().getName() + "." + methodName + "(单参数) 不存在");
    }

    /**
     * 排到 tick 线程再等结果。nms 为 null 时明确拒绝：在没有服务端的情况下动插件状态
     * 只会得到一半生效的鬼状态，界面上宁可什么都不做。
     */
    private static String onTick(ClassLoader loader, Object nms, String subject, String verb, Callable<String> body) {
        if (loader == null) {
            return verb + " " + subject + " 失败：服务端 loader 未取到";
        }
        if (nms == null) {
            return verb + " " + subject + " 失败：服务端未运行（插件操作只能在运行中做）";
        }
        AtomicReference<String> outcome = new AtomicReference<>(verb + " " + subject + " 未产生结果");
        CountDownLatch done = new CountDownLatch(1);
        Runnable task = () -> {
            try {
                outcome.set(body.call());
            } catch (Throwable failure) {
                outcome.set(verb + " " + subject + " 失败: " + rootOf(failure));
            } finally {
                done.countDown();
            }
        };
        try {
            nms.getClass().getMethod("executeIfPossible", Runnable.class).invoke(nms, task);
        } catch (Throwable failure) {
            // tick 线程收不下就直接在本线程跑一次，至少把真实异常交给界面，而不是无声失败
            task.run();
            return outcome.get() + "（executeIfPossible 失败，退回 MSC 线程执行: " + rootOf(failure) + "）";
        }
        try {
            if (!done.await(TICK_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return verb + " " + subject + " 已排给 tick 线程，但 " + TICK_TIMEOUT_MS
                        + "ms 内未跑完（服务端卡顿或正在停止服务器）";
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return verb + " " + subject + " 等待被中断";
        }
        return outcome.get();
    }

    private static Method findDeclared(Class<?> type, String methodName) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredMethod(methodName);
            } catch (NoSuchMethodException absent) {
                // 继续往上找：getFile() 声明在 JavaPlugin，插件自己类里没有
            }
        }
        return null;
    }

    private static String string(Object target, String methodName, String fallback) {
        try {
            Object value = target.getClass().getMethod(methodName).invoke(target);
            return value == null ? fallback : value.toString();
        } catch (Throwable absent) {
            return fallback;
        }
    }

    private static String rootOf(Throwable failure) {
        Throwable root = failure;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }

    private PluginControl() {
    }
}
