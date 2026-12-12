package newfogl.fabricroom;

import net.fabricmc.loader.impl.util.log.LogCategory;
import net.fabricmc.loader.impl.util.log.LogHandler;
import net.fabricmc.loader.impl.util.log.LogLevel;

/**
 * StdoutLogHandler - 官方 fabric-loader 日志到标准输出
 *
 * 职责：
 *   · 把官方 Log 的输出转成游戏进程的 stdout 行，由启动器统一收进 runtime.log
 *
 * 说明：
 *   · 官方 Knot 自己带日志实现；我们只是替换输出端，过滤与格式仍由官方决定
 *   · 不加时间戳前缀：启动器已经给每行加过，重复加会串行
 *
 * @author NewFogL
 * @since 1.0.0
 */
final class StdoutLogHandler implements LogHandler {

    @Override
    public void log(long timestamp, LogLevel level, LogCategory category,
                    String message, Throwable t, boolean isConcat, boolean isDefault) {
        String line = "[Fabric/" + level.name() + "] " + message;
        if (isConcat) {
            System.out.print(line);
        } else {
            System.out.println(line);
        }
        if (t != null) {
            t.printStackTrace(System.out);
        }
    }

    @Override
    public boolean shouldLog(LogLevel level, LogCategory category) {
        // 与官方默认一致：INFO 及以上；DEBUG/TRACE 属于排查用，默认不刷
        return level.ordinal() >= LogLevel.INFO.ordinal();
    }

    @Override
    public void close() {
        // 标准输出不需要收尾
    }
}
