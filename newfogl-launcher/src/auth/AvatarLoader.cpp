#include "auth/AvatarLoader.h"

#include <QDir>
#include <QFile>
#include <QFileInfo>

#include "core/PathResolver.h"
#include "net/HttpClient.h"

/**
 * AvatarLoader.cpp - 玩家头像图层加载实现
 *
 * 说明：
 *   · 皮肤是 64x64 纹理，脸层位于 (8,8)，头发层位于 (40,8)
 *   · 两层单独裁剪，不做合并，交给界面分别缩放叠加
 *   · 缓存的是皮肤原图，换皮肤刷新时只需删缓存
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    namespace {

        constexpr int kFaceX    = 8;
        constexpr int kFaceY    = 8;
        constexpr int kHairX    = 40;
        constexpr int kHairY    = 8;
        constexpr int kLayerSize = 8;

        /**
         * 皮肤缓存路径
         *
         * @param uuid 玩家 UUID
         * @return 缓存文件绝对路径
         */
        std::string skinPath(const std::string& uuid) {
            return PathResolver::getCacheDir() + "\\avatars\\" + uuid + "_skin.png";
        }

    }

    AvatarImages AvatarLoader::loadAvatar(const std::string& uuid,
                                          const std::string& skinUrl,
                                          std::string& error) {
        AvatarImages result;

        if (uuid.empty()) {
            error = "缺少玩家 UUID";
            return result;
        }

        const QString cachePath = QString::fromStdString(skinPath(uuid));
        QImage skin;

        if (QFileInfo::exists(cachePath)) {
            skin = QImage(cachePath);
        }

        if (skin.isNull()) {
            if (skinUrl.empty()) {
                error = "账号未返回皮肤地址";
                return result;
            }

            const HttpResponse resp = HttpClient::get(skinUrl);
            if (!resp.ok() || resp.body.empty()) {
                error = "皮肤下载失败";
                return result;
            }

            if (!skin.loadFromData(reinterpret_cast<const uchar*>(resp.body.data()),
                                   static_cast<int>(resp.body.size()), "PNG")) {
                error = "皮肤图片无法解析";
                return result;
            }

            QDir().mkpath(QString::fromStdString(PathResolver::getCacheDir()) + "\\avatars");
            skin.save(cachePath, "PNG");
        }

        // 现代皮肤 64x64，旧版 64x32，脸层坐标一致
        if (skin.width() < 64 || skin.height() < 32) {
            error = "皮肤尺寸不受支持";
            return result;
        }

        result.face = skin.copy(kFaceX, kFaceY, kLayerSize, kLayerSize);

        // 头发层只在确实存在时返回，避免纯色皮肤叠出一块色斑
        if (skin.width() >= kHairX + kLayerSize
            && skin.height() >= kHairY + kLayerSize) {
            result.hair = skin.copy(kHairX, kHairY, kLayerSize, kLayerSize);
        }

        error.clear();
        return result;
    }

    void AvatarLoader::clearCache(const std::string& uuid) {
        if (uuid.empty()) return;
        QFile::remove(QString::fromStdString(skinPath(uuid)));
    }

}