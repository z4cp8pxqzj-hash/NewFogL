package com.newfogl.loader.launcher;

import com.newfogl.loader.deploy.CacheValidator;
import com.newfogl.loader.deploy.DeployManifestWriter;
import com.newfogl.loader.deploy.FingerprintGenerator;
import com.newfogl.loader.deploy.ModDeployer;
import com.newfogl.loader.deploy.ModIniWriter;
import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.sandbox.SandboxPlanner;
import com.newfogl.loader.sandbox.SharedLibraryResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * DeployStage - 阶段 6-8：沙盒规划、指纹校验、部署
 *
 * 文档依据：03 号文档 10.1、9.3、9.4 节
 *
 * 职责：
 *   · 识别共享库并规划沙盒
 *   · 生成指纹并比对缓存，必要时执行部署
 *
 * 不负责：
 *   · 依赖解析（阶段 4）
 *   · 拉起游戏（阶段 10）
 */
public final class DeployStage {

    private DeployStage() {
    }

    /** 沙盒规划结果 */
    public static final class Sandbox {
        public final List<SandboxPlanner.SandboxPlan> plans;

        public Sandbox(List<SandboxPlanner.SandboxPlan> plans) {
            this.plans = plans;
        }
    }

    /** 部署结果 */
    public static final class Deployed {
        /** 部署区现有文件数（命中缓存时为目录内文件数） */
        public final int fileCount;

        public Deployed(int fileCount) {
            this.fileCount = fileCount;
        }
    }

    /** 部署失败（sandboxPhase 用于区分退出码 4 / 3） */
    public static final class DeployException extends Exception {
        public final boolean sandboxPhase;

        public DeployException(String message, boolean sandboxPhase) {
            super(message);
            this.sandboxPhase = sandboxPhase;
        }
    }

    /**
     * 阶段 6：沙盒规划
     */
    public static Sandbox planSandbox(LoaderContext context, List<ModDescriptor> mods)
            throws DeployException {
        try {
            SharedLibraryResolver.Result shared = SharedLibraryResolver.resolve(mods);
            context.logger.info(LogModule.Arbiter,
                    "共享库识别: " + shared.getSharedLibs().size() + " 个");

            List<SandboxPlanner.SandboxPlan> plans = SandboxPlanner.plan(mods);
            for (SandboxPlanner.SandboxPlan plan : plans) {
                context.logger.info(LogModule.Arbiter,
                        "沙盒 [" + plan.getClassLoaderName() + "]: "
                                + plan.getMods().size() + " 个模组");
            }
            return new Sandbox(new ArrayList<>(plans));
        } catch (RuntimeException e) {
            throw new DeployException("沙盒规划失败: " + e.getMessage(), true);
        }
    }

    /**
     * 阶段 7-8：指纹校验与部署
     */
    public static Deployed deploy(LoaderContext context, List<ModDescriptor> mods)
            throws DeployException {
        try {
            Path cacheDir = context.paths.cacheDir;
            Path deployedDir = context.paths.deployedModsDir;

            String fingerprint = FingerprintGenerator.generate(mods);
            context.logger.info(LogModule.Deploy,
                    "计算指纹: " + fingerprint.substring(0, 16) + "...");

            CacheValidator.Verdict verdict = CacheValidator.validate(cacheDir, fingerprint);
            context.logger.info(LogModule.Deploy, "缓存判定: " + verdict.name());

            if (verdict == CacheValidator.Verdict.MATCH
                    && verifyDeployedJars(cacheDir, mods, context.logger)) {
                context.logger.info(LogModule.Deploy, "指纹一致，跳过部署");
                // 让启动器确认这是内容级哈希比对的结果，而不是文件存在判定
                StateReporter.state("CACHE_MATCH", "");
            } else {
                StateReporter.state("CACHE_MISS", "");
                ModDeployer deployer = new ModDeployer(context.logger);
                ModDeployer.Result result = deployer.deploy(mods, cacheDir);
                // M04-001：任何模组失败都不写清单、不封指纹——失败一旦
                // 被封存成"成功"，下次启动指纹比对 MATCH 会跳过部署，
                // 缺失模组永不重试。按部署失败上抛（退出码 3），本轮
                // 不落盘任何成功状态，下次启动从 MISS 全量重部署
                if (result.getFailed() > 0) {
                    throw new DeployException("部署失败 " + result.getFailed()
                            + " 个模组，样例: " + String.join("；", result.getFailedSamples())
                            + "（未写部署清单与缓存指纹，下次启动将全量重部署）", false);
                }
                DeployManifestWriter.write(cacheDir, result.getMappings(), context.logger);
                CacheValidator.writeFingerprint(cacheDir, fingerprint);
            }

            // 纯存表单：以源目录为准写 mod.ini（NewFogL/{实例}/mod.ini），无人调用
            ModIniWriter.write(context.paths.modsDir, mods, context.logger);

            return new Deployed(countFiles(deployedDir));
             } catch (RuntimeException e) {
            throw new DeployException("部署失败: " + e.getMessage(), false);
        }
    }

