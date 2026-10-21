#pragma once

#include <string>

/**
 * Junction.h - NTFS 目录链接（Junction）操作
 *
 * 文档依据：04 号文档（启动器开发文档）6.3 节
 *
 * 职责：
 *   · 创建目录 Junction
 *   · 判断路径是否为 Junction
 *   · 判断 Junction 是否指向指定目标
 *
 * 不负责：
 *   · 判断是否应该创建 Junction（由 JunctionSync 负责）
 *   · 同步实例目录结构（由 JunctionSync 负责）
 *   · 文件级硬链接（由 HardLink 负责）
 *
 * 依赖：
 *   · <windows.h> - GetFileAttributesW / DeviceIoControl
 *   · Logger - 失败时记录
 *
 * 被依赖：
 *   · JunctionSync - 同步实例目录时调用
 *   · PackImporter - 导入整合包时调用
 *
 * 说明：
 *   · 全部方法为静态方法，无需实例化
 *   · Junction 是 NTFS 的 reparse point 的一种
 *   · 路径统一用反斜杠，参数顺序遵循 04 号文档 6.3 节
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class Junction {
    public:
        /**
         * 创建目录 Junction
         *
         * 文档依据：04 号文档 6.3 节
         *
         * @param target 新建的 Junction 路径（门）
         * @param source 真实目标目录（楼）
         * @return 创建成功返回 true；失败返回 false 并写 ERROR 日志
         *
         * 注意事项：
         *   · 通过 FSCTL_SET_REPARSE_POINT 实现（WinAPI 原生支持）
         *   · target 必须不存在；source 必须已存在且为目录
         *   · 失败时清理已创建的空目录，不留残渣
         *   · 参数顺序与 HardLink::createHardLink 相反，注意不要混淆
         */
        static bool createJunction(const std::string& target,
                                   const std::string& source);

        /**
         * 判断路径是否为 Junction
         *
         * 文档依据：04 号文档 6.3 节
         *
         * @param path 待判断的路径
         * @return 是 reparse point 返回 true；否则返回 false
         *
         * 注意事项：
         *   · 本方法判断的是"是否为 reparse point"，
         *     包含符号链接（symlink）、Junction、云占位符等
         *   · 项目内只创建 Junction，实际使用中不会混淆
         *   · 需要更精确判定时再升级为读取 reparse tag
         */
        static bool isJunction(const std::string& path);

        /**
         * 判断 Junction 是否指向指定目标
         *
         * 文档依据：04 号文档 6.3 节
         *
         * @param junction Junction 路径
         * @param target   期望指向的目标目录
         * @return 指向相同返回 true；不同或读取失败返回 false
         *
         * 注意事项：
         *   · 通过 DeviceIoControl + FSCTL_GET_REPARSE_POINT 读取
         *   · 目标路径比较不区分大小写
         *   · 不做完整的路径规范化（如 8.3 短名、尾部斜杠差异）
         */
        static bool isJunctionPointingTo(const std::string& junction,
                                         const std::string& target);
    };

}