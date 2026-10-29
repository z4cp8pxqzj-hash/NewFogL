package com.newfogl.loader.preflight;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.ModDescriptor;

import java.nio.file.Path;
import java.util.List;

/**
 * PreFlightChecker - 静态预检主控
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.1 节
 *
 * 职责：
 *   · 按固定顺序调用五道红线
 *   · 记录每道红线的检查结果
 *   · 任一红线触发即中止
 *
 * 执行顺序（不能变）：
 *   1. MultiVersionChecker    同加载器下同 modid 多版本
 *   2. CrossLoaderChecker     跨加载器缝合怪
 *   3. DependencyChecker      依赖缺失 / 版本不匹配 / 加载器归属不明
 *   4. SkinModChecker         套壳模组（字节码相似度 >85%）
 *   5. DuplicateChecker       同一 modid 跨多个加载器
 *
 * 被依赖：
 *   · Main - 启动流程阶段3
 */
public class PreFlightChecker {

    private final NewFogLogger logger;

    public PreFlightChecker(NewFogLogger logger) {
        this.logger = logger;
    }

    /**
     * 执行完整静态预检
     *
     * @param mods     所有已解析的模组
     * @param cacheDir 缓存目录（供 SkinModChecker 与多版本报告使用）
     * @throws FatalArbitrationError 任意一道红线触发时抛出
     */
    public void check(List<ModDescriptor> mods, Path cacheDir) {
        check(mods, cacheDir, null);
    }

    /**
     * 执行完整静态预检
     *
     * @param mods     所有已解析的模组
     * @param cacheDir 缓存目录（供 SkinModChecker 与多版本报告使用）
     * @param instance 实例名，用于多版本报告
     * @throws FatalArbitrationError 任意一道红线触发时抛出
     */
    public void check(List<ModDescriptor> mods, Path cacheDir, String instance) {
        logger.info(LogModule.PreFlight, "开始静态预检");

        runCheck("多版本拦截",
                () -> MultiVersionChecker.check(mods, cacheDir, instance, logger));
        runCheck("缝合怪拦截", () -> CrossLoaderChecker.check(mods, logger));
        runCheck("依赖模糊拦截", () -> DependencyChecker.check(mods, logger));
        runCheck("套壳模组拦截", () -> SkinModChecker.check(mods, cacheDir));
        runCheck("跨加载器重复拦截", () -> DuplicateChecker.check(mods));

        logger.info(LogModule.PreFlight, "静态预检通过");
    }

    /**
     * 执行一道红线，记录结果
     */
    private void runCheck(String name, Runnable check) {
        try {
            check.run();
            logger.info(LogModule.PreFlight, name + ": 通过");
        } catch (FatalArbitrationError e) {
            logger.error(LogModule.PreFlight, name + ": 失败");
            logger.error(LogModule.PreFlight, e.getLogMessage());
            throw e;
        }
    }
}