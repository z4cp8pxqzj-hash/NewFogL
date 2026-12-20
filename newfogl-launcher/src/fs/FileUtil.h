#pragma once

#include <string>
#include <vector>

/**
 * FileUtil.h - 文件系统基础操作
 *
 * 文档依据：04 号文档（启动器开发文档）6.1 节
 *
 * 职责：
 *   · 路径存在性、类型判断
 *   · 目录创建、复制、删除
 *   · 文件复制、删除、读取、写入
 *   · 目录枚举、文件大小查询
 *
 * 不负责：
 *   · 硬链接（由 HardLink 负责）
 *   · Junction 目录链接（由 Junction 负责）
 *   · 文件占用检测（由 FileLock 负责）
 *   · 文件哈希（按文档规划留待后续补充）
 *
 * 依赖：
 *   · Logger - 失败时记录 error_code.message()
 *   · <filesystem> - C++17 标准文件系统库
 *
 * 被依赖：
 *   · Config / InstanceManager / PackExporter / PackImporter 等
 *
 * 说明：
 *   · 全部方法为静态方法，无需实例化
 *   · 失败时不抛异常，返回 false / 空值，并写 ERROR 日志
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class FileUtil {
    public:
        // ============ 路径判断 ============

        /**
         * 判断路径是否存在（文件或目录均可）
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param path 待判断的路径
         * @return 存在返回 true；不存在或判断失败返回 false
         */
        static bool exists(const std::string& path);

        /**
         * 判断路径是否为目录
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param path 待判断的路径
         * @return 是目录返回 true；不是或判断失败返回 false
         */
        static bool isDirectory(const std::string& path);

        /**
         * 判断路径是否为普通文件
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param path 待判断的路径
         * @return 是普通文件返回 true；不是或判断失败返回 false
         */
        static bool isFile(const std::string& path);

        // ============ 目录操作 ============

        /**
         * 递归创建目录（中间层级自动创建）
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param path 目录路径
         * @return 创建成功或目录已存在返回 true；失败返回 false
         */
        static bool createDirectories(const std::string& path);

        /**
         * 递归复制目录内容到目标位置
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param src 源目录
         * @param dst 目标目录（不存在则自动创建）
         * @return 成功返回 true；失败返回 false
         *
         * 注意事项：
         *   · 已存在的同名文件会被覆盖
         */
        static bool copyDirectory(const std::string& src, const std::string& dst);

        /**
         * 递归删除目录（含全部内容）
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param path 目录路径
         * @return 删除成功或目录本就不存在返回 true；失败返回 false
         */
        static bool deleteDirectory(const std::string& path);

        // ============ 文件操作 ============

        /**
         * 复制单个文件
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param src 源文件
         * @param dst 目标文件
         * @return 成功返回 true；失败返回 false
         *
         * 注意事项：
         *   · 目标已存在时会被覆盖
         */
        static bool copyFile(const std::string& src, const std::string& dst);

        /**
         * 删除单个文件
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param path 文件路径
         * @return 删除成功或文件本就不存在返回 true；失败返回 false
         */
        static bool deleteFile(const std::string& path);

        /**
         * 读取整个文件内容
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param path 文件路径
         * @return 文件内容；失败返回空字符串
         *
         * 注意事项：
         *   · 以二进制模式读取，不做换行符转换
         */
        static std::string readFile(const std::string& path);

        /**
         * 读取文件尾部（最多 maxBytes）
         *
         * M09-013：给"只关心末尾内容的解析器"（崩溃日志分析等）用，
         * 避免大文件整读进内存
         *
         * @param path    文件路径
         * @param maxBytes 最多读取的字节数
         * @return 文件尾部内容；文件不大于 maxBytes 时返回全文；
         *         大小查询失败时退回整读，打开失败返回空串
         */
        static std::string readFileTail(const std::string& path,
                                        unsigned long long maxBytes);

        /**
         * 写入文件（覆盖式）
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param path    文件路径
         * @param content 要写入的内容
         * @return 成功返回 true；失败返回 false
         *
         * 注意事项：
         *   · 目标已存在时会被完整覆盖
         *   · 以二进制模式写入，不做换行符转换
         */
        static bool writeFile(const std::string& path, const std::string& content);

        // ============ 查询 ============

        /**
         * 列出目录下的所有普通文件（不含子目录）
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param dir 目录路径
         * @return 文件完整路径列表；目录不存在或读取失败返回空列表
         *
         * 注意事项：
         *   · 只列出直接子文件，不递归
         *   · 返回路径形式与传入 dir 一致（相对传入则相对返回）
         */
        static std::vector<std::string> listFiles(const std::string& dir);

        /**
         * 查询文件大小
         *
         * 文档依据：04 号文档 6.1 节
         *
         * @param path 文件路径
         * @return 文件字节数；失败返回 0
         */
        static unsigned long long getFileSize(const std::string& path);
    };

}