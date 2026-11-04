package dev.msc.server;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 钉住类加载器的东西只有两类：还活着的线程，和注册进 JVM 的 shutdown hook。
 * 这里把两者按 loader 归类点名，不猜。
 */
public final class ThreadCensus {
    private final Map<ClassLoader, List<String>> byLoader;
    private final List<String> hookOwners;
    private final int threadCount;

    private ThreadCensus(Map<ClassLoader, List<String>> byLoader, List<String> hookOwners, int threadCount) {
        this.byLoader = byLoader;
        this.hookOwners = hookOwners;
        this.threadCount = threadCount;
    }

    public static ThreadCensus take(ClassLoader serverLoader, ClassLoader paperclipLoader) {
        Map<ClassLoader, List<String>> grouped = new IdentityHashMap<>();
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            ClassLoader loader = classify(thread, serverLoader, paperclipLoader);
            grouped.computeIfAbsent(loader, key -> new ArrayList<>()).add(thread.getName()
                    + (thread.isDaemon() ? "" : "[非守护]"));
        }
        List<String> hooks = enumerateShutdownHooks(serverLoader, paperclipLoader);
        return new ThreadCensus(grouped, hooks, Thread.getAllStackTraces().size());
    }

    /** 把线程归到它真正属于的加载器：先看 contextClassLoader，再看它自己那个 Runnable 的类。 */
    private static ClassLoader classify(Thread thread, ClassLoader serverLoader, ClassLoader paperclipLoader) {
        ClassLoader context = thread.getContextClassLoader();
        if (context != null && (context == serverLoader || context == paperclipLoader)) {
            return context;
        }
        ClassLoader owner = ownerOf(thread);
        if (owner != null) {
            return owner;
        }
        return context != null ? context : ClassLoader.getSystemClassLoader();
    }

    private static ClassLoader runnableLoaderOf(Thread thread) {
        try {
            Field target = Thread.class.getDeclaredField("target");
            target.setAccessible(true);
            Runnable runnable = (Runnable) target.get(thread);
            return runnable == null ? null : runnable.getClass().getClassLoader();
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }

    /**
     * 线程属于哪个 loader。
     * 先问 Thread.target（lambda / Runnable 包装的情况）；target 为空说明这个线程本身就是某个类的
     * 子类（比如 Paper 的 ServerShutdownThread 直接 extends Thread），那就只能问它自己的类属于谁 ——
     * 早先只认 target，把服务端注册的 hook 全当成"没有主人"，一个都没摘掉（已实测）。
     */
    private static ClassLoader ownerOf(Thread thread) {
        ClassLoader runnable = runnableLoaderOf(thread);
        return runnable != null ? runnable : thread.getClass().getClassLoader();
    }

    private static String describeOwner(ClassLoader loader, ClassLoader serverLoader, ClassLoader paperclipLoader) {
        if (loader == null) {
            return "引导/系统";
        }
        if (loader == serverLoader) {
            return "服务端";
        }
        if (loader == paperclipLoader) {
            return "paperclip";
        }
        return loader.getClass().getSimpleName() + "@" + Integer.toHexString(System.identityHashCode(loader));
    }

    private static List<String> enumerateShutdownHooks(ClassLoader serverLoader, ClassLoader paperclipLoader) {
        List<String> owners = new ArrayList<>();
        try {
            Class<?> hooksClass = Class.forName("java.lang.ApplicationShutdownHooks");
            Field hooksField = hooksClass.getDeclaredField("hooks");
            hooksField.setAccessible(true);
            Map<?, ?> hooks = (Map<?, ?>) hooksField.get(null);
            for (Object value : hooks.keySet()) {
                Thread hook = (Thread) value;
                owners.add(hook.getName() + " -> " + describeOwner(ownerOf(hook), serverLoader, paperclipLoader)
                        + " (" + hook.getClass().getName() + ")");
            }
        } catch (ReflectiveOperationException | RuntimeException blocked) {
            owners.add("无法枚举（需要 --add-opens java.base/java.lang=ALL-UNNAMED）: " + blocked.getClass().getSimpleName());
        }
        return owners;
    }

    public void print(java.io.PrintStream out) {
        out.println("[普查] 存活线程 = " + threadCount + "，按加载器分组：");
        List<Map.Entry<ClassLoader, List<String>>> entries = new ArrayList<>(byLoader.entrySet());
        entries.sort(Comparator.comparingInt(entry -> -entry.getValue().size()));
        for (Map.Entry<ClassLoader, List<String>> entry : entries) {
            out.println("       " + describe(entry.getKey()) + " × " + entry.getValue().size()
                    + " : " + String.join(", ", entry.getValue()));
        }
        out.println("[普查] shutdown hook（它们会把 loader 钉到 JVM 退出为止）：");
        for (String owner : hookOwners) {
            out.println("       " + owner);
        }
        out.flush();
    }

    private static String describe(ClassLoader loader) {
        if (loader == null) {
            return "bootstrap";
        }
        return loader.getClass().getSimpleName() + "@" + Integer.toHexString(System.identityHashCode(loader));
    }

    /**
     * 摘掉属于这些 loader 的 shutdown hook，返回被摘掉的 hook 名。
     * 不摘就没法安全 System.exit：Paper 的 ServerShutdownThread 只是睡循环等服务器自己停，
     * 服务端还活着时退出会永久卡住它（实测卡了 13 分钟，得靠 taskkill）。
     */
    @SuppressWarnings("unchecked")
    public static List<String> removeHooksFor(ClassLoader... loaders) {
        List<String> removed = new ArrayList<>();
        try {
            Class<?> hooksClass = Class.forName("java.lang.ApplicationShutdownHooks");
            Field hooksField = hooksClass.getDeclaredField("hooks");
            hooksField.setAccessible(true);
            Map<Thread, Thread> hooks = (Map<Thread, Thread>) hooksField.get(null);
            for (Thread hook : new ArrayList<>(hooks.keySet())) {
                ClassLoader owner = ownerOf(hook);
                for (ClassLoader loader : loaders) {
                    if (loader != null && owner == loader) {
                        synchronized (hooksClass) {
                            hooks.remove(hook);
                        }
                        removed.add(hook.getName() + "(" + hook.getClass().getName() + ")");
                        break;
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException blocked) {
            removed.add("无法摘除（需要 --add-opens java.base/java.lang=ALL-UNNAMED）: "
                    + blocked.getClass().getSimpleName() + " " + blocked.getMessage());
        }
        return removed;
    }

    /** 把属于服务端 loader 的线程打断并限时等待，用来验证"残留线程是不是唯一钉子"。 */
    public static int reapServerThreads(ClassLoader serverLoader, ClassLoader paperclipLoader, long joinMs) {
        int reaped = 0;
        for (Thread thread : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
            ClassLoader owner = classify(thread, serverLoader, paperclipLoader);
            if (owner != serverLoader && owner != paperclipLoader) {
                continue;
            }
            if (thread == Thread.currentThread()) {
                continue;
            }
            thread.interrupt();
            try {
                thread.join(joinMs);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return reaped;
            }
            if (!thread.isAlive()) {
                reaped++;
            }
        }
        return reaped;
    }
}
