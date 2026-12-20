#include "ipc/StateParser.h"

/**
 * StateParser.cpp - [STATE] 行解析实现
 *
 * 文档依据：04 号文档（启动器开发文档）10.2 节
 *
 * 职责：
 *   · 拆分 "[STATE] <阶段> <参数>"
 *   · 阶段名 → LoaderState 枚举
 *
 * 依赖：
 *   · StateParser.h
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        // 状态行前缀
        // 文档依据：02 号接口文档 4.4 节
        constexpr const char* kPrefix = "[STATE]";

        /**
         * 判断字符是否为空白
         *
         * @param c 字符
         * @return 是空格 / 制表符 / 回车 / 换行返回 true
         */
        bool isSpace(char c) {
            return c == ' ' || c == '\t' || c == '\r' || c == '\n';
        }

        /**
         * 去掉字符串两端的空白
         *
         * @param s 原字符串
         * @return 去空白后的结果
         */
        std::string trim(const std::string& s) {
            size_t begin = 0;
            while (begin < s.size() && isSpace(s[begin])) ++begin;

            size_t end = s.size();
            while (end > begin && isSpace(s[end - 1])) --end;

            return s.substr(begin, end - begin);
        }

    }

    LoaderState StateParser::parseState(const std::string& line,
                                        std::string& param) {
        param.clear();

        const std::string prefix(kPrefix);
        if (line.size() <= prefix.size()) {
            return LoaderState::UNKNOWN;
        }
        if (line.compare(0, prefix.size(), prefix) != 0) {
            return LoaderState::UNKNOWN;
        }

        // 前缀后必须紧跟空白，形如 [STATE]X 不算状态行
        if (!isSpace(line[prefix.size()])) {
            return LoaderState::UNKNOWN;
        }

        std::string content = trim(line.substr(prefix.size()));
        if (content.empty()) {
            return LoaderState::UNKNOWN;
        }

        // 按第一个空白拆成 阶段名 + 参数
        size_t sep = content.find_first_of(" \t");
        std::string stage;
        if (sep == std::string::npos) {
            stage = content;
        } else {
            stage = content.substr(0, sep);
            param = trim(content.substr(sep));
        }

        // 阶段名 → 枚举
        // 名称清单来自 02 号接口文档 4.5 节
        if (stage == "SCAN_START")      return LoaderState::SCAN_START;
        if (stage == "SCAN_DONE")       return LoaderState::SCAN_DONE;
        if (stage == "PREFLIGHT_START") return LoaderState::PREFLIGHT_START;
        if (stage == "PREFLIGHT_DONE")  return LoaderState::PREFLIGHT_DONE;
        if (stage == "RESOLVE_START")   return LoaderState::RESOLVE_START;
        if (stage == "RESOLVE_DONE")    return LoaderState::RESOLVE_DONE;
        if (stage == "DEPLOY_START")    return LoaderState::DEPLOY_START;
        if (stage == "DEPLOY_DONE")     return LoaderState::DEPLOY_DONE;
        if (stage == "SANDBOX_START")   return LoaderState::SANDBOX_START;
        if (stage == "SANDBOX_DONE")    return LoaderState::SANDBOX_DONE;
        if (stage == "PRETRANSFORM_START") return LoaderState::PRETRANSFORM_START;
        if (stage == "PRETRANSFORM_DONE")  return LoaderState::PRETRANSFORM_DONE;
        if (stage == "INSTALL_START")   return LoaderState::INSTALL_START;
        if (stage == "INSTALL_DONE")    return LoaderState::INSTALL_DONE;
        if (stage == "CACHE_MATCH")     return LoaderState::CACHE_MATCH;
        if (stage == "CACHE_MISS")      return LoaderState::CACHE_MISS;
        if (stage == "PLAN_READY")      return LoaderState::PLAN_READY;
        if (stage == "ABORT")           return LoaderState::ABORT;
        // Java 管线在返回退出码 9 前发出，参数为游戏原始退出码（M09-026）
        if (stage == "GAME_EXIT")       return LoaderState::GAME_EXIT;
        if (stage == "PROGRESS")        return LoaderState::PROGRESS;
        if (stage == "ESTIMATE")        return LoaderState::ESTIMATE;

        // 阶段名不识别：不算错误，仅返回 UNKNOWN
        param.clear();
        return LoaderState::UNKNOWN;
    }

    std::string StateParser::toString(LoaderState state) {
        switch (state) {
            case LoaderState::SCAN_START:      return "开始扫描";
            case LoaderState::SCAN_DONE:       return "扫描完成";
            case LoaderState::PREFLIGHT_START: return "开始静态预检";
            case LoaderState::PREFLIGHT_DONE:  return "静态预检完成";
            case LoaderState::RESOLVE_START:   return "开始依赖解析";
            case LoaderState::RESOLVE_DONE:    return "依赖解析完成";
            case LoaderState::DEPLOY_START:    return "开始部署";
            case LoaderState::DEPLOY_DONE:     return "部署完成";
            case LoaderState::SANDBOX_START:   return "开始沙盒规划";
            case LoaderState::SANDBOX_DONE:    return "沙盒规划完成";
            case LoaderState::PRETRANSFORM_START: return "开始预转换";
            case LoaderState::PRETRANSFORM_DONE:  return "预转换完成";
            case LoaderState::INSTALL_START:   return "开始安装加载器";
            case LoaderState::INSTALL_DONE:    return "加载器安装完成";
            case LoaderState::CACHE_MATCH:     return "缓存命中";
            case LoaderState::CACHE_MISS:      return "缓存失效";
            case LoaderState::PLAN_READY:      return "启动计划已就绪";
            case LoaderState::ABORT:           return "中止";
            case LoaderState::GAME_EXIT:       return "游戏已退出";
            case LoaderState::PROGRESS:        return "进度";
            case LoaderState::ESTIMATE:        return "预计时间";
            case LoaderState::UNKNOWN:         return "未知状态";
            default:                           return "未知状态";
        }
    }

}