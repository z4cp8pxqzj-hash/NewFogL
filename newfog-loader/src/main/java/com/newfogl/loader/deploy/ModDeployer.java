package com.newfogl.loader.deploy;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * ModDeployer - 部署主逻辑
 *
 * 文档依据：03 号文档（mod加载器开发文档）9.3 节
 *
 * 职责：
 *   · 清理旧的部署区
 *   · 按规则重命名：F001_jei.jar（短编号去掉横线 + 下划线 + modId）
 *   · 调用 FileLinker 硬链接或复制
 *   · 返回部署映射列表（供 DeployManifestWriter 写清单）
 *
 * 不负责：
 *   · 指纹比对（由 CacheValidator 负责）
 *   · 写清单文件（由 DeployManifestWriter 负责）
 *
 * 部署目录结构：
 *   {cacheDir}/mods-deployed/
 *       F001_jei.jar
 *       F002_geckolib.jar
 *       N001_mr_twilightforest_smithing.jar
 *       B001_jei.jar
 *       ...
 *
 * 被依赖：
 *   · Main - 阶段7 部署
 */
public class ModDeployer {

    private static final String DEPLOYED_DIR_NAME = "mods-deployed";

    /**
     * 一条部署映射（供清单使用）
     */
    public static class Mapping {

        private final String source;
        private final String target;
        private final String loader;
        private final String shortId;
        private final String modId;
        private final String hash;

        public Mapping(String source, String target, String loader,
                       String shortId, String modId, String hash) {
            this.source = source;
            this.target = target;
            this.loader = loader;
            this.shortId = shortId;
            this.modId = modId;
            this.hash = hash;
        }

        public String getSource() { return source; }
        public String getTarget() { return target; }
        public String getLoader() { return loader; }
        public String getShortId() { return shortId; }
        public String getModId() { return modId; }
        public String getHash() { return hash; }
    }

    /**
     * 部署结果
     */
    public static class Result {

        private final List<Mapping> mappings;
        private final int hardLinks;
        private final int copied;
        private final int failed;

        public Result(List<Mapping> mappings, int hardLinks, int copied, int failed) {
            this.mappings = mappings;
            this.hardLinks = hardLinks;
            this.copied = copied;
            this.failed = failed;
        }

        public List<Mapping> getMappings() { return mappings; }
        public int getHardLinks() { return hardLinks; }
        public int getCopied() { return copied; }
        public int getFailed() { return failed; }
    }

    private final NewFogLogger logger;

    public ModDeployer(NewFogLogger logger) {
        this.logger = logger;
    }

    /**
     * 执行部署
     *
     * @param mods     所有已解析的模组（短编号已分配）
     * @param cacheDir 缓存目录
     * @return 部署结果
     */
    public Result deploy(List<ModDescriptor> mods, Path cacheDir) {
        Path deployedDir = cacheDir.resolve(DEPLOYED_DIR_NAME);

        logger.info(LogModule.Deploy, "开始部署: " + mods.size() + " 个模组");

        // 1. 清理旧部署区
        clearDirectory(deployedDir);

        // 2. 按短编号排序（部署顺序稳定）
        List<ModDescriptor> sorted = new ArrayList<>(mods);
        sorted.sort(Comparator.comparing(
                m -> m.getShortId() == null ? "" : m.getShortId()));

        // 3. 逐个部署
        List<Mapping> mappings = new ArrayList<>();
        int hardLinks = 0;
        int copied = 0;
        int failed = 0;

        for (ModDescriptor mod : sorted) {
            if (mod.getShortId() == null || mod.getJarPath() == null) {
                continue;
            }

            String newFileName = buildNewFileName(mod);
            Path target = deployedDir.resolve(newFileName);

            FileLinker.LinkResult result = FileLinker.linkOrCopy(mod.getJarPath(), target);

            switch (result) {
                case HARD_LINK:
                    hardLinks++;
                    logger.debug(LogModule.Deploy,
                            "硬链接: " + mod.getJarFileName() + " → " + newFileName);
                    break;
                case COPIED:
                    copied++;
                    logger.debug(LogModule.Deploy,
                            "复制: " + mod.getJarFileName() + " → " + newFileName);
                    break;
                case FAILED:
                    failed++;
                    logger.error(LogModule.Deploy,
                            "部署失败: " + mod.getJarFileName());
                    continue;
            }

            mappings.add(new Mapping(
                    mod.getJarPath().toString(),
                    target.toString(),
                    mod.getLoaderType().name(),
                    mod.getShortId(),
                    mod.getModId(),
                    mod.getFileHash()
            ));
        }

        logger.info(LogModule.Deploy,
                "部署完成: 硬链接=" + hardLinks + ", 复制=" + copied + ", 失败=" + failed);

        return new Result(mappings, hardLinks, copied, failed);
    }

    /**
     * 生成部署后的文件名
     * F-001 + jei → F001_jei.jar
     */
    private String buildNewFileName(ModDescriptor mod) {
        String shortId = mod.getShortId().replace("-", "");
        String modId = mod.getModId() == null ? "unknown" : mod.getModId();
        return shortId + "_" + modId + ".jar";
    }

    /**
     * 清空目录（保留空目录）
     */
    private void clearDirectory(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            try {
                if (dir != null) {
                    Files.createDirectories(dir);
                }
            } catch (IOException e) {
                logger.error(LogModule.Deploy, "创建部署目录失败: " + e.getMessage());
            }
            return;
        }

        try (Stream<Path> stream = Files.list(dir)) {
            stream.forEach(path -> {
                try {
                    Files.delete(path);
                } catch (IOException e) {
                    logger.warn(LogModule.Deploy,
                            "删除旧文件失败: " + path.getFileName());
                }
            });
        } catch (IOException e) {
            logger.error(LogModule.Deploy, "清理部署目录失败: " + e.getMessage());
        }
    }
}