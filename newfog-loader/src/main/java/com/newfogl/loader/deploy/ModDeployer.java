package com.newfogl.loader.deploy;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * ModDeployer - 部署主逻辑
 *
 * 文档依据：03 号文档 9.3 节、10.1 节（沙盒隔离）
 *
 * 职责：
 *   · 清理旧的部署区
 *   · 按加载器归属分子目录部署，避免不同加载器互相看到对方的 jar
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
 *       forge/F001_jei.jar
 *       neoforge/N001_mr_twilightforest_smithing.jar
 *       fabric/B001_sodium.jar
 *       newfog/X001_custom.jar
 *
 * 被依赖：
 *   · Main - 阶段7 部署
 */
public class ModDeployer {

    private static final String DEPLOYED_DIR_NAME = "mods-deployed";
    /** 四个部署子目录，清理时只动这四个 */
    private static final Set<String> LOADER_DIRS =
            Set.of("forge", "neoforge", "fabric", "newfog");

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
        Path deployedRoot = cacheDir.resolve(DEPLOYED_DIR_NAME);

        logger.info(LogModule.Deploy, "开始部署: " + mods.size() + " 个模组");
        prepareDirectories(deployedRoot);

        // 按短编号排序（部署顺序稳定）
        List<ModDescriptor> sorted = new ArrayList<>(mods);
        sorted.sort(Comparator.comparing(
                m -> m.getShortId() == null ? "" : m.getShortId()));

        List<Mapping> mappings = new ArrayList<>();
        int hardLinks = 0;
        int copied = 0;
        int failed = 0;
        int crossStore = 0;
        boolean crossWarned = false;
        List<String> copiedSamples = new ArrayList<>();

        for (ModDescriptor mod : sorted) {
            if (mod.getShortId() == null || mod.getJarPath() == null) {
                continue;
            }

            String loaderDir = loaderDirName(mod.getLoaderType());
            Path targetDir = deployedRoot.resolve(loaderDir);
            String newFileName = buildNewFileName(mod);
            Path target = targetDir.resolve(newFileName);

            try {
                Files.createDirectories(targetDir);
            } catch (IOException e) {
                failed++;
                logger.error(LogModule.Deploy,
                        "创建部署子目录失败: " + targetDir + "，" + e.getMessage());
                continue;
            }

            FileLinker.LinkResult result = FileLinker.linkOrCopy(mod.getJarPath(), target);

            switch (result) {
                case HARD_LINK:
                    hardLinks++;
                    logger.debug(LogModule.Deploy,
                            "硬链接: " + mod.getJarFileName() + " → " + loaderDir + "/" + newFileName);
                    break;
                case COPIED:
                    copied++;
                    // 跨卷是玩家最容易感知的性能问题：报出来，不静默降级
                    if (!FileLinker.isSameStore(mod.getJarPath(), targetDir)) {
                        crossStore++;
                        if (!crossWarned) {
                            crossWarned = true;
                            logger.warn(LogModule.Deploy,
                                    "检测到模组源目录与实例目录不在同一磁盘，"
                                    + "自动改用复制；本次启动可能比平时慢");
                        }
                    }
                    if (copiedSamples.size() < 5) {
                        copiedSamples.add(mod.getJarFileName() + " → "
                                + loaderDir + "/" + newFileName);
                    }
                    logger.debug(LogModule.Deploy,
                            "复制: " + mod.getJarFileName() + " → " + loaderDir + "/" + newFileName);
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
                "部署完成: 硬链接=" + hardLinks + ", 复制=" + copied
                        + "（跨卷=" + crossStore + "）, 失败=" + failed);
        if (copied > 0) {
            logger.warn(LogModule.Deploy,
                    "本次有 " + copied + " 个模组需要复制到实例目录（跨磁盘 "
                    + crossStore + " 个），启动会比平时慢一些");
            logger.debug(LogModule.Deploy,
                    "复制部署样例: " + String.join("；", copiedSamples));
        }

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
     * 加载器归属 → 部署子目录名
     *
     * @param tag 加载器标签
     * @return forge / neoforge / fabric / newfog
     */
    private String loaderDirName(LoaderTag tag) {
        if (tag == null) {
            return "newfog";
        }
        switch (tag) {
            case FORGE:    return "forge";
            case NEOFORGE: return "neoforge";
            case FABRIC:   return "fabric";
            default:       return "newfog";
        }
    }

    /**
     * 准备部署目录
     *
     * 清空四个加载器子目录，同时删除旧版布局遗留在根目录下的平铺文件，
     * 避免升级后旧 jar 和新的同名 jar 同时被加载。
     *
     * @param deployedRoot 部署区根目录
     */
    private void prepareDirectories(Path deployedRoot) {
        try {
            Files.createDirectories(deployedRoot);
        } catch (IOException e) {
            logger.error(LogModule.Deploy, "创建部署区失败: " + e.getMessage());
            return;
        }

        List<Path> children;
        try (Stream<Path> stream = Files.list(deployedRoot)) {
            children = stream.collect(Collectors.toList());
        } catch (IOException e) {
            logger.error(LogModule.Deploy, "读取部署区失败: " + e.getMessage());
            return;
        }

        for (Path child : children) {
            String name = child.getFileName().toString();
            if (Files.isDirectory(child)) {
                if (LOADER_DIRS.contains(name)) {
                    clearDirectory(child);
                }
            } else {
                try {
                    Files.deleteIfExists(child);
                    logger.debug(LogModule.Deploy, "清理旧版部署文件: " + name);
                } catch (IOException e) {
                    logger.warn(LogModule.Deploy, "删除旧版部署文件失败: " + name);
                }
            }
        }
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