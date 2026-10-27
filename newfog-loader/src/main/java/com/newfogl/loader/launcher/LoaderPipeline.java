package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.preflight.FatalArbitrationError;

import java.util.List;

/**
 * LoaderPipeline - 十个阶段的编排
 *
 * 文档依据：03 号文档 14.1 节、02 号接口文档 4.5 节
 *
 * 职责：
 *   · 按文档顺序调用各阶段类
 *   · 在每个阶段开始与结束时输出 [STATE] 行
 *   · 把阶段失败翻译成文档规定的退出码，并输出 [STATE] ABORT
 *
 * 不负责：
 *   · 各阶段内部算法（由各 Stage 类负责）
 *   · 进程退出（由 Main 负责）
 *
 * 退出码：
 *   · 0 成功、1 预检失败、2 依赖解析失败、3 部署失败、
 *     4 沙盒失败、5 内部错误、6 参数错误、7 游戏拉起失败、
 *     8 三大加载器安装失败
 */
public final class LoaderPipeline {

    private static final int EXIT_OK = 0;
    private static final int EXIT_PREFLIGHT_FAILED = 1;
    private static final int EXIT_RESOLVE_FAILED = 2;
    private static final int EXIT_DEPLOY_FAILED = 3;
    private static final int EXIT_SANDBOX_FAILED = 4;
    private static final int EXIT_INTERNAL_ERROR = 5;
    private static final int EXIT_LAUNCH_FAILED = 7;
    private static final int EXIT_INSTALL_FAILED = 8;

    private LoaderPipeline() {
    }

    /**
     * 执行全部阶段
     *
     * @param context 加载器上下文
     * @return 退出码
     */
    public static int run(LoaderContext context) {
        try {
            // ---------- 阶段 1-2：扫描与短编号 ----------
            StateReporter.state("SCAN_START", "");
            List<ModDescriptor> mods = ScanStage.scan(context);
            StateReporter.state("SCAN_DONE", String.valueOf(mods.size()));

            // ---------- 阶段 3：静态预检 ----------
            StateReporter.state("PREFLIGHT_START", "");
            PreflightStage.check(context, mods);
            StateReporter.state("PREFLIGHT_DONE", "PASS");

            // ---------- 阶段 4-5：依赖解析与优先级 ----------
            StateReporter.state("RESOLVE_START", "");
            ResolveStage.Result resolved = ResolveStage.resolve(context, mods);
            StateReporter.state("RESOLVE_DONE", "PASS");

            // ---------- 阶段 6：沙盒规划 ----------
            StateReporter.state("SANDBOX_START", "");
            DeployStage.Sandbox sandbox = DeployStage.planSandbox(context, mods);
            StateReporter.state("SANDBOX_DONE", "PASS");

            // ---------- 阶段 7-8：指纹校验与部署 ----------
            StateReporter.state("DEPLOY_START", "");
            DeployStage.Deployed deployed = DeployStage.deploy(context, mods);
            StateReporter.state("DEPLOY_DONE", String.valueOf(deployed.fileCount));

            // ---------- 阶段 8.5：三大加载器静默安装 ----------
            StateReporter.state("INSTALL_START", "");
            InstallStage.Result install = InstallStage.install(context);
            StateReporter.state("INSTALL_DONE",
                    install.installed ? install.versionId : "SKIP");

            // ---------- 阶段 9-10：启动计划与拉起游戏 ----------
            LaunchStage.Result launched = LaunchStage.launch(
                    context, mods, sandbox, resolved, deployed, install);

            return launched.gameExitCode;

        } catch (FatalArbitrationError e) {
            StateReporter.state("ABORT", safe(e.getMessage()));
            context.logger.error(LogModule.Launcher, "静态预检失败: " + e.getMessage());
            return EXIT_PREFLIGHT_FAILED;
        } catch (ResolveStage.ResolveException e) {
            StateReporter.state("ABORT", safe(e.getMessage()));
            context.logger.error(LogModule.Resolver, "依赖解析失败: " + e.getMessage());
            return EXIT_RESOLVE_FAILED;
        } catch (DeployStage.DeployException e) {
            StateReporter.state("ABORT", safe(e.getMessage()));
            context.logger.error(LogModule.Deploy, "部署失败: " + e.getMessage());
            return e.sandboxPhase ? EXIT_SANDBOX_FAILED : EXIT_DEPLOY_FAILED;
        } catch (InstallStage.InstallException e) {
            StateReporter.state("ABORT", safe(e.getMessage()));
            context.logger.error(LogModule.Launcher, "三大加载器安装失败: " + e.getMessage());
            return EXIT_INSTALL_FAILED;
        } catch (LaunchStage.LaunchException e) {
            StateReporter.state("ABORT", safe(e.getMessage()));
            context.logger.error(LogModule.Game, "拉起游戏失败: " + e.getMessage());
            return EXIT_LAUNCH_FAILED;
        } catch (Exception e) {
            StateReporter.state("ABORT", safe(e.getMessage()));
            context.logger.error(LogModule.Launcher, "加载器内部错误: " + e.getMessage());
            return EXIT_INTERNAL_ERROR;
        }
    }

    private static String safe(String value) {
        return (value == null || value.isEmpty()) ? "unknown" : value;
    }
}