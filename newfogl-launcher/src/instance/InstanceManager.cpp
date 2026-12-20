#include "instance/InstanceManager.h"

#include <QSettings>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "fs/FileUtil.h"

/**
 * InstanceManager.cpp - 实例生命周期管理实现
 *
 * 文档依据：04 号文档（启动器开发文档）12.2 节
 *
 * 职责：
 *   · 用 PathResolver 推导路径
 *   · 用 InstanceConfigIO 读写配置
 *   · 用 FileUtil 创建 / 删除目录
 *
 * 依赖：
 *   · InstanceManager.h
 *   · PathResolver / InstanceConfigIO / FileUtil / Logger
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Instance";

        /**
         * 取得实例的"存在标记"文件路径
         *
         * @param name 实例名
         * @return NewFogL\instances\{name}.json
         */
        std::string getInstanceMarkerPath(const std::string& name) {
            return PathResolver::getInstancesDir() + "\\" + name + ".json";
        }

    }

    bool InstanceManager::isValidInstanceName(const std::string& name) {
        // 非空、长度上限（与既有 UI 口径一致）
        if (name.empty() || name.size() > 64) return false;

        // 字符集与结构校验
        if (name.find("..") != std::string::npos) return false;
        const char first = name.front();
        const char last = name.back();
        if (first == '.' || first == ' ' || last == '.' || last == ' ') return false;
        for (unsigned char c : name) {
            if (c == '"' || c == '\\' || c == '/' || c == ':' || c == '*'
                    || c == '?' || c == '<' || c == '>' || c == '|' || c < 0x20) {
                return false;
            }
        }

        // Windows 保留名：按第一个点号前的基名、大小写不敏感比较
        const std::string base = name.substr(0, name.find('.'));
        static const char* kReserved[] = {
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
        };
        std::string upper;
        upper.reserve(base.size());
        for (char c : base) {
            upper.push_back(static_cast<char>(c >= 'a' && c <= 'z' ? c - 'a' + 'A' : c));
        }
        for (const char* reserved : kReserved) {
            if (upper == reserved) return false;
        }
        return true;
    }

    std::vector<InstanceConfig> InstanceManager::loadAll() {
        std::vector<InstanceConfig> result;

        std::string dir = PathResolver::getInstancesDir();
        if (!FileUtil::isDirectory(dir)) {
            Logger::instance().warn(kLogModule,
                "实例目录不存在，返回空列表: " + dir);
            return result;
        }

        std::vector<std::string> files = FileUtil::listFiles(dir);
        for (const auto& file : files) {
            if (file.size() < 5) continue;
            if (file.compare(file.size() - 5, 5, ".json") != 0) continue;

            InstanceConfig cfg = InstanceConfigIO::load(file);
            if (cfg.instanceName.empty()) {
                Logger::instance().warn(kLogModule,
                    "实例配置缺少 instanceName，跳过: " + file);
                continue;
            }
            result.push_back(cfg);
        }

        Logger::instance().debug(kLogModule,
            "扫描到 " + std::to_string(result.size()) + " 个实例");
        return result;
    }

    InstanceConfig InstanceManager::load(const std::string& name) {
        if (name.empty()) {
            Logger::instance().error(kLogModule,
                "InstanceManager::load 实例名为空");
            return InstanceConfig();
        }

        // 优先读 instances 目录下的副本
        std::string marker = getInstanceMarkerPath(name);
        if (FileUtil::exists(marker)) {
            return InstanceConfigIO::load(marker);
        }

        // 回退到 versions 目录下的主配置
        std::string main = PathResolver::getInstanceConfigPath(name);
        if (FileUtil::exists(main)) {
            return InstanceConfigIO::load(main);
        }

        Logger::instance().warn(kLogModule,
            "实例配置不存在: " + name);

        InstanceConfig cfg;
        cfg.instanceName = name;
        return cfg;
    }

    bool InstanceManager::save(const InstanceConfig& config) {
        if (config.instanceName.empty()) {
            Logger::instance().error(kLogModule,
                "InstanceManager::save 实例名为空");
            return false;
        }

        // 写主配置
        std::string main = PathResolver::getInstanceConfigPath(config.instanceName);
        std::string mainDir = PathResolver::getInstanceDir(config.instanceName);
        if (!FileUtil::createDirectories(mainDir)) {
            Logger::instance().error(kLogModule,
                "实例目录创建失败: " + mainDir);
            return false;
        }
        if (!InstanceConfigIO::save(main, config)) {
            return false;
        }

        // 写副本
        std::string marker = getInstanceMarkerPath(config.instanceName);
        if (!FileUtil::createDirectories(PathResolver::getInstancesDir())) {
            Logger::instance().error(kLogModule,
                "instances 目录创建失败");
            return false;
        }
        if (!InstanceConfigIO::save(marker, config)) {
            // M09-006 修复：主配置已落盘但副本失败，两份会长期不一致。
            // 回滚掉刚写的主配置（更旧的主配置被覆盖的场景下宁可回到
            // "无主配置、读旧副本"的状态，load 的优先级是副本在前，
            // 不会因此丢配置），把失败如实报给调用方
            Logger::instance().error(kLogModule,
                "实例配置副本写入失败，回滚主配置以保持两份一致: "
                + marker);
            FileUtil::deleteFile(main);
            return false;
        }

        Logger::instance().info(kLogModule,
            "实例已保存: " + config.instanceName);
        return true;
    }

    bool InstanceManager::remove(const std::string& name) {
        if (name.empty()) {
            Logger::instance().error(kLogModule,
                "InstanceManager::remove 实例名为空，拒绝执行");
            return false;
        }

        bool ok = true;

        // 1. instances 目录下的配置副本
        if (!FileUtil::deleteFile(getInstanceMarkerPath(name))) {
            ok = false;
        }

        // 2. versions 目录
        if (!FileUtil::deleteDirectory(
                PathResolver::getInstanceDir(name))) {
            ok = false;
        }

        // 3. cache 目录
        if (!FileUtil::deleteDirectory(
                PathResolver::getInstanceCacheDir(name))) {
            ok = false;
        }

        // 4. mods 目录
        std::string modsRoot = PathResolver::getModsDir() + "\\" + name;
        if (!FileUtil::deleteDirectory(modsRoot)) {
            ok = false;
        }

        // 5. logs 目录
        if (!FileUtil::deleteDirectory(
                PathResolver::getInstanceLogDir(name))) {
            ok = false;
        }

        // 6. QSettings 里的实例级配置
        // M09-006 修复：此前只有 UI 层删除时顺带清理，直接调
        // Manager::remove 的入口（导入失败清理、未来的 CLI 等）会残留
        // "instance/<name>/*" 键；统一在 Manager 层清，UI 只做入口
        {
            QSettings settings("NewFogL", "Launcher");
            settings.beginGroup(("instance/" + name).c_str());
            settings.remove("");
            settings.endGroup();
        }

        if (ok) {
            Logger::instance().info(kLogModule,
                "实例已删除: " + name);
        } else {
            Logger::instance().warn(kLogModule,
                "实例部分残留未删干净: " + name);
        }
        return ok;
    }

    bool InstanceManager::exists(const std::string& name) {
        if (name.empty()) return false;
        return FileUtil::exists(getInstanceMarkerPath(name));
    }

    bool InstanceManager::createInstanceDirectories(const std::string& name) {
        if (name.empty()) {
            Logger::instance().error(kLogModule,
                "createInstanceDirectories 实例名为空");
            return false;
        }

        bool ok = true;
        if (!FileUtil::createDirectories(
                PathResolver::getInstanceDir(name))) ok = false;

        if (!FileUtil::createDirectories(
                PathResolver::getInstanceCacheDir(name))) ok = false;

        if (!FileUtil::createDirectories(
                PathResolver::getInstanceModsDir(name))) ok = false;

        if (!FileUtil::createDirectories(
                PathResolver::getInstanceLogDir(name))) ok = false;

        if (ok) {
            Logger::instance().debug(kLogModule,
                "实例目录结构已创建: " + name);
        }
        return ok;
    }

}