    private static int countFiles(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            return (int) stream.filter(Files::isRegularFile).count();
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * 缓存命中后的部署区轻量存在性复查（M04-026 方案 a）
     *
     * 文档依据：03 号文档 9.2 节（缓存命中前提）、12 号文档（降级必须计数可见）
     *
     * 指纹一致只说明模组清单内容没变，不代表部署区文件还在（外部清理 / 移动 /
     * 手工删除）。复查按部署清单逐条核对部署区 jar 是否仍存在；任一缺失、
     * 清单条目数与模组数不符、或清单本身读不回来时返回 false，调用方按
     * MISS 全量重部署自愈。这没有改变"指纹 = 内容级哈希比对"的判定语义，
     * 只补上命中后的前置校验，不会把坏缓存继续当成功使用。
     *
     * @return true 复查通过，可信任缓存；false 降级重部署（原因已计数 + 样例记录）
     */
    private static boolean verifyDeployedJars(Path cacheDir,
                                              List<ModDescriptor> mods,
                                              NewFogLogger logger) {
        Path manifestPath = cacheDir.resolve(DeployManifestWriter.MANIFEST_FILE);
        if (!Files.isRegularFile(manifestPath)) {
            logger.warn(LogModule.Deploy, "缓存命中但部署清单缺失（"
                    + manifestPath.getFileName() + "），按 MISS 全量重部署");
            return false;
        }

        List<String> targets = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(manifestPath, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                // 清单由 DeployManifestWriter 手工拼接，target 行固定形如
                // "target": "<转义后的部署区绝对路径>"，无需完整 JSON 解析
                if (trimmed.startsWith("\"target\": \"")) {
                    String raw = trimmed.substring("\"target\": \"".length());
                    int end = raw.lastIndexOf('"');
                    if (end > 0) {
                        targets.add(unescape(raw.substring(0, end)));
                    }
                }
            }
        } catch (IOException e) {
            logger.warn(LogModule.Deploy, "缓存命中但部署清单读取失败: "
                    + e.getMessage() + "，按 MISS 全量重部署");
            return false;
        }

        // 历史清单（M04-001 修复前失败模组不进清单）或外部改动会造成条目数
        // 不符，重部署一次即自愈，也是期望的迁移路径
        if (targets.size() != mods.size()) {
            logger.warn(LogModule.Deploy, "缓存命中但清单条目数 " + targets.size()
                    + " 与模组数 " + mods.size() + " 不符，按 MISS 全量重部署");
            return false;
        }

        int missing = 0;
        List<String> samples = new ArrayList<>();
        for (String target : targets) {
            boolean present;
            try {
                present = Files.isRegularFile(Path.of(target));
            } catch (InvalidPathException e) {
                // 清单条目损坏（非法路径字符）按缺失计入
                present = false;
            }
            if (!present) {
                missing++;
                if (samples.size() < 5) {
                    samples.add(target);
                }
            }
        }
        if (missing > 0) {
            logger.warn(LogModule.Deploy, "缓存命中但部署区缺 " + missing
                    + " 个 jar，样例: " + String.join("；", samples)
                    + "，按 MISS 全量重部署");
            return false;
        }
        return true;
    }

    /**
     * DeployManifestWriter.escape 的对称反转义（清单 target 路径读取用）
     */
    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(++i);
                switch (next) {
                    case '"':
                        sb.append('"');
                        break;
                    case '\\':
                        sb.append('\\');
                        break;
                    case 'n':
                        sb.append('\n');
                        break;
                    case 'r':
                        sb.append('\r');
                        break;
                    case 't':
                        sb.append('\t');
                        break;
                    default:
                        sb.append(next);
                        break;
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}