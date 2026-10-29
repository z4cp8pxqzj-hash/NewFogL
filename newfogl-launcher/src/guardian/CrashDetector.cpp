#include "guardian/CrashDetector.h"

/**
 * CrashDetector.cpp - 崩溃类型判定实现
 *
 * 文档依据：04 号文档（启动器开发文档）8.1 节
 *
 * 职责：
 *   · switch 映射退出码 → CrashType
 *   · CrashType → 中文名称
 *
 * 依赖：
 *   · CrashDetector.h
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    CrashType CrashDetector::detect(unsigned long exitCode) {
        // 退出码定义见 04 号文档 7.1 节、03 号文档 14.3 节
        switch (exitCode) {
            case 0: return CrashType::NONE;
            case 1: return CrashType::PREFLIGHT_FAILED;
            case 2: return CrashType::RESOLVE_FAILED;
            case 3: return CrashType::DEPLOY_FAILED;
            case 4: return CrashType::SANDBOX_FAILED;
            case 5: return CrashType::INTERNAL_ERROR;
            case 6: return CrashType::PARAM_ERROR;
            case 7: return CrashType::GAME_LAUNCH_FAILED;
            case 8: return CrashType::INSTALL_FAILED;
            case 9: return CrashType::GAME_CRASHED;
            default: return CrashType::UNKNOWN;
        }
    }

    std::string CrashDetector::toString(CrashType type) {
        switch (type) {
            case CrashType::NONE:               return "正常退出";
            case CrashType::PREFLIGHT_FAILED:   return "静态预检失败";
            case CrashType::RESOLVE_FAILED:     return "依赖解析失败";
            case CrashType::DEPLOY_FAILED:      return "部署失败";
            case CrashType::SANDBOX_FAILED:     return "沙盒规划失败";
            case CrashType::INTERNAL_ERROR:     return "加载器内部错误";
            case CrashType::PARAM_ERROR:        return "参数错误";
            case CrashType::GAME_LAUNCH_FAILED: return "游戏进程拉起失败";
            case CrashType::INSTALL_FAILED:     return "三大加载器安装失败";
            case CrashType::GAME_CRASHED:       return "游戏异常退出";
            case CrashType::UNKNOWN:            return "未知错误";
            default:                            return "未知错误";
        }
    }

}