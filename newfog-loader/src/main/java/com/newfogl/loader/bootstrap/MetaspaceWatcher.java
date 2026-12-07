package com.newfogl.loader.bootstrap;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;

/**
 * MetaspaceWatcher - 游戏进程元空间采样器
 *
 * 职责：
 *   · 每 5 秒读取一次 JVM 的 Metaspace 使用量
 *   · 按固定前缀输出到 stdout，由加载器中转给启动器
 *   · 只在采样失败时静默退出，绝不影响游戏主流程
 *
 * 不负责：
 *   · 设置上限（由 JvmArgsBuilder 写入 -XX:MaxMetaspaceSize）
 *   · 强制停机（由启动器根据百分比决定是否提示）
 *
 * 输出协议：
 *   [NEWFOG_METASPACE] used=<字节> max=<字节> committed=<字节> pct=<百分比>
 *   · max 为 -1 表示没有上限；pct 为 -1 表示无法计算
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class MetaspaceWatcher {

    /** 输出前缀，加载器会原样转发 */
    public static final String PREFIX = "[NEWFOG_METASPACE]";

    /** 采样间隔 */
    private static final long INTERVAL_MS = 5000L;

    private MetaspaceWatcher() {
    }

    /**
     * 启动守护线程
     *
     * 说明：
     *   · 线程是 daemon，不阻止游戏退出
     *   · 任何异常（包括 java.management 模块缺失）都只结束采样，不冒泡
     */
    public static void start() {
        Thread watcher = new Thread(() -> {
            while (true) {
                try {
                    MemoryPoolMXBean pool = findMetaspacePool();
                    if (pool == null) {
                        return;
                    }

                    MemoryUsage usage = pool.getUsage();
                    if (usage == null) {
                        return;
                    }

                    long used = usage.getUsed();
                    long max = usage.getMax();
                    long committed = usage.getCommitted();
                    int pct = max > 0
                            ? (int) Math.min(100L, used * 100L / max)
                            : -1;

                    System.out.println(PREFIX
                            + " used=" + used
                            + " max=" + max
                            + " committed=" + committed
                            + " pct=" + pct);
                    System.out.flush();

                    Thread.sleep(INTERVAL_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Throwable ignored) {
                    // 采样失败不允许拖垮游戏
                    return;
                }
            }
        }, "NewFogMetaspaceWatcher");
        watcher.setDaemon(true);
        watcher.start();
    }

    /**
     * 找到 Metaspace 内存池
     *
     * @return 内存池；JVM 不提供时返回 null
     */
    private static MemoryPoolMXBean findMetaspacePool() {
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if ("Metaspace".equalsIgnoreCase(pool.getName())) {
                return pool;
            }
        }
        return null;
    }
}
