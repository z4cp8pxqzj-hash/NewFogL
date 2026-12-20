package com.newfogl.loader;

import com.newfogl.loader.launcher.LaunchArguments;
import com.newfogl.loader.launcher.LoaderContext;
import com.newfogl.loader.launcher.LoaderPaths;
import com.newfogl.loader.launcher.LoaderPipeline;
import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.util.ProxyBootstrap;
import com.newfogl.loader.version.LoaderVersion;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * Main - 加载器入口
 *
 * 文档依据：03 号文档 14.1 节、02 号接口文档 2.2 节
 *
 * 职责：
 *   · 固定 stdout / stderr 为 UTF-8
 *   · 解析命令行参数并校验必填项
 *   · 初始化日志，交给 LoaderPipeline 执行十个阶段
 *   · 把异常映射成文档规定的退出码
 *
 * 不负责：
 *   · 各阶段的具体算法（由五个 Stage 类负责）
 *   · 路径推导（由 LoaderPaths 负责）
 *   · [STATE] 输出格式（由 StateReporter 负责）
 *
 * 说明：
 *   · 参数错误退出码 6；预检失败 1；其余内部错误 5
 *   · 阶段自己的失败退出码由 LoaderPipeline 返回
 */
public final class Main {

    private static final int EXIT_ARGUMENT_ERROR = 6;
    private static final int EXIT_INTERNAL_ERROR = 5;

    private Main() {
    }

    public static void main(String[] args) {
        // 文档依据：02 接口文档 6.2（统一 UTF-8 无 BOM）
        System.setOut(new PrintStream(
                new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(
                new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));

        // 启动器已经把系统代理读成 host:port，这里统一应用到加载器的 HTTP 栈
        ProxyBootstrap.apply();

        LaunchArguments arguments;
        try {
            arguments = LaunchArguments.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("[ERROR] [Launcher] " + e.getMessage());
            System.exit(EXIT_ARGUMENT_ERROR);
            return;
        }

        final LoaderPaths paths = LoaderPaths.from(arguments);

        NewFogLogger logger = null;
        int exitCode = EXIT_INTERNAL_ERROR;
        try {
            logger = new NewFogLogger(paths.logFile);
            logger.info(LogModule.Launcher,
                    "New Fog Loader v" + LoaderVersion.VERSION + " (Java 21)");
            logger.info(LogModule.Launcher, "实例: " + arguments.instance);
            logger.info(LogModule.Launcher, "mods 目录: " + paths.modsDir);
            logger.info(LogModule.Launcher, "游戏目录: " + paths.gameDir);

            LoaderContext context = new LoaderContext(arguments, paths, logger);
            exitCode = LoaderPipeline.run(context);

            logger.info(LogModule.Launcher, "加载器结束，退出码: " + exitCode);
        } catch (Throwable t) {
            // 内部错误（L4）不降级：Error 也必须落到退出码 5。
            // 只 catch Exception 会让 OOM / NoClassDefFoundError 以 JVM 默认的
            // 退出码 1 冒出去，外层会把内部崩溃误判成普通失败
            String message = describe(t);
            if (logger != null) {
                try {
                    logger.error(LogModule.Launcher, "加载器异常: " + message);
                } catch (Throwable ignored) {
                    // OOM 时连日志缓冲都可能分配失败，stderr 随后兜底
                }
            }
            System.err.println("[ERROR] [Launcher] " + message);
            // M01-001 修复：L4 内部错误按规范输出完整堆栈到 stderr
            //（docs/07 §1.5 L4、docs/03 §14.2），只有"类名+消息"时
            // 线上无法定位。堆栈输出同样包在兜底 try 里：OOM 边缘下
            // getStackTrace 可能再次分配失败，失败不影响退出码 5 的收敛
            try {
                t.printStackTrace();
            } catch (Throwable ignored) {
                // 连堆栈都取不出来，保留上面的消息行即可
            }
            exitCode = EXIT_INTERNAL_ERROR;
        } finally {
            if (logger != null) {
                logger.close();
            }
        }

        System.exit(exitCode);
    }

    /**
     * 生成异常描述
     *
     * 说明：不依赖 getMessage() 非空，也不调用可能再次分配的格式化 API。
     *
     * @param t 异常或错误
     * @return 类型名加消息
     */
    private static String describe(Throwable t) {
        String message = t.getMessage();
        return message == null || message.isEmpty()
                ? t.getClass().getName()
                : t.getClass().getName() + ": " + message;
    }
}