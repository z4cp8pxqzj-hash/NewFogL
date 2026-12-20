#pragma once

#include <functional>
#include <string>

/**
 * RuntimeDeployer.h - 内置资源释放与校验
 *
 * 文档依据：01 架构文档 目录结构、04 号文档 启动流程
 *
 * 职责：
 *   · 把内嵌的 jre-17.zip、jre-21.zip 释放到 <exe目录>\runtime
 *   · 把内嵌的 newfog-loader.jar 与 newfog-forge-adapter.jar 释放到 <exe目录>\NewFogL\core
 *   · 校验自带环境：JRE 是否包含全部必需模块、两个加载器 jar 是否与内置版本一致
 *   · 缺失或校验失败时整体补全，补全后复检
 *
 * 说明：
 *   · JRE 校验跑 `java --list-modules`，逐项核对必需模块，
 *     而不只是看 java -version 能不能跑起来
 *   · 必需模块清单必须与 tools\prepare-runtime.ps1 的 $kModules 保持一致
 *
 * 不负责：
 *   · 生成压缩包（由 tools\prepare-runtime.ps1 完成）
 *   · 生成加载器 jar（由 textNewFogL-jar.bat 完成）
 *   · Java 版本选择（由启动流程按用途决定）
 *
 * 依赖：
 *   · PathResolver::getRuntimeDir / getNewFogLDir
 *   · ProcessLauncher（tar.exe 解压、java --list-modules 校验）
 *   · Sha1（判断加载器 jar 是否需要更新）
 *   · Logger
 *
 * 被依赖：
 *   · main.cpp - 启动时自动校验/补全
 *   · ui/SettingsPage - 手动校验并补全
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

/**
 * 自带环境校验结果
 */
struct EnvironmentStatus {
    bool jre17Ok   = false;
    bool jre21Ok   = false;
    bool loaderOk  = false;
    /** Forge 部署定位器适配 jar（core\newfog-forge-adapter.jar）是否就位 */
    bool adapterOk = false;

    /**
     * @return 四项全部通过返回 true
     */
    bool allOk() const { return jre17Ok && jre21Ok && loaderOk && adapterOk; }

    /**
     * @return 中文描述；全部通过时返回"自带环境完整"
     */
    std::string summary() const;
};

class RuntimeDeployer {
public:
    /**
     * 补全进度回调
     *
     * 说明：
     *   · 解压由 tar.exe 一次完成，拿不到字节级进度，因此按阶段上报
     *   · 回调可能在后台线程被调用，界面更新要自行投递回主线程
     *
     * @param percent 进度百分比，0~100
     * @param stage   当前阶段文字
     */
    using ProgressCallback = std::function<void(int percent, const std::string& stage)>;

    /**
     * 校验自带环境，不修改任何文件
     *
     * 校验内容：
     *   · jre-17 / jre-21：bin\java.exe 存在，
     *     且 `java --list-modules` 能以 0 退出并包含全部必需模块
     *   · NewFog 加载器 jar：存在且 SHA-1 与内嵌版本一致
     *
     * @return 各项校验结果
     */
    static EnvironmentStatus verify();

    /**
     * 确保 jre-17 与 jre-21 已部署
     *
     * @param error 失败原因
     * @return 成功或无需部署返回 true
     */
    static bool ensureDeployed(std::string& error);

    /**
     * 确保两个加载器 jar 已释放到 <exe目录>\NewFogL\core
     * （newfog-loader.jar 与 newfog-forge-adapter.jar，成对处理）
     *
     * @param error 失败原因
     * @return 成功或无需释放返回 true
     */
    static bool ensureLoaderDeployed(std::string& error);

    /**
     * 释放玩家可编辑的版本清单模板
     *
     * 说明：
     *   · 只在 {mcDir}\NewFogL\newfogl-runtime.json 缺失时写入，
     *     已存在的文件绝不覆盖，避免冲掉玩家改过的版本号
     *   · 模板内容与 C++ / Java 两侧 RuntimeCatalog 的默认值一致
     *   · 写失败不阻断启动，由调用方记录警告
     *
     * @param error 失败原因
     * @return 文件已存在或写入成功返回 true
     */
    static bool ensureConfigDeployed(std::string& error);

    /**
     * 把内嵌的依赖模组释放到实例 mods 目录
     *
     * @param loader  实例加载器，只有 fabric 需要内嵌依赖
     * @param modsDir 实例 mods 目录
     * @param error   失败原因
     * @return 成功或无需释放返回 true
     *
     * 说明：
     *   · 以文件名 + SHA-1 判断，内容一致就不重复拷贝
     *   · 资源目录里新增 jar 后无需改代码，启动时逐个补齐
     */
    static bool ensureBundledMods(const std::string& loader,
                                  const std::string& modsDir,
                                  std::string& error);

    /**
     * 校验并补全自带环境
     *
     * @param error      失败原因
     * @param onProgress 进度回调，可为空
     * @return 补全后校验通过返回 true
     *
     * 说明：
     *   · 只重建校验不通过的项，完整项不动
     *   · 补全后会再校验一次，避免"看似写入成功但实际不可用"
     */
    static bool repairAll(std::string& error,
                          const ProgressCallback& onProgress = {});
};

}
