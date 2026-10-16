package com.newfogl.loader;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.scanner.MetadataScanner;

import java.nio.file.Path;
import java.util.List;

/**
 * Main - 加载器程序入口
 *
 * 文档依据：03 号文档（mod加载器开发文档）14.1 节
 *
 * 职责：
 *   · 解析命令行参数
 *   · 初始化日志
 *   · 串联 10 个阶段
 *
 * 阶段进度：
 *   [1] 扫描 mods        ✅ 已实现
 *   [2] 分配短编号        ⬜ 待实现
 *   [3] 静态预检          ⬜ 待实现
 *   [4] 依赖解析          ⬜ 待实现
 *   [5] 加载器优先级      ⬜ 待实现
 *   [6] 指纹比对          ⬜ 待实现
 *   [7] 部署              ⬜ 待实现
 *   [8] 沙盒规划          ⬜ 待实现
 *   [9] 生成启动脚本      ⬜ 待实现
 *   [10] 拉起游戏         ⬜ 待实现
 */
public class Main {

    public static void main(String[] args) {
        try {
            // ========== 解析命令行参数 ==========
            if (args.length < 1) {
                System.err.println("用法: java com.newfogl.loader.Main <mods目录>");
                System.exit(6);
            }
            Path modsDir = Path.of(args[0]);

            // ========== 初始化日志 ==========
            Path logPath = Path.of("newfog-loader/build/logs/runtime.log");
            NewFogLogger logger = new NewFogLogger(logPath);
            logger.info(LogModule.Launcher, "New Fog Loader v1.0.0 (Java 21)");
            logger.info(LogModule.Launcher, "mods 目录: " + modsDir.toAbsolutePath());

            // ========== 阶段1：扫描 mods ==========
            MetadataScanner scanner = new MetadataScanner(logger);
            List<ModDescriptor> mods = scanner.scan(modsDir);

            logger.info(LogModule.Launcher, "========== 扫描结果 ==========");
            for (ModDescriptor mod : mods) {
                logger.info(LogModule.Launcher,
                        "[" + mod.getLoaderType().name() + "] "
                        + mod.getModId() + " v" + mod.getVersion()
                        + "  (" + mod.getJarFileName() + ")");
            }
            logger.info(LogModule.Launcher, "总计 " + mods.size() + " 个模组");

            // ========== 阶段2：分配短编号 ==========
            // TODO: 等 MetadataScanner 扩展后调用

            // ========== 阶段3：静态预检 ==========
            // TODO: 等 PreFlightChecker 写完

            // ========== 阶段4：依赖解析 ==========
            // TODO: 等 TopologicalSorter 写完

            // ========== 阶段5~10 ==========
            // TODO: 逐步补充

            // ========== 收尾 ==========
            logger.info(LogModule.Launcher, "加载器完成（当前仅实现扫描阶段）");
            logger.close();

        } catch (Exception e) {
            System.err.println("加载器异常: " + e.getMessage());
            e.printStackTrace();
            System.exit(5);
        }
    }
}