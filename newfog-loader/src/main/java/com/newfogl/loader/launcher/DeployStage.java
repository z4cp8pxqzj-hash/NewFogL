package com.newfogl.loader.launcher;

import com.newfogl.loader.deploy.CacheValidator;
import com.newfogl.loader.deploy.DeployManifestWriter;
import com.newfogl.loader.deploy.FingerprintGenerator;
import com.newfogl.loader.deploy.ModDeployer;
import com.newfogl.loader.deploy.ModIniWriter;
import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.sandbox.SandboxPlanner;
import com.newfogl.loader.sandbox.SharedLibraryResolver;

import java.io.IOException;
import java.nio.file.Files;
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

            if (verdict == CacheValidator.Verdict.MATCH) {
                context.logger.info(LogModule.Deploy, "指纹一致，跳过部署");
                // 让启动器确认这是内容级哈希比对的结果，而不是文件存在判定
                StateReporter.state("CACHE_MATCH", "");
            } else {
                StateReporter.state("CACHE_MISS", "");
                ModDeployer deployer = new ModDeployer(context.logger);
                ModDeployer.Result result = deployer.deploy(mods, cacheDir);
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
}