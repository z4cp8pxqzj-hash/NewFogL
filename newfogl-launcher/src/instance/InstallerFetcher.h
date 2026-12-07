#pragma once

#include <string>

#include "core/RuntimeCatalog.h"

/**
 * InstallerFetcher.h - 三大加载器安装器的本地就位
 *
 * 文档依据：04 号文档（启动器开发文档）13.4 节、03 号文档第十一部分（安装器）
 *
 * 职责：
 *   · 按加载器查出安装器的文件名、官方地址、镜像地址与 SHA-1
 *   · 本地已有且 SHA-1 对得上时直接跳过，不重复下载
 *   · 优先释放 exe 内嵌的安装器（:/installers/<文件名>），离线也能装
 *   · 内嵌缺失或释放失败时，才联网下载到 {mcDir}\NewFogL\installers
 *   · 官方源失败时按镜像重试一次，日志里写明镜像来源
 *
 * 不负责：
 *   · 执行安装器（由加载器侧 InstallStage 调 SilentLoaderInstaller 负责）
 *   · 安装产物的合并与 .done 标记（由加载器侧 SilentLoaderInstaller 负责）
 *   · 版本 json 合并与启动命令（由加载器侧 LaunchStage 负责）
 *
 * 依赖：
 *   · net/FileDownloader - 流式下载、.part 改名、下载后校验
 *   · core/Sha1         - 本地文件的 SHA-1 校验
 *   · fs/FileUtil       - 存在性判断、目录创建、删除坏文件
 *   · core/Logger       - 过程日志
 *
 * 被依赖：
 *   · app/LaunchFlow - 拉起加载器前确保三家安装器就位
 *
 * 说明：
 *   · 版本字段统一来自 RuntimeCatalog（newfogl-runtime.json），
 *     与加载器侧的 com.newfogl.loader.installer.InstallerCatalog 同源
 *   · SHA-1 只对内置默认版本有效；自定义版本的校验值留空表示跳过校验
 *   · 镜像只作为官方源失败后的重试，不改变官方源的优先级
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    class InstallerFetcher {
    public:
        /**
         * 安装器存放目录
         *
         * 与加载器侧 InstallerCatalog.installerDirHint 保持一致
         *
         * @param mcDir .minecraft 根目录
         * @return {mcDir}\NewFogL\installers
         */
        static std::string installerDir(const std::string& mcDir);

        /**
         * 确保安装器文件就位
         *
         * @param loader       加载器名：forge / neoforge / fabric
         * @param installerDir 安装器目录（installerDir 的结果）
         * @param catalog      运行时版本清单，决定安装器版本与文件名
         * @param error        失败原因（输出），成功时不改
         * @return 文件已就位且校验通过返回 true；
         *         不需要安装器（newfog 等）也返回 true
         *
         * 注意事项：
         *   · 目录不存在会自动创建
         *   · 本地文件 SHA-1 不符时先删除再下载，避免半损坏文件被安装器复用
         *   · 清单里 SHA-1 为空（自定义版本）时跳过校验
         */
        static bool ensure(const std::string& loader,
                           const std::string& installerDir,
                           const RuntimeCatalog& catalog,
                           std::string& error);
    };

}
