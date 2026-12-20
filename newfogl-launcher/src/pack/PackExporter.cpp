#include "pack/PackExporter.h"

#include <windows.h>
#include <nlohmann/json.hpp>

#include <QFileInfo>
#include <QString>

#include "core/Logger.h"
#include "core/PathResolver.h"
#include "fs/FileUtil.h"
#include "instance/InstanceConfig.h"
#include "instance/InstanceManager.h"
#include "pack/PackManifest.h"
#include "process/ProcessLauncher.h"
#include "resource/ModJarReader.h"

/**
 * PackExporter.cpp - 整合包导出器实现
 *
 * 文档依据：04 号文档（启动器开发文档）9.3 节
 *
 * 职责：
 *   · 组装 manifest、复制文件、调用 tar 压缩
 *
 * 依赖：
 *   · PackExporter.h
 *   · PathResolver / FileUtil / InstanceManager
 *   · ProcessLauncher / Logger
 *   · <windows.h> / nlohmann-json
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Pack";

        // 文档依据：04 号文档 9.3 节
                // 临时文件目录位于 NewFogL\exports\临时文件 下的 timestamp 目录
        std::string makeTempDir() {
            SYSTEMTIME st;
            GetLocalTime(&st);

            char buf[64];
            std::snprintf(buf, sizeof(buf), "temp_%04d%02d%02d_%02d%02d%02d",
                st.wYear, st.wMonth, st.wDay,
                st.wHour, st.wMinute, st.wSecond);

            std::string dir = PathResolver::getExportsDir() 
                            + "\\临时文件\\" + buf;
            FileUtil::createDirectories(dir);
            return dir;
        }

        /**
         * 生成 manifest.json 并写入临时目录
         *
         * M09-017 修复：mods 清单不再留空 TODO——由调用方扫描部署区
         * 生成 entries 逐条写入，modCount 直接取 entries 数量，
         * 与 ManifestValidator 的"modCount 与 mods 长度一致"契约对齐
         */
        bool writeManifest(const std::string& tempDir,
                           const ExportOptions& opt,
                           const InstanceConfig& instCfg,
                           const std::vector<PackManifest::ModEntry>& entries) {
            PackManifest m;
            m.formatVersion = 1;
            m.packName      = opt.packName;
            m.packVersion   = opt.packVersion;
            m.author        = opt.author;
            m.description   = opt.description;
            m.gameVersion   = "1.20.1"; // 当前固定
            // 实例不再声明单一加载器，整合包里统一写 mixed：
            // 具体某个模组属于哪家由 mods 列表里各自的归属决定
            m.loader        = "mixed";
            m.loaderVersion = "";
            m.javaVersion   = instCfg.javaVersion;
            m.modCount      = static_cast<int>(entries.size());
            m.mods          = entries;

            // includes 配置
            m.includes.saves         = opt.includeSaves;
            m.includes.resourcepacks = opt.includeResourcepacks;
            m.includes.shaderpacks   = opt.includeShaderpacks;
            m.includes.screenshots   = opt.includeScreenshots;
            m.includes.servers       = opt.includeServers;
            m.includes.options       = opt.includeOptions;
            m.includes.skins         = opt.includeSkins;

            nlohmann::json j;
            j["formatVersion"] = m.formatVersion;
            j["packName"]      = m.packName;
            j["packVersion"]   = m.packVersion;
            j["author"]        = m.author;
            j["description"]   = m.description;
            j["gameVersion"]   = m.gameVersion;
            j["loader"]        = m.loader;
            j["loaderVersion"] = m.loaderVersion;
            j["javaVersion"]   = m.javaVersion;
            j["modCount"]      = m.modCount;

            // M09-017：mods 逐条落进 manifest，占位行删除
            nlohmann::json mods = nlohmann::json::array();
            for (const PackManifest::ModEntry& entry : m.mods) {
                mods.push_back({
                    {"file",    entry.file},
                    {"modId",   entry.modId},
                    {"version", entry.version}
                });
            }
            j["mods"] = std::move(mods);

            j["includes"] = {
                {"saves",         m.includes.saves},
                {"resourcepacks", m.includes.resourcepacks},
                {"shaderpacks",   m.includes.shaderpacks},
                {"screenshots",   m.includes.screenshots},
                {"servers",       m.includes.servers},
                {"options",       m.includes.options},
                {"skins",         m.includes.skins}
            };

            std::string path = tempDir + "\\manifest.json";
            return FileUtil::writeFile(path, j.dump(4));
        }

        /**
         * 将临时目录压缩为 .nfp
         * 用 tar.exe 作为替代方案（Win10 自带）
         */
        bool zipDirectory(const std::string& sourceDir, const std::string& targetNfp) {
            // tar -a -c -f "target.nfp" -C "sourceDir" .
            // -a 会根据后缀名自动推断压缩格式，.nfp 虽然不标准，但可以压缩成 zip
            // 如果后缀不被识别，就显式指定 --format=zip
            // 注意：tar 压缩后文件扩展名不强制，只要内容符合 zip 就行
            
            FileUtil::deleteFile(targetNfp);

            // 路径会拼进命令行，含引号会破坏参数边界
            if (sourceDir.find('"') != std::string::npos
                || targetNfp.find('"') != std::string::npos) {
                Logger::instance().error(kLogModule, "导出路径包含非法字符");
                return false;
            }

            // 使用 tar 强制创建 zip 格式
            std::string cmd = "tar.exe -c -f \"" + targetNfp + "\" --format=zip -C \"" 
                            + sourceDir + "\" .";
            
            ProcessResult res = ProcessLauncher::executeAndWait(cmd, "", nullptr);
            if (res.exitCode != 0) {
                Logger::instance().error(kLogModule, "压缩失败: " + res.output);
                return false;
            }
            return true;
        }

    }

    ExportResult PackExporter::exportPack(
        const std::string& instanceName,
        const std::string& outputNfpPath,
        const ExportOptions& options,
        std::function<void(const std::string&)> onProgress) {

        ExportResult result;
        std::string tempDir;

        auto report = [&](const std::string& msg) {
            Logger::instance().info(kLogModule, msg);
            if (onProgress) onProgress(msg);
        };

        // 1. 检查实例
        report("检查实例: " + instanceName);
        if (!InstanceManager::exists(instanceName)) {
            result.errorMsg = "实例不存在: " + instanceName;
            return result;
        }
        InstanceConfig cfg = InstanceManager::load(instanceName);

        // 2. 创建临时目录
        report("创建临时目录...");
        tempDir = makeTempDir();
        if (tempDir.empty()) {
            result.errorMsg = "无法创建临时目录";
            return result;
        }

        // 3. 准备数据源路径
        std::string cacheDir = PathResolver::getInstanceCacheDir(instanceName);

        // 4. 复制 mods：以用户放进实例的源目录为准，
        //    mods-deployed 是加载器生成的部署区，不应作为导出来源
        report("收集模组文件...");
        std::string modsSrc = PathResolver::getInstanceModsDir(instanceName);
        if (!FileUtil::isDirectory(modsSrc)) {
            modsSrc = cacheDir + "\\mods-deployed";
        }

        if (FileUtil::isDirectory(modsSrc)) {
            FileUtil::copyDirectory(modsSrc, tempDir + "\\mods");
        }

        // M09-017 修复：逐 jar 读元数据生成 mods 清单——modId/版本读不到
        // 时回退文件名，modCount 直接取清单长度，与 manifest 契约一致
        std::vector<PackManifest::ModEntry> modEntries;
        const std::string modsDest = tempDir + "\\mods";
        if (FileUtil::isDirectory(modsDest)) {
            for (const std::string& jar : FileUtil::listFiles(modsDest)) {
                if (jar.size() < 4
                        || jar.compare(jar.size() - 4, 4, ".jar") != 0) {
                    continue;
                }
                PackManifest::ModEntry entry;
                const QString jarPath = QString::fromStdString(jar);
                entry.file = "mods/"
                    + QFileInfo(jarPath).fileName().toStdString();
                const ModJarReader::ModInfo info = ModJarReader::read(jarPath);
                entry.modId = (info.ok && !info.modId.isEmpty())
                    ? info.modId.toStdString()
                    : QFileInfo(jarPath).completeBaseName().toStdString();
                entry.version = info.version.toStdString();
                modEntries.push_back(entry);
            }
        }

        // 5. 复制配置：Junction 映射的是 Minecraft 标准的 config
        report("收集配置文件...");
        std::string configSrc = cacheDir + "\\config";
        if (FileUtil::isDirectory(configSrc)) {
            // 包内容器名保持 configs，导入端会归一化成 config
            FileUtil::copyDirectory(configSrc, tempDir + "\\configs");
        }

        // 6. 复制可选内容：与导入端的落点表一一对应
        auto copyOptional = [&](bool enabled, const char* dirName) {
            if (!enabled) return;
            const std::string src = cacheDir + "\\" + dirName;
            if (FileUtil::isDirectory(src)) {
                FileUtil::copyDirectory(src, tempDir + "\\" + dirName);
            }
        };

        copyOptional(options.includeSaves,         "saves");
        copyOptional(options.includeResourcepacks, "resourcepacks");
        copyOptional(options.includeShaderpacks,   "shaderpacks");
        copyOptional(options.includeScreenshots,   "screenshots");

        // 游戏设置是版本目录根下的单个文件，不属于 cache 下的任何目录
        if (options.includeOptions) {
            const std::string optionsTxt =
                PathResolver::getInstanceDir(instanceName) + "\\options.txt";
            if (FileUtil::isFile(optionsTxt)) {
                FileUtil::copyFile(optionsTxt, tempDir + "\\options.txt");
            }
        }

        // 7. 生成 manifest
        report("生成 manifest.json...");
        if (!writeManifest(tempDir, options, cfg, modEntries)) {
            result.errorMsg = "生成 manifest.json 失败";
            FileUtil::deleteDirectory(tempDir);
            return result;
        }

        // 8. 压缩
        report("正在压缩整合包...");
        if (!zipDirectory(tempDir, outputNfpPath)) {
            result.errorMsg = "压缩过程失败";
            FileUtil::deleteDirectory(tempDir);
            return result;
        }

        // 9. 清理
        report("清理临时文件...");
        FileUtil::deleteDirectory(tempDir);

        result.success = true;
        result.outputPath = outputNfpPath;
        result.fileSize = FileUtil::getFileSize(outputNfpPath);

        report("导出完成");
        return result;
    }

}