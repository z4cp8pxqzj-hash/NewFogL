package com.newfogl.loader.bootstrap;

import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * GameBootstrap - 游戏进程内的引导入口
 *
 * 文档依据：03 号文档 11.2 节（沙盒隔离）、12.3 节（拉起游戏）、04 号文档 13.2 节（环境缺失处理）
 *
 * 职责：
 *   · 在游戏主类之前运行，先建立模组专属的类加载器
 *   · 把部署区里的 jar 交给该加载器，隔离模组自带的库
 *   · 设置线程上下文类加载器，再反射调用原版主类
 *   · 运行环境缺类时输出固定标记，供启动器捕获后引导用户换完整 JDK
 *
 * 不负责：
 *   · 扫描、预检、依赖排序与部署（由启动器侧各阶段完成）
 *   · 日志文件（本进程的 stdout 会被启动器转发进日志）
 *
 * 说明：
 *   · 本类必须由系统类加载器加载，因此它自身不能出现在部署区
 *   · 原版与 libraries 仍由系统类加载器提供，模组通过父委派解析到它们
 *   · 参数约定：--newfogl-mods=<部署区目录>，其余参数原样交给游戏
 *
 * 标记协议：
 *   · 启动器看到 "[NEWFOG_ENV] MISSING_MODULE" 即判定为运行环境缺失
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class GameBootstrap {

    private static final String MODS_PREFIX = "--newfogl-mods=";
    private static final String PREFIX = "[NewFog] ";
    private static final String ENV_TAG = "[NEWFOG_ENV] MISSING_MODULE ";

    private GameBootstrap() {
    }

    public static void main(String[] args) throws Throwable {
        String modsDir = null;
        List<String> gameArgs = new ArrayList<>();

        for (String arg : args) {
            if (arg != null && arg.startsWith(MODS_PREFIX)) {
                modsDir = arg.substring(MODS_PREFIX.length());
            } else {
                gameArgs.add(arg);
            }
        }

        try {
            launchGame(modsDir, gameArgs);
        } catch (Throwable t) {
            if (looksLikeEnvError(t)) {
                System.out.println(ENV_TAG + describe(t));
                System.out.flush();
            }
            throw t;
        }
    }

    /**
     * 建立沙盒并进入原版主类
     *
     * @param modsDir  部署区目录
     * @param gameArgs 游戏参数
     * @throws Throwable 游戏主类抛出的任何异常都原样上抛
     */
    private static void launchGame(String modsDir, List<String> gameArgs) throws Throwable {
        List<URL> modUrls = listModJars(modsDir);

        if (modUrls.isEmpty()) {
            System.out.println(PREFIX + "部署区没有模组，直接启动游戏");
        } else {
            // 子加载器只负责模组；原版与 libraries 走父加载器
            URLClassLoader sandbox = new URLClassLoader(
                    "NewFogSandbox",
                    modUrls.toArray(new URL[0]),
                    ClassLoader.getSystemClassLoader());
            Thread.currentThread().setContextClassLoader(sandbox);
            System.out.println(PREFIX + "沙盒装载 " + modUrls.size() + " 个模组");
        }

        // 用系统类加载器解析原版主类，避免被沙盒遮蔽
        Class<?> mainClass = Class.forName("net.minecraft.client.main.Main",
                true, ClassLoader.getSystemClassLoader());
        mainClass.getMethod("main", String[].class)
                .invoke(null, (Object) gameArgs.toArray(new String[0]));
    }

    /**
     * 判断异常链里是否有"环境缺失"类错误
     *
     * 典型场景：内置精简 JRE 缺模块、JDK 版本过低、运行库缺失
     *
     * @param throwable 待检查的异常
     * @return 命中返回 true
     */
    private static boolean looksLikeEnvError(Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (current instanceof InvocationTargetException) {
                current = current.getCause();
                continue;
            }

            String name = current.getClass().getName();
            if (name.equals("java.lang.NoClassDefFoundError")
                    || name.equals("java.lang.ClassNotFoundException")
                    || name.equals("java.lang.UnsupportedClassVersionError")
                    || name.equals("java.nio.charset.UnsupportedCharsetException")
                    || name.equals("java.lang.module.FindException")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 拼一句可读的缺失描述
     *
     * @param throwable 异常
     * @return "类名: 消息" 形式
     */
    private static String describe(Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; current.getCause() != null && depth < 8; depth++) {
            current = current.getCause();
        }

        String message = current.getMessage();
        String text = current.getClass().getName();
        if (message != null && !message.isEmpty()) {
            text += ": " + message;
        }
        return text;
    }

    /**
     * 列出部署区里的模组 jar
     *
     * @param modsDir 部署区目录
     * @return jar 的 URL 列表；目录不存在时返回空列表
     */
    private static List<URL> listModJars(String modsDir) {
        List<URL> urls = new ArrayList<>();
        if (modsDir == null || modsDir.isEmpty()) {
            return urls;
        }

        Path dir = Path.of(modsDir);
        if (!Files.isDirectory(dir)) {
            System.out.println(PREFIX + "部署区不存在: " + modsDir);
            return urls;
        }

        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> jars = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".jar"))
                    .collect(Collectors.toList());

            for (Path jar : jars) {
                urls.add(jar.toUri().toURL());
            }
        } catch (Exception e) {
            System.out.println(PREFIX + "读取部署区失败: " + e.getMessage());
        }
        return urls;
    }
}
