package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.scanner.MetadataScanner;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * ScanStage - 阶段 1-2：扫描与短编号
 *
 * 文档依据：03 号文档 14.1 节、5.4 节
 *
 * 职责：
 *   · 用 MetadataScanner 扫描 mods 目录
 *   · 为每个模组分配短编号（F-001 / N-001 / B-001）
 *
 * 不负责：
 *   · 解析 jar 细节（由 MetadataScanner 负责）
 *   · 预检与依赖解析（由后续阶段负责）
 */
public final class ScanStage {

    private ScanStage() {
    }

    /**
     * 扫描并分配短编号
     *
     * @param context 加载器上下文
     * @return 扫描结果
     */
    public static List<ModDescriptor> scan(LoaderContext context) {
        MetadataScanner scanner = new MetadataScanner(context.logger);
        List<ModDescriptor> mods = scanner.scan(context.paths.modsDir);

        context.logger.info(LogModule.Launcher, "========== 扫描结果 ==========");
        for (ModDescriptor mod : mods) {
            context.logger.info(LogModule.Launcher,
                    "[" + mod.getLoaderType().name() + "] "
                            + mod.getModId() + " v" + mod.getVersion()
                            + "  (" + mod.getJarFileName() + ")");
        }
        context.logger.info(LogModule.Launcher, "总计 " + mods.size() + " 个模组");

        assignShortIds(mods, context);
        return mods;
    }

    /**
     * 分配短编号
     *
     * 规则：
     *   · Forge → F，NeoForge → N，Fabric → B，未知 → U
     *   · 同类按扫描顺序从 001 递增
     */
    private static void assignShortIds(List<ModDescriptor> mods, LoaderContext context) {
        Map<LoaderTag, Integer> counters = new EnumMap<>(LoaderTag.class);

        for (ModDescriptor mod : mods) {
            LoaderTag tag = mod.getLoaderType();
            String prefix;
            switch (tag) {
                case FORGE:
                    prefix = "F";
                    break;
                case NEOFORGE:
                    prefix = "N";
                    break;
                case FABRIC:
                    prefix = "B";
                    break;
                default:
                    prefix = "U";
                    break;
            }

            int next = counters.getOrDefault(tag, 0) + 1;
            counters.put(tag, next);

            String shortId = String.format("%s-%03d", prefix, next);
            mod.setShortId(shortId);
        }

        context.logger.info(LogModule.Scanner,
                "短编号分配完成，共 " + mods.size() + " 项");
    }
}