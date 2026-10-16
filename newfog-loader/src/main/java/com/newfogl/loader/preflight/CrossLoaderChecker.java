package com.newfogl.loader.preflight;

import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.scanner.ForbiddenCompatChecker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * CrossLoaderChecker - 红线2：缝合怪拦截
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.3 节
 *
 * 职责：
 *   · 调用 ForbiddenCompatChecker 检测每个模组
 *   · 检测到缝合怪时抛出 FatalArbitrationError
 *
 * 不负责：
 *   · 实际检测逻辑（由 ForbiddenCompatChecker 负责）
 *   · 中止启动（由 PreFlightChecker 捕获后处理）
 *
 * 检测规则：
 *   · 依赖 sinytra_connector / forgified-fabric-api
 *   · Forge/NeoForge 模组依赖 Fabric API
 *   · Fabric 模组依赖 Forge / NeoForge
 *
 * 被依赖：
 *   · PreFlightChecker - 六道红线第二道
 */
public class CrossLoaderChecker {

    /**
     * 检查是否存在跨加载器缝合怪
     *
     * @param mods 所有已解析的模组
     * @throws FatalArbitrationError 检测到缝合怪时抛出
     */
    public static void check(List<ModDescriptor> mods) {
        for (ModDescriptor mod : mods) {
            String reason = ForbiddenCompatChecker.check(mod);
            if (reason != null) {
                List<String> affected = new ArrayList<>();
                affected.add(mod.getJarFileName());

                String message = "模组 " + mod.getJarFileName()
                        + " 使用了跨加载器兼容层: " + reason;

                throw new FatalArbitrationError("CrossLoader", message, affected);
            }
        }
    }
}