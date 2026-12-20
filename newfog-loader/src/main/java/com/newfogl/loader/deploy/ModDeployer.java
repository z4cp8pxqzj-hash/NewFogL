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

        /** 失败样例（最多 5 条，M04-001：失败必须计数+样例上报，不静默） */
        private final List<String> failedSamples;

        public Result(List<Mapping> mappings, int hardLinks, int copied, int failed,
                      List<String> failedSamples) {
            this.mappings = mappings;
            this.hardLinks = hardLinks;
            this.copied = copied;
            this.failed = failed;
            this.failedSamples = failedSamples == null ? List.of() : failedSamples;
        }

        public List<Mapping> getMappings() { return mappings; }
        public int getHardLinks() { return hardLinks; }
        public int getCopied() { return copied; }
        public int getFailed() { return failed; }
        public List<String> getFailedSamples() { return failedSamples; }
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
        // M04-001：失败必须计数+样例，交给上层判定是否阻断（不静默降级铁律）
        List<String> failedSamples = new ArrayList<>();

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
                if (failedSamples.size() < 5) {
                    failedSamples.add(mod.getJarFileName()
                            + "（创建部署子目录失败: " + targetDir + "）");
                }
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
                    if (failedSamples.size() < 5) {
                        failedSamples.add(mod.getJarFileName() + "（硬链接与复制均失败）");
                    }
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

        return new Result(mappings, hardLinks, copied, failed, failedSamples);
    }

    /**
     * 生成部署后的文件名
     * F-001 + jei → F001_jei.jar
     */
    private String buildNewFileName(ModDescriptor mod) {
        String shortId = mod.getShortId().replace("-", "");
        String modId = mod.getModId() == null ? "unknown" : sanitizeFileToken(mod.getModId());
        return shortId + "_" + modId + ".jar";
    }

    /**
     * 部署文件名成分清洗（M04-025）
     *
     * modId 来自模组清单（fabric.modjson / mods.toml），可能携带路径
     * 分隔符、盘符、冒号等 Windows 文件名非法字符，直接拼进部署文件名
     * 会写出部署子目录之外。白名单保留字母数字与 . _，其余替换 '_'；
     * 清洗发生时 WARN，全空回退 "unknown"
     */
    private String sanitizeFileToken(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        boolean changed = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
                changed = true;
            }
        }
        if (changed) {
            logger.warn(LogModule.Deploy,
                    "modId 含文件名非法字符，部署名已清洗: "
                            + raw + " -> " + sb);
        }
        return sb.length() == 0 ? "unknown" : sb.toString();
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
            // M04-008 修复：不跟随符号链接判定——指向外部目录的链接不再
            // 被当子目录清理，作为部署区内的普通条目删除（只删链接本体）
            if (Files.isDirectory(child, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(child)) {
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
     * 清空目录内容（目录本身保留）
     *
     * M04-024：嵌套子目录按 03 号文档 9.3"递归删除"口径清空，
     * 不再残留旧版布局的非空子目录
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
            stream.forEach(this::deleteRecursively);
        } catch (IOException e) {
            logger.warn(LogModule.Deploy, "清空部署目录失败: " + dir);
        }
    }

    /**
     * 递归删除一个条目（M04-008 / M04-024）
     *
     * 先尝试直接 delete：常规文件、链接、空目录一步完成；
     * 只有真实挂在本位的非空目录才抛 DirectoryNotEmptyException，
     * 届时再递归清空内容后删目录。符号链接 / 目录联接（junction）的
     * Files.delete 只删链接本体、不进入目标，天然不会越界删除部署区
     * 之外的目录；非空子目录按 03 号文档 9.3"递归删除"口径清空，
     * 不再残留嵌套旧目录。
     */
    private void deleteRecursively(Path path) {
        try {
            Files.delete(path);
        } catch (java.nio.file.DirectoryNotEmptyException nonEmpty) {
            try (Stream<Path> stream = Files.list(path)) {
                stream.forEach(this::deleteRecursively);
            } catch (IOException e) {
                logger.warn(LogModule.Deploy, "枚举部署子目录失败: " + path);
            }
            try {
                Files.delete(path);
            } catch (IOException e) {
                logger.warn(LogModule.Deploy, "删除部署子目录失败: " + path);
            }
        } catch (IOException e) {
            logger.warn(LogModule.Deploy, "删除旧文件失败: " + path);
        }
    }
}