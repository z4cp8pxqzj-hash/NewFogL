#include "instance/InstallerFetcher.h"

#include <cctype>

#include <QDir>
#include <QFile>
#include <QFileInfo>

#include "core/Logger.h"
#include "core/Sha1.h"
#include "fs/FileUtil.h"
#include "net/FileDownloader.h"

/**
 * InstallerFetcher.cpp - 安装器下载与校验实现
 *
 * 文档依据：04 号文档 13.4 节、03 号文档第十一部分
 *
 * 职责：
 *   · 维护三家安装器的文件名、地址与 SHA-1
 *   · 先查本地，再下载，最后统一校验
 *
 * 依赖：
 *   · FileDownloader::download - 下载与 .part 处理
 *   · Sha1::ofFile             - 本地校验
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        constexpr const char* kLogModule = "Launcher";

        constexpr const char* kDefaultGame = "1.20.1";
        constexpr const char* kDefaultForge = "47.4.28";
        constexpr const char* kDefaultNeoForge = "47.1.106";

        // 下列 SHA-1 只对应内置默认版本的安装器；自定义版本无法预知，留空跳过校验
        constexpr const char* kForgeSha1 =
            "585dd6071897becaed3b09bff4c3d9559e0cbc75";
        constexpr const char* kNeoForgeSha1 =
            "0c00955fbd7aa6cc5f4c2ba005038be79b298605";

        // Fabric 安装器是独立工具，文件名与加载器版本无关
        constexpr const char* kFabricInstallerFile =
            "fabric-installer-1.1.2.jar";
        constexpr const char* kFabricInstallerUrl =
            "https://maven.fabricmc.net/net/fabricmc/fabric-installer/"
            "1.1.2/fabric-installer-1.1.2.jar";
        constexpr const char* kFabricSha1 =
            "74685b5a0178c4dabd4be741a276d35c59b5ec96";

        /**
         * 一家加载器的安装器描述
         *
         * 字段含义与加载器侧的 InstallerCatalog.Spec 对齐
         */
        struct Spec {
            std::string key;        // instance.json 的 loader 字段值
            std::string label;      // 显示名
            std::string fileName;   // 落地文件名
            std::string url;        // 官方地址
            std::string mirrorUrl;  // 镜像地址；空串表示没有镜像
            std::string sha1;       // 官方 SHA-1；空串表示跳过校验
        };

        Spec forgeSpec(const RuntimeCatalog& catalog) {
            const bool builtin = catalog.gameVersion == kDefaultGame
                    && catalog.forgeVersion == kDefaultForge;
            const std::string artifact =
                catalog.gameVersion + "-" + catalog.forgeVersion;
            const std::string file = "forge-" + artifact + "-installer.jar";

            return Spec{
                "forge", "Forge", file,
                "https://maven.minecraftforge.net/net/minecraftforge/forge/"
                    + artifact + "/" + file,
                "https://bmclapi2.bangbang93.com/maven/net/minecraftforge/forge/"
                    + artifact + "/" + file,
                builtin ? kForgeSha1 : ""
            };
        }

        Spec neoForgeSpec(const RuntimeCatalog& catalog) {
            const bool builtin = catalog.gameVersion == kDefaultGame
                    && catalog.neoforgeVersion == kDefaultNeoForge;
            const std::string artifact =
                catalog.gameVersion + "-" + catalog.neoforgeVersion;
            const std::string file = "neoforge-" + artifact + "-installer.jar";
            // NeoForge 1.20.1 的下载文件仍以 forge- 命名，产物版本号也是 forge-
            const std::string remote = "forge-" + artifact + "-installer.jar";

            return Spec{
                "neoforge", "NeoForge", file,
                "https://maven.neoforged.net/releases/net/neoforged/forge/"
                    + artifact + "/" + remote,
                "https://bmclapi2.bangbang93.com/maven/net/neoforged/forge/"
                    + artifact + "/" + remote,
                builtin ? kNeoForgeSha1 : ""
            };
        }

        Spec fabricSpec(const RuntimeCatalog& catalog) {
            return Spec{
                "fabric", "Fabric", kFabricInstallerFile,
                kFabricInstallerUrl, "",
                // 安装器文件与加载器版本无关，任何版本都适用同一份校验值
                kFabricSha1
            };
        }

        /**
         * 按加载器名构建描述
         *
         * @param loader  加载器名
         * @param catalog 运行时版本清单
         * @param out     输出描述
         * @return 归本类处理返回 true；newfog 与未知加载器返回 false
         */
        bool buildSpec(const std::string& loader,
                       const RuntimeCatalog& catalog,
                       Spec& out) {
            if (loader == "forge") {
                out = forgeSpec(catalog);
                return true;
            }
            if (loader == "neoforge") {
                out = neoForgeSpec(catalog);
                return true;
            }
            if (loader == "fabric") {
                out = fabricSpec(catalog);
                return true;
            }
            return false;
        }

        /**
         * 忽略大小写比较两个 SHA-1 字符串
         *
         * @param actual 实际值
         * @param expect 期望值
         * @return 相同返回 true；任一方为空返回 false
         */
        bool sameSha1(const std::string& actual, const std::string& expect) {
            if (actual.empty() || expect.empty()) return false;
            if (actual.size() != expect.size()) return false;

            for (std::size_t i = 0; i < actual.size(); ++i) {
                const unsigned char a = static_cast<unsigned char>(actual[i]);
                const unsigned char b = static_cast<unsigned char>(expect[i]);
                if (std::tolower(a) != std::tolower(b)) return false;
            }
            return true;
        }

        /** 内嵌释放的结果，区分"没有内嵌"和"释放失败" */
        enum class EmbeddedResult {
            NotFound,   // exe 里没有这个安装器，交给在线下载
            Deployed,   // 已释放到目标路径，仍需调用方校验 SHA-1
            Failed      // 有内嵌但写不出来，例如目标被占用
        };

        /**
         * 把内嵌的安装器释放到目标路径
         *
         * qrc 资源是只读属性，复制出来的文件会继承只读，必须先改权限再改名，
         * 否则下一次覆盖旧版本时会失败。
         *
         * @param spec   安装器描述
         * @param target 目标文件绝对路径
         * @return 释放结果
         */
        EmbeddedResult deployEmbedded(const Spec& spec, const std::string& target) {
            const QString resource =
                QStringLiteral(":/installers/") + QString::fromUtf8(spec.fileName);
            if (!QFileInfo::exists(resource)) {
                return EmbeddedResult::NotFound;
            }

            const QString targetPath = QString::fromStdString(target);
            const QString tmp = targetPath + QStringLiteral(".tmp");

            QFile::setPermissions(tmp,
                QFileDevice::ReadOwner | QFileDevice::WriteOwner);
            QFile::remove(tmp);
            if (!QFile::copy(resource, tmp)) {
                return EmbeddedResult::Failed;
            }

            QFile::setPermissions(tmp,
                QFileDevice::ReadOwner | QFileDevice::WriteOwner);
            QFile::setPermissions(targetPath,
                QFileDevice::ReadOwner | QFileDevice::WriteOwner);
            QFile::remove(targetPath);
            if (!QFile::rename(tmp, targetPath)) {
                QFile::remove(tmp);
                return EmbeddedResult::Failed;
            }
            return EmbeddedResult::Deployed;
        }

    }

    std::string InstallerFetcher::installerDir(const std::string& mcDir) {
        return mcDir + "\\NewFogL\\installers";
    }

    bool InstallerFetcher::ensure(const std::string& loader,
                                  const std::string& installerDir,
                                  const RuntimeCatalog& catalog,
                                  std::string& error) {
        Spec spec;
        if (!buildSpec(loader, catalog, spec)) {
            // newfog 与未知加载器不归这里管，直接放行
            return true;
        }

        const std::string target = installerDir + "\\" + spec.fileName;

        // 校验值留空表示自定义版本，无法比对，只能确认文件存在
        const auto matches = [&spec](const std::string& actual) {
            return spec.sha1.empty() || sameSha1(actual, spec.sha1);
        };

        // 1. 本地已有且校验通过 → 直接复用
        if (FileUtil::isFile(target)) {
            const std::string actual = Sha1::ofFile(target);
            if (matches(actual)) {
                Logger::instance().info(kLogModule,
                        spec.label + " 安装器已就位: " + target);
                return true;
            }

            // 损坏的半截文件必须删掉，否则安装器会一直报校验失败
            Logger::instance().warn(kLogModule,
                    spec.label + " 安装器校验不通过，重新下载: "
                            + target + "（实际 SHA-1: "
                            + (actual.empty() ? "读取失败" : actual) + "）");
            FileUtil::deleteFile(target);
        }

        if (!FileUtil::createDirectories(installerDir)) {
            error = "无法创建安装器目录: " + installerDir;
            Logger::instance().error(kLogModule, error);
            return false;
        }

        // 2. 内嵌优先：exe 自带三家安装器，先释放，省得每次装都要联网
        const EmbeddedResult embedded = deployEmbedded(spec, target);
        if (embedded == EmbeddedResult::Deployed) {
            const std::string actual = Sha1::ofFile(target);
            if (matches(actual)) {
                Logger::instance().info(kLogModule,
                        spec.label + " 安装器已从内置资源释放: " + target);
                return true;
            }

            // 内嵌包与清单不符属于打包错误，记下来后改走在线下载
            Logger::instance().warn(kLogModule,
                    "内置 " + spec.label + " 安装器校验不符，改用在线下载"
                            + "（实际 SHA-1: "
                            + (actual.empty() ? "读取失败" : actual) + "）");
            FileUtil::deleteFile(target);
        } else if (embedded == EmbeddedResult::Failed) {
            Logger::instance().warn(kLogModule,
                    "释放内置 " + spec.label + " 安装器失败，改用在线下载");
        }

        // 3. 在线兜底：先官方源，失败再镜像；两次下载的结果都要过 SHA-1
        const std::string urls[2] = { spec.url, spec.mirrorUrl };
        std::string lastError;

        for (const std::string& url : urls) {
            if (url.empty()) {
                continue;
            }

            DownloadTask task;
            task.url      = url;
            task.savePath = target;
            task.size     = 0;          // 大小未知，交给 SHA-1 判定
            task.sha1     = spec.sha1;  // 空值时下载器跳过校验

            Logger::instance().info(kLogModule,
                    "开始下载 " + spec.label + " 安装器: " + url);

            std::string downloadError;
            if (!FileDownloader::download(task, nullptr, downloadError)) {
                lastError = downloadError.empty() ? "下载失败" : downloadError;
                Logger::instance().warn(kLogModule,
                        "下载失败: " + url + "，" + lastError);
                FileUtil::deleteFile(target);
                continue;
            }

            // 下载器已校验一次，这里再要一次最终文件，
            // 防止 .part 改名后被外部程序截断
            const std::string actual = Sha1::ofFile(target);
            if (matches(actual)) {
                Logger::instance().info(kLogModule,
                        spec.label + " 安装器下载完成: " + target);
                return true;
            }

            lastError = "下载后校验失败，实际 SHA-1: "
                    + (actual.empty() ? std::string("读取失败") : actual);
            FileUtil::deleteFile(target);
        }

        // 4. 全部失败：给一份能照着做的说明，不让用户去猜目录
        error = spec.label + " 安装器获取失败\n"
                + "官方地址： " + spec.url + "\n";
        if (!spec.mirrorUrl.empty()) {
            error += "镜像地址： " + spec.mirrorUrl + "\n";
        }
        error += "最后错误： " + (lastError.empty() ? "官方与镜像都不可用" : lastError) + "\n"
                + "可以手动下载后放到： " + target + "\n";
        if (!spec.sha1.empty()) {
            error += "要求 SHA-1： " + spec.sha1;
        }

        Logger::instance().error(kLogModule, error);
        return false;
    }

}
