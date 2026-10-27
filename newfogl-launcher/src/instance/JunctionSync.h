#pragma once

#include <string>
#include <vector>

/**
 * JunctionSync.h - 实例目录的 Junction 同步
 *
 * 文档依据：04 号文档（启动器开发文档）12.3 节
 *
 * 职责：
 *   · 为实例建立原版必备目录的 Junction
 *   · 把 versions\{name}\{dir} 链接到 NewFogL\cache\{name}\{dir}
 *   · 动态接管 mod 自行创建的目录（不维护 mod 名单）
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
 *   · 原版必备目录固定；mod 目录不写死，按实例与缓存里实际出现的目录动态接管
 *     （如 journeymap、xaero、iris、sodium 以及其他 mod 自建目录）
 *   · 只管目录，不管单文件（如 options.txt 是单文件，无法用 Junction）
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
         * 原版必备目录清单
         *
         * 文档依据：01 架构文档 1.1 节
         *
         * 说明：只放原版与加载器一定会用到的目录；mod 目录不在此列
         */
        static const std::vector<std::string> ESSENTIAL_DIRS;

        /**
         * 找出需要额外同步的目录
         *
         * 来源为实例目录与缓存目录下实际存在的子目录，
         * 排除原版必备目录、运行期产物与隐藏目录
         *
         * @param instanceName 实例名
         * @return 目录名列表（已去重）
         */
        static std::vector<std::string> discoverExtraDirs(const std::string& instanceName);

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