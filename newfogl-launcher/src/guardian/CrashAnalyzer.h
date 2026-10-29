#pragma once

#include <string>

/**
 * CrashAnalyzer.h - 崩溃原因分析
 *
 * 文档依据：04 号文档（启动器开发文档）8.2 节
 *
 * 职责：
 *   · 读取日志文件末尾若干行
 *   · 按关键词匹配，推断崩溃原因
 *   · 返回一句用户可读的中文结论
 *
 * 不负责：
 *   · 判断崩溃类型（由 CrashDetector 负责）
 *   · 弹出对话框（由 CrashDialog 负责）
 *   · 修改日志文件（只读）
 *
 * 依赖：
 *   · FileUtil - 读取日志文件
 *   · Logger   - 失败时记录
 *
 * 被依赖：
 *   · CrashDialog - 展示崩溃详情时调用
 *   · main 流程   - 加载器退出码非 0 时调用
 *
 * 说明：
 *   · 全部方法为静态方法，无需实例化
 *   · 只读日志末尾 100 行（关键词通常出现在末尾）
 *   · 无匹配时返回固定兜底文案，不返回空串
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class CrashAnalyzer {
    public:
        /**
         * 分析日志文件，推断崩溃原因
         *
         * 文档依据：04 号文档 8.2 节
         *
         * @param logFilePath 日志文件路径
         * @return 崩溃原因的中文描述；无法识别时返回兜底文案
         *
         * 注意事项：
         *   · 只扫描文件末尾 100 行
         *   · 关键词按 04 号文档 8.2 节定义：
         *       OutOfMemoryError     → 内存不足
         *       NoClassDefFoundError → 缺少依赖库
         *       MixinApplyError      → 模组 Mixin 冲突
         *       依赖缺失              → 缺少依赖
         *   · NoClassDefFoundError 按类名前缀细分：
         *       缺 java/ javax/ jdk/ sun/ com/sun/ 下的类
         *       → 内置运行环境缺少模块（不是 mod 依赖问题）
         *   · 含 "Error loading class:" 且带缺类异常的行是模组探测
         *     可选类的噪音，跳过，不当作崩溃原因
         *   · 文件不存在或读取失败时返回兜底文案并记 WARN
         *   · 同一行命中多个关键词时，以先定义者为准
         */
        static std::string analyze(const std::string& logFilePath);

        /**
         * 取得兜底文案
         *
         * 用途：调用方判断是否"未识别出原因"
         *
         * @return 未识别出原因时返回的固定文案
         */
        static std::string fallbackMessage();
    };

}