package com.newfogl.loader.installer;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.util.ProxyBootstrap;
import com.newfogl.loader.version.RuntimeCatalog;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * InstallerCli - 安装器命令行入口
 *
 * 用法：
 *   java -cp newfog-loader.jar com.newfogl.loader.installer.InstallerCli \
 *        <forge|neoforge|fabric> <java.exe> <mcDir> [installerDir]
 *
 * 说明：
 *   · installerDir 省略时使用 <mcDir>\NewFogL\installers
 *   · 退出码：0 成功，1 参数错误，2 安装失败
 *   · 由启动器在拉起加载器之前调用；加载器主流程读到 .done 标记后直接复用
 */
public final class InstallerCli {

    private InstallerCli() {
    }

    public static void main(String[] args) {
        // 与加载器入口保持一致：控制台固定 UTF-8，避免中文乱码
        System.setOut(new PrintStream(
                new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(
                new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));

        ProxyBootstrap.apply();

        if (args.length < 3) {
            System.out.println("用法: InstallerCli <forge|neoforge|fabric> "
                    + "<java.exe> <mcDir> [installerDir]");
            System.exit(1);
            return;
        }

        LoaderKind kind = LoaderKind.fromString(args[0]);
        if (kind == null) {
            System.out.println("[错误] 未知加载器: " + args[0]);
            System.exit(1);
            return;
        }

        Path javaPath;
        Path mcDir;
        Path installerDir;
        try {
            // M01-002 修复：路径参数解析失败（空参数 / 非法字符）按
            // "参数错误"归类退出码 1，而不是让 InvalidPathException /
            // IllegalArgumentException 逃逸成 JVM 默认处理
            javaPath = Path.of(args[1]).toAbsolutePath();
            mcDir = Path.of(args[2]).toAbsolutePath();
            installerDir = (args.length >= 4)
                    ? Path.of(args[3]).toAbsolutePath()
                    : Path.of(InstallerCatalog.installerDirHint(mcDir.toString()));
        } catch (RuntimeException e) {
            System.out.println("[错误] 路径参数非法: " + e.getMessage());
            System.exit(1);
            return;
        }

        InstallerCatalog.Spec spec =
                InstallerCatalog.spec(kind, RuntimeCatalog.load(mcDir));
        if (spec == null) {
            System.out.println("[错误] 没有内置安装器清单: " + args[0]);
            System.exit(1);
            return;
        }

        NewFogLogger logger = null;
        InstallResult result;
        try {
            logger = new NewFogLogger(
                    mcDir.resolve("NewFogL").resolve("logs").resolve("installer.log"));
            result = new SilentLoaderInstaller(logger)
                    .install(spec, javaPath, mcDir, installerDir);
        } catch (IOException e) {
            System.out.println("[失败] 日志初始化失败: " + e.getMessage());
            System.exit(2);
            return;
        } catch (RuntimeException e) {
            // M01-002 修复：安装过程抛出的非 IO 运行时异常按"安装失败"
            // 归类退出码 2（docs/03 §11.3），不再以 JVM 默认退出码 1 逃逸
            System.out.println("[失败] 安装异常: " + e);
            System.exit(2);
            return;
        } finally {
            if (logger != null) logger.close();
        }

        System.out.println(result.success
                ? "[成功] " + result.versionId + " -> " + result.versionJson
                : "[失败] " + result.message);
        System.exit(result.success ? 0 : 2);
    }
}
