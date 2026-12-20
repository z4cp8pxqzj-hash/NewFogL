#pragma once

#include <string>
#include <vector>

#include "instance/InstanceConfig.h"

/**
 * InstanceManager.h - 实例生命周期管理
 *
 * 文档依据：04 号文档（启动器开发文档）12.2 节
 *
 * 职责：
 *   · 扫描 NewFogL\instances\ 下的所有实例
 *   · 读取、保存、删除实例配置与目录
 *   · 创建实例所需的标准目录结构
 *   · 集中校验实例名合法性（M09-005：UI 新建/重命名与导入共用
 *     同一口径，不再各自维护一份宽松版规则）
 *
 * 不负责：
 *   · 实例配置字段的解析细节（由 InstanceConfigIO 负责）
 *   · Junction 的建立（由 JunctionSync 负责）
 *   · UI 层面的"覆盖/重命名"交互（由 UI 层负责）
 *
 * 依赖：
 *   · PathResolver - 推导实例相关路径
 *   · InstanceConfigIO - 读写 instance.json
 *   · FileUtil - 目录 / 文件操作
 *   · Logger - 失败时记录
 *
 * 被依赖：
 *   · main 流程 - 加载实例列表
 *   · pack/PackImporter - 创建新实例
 *   · UI（VersionSelectPage / InstanceSettingsPage）- 新建与重命名校验
 *
 * 说明：
 *   · 全部方法为静态方法，无需实例化
 *   · 以 NewFogL\instances\{name}.json 作为"实例存在"的判据
 *   · 配置会同时写入 versions\{name}\instance.json 与 instances\{name}.json 两份
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class InstanceManager {
    public:
        /**
         * 校验实例名是否合法（M09-005 集中口径）
         *
         * @param name 待校验的实例名（应为已 trim 的字符串）
         * @return 合法返回 true
         *
         * 规则：
         *   · 非空且长度 ≤ 64
         *   · 不含 " \ / : * ? < > | 与控制字符（< 0x20）
         *   · 不含 ".."
         *   · 首尾不是点号或空格（Windows 会静默剥除，造成路径错位）
         *   · 不是 Windows 保留名（CON/PRN/AUX/NUL/COM1-9/LPT1-9，
         *     大小写不敏感，按第一个点号前的基名比较）
         */
        static bool isValidInstanceName(const std::string& name);

        /**
         * 扫描所有实例
         *
         * 文档依据：04 号文档 12.2 节
         *
         * @return 实例配置列表；目录不存在时返回空列表
         *
         * 注意事项：
         *   · 以 NewFogL\instances\ 下的 *.json 为数据源
         *   · 单个文件解析失败会跳过并记 WARN，不中断整体扫描
         */
        static std::vector<InstanceConfig> loadAll();

        /**
         * 读取指定实例的配置
         *
         * 文档依据：04 号文档 12.2 节
         *
         * @param name 实例名
         * @return 实例配置；不存在时返回默认配置（instanceName 为 name）
         *
         * 注意事项：
         *   · 优先读 instances\{name}.json
         *   · 该文件不存在时回退到 versions\{name}\instance.json
         */
        static InstanceConfig load(const std::string& name);

        /**
         * 保存实例配置
         *
         * 文档依据：04 号文档 12.2 节、08 补充文档 3.1 节
         *
         * @param config 要保存的配置（使用 config.instanceName 作为名字）
         * @return 成功返回 true
         *
         * 注意事项：
         *   · 同时写入 versions\{name}\instance.json 与 instances\{name}.json
         *   · 自动创建配置所需的父目录
         *   · 名字为空时返回 false
         */
        static bool save(const InstanceConfig& config);

        /**
         * 删除实例
         *
         * 文档依据：04 号文档 12.2 节
         *
         * @param name 实例名
         * @return 成功返回 true
         *
         * 注意事项：
         *   · 删除 instances\{name}.json
         *   · 递归删除 versions\{name}\、cache\{name}\、
         *     mods\{name}\、logs\{name}\
         *   · 名字为空时拒绝执行，返回 false
         *   · 不做二次确认（由 UI 层负责）
         */
        static bool remove(const std::string& name);

        /**
         * 判断实例是否存在
         *
         * 文档依据：04 号文档 12.2 节
         *
         * @param name 实例名
         * @return 存在返回 true
         *
         * 注意事项：
         *   · 以 instances\{name}.json 是否存在为准
         */
        static bool exists(const std::string& name);

        /**
         * 创建实例的标准目录结构
         *
         * 文档依据：04 号文档 12.2 节、13.2 节
         *
         * @param name 实例名
         * @return 全部创建成功返回 true
         *
         * 注意事项：
         *   · 创建 versions\{name}\
         *   · 创建 NewFogL\cache\{name}\
         *   · 创建 NewFogL\mods\{name}\mods\
         *   · 创建 NewFogL\logs\{name}\
         *   · 已存在的目录不报错
         */
        static bool createInstanceDirectories(const std::string& name);
    };

}