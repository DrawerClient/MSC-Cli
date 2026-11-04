package dev.msc.server;

import java.io.PrintStream;
import java.lang.management.ClassLoadingMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * 泄漏仪表：不靠感觉判断内嵌重启的代价，直接读数。
 * loadedClassCount 回落 + WeakReference 被清 = 类加载器真的卸载了；否则就是被钉住了。
 */
public final class LeakProbe {
    private final MemoryPoolMXBean metaspace;
    private final ClassLoadingMXBean classLoading = ManagementFactory.getClassLoadingMXBean();
    private final ReferenceQueue<ClassLoader> queue = new ReferenceQueue<>();
    private final List<Track> tracks = new ArrayList<>();
    /**
     * 构造时抓住原始 stdout。服务端起来以后 System.out 已经被 log4j 接管，
     * 那套异步 appender 在宿主 halt 时会把最后几行读数咽掉（实测"收线程后/强制 GC 后"两行丢失）。
     */
    private final PrintStream out = System.out;

    public LeakProbe() {
        metaspace = ManagementFactory.getMemoryPoolMXBeans().stream()
                .filter(pool -> "Metaspace".equals(pool.getName()))
                .findFirst()
                .orElse(null);
    }

    public void track(String name, ClassLoader loader) {
        if (loader != null) {
            tracks.add(new Track(name, new WeakReference<>(loader, queue)));
        }
    }

    public void report(String label) {
        long used = metaspace == null ? -1 : metaspace.getUsage().getUsed();
        out.printf("[LeakProbe] %-18s metaspace=%s loaded=%d totalLoaded=%d threads=%d%n",
                label,
                used < 0 ? "n/a" : (used / 1024 / 1024) + "MB",
                classLoading.getLoadedClassCount(),
                classLoading.getTotalLoadedClassCount(),
                Thread.activeCount());
        out.flush();
    }

    /** 反复 GC 并等待，返回仍被钉住的类加载器名字；空列表表示全部真的卸载了。 */
    public List<String> awaitUnload(long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            System.gc();
            Thread.sleep(250);
            while (queue.poll() != null) {
                // 让 Reference 进队即视为已回收，下面按 get()==null 统计
            }
            List<String> retained = retained();
            if (retained.isEmpty()) {
                return retained;
            }
        }
        return retained();
    }

    public List<String> retained() {
        List<String> out = new ArrayList<>();
        for (Track track : tracks) {
            if (track.ref().get() != null) {
                out.add(track.name());
            }
        }
        return out;
    }

    private record Track(String name, WeakReference<ClassLoader> ref) {
    }
}
