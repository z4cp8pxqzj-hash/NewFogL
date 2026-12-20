package com.newfogl.loader.preflight;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * MultiVersionChecker - 红线1：多版本拦截
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.2 节
 *
 * 职责：
 *   · 检测同一加载器下，同 modid 是否出现多个版本
 *   · 收集全部重复组，生成启停建议与依赖区间报告
 *   · 触发时抛出 FatalArbitrationError，并附带报告路径
 *
 * 不负责：
 *   · 中止启动（由 PreFlightChecker 捕获后处理）
 *   · 改名或删除文件（由启动器在玩家确认后执行）
 *   · 处理跨加载器重复（由 DuplicateChecker 负责）
 *
 * 判定规则：
 *   · 用 key = loaderType:modId 分组
 *   · 任何一组数量 > 1，判定为多版本冲突
 *   · 报告写入 cacheDir/multi-version-report.json，
 *     启动器凭该文件展示版本范围与推荐保留项
 *
 * 被依赖：
 *   · PreFlightChecker - 五道红线第一道
 */
public class MultiVersionChecker {

    /**
     * 检查是否存在多版本冲突
     *
     * @param mods     所有已解析的模组
     * @param cacheDir 缓存目录；为空时不写报告
     * @param instance 实例名，可为空
     * @param logger   日志器，可为空
     * @throws FatalArbitrationError 检测到多版本冲突时抛出
     */
    public static void check(List<ModDescriptor> mods,
                             Path cacheDir,
                             String instance,
                             NewFogLogger logger) {
        MultiVersionReport report = MultiVersionReport.collect(mods);
        if (report.isEmpty()) {
            return;
        }

        Path reportPath = null;
        if (cacheDir != null) {
            try {
                reportPath = report.write(cacheDir, instance);
                if (logger != null) {
                    logger.info(LogModule.PreFlight,
                            "多版本报告已写入: " + reportPath);
                }
            } catch (IOException e) {
                if (logger != null) {
                    // M03-014 修复：写盘失败时保留目标目录与异常类型——
                    // reportPath 为 null 后启动器不会拿到版本选择框，
                    // 这条 WARN 是失败路径唯一的留痕，必须够定位
                    logger.warn(LogModule.PreFlight,
                            "多版本报告写入失败（目录: " + cacheDir
                                    + "，原因: " + e.getClass().getSimpleName()
                                    + ": " + e.getMessage() + "），"
                                    + "启动器将拿不到版本选择报告");
                }
            }
        }

        throw new FatalArbitrationError(
                "MultiVersion",
                report.summary(),
                report.affectedJarFiles(),
                reportPath == null ? null : reportPath.toString());
    }

    /**
     * 兼容旧调用：不写报告
     *
     * @param mods 所有已解析的模组
     * @throws FatalArbitrationError 检测到多版本冲突时抛出
     */
    public static void check(List<ModDescriptor> mods) {
        check(mods, null, null, null);
    }
}
