#pragma once

#include <string>
#include <vector>

/**
 * JunctionSync.h - 实例目录的 Junction 同步
 *
 * 文档依据：04 号文档（启动器开发文档）12.3 节
 *
 * 职责：
 *   · 为实例建立所有标准目录的 Junction
 *   · 把 versions\{name}\{dir} 链接到 NewFogL\cache\{name}\{dir}
 *   · 处理"目标已是 Junction 但指向错误"的情况
 *   · 处理"目标是非空普通目录"的遗留数据迁移
 *
 * 不负责：
 *   · Junction 的底层创建（由 fs/Junction 负责）
 *   · 实例配置的读写（由 InstanceConfig 负责）
 *
 * 依赖：
 *   · fs/Junction - 底层链接操作
 *   · PathResolver - 路径推导
 *   · FileUtil - 目录迁移与删除
 *   · Logger - 记录日志
 *
 * 被依赖：
 *   · main 流程 - 启动游戏前、导入整合包后
 *
 * 说明：
 *   · 全部方法为静态方法
 *   · 只管标准目录（mods / config / saves 等），不管单文件
 *     （如 options.txt 是单文件，无法用 Junction，后续单独处理）
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class JunctionSync {
    public:
        /**
         * 同步实例的所有标准目录
         *
         * 文档依据：04 号文档 12.3 节、01 架构文档 1.1 节
         *
         * @param instanceName 实例名
         * @return 全部成功返回 true；任意一个失败返回 false
         *
         * 注意事项：
         *   · 自动创建 NewFogL\cache\{name}\{dir} 作为真实存放地
         *   · 如果 versions\{name}\{dir} 是普通目录，会先迁移内容到 cache 再删除
         *   · 如果已经是 Junction 且指向正确，直接跳过
         */
        static bool syncAll(const std::string& instanceName);

    private:
        /**
         * 标准需要 Junction 的目录清单
         *
         * 文档依据：01 架构文档 1.1 节
         */
        static const std::vector<std::string> STANDARD_DIRS;

        /**
         * 同步单个目录
         *
         * @param instanceName 实例名
         * @param dirName      目录名（如 "mods"）
         * @return 成功返回 true
         */
        static bool syncDirectory(const std::string& instanceName,
                                  const std::string& dirName);
    };

}