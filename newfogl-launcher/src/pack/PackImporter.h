#pragma once

#include <string>
#include <functional>

/**
 * PackImporter.h - 整合包导入器
 *
 * 文档依据：04 号文档（启动器开发文档）9.4 节
 *          01 架构文档 5.2 节
 *
 * 职责：
 *   · 识别 .nfp 与 PCL 系整合包（CurseForge / Modrinth / HMCL / MMC / MCBBS）
 *   · 校验整合包声明的 Minecraft 版本
 *   · 把包内文件按实例落点规则搬运到正确位置
 *   · 对只能在线上获取的文件生成 .pending 占位文件
 *
 * 不负责：
 *   · 联网下载缺失模组（当前版本只生成占位与说明）
 *   · 安装游戏本体与加载器
 *   · UI 交互（由 VersionSelectPage 负责）
 *
 * 依赖：
 *   · PendingMod - 占位文件读写
 *   · InstanceManager / JunctionSync
 *   · FileUtil / ProcessLauncher（调用 tar.exe 解压）
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

/**
 * 整合包类型
 */
enum class PackKind {
    Nfp,           // NewFogL 自有格式
    CurseForge,
    Modrinth,
    Hmcl,
    Mmc,
    Mcbbs,
    LauncherPack,  // 包里自带启动器，不能当整合包导入
    ClientFolder,  // 一整个游戏目录
    Unknown
};

struct ImportOptions {
    std::string sourceNfpPath;
    std::string targetInstanceName;        // 可为空：为空时按包内名字或文件名推导
    bool        allowForeignPack = false;  // 用户已确认继续导入非 NewFogL 包
};

struct ImportResult {
    bool        success = false;
    std::string instanceName;
    std::string errorMsg;

    bool        needsConfirm = false;   // 需要 UI 先弹确认框
    std::string confirmMessage;
    std::string packKindLabel;
    std::string gameVersion;            // 包内声明的 Minecraft 版本

    int         modCount = 0;           // 实际放进去的 jar 数量
    int         pendingCount = 0;       // 生成或声明的待下载文件数量
};

class PackImporter {
public:
    /**
     * 取得包类型的中文名
     *
     * @param kind 类型
     * @return 中文名
     */
    static std::string kindLabel(PackKind kind);

    /**
     * 导入整合包
     *
     * 文档依据：04 号文档 9.4 节
     *
     * @param options    导入选项
     * @param onProgress 进度回调（当前步骤描述），可为空
     * @return 导入结果
     *
     * 注意事项：
     *   · 第一次调用只做探测；若是外来包会返回 needsConfirm，
     *     此时不创建实例、不落盘
     *   · 版本不是 1.20.1 时直接返回失败，不进入确认流程
     *   · UI 确认后带 allowForeignPack = true 再调一次，才真正搬运
     */
    static ImportResult importPack(
        const ImportOptions& options,
        std::function<void(const std::string&)> onProgress);
};

}
