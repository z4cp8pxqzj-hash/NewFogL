#include "pack/PackImporter.h"

#include <windows.h>
#include <nlohmann/json.hpp>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "fs/FileUtil.h"
#include "instance/InstanceConfig.h"
#include "instance/InstanceManager.h"
#include "instance/JunctionSync.h"
#include "pack/ManifestValidator.h"
#include "process/ProcessLauncher.h"

/**
 * PackImporter.cpp - 整合包导入器实现
 *
 * 文档依据：04 号文档（启动器开发文档）9.4 节
 *
 * 职责：
 *   · 解压、校验、创建实例、复制文件、同步
 *
 * 依赖：
 *   · PackImporter.h
 *   · PathResolver / FileUtil / InstanceManager / JunctionSync
 *   · ProcessLauncher / Logger
 *   · <windows.h> / nlohmann-json
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Pack";

        std::string makeTempDir() {
            SYSTEMTIME st;
            GetLocalTime(&st);

            char buf[64];
            std::snprintf(buf, sizeof(buf), "imp_%04d%02d%02d_%02d%02d%02d",
                st.wYear, st.wMonth, st.wDay,
                st.wHour, st.wMinute, st.wSecond);

            std::string dir = PathResolver::getImportsDir() 
                            + "\\" + buf;
            FileUtil::createDirectories(dir);
            return dir;
        }

        bool unzipFile(const std::string& sourceNfp, const std::string& destDir) {
            // tar -x -f "source.nfp" -C "destDir"
            std::string cmd = "tar.exe -x -f \"" + sourceNfp + "\" -C \"" + destDir + "\"";
            ProcessResult res = ProcessLauncher::executeAndWait(cmd, "", nullptr);
            if (res.exitCode != 0) {
                Logger::instance().error(kLogModule, "解压失败: " + res.output);
                return false;
            }
            return true;
        }

        bool parseManifest(const std::string& tempDir, PackManifest& m) {
            std::string path = tempDir + "\\manifest.json";
            if (!FileUtil::exists(path)) {
                Logger::instance().error(kLogModule, "未找到 manifest.json");
                return false;
            }

            std::string content = FileUtil::readFile(path);
            try {
                nlohmann::json j = nlohmann::json::parse(content);
                m.formatVersion = j.value("formatVersion", 0);
                m.packName      = j.value("packName", "");
                m.packVersion   = j.value("packVersion", "");
                m.gameVersion   = j.value("gameVersion", "");
                m.loader        = j.value("loader", "");
                m.loaderVersion = j.value("loaderVersion", "");
                m.javaVersion   = j.value("javaVersion", 17);
                m.minMemory     = j.value("minMemory", "2G");
                m.recommendedMemory = j.value("recommendedMemory", "4G");
                
                if (j.contains("includes") && j["includes"].is_object()) {
                    auto& inc = j["includes"];
                    m.includes.saves         = inc.value("saves", false);
                    m.includes.resourcepacks = inc.value("resourcepacks", false);
                    m.includes.shaderpacks   = inc.value("shaderpacks", false);
                    m.includes.screenshots   = inc.value("screenshots", false);
                    m.includes.servers       = inc.value("servers", false);
                    m.includes.options       = inc.value("options", false);
                    m.includes.skins         = inc.value("skins", false);
                }
            } catch (const std::exception& e) {
                Logger::instance().error(kLogModule,
                    std::string("manifest.json 解析失败: ") + e.what());
                return false;
            }
            return true;
        }

    }

    ImportResult PackImporter::importPack(
        const ImportOptions& options,
        std::function<void(const std::string&)> onProgress) {

        ImportResult result;
        result.instanceName = options.targetInstanceName;

        auto report = [&](const std::string& msg) {
            Logger::instance().info(kLogModule, msg);
            if (onProgress) onProgress(msg);
        };

        // 1. 检查目标实例是否存在
        report("检查目标实例: " + options.targetInstanceName);
        if (InstanceManager::exists(options.targetInstanceName)) {
            result.errorMsg = "同名实例已存在: " + options.targetInstanceName;
            return result;
        }

        // 2. 创建临时解压目录
        report("创建临时目录...");
        std::string tempDir = makeTempDir();
        if (tempDir.empty()) {
            result.errorMsg = "无法创建临时目录";
            return result;
        }

        // 3. 解压
        report("正在解压...");
        if (!unzipFile(options.sourceNfpPath, tempDir)) {
            result.errorMsg = "解压失败，可能不是有效的 zip 文件";
            FileUtil::deleteDirectory(tempDir);
            return result;
        }

        // 4. 读取 manifest
        report("读取 manifest.json...");
        PackManifest m;
        if (!parseManifest(tempDir, m)) {
            result.errorMsg = "manifest.json 缺失或损坏";
            FileUtil::deleteDirectory(tempDir);
            return result;
        }

        // 5. 校验
        report("校验整合包信息...");
        std::string errMsg;
        if (!ManifestValidator::validate(m, errMsg)) {
            result.errorMsg = errMsg;
            FileUtil::deleteDirectory(tempDir);
            return result;
        }

        // 6. 创建实例配置
        report("创建实例配置...");
        InstanceConfig cfg;
        cfg.instanceName = options.targetInstanceName;
        cfg.gameVersion = m.gameVersion;
        cfg.loader = m.loader;
        cfg.loaderVersion = m.loaderVersion;
        cfg.javaVersion = m.javaVersion;
        cfg.minMemory = m.minMemory;
        cfg.maxMemory = m.recommendedMemory;

        InstanceManager::createInstanceDirectories(options.targetInstanceName);
        if (!InstanceManager::save(cfg)) {
            result.errorMsg = "创建实例配置失败";
            FileUtil::deleteDirectory(tempDir);
            return result;
        }

        // 7. 复制文件到实例目录
        std::string cacheDir = PathResolver::getInstanceCacheDir(options.targetInstanceName);
        
        report("复制模组文件...");
        // 7.1 mods
        std::string modsSrc = tempDir + "\\mods";
        if (FileUtil::exists(modsSrc)) {
            std::string modsDest = cacheDir + "\\mods-deployed";
            FileUtil::copyDirectory(modsSrc, modsDest);
        }

        // 7.2 configs
        std::string configsSrc = tempDir + "\\configs";
        if (FileUtil::exists(configsSrc)) {
            std::string configsDest = cacheDir + "\\configs";
            FileUtil::copyDirectory(configsSrc, configsDest);
        }

        // 8. 同步 Junction
        report("同步实例目录...");
        JunctionSync::syncAll(options.targetInstanceName);

        // 9. 清理临时目录
        report("清理临时文件...");
        FileUtil::deleteDirectory(tempDir);

        report("导入完成");
        result.success = true;
        return result;
    }

}