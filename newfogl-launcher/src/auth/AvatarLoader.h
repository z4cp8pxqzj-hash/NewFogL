#pragma once

#include <QImage>
#include <string>

/**
 * AvatarLoader.h - 玩家头像图层加载
 *
 * 文档依据：启动器开发文档 5.4 节（路径推导）、13 节（登录流程）
 *
 * 职责：
 *   · 下载并缓存账号皮肤原图
 *   · 按官方皮肤布局裁出脸层与头发层两张 8x8 图
 *
 * 不负责：
 *   · 网络请求的线程调度（由调用方放到工作线程）
 *   · 图层缩放与界面显示（由 Sidebar 负责）
 *
 * 依赖：
 *   · HttpClient - 下载皮肤纹理
 *   · PathResolver - 缓存目录
 *
 * 被依赖：
 *   · ui/Sidebar - 登录后加载、退出时清理
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    /**
     * 头像图层
     *
     * 脸层固定存在；头发层可能为空（旧皮肤或纯色皮肤）
     */
    struct AvatarImages {
        QImage face;   // 8x8 脸层
        QImage hair;   // 8x8 头发层，可能为空
    };

    class AvatarLoader {
    public:
        /**
         * 载入指定账号的头像图层
         *
         * 该调用会阻塞并可能访问网络，应放在工作线程执行
         *
         * @param uuid    玩家 UUID，用于缓存文件名
         * @param skinUrl 皮肤纹理地址，可为空
         * @param error   失败原因
         * @return 两层图像；失败时两层均为空
         */
        static AvatarImages loadAvatar(const std::string& uuid,
                                       const std::string& skinUrl,
                                       std::string& error);

        /**
         * 删除指定账号的皮肤缓存
         *
         * @param uuid 玩家 UUID
         */
        static void clearCache(const std::string& uuid);
    };

}