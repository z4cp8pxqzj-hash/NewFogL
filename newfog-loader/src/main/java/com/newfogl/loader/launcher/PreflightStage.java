package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.preflight.FatalArbitrationError;
import com.newfogl.loader.preflight.PreFlightChecker;

import java.util.List;

/**
 * PreflightStage - 阶段 3：静态预检
 *
 * 文档依据：03 号文档 7.1 节
 *
 * 职责：
 *   · 调用五道红线预检
 *
 * 不负责：
 *   · 异常翻译（FatalArbitrationError 直接向上抛，由管线映射退出码 1）
 */
public final class PreflightStage {

    private PreflightStage() {
    }

    /**
     * 执行预检
     *
     * @param context 加载器上下文
     * @param mods    扫描结果
     * @throws FatalArbitrationError 预检发现不可继续的问题
     */
    public static void check(LoaderContext context, List<ModDescriptor> mods)
            throws FatalArbitrationError {
        PreFlightChecker checker = new PreFlightChecker(context.logger);
        checker.check(mods, context.paths.cacheDir, context.arguments.instance);
        context.logger.info(LogModule.PreFlight, "静态预检通过");
    }
}