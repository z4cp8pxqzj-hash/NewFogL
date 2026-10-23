#include "core/PathResolver.h"

#include <windows.h>

#include "core/Constants.h"

/**
 * PathResolver.cpp - 路径推导实现
 *
 * 文档依据：04 号文档（启动器开发文档）5.4 节
 *
 * 职责：
 *   · 以 exe 所在目录为基准，推导 .minecraft 及所有子目录
 *   · 推导 NewFogL 配置目录及其下所有子目录
 *   · 推导特定实例的目录
 *
 * 不负责：
 *   · 创建目录（由调用方负责）
 *   · 校验目录是否存在（由调用方负责）
 *
 * 依赖：
 *   · Constants.h - 目录名常量与路径分隔符
 *   · <windows.h> - GetModuleFileNameW
 *
 * 被依赖：
 *   · main.cpp - 启动时打印关键路径
 *   · 后续所有需要文件路径的模块
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    // ============ 私有辅助 ============

    /**
     * 拼接两段路径，中间自动补一个反斜杠
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @param base 基础路径
     * @param sub  子路径
     * @return 拼接结果
     *
     * 注意事项：
     *   · base 为空时返回 sub，sub 为空时返回 base
     *   · base 末尾已是分隔符时不重复添加
     */
    std::string PathResolver::join(const std::string& base,
                                   const std::string& sub) {
        if (base.empty()) return sub;
        if (sub.empty()) return base;
        char last = base.back();
        if (last == '\\' || last == '/') {
            return base + sub;
        }
        return base + PATH_SEP + sub;
    }

    // ============ 基准 ============

    /**
     * 取得当前进程 exe 所在目录（不含尾部反斜杠）
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return exe 所在目录；失败时返回空字符串
     */
    std::string PathResolver::getExeDir() {
        // 必须用宽字符版本。
        // GetModuleFileNameA 返回的字节按系统 ANSI 编码（中文系统是 GBK），
        // 而项目内所有 std::string 路径统一约定为 UTF-8，
        // 两者混用会让中文目录变成乱码，后面 QDir 就找不到目录。
        constexpr DWORD kBufLen = 32768;
        wchar_t buf[kBufLen] = {};
        const DWORD len = GetModuleFileNameW(nullptr, buf, kBufLen);
        if (len == 0 || len >= kBufLen) {
            return "";
        }

        // 宽字符 -> UTF-8，与 QString::fromStdString 的约定对齐
        const int utf8Len = WideCharToMultiByte(
            CP_UTF8, 0, buf, static_cast<int>(len), nullptr, 0, nullptr, nullptr);
        if (utf8Len <= 0) {
            return "";
        }

        std::string fullPath(static_cast<size_t>(utf8Len), '\0');
        WideCharToMultiByte(CP_UTF8, 0, buf, static_cast<int>(len),
                            fullPath.data(), utf8Len, nullptr, nullptr);

        const size_t pos = fullPath.find_last_of("\\/");
        if (pos == std::string::npos) {
            return fullPath;
        }
        return fullPath.substr(0, pos);
    }

    /**
     * 取得 .minecraft 目录
     *
     * 文档依据：01 架构文档 1.1 节
     *
     * @return .minecraft 目录绝对路径
     *
     * 注意事项：
     *   · exe 本身就在 .minecraft 根（见 01 架构 1.1 节目录树），
     *     所以本方法等价于 getExeDir()
     *   · 保留独立方法是为了语义清晰：将来若 exe 位置改变，
     *     只需修改本方法，其他所有方法不动
     */
    std::string PathResolver::getMcDir() {
        return getExeDir();
    }

    // ============ .minecraft 下的子目录 ============

    /**
     * 取得 versions 目录
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return versions 目录绝对路径
     */
    std::string PathResolver::getVersionsDir() {
        return join(getMcDir(), DIR_VERSIONS);
    }

    /**
     * 取得 NewFogL 配置目录
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return NewFogL 配置目录绝对路径
     */
    std::string PathResolver::getNewFogLDir() {
        return join(getMcDir(), DIR_NEWFOGL);
    }

    /**
     * 取得 libraries 目录
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return libraries 目录绝对路径
     */
    std::string PathResolver::getLibrariesDir() {
        return join(getMcDir(), DIR_LIBRARIES);
    }

    /**
     * 取得 assets 目录
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return assets 目录绝对路径
     */
    std::string PathResolver::getAssetsDir() {
        return join(getMcDir(), DIR_ASSETS);
    }

    /**
     * 取得 runtime 目录（内嵌 JRE 释放位置）
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return runtime 目录绝对路径
     */
    std::string PathResolver::getRuntimeDir() {
        return join(getMcDir(), DIR_RUNTIME);
    }

    // ============ NewFogL 下的子目录 ============

    /**
     * 取得 NewFogL 主配置文件路径
     *
     * 文档依据：08 补充文档 2.1 节
     *
     * @return 配置文件绝对路径
     */
    std::string PathResolver::getConfigPath() {
        return join(getNewFogLDir(), "NewFogL-config.json");
    }

    /**
     * 取得 instances 目录（实例配置副本存放处）
     *
     * 文档依据：01 架构文档 1.1 节
     *
     * @return instances 目录绝对路径
     */
    std::string PathResolver::getInstancesDir() {
        return join(getNewFogLDir(), "instances");
    }

    /**
     * 取得 mod 源目录（用户放置 jar 的位置）
     *
     * 文档依据：01 架构文档 1.1 节
     *
     * @return mod 源目录绝对路径
     */
    std::string PathResolver::getModsDir() {
        return join(getNewFogLDir(), "mods");
    }

    /**
     * 取得共享缓存根目录
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return cache 目录绝对路径
     */
    std::string PathResolver::getCacheDir() {
        return join(getNewFogLDir(), "cache");
    }

    /**
     * 取得共享库目录
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return shared 目录绝对路径
     */
    std::string PathResolver::getSharedDir() {
        return join(getNewFogLDir(), "shared");
    }

    /**
     * 取得导出目录
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return exports 目录绝对路径
     */
    std::string PathResolver::getExportsDir() {
        return join(getNewFogLDir(), "exports");
    }

    /**
     * 取得导入暂存目录
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return imports 目录绝对路径
     */
    std::string PathResolver::getImportsDir() {
        return join(getNewFogLDir(), "imports");
    }

    /**
     * 取得日志目录
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return logs 目录绝对路径
     */
    std::string PathResolver::getLogsDir() {
        return join(getNewFogLDir(), "logs");
    }

    /**
     * 取得启动脚本目录
     *
     * 文档依据：02 号接口文档 6.1 节
     *
     * @return scripts 目录绝对路径
     */
    std::string PathResolver::getScriptsDir() {
        return join(getNewFogLDir(), "scripts");
    }

    /**
     * 取得背景图片目录
     *
     * 文档依据：04 号文档（启动器开发文档）5.4 节
     *
     * @return 背景图片目录绝对路径
     *
     * 注意事项：
     *   · 用户把图片放在这里，设置页扫描该目录并写入配置
     *   · 目录名按命名规范使用单数
     */
    std::string PathResolver::getBackgroundsDir() {
        return join(getNewFogLDir(), "background");
    }

    // ============ 特定实例的目录 ============

    /**
     * 取得指定实例的根目录（游戏进程看到的目录）
     *
     * 文档依据：01 架构文档 1.1 节
     *
     * @param name 实例名
     * @return 实例根目录绝对路径
     */
    std::string PathResolver::getInstanceDir(const std::string& name) {
        return join(getVersionsDir(), name);
    }

    /**
     * 取得指定实例的配置文件路径（实例目录内主文件）
     *
     * 文档依据：08 补充文档 3.1 节
     *
     * @param name 实例名
     * @return 实例配置文件绝对路径
     */
    std::string PathResolver::getInstanceConfigPath(const std::string& name) {
        return join(getInstanceDir(name), "instance.json");
    }

    /**
     * 取得指定实例的缓存目录
     *
     * 文档依据：01 架构文档 1.1 节
     *
     * @param name 实例名
     * @return 实例缓存目录绝对路径
     */
    std::string PathResolver::getInstanceCacheDir(const std::string& name) {
        return join(getCacheDir(), name);
    }

    /**
     * 取得指定实例的 mod 源目录（用户放入 jar 的位置）
     *
     * 文档依据：01 架构文档 1.1 节
     *
     * @param name 实例名
     * @return 实例 mod 源目录绝对路径
     */
    std::string PathResolver::getInstanceModsDir(const std::string& name) {
        return join(join(getModsDir(), name), "mods");
    }

    /**
     * 取得指定实例的日志目录
     *
     * 文档依据：01 架构文档 1.1 节
     *
     * @param name 实例名
     * @return 实例日志目录绝对路径
     */
    std::string PathResolver::getInstanceLogDir(const std::string& name) {
        return join(getLogsDir(), name);
    }

}