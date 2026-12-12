#include "fs/InstanceRunLock.h"

#include <windows.h>

#include <cstdint>
#include <string>

/**
 * InstanceRunLock.cpp - 实例运行互斥锁实现
 *
 * 文档依据：04 号文档（启动器开发文档）3.2 节（单实例约束）
 *
 * 职责：
 *   · 用命名互斥体标记实例运行状态
 *   · 构造持有、析构释放，进程退出时系统自动回收
 *   · 静态 isRunning 供界面探测
 *
 * 不负责：
 *   · 进程终止（由 ProcessKiller 负责）
 *
 * 依赖：
 *   · InstanceRunLock.h
 *   · <windows.h>
 *
 * 说明：
 *   · 互斥体名 = Local\NewFogL.InstanceRun.<FNV-1a 哈希(实例名)>
 *   · 实例名可能含中文、空格，直接拼进内核对象名不可靠，取哈希最稳
 *   · 探测原理：OpenMutexW 失败（对象不存在）→ 未运行；
 *     成功且 WaitForSingleObject 返回 WAIT_TIMEOUT → 被占用 → 运行中
 *
 * @author NewFogL
 * @since 1.0.3
 */

namespace NewFogL {

    namespace {

        // FNV-1a：纯字符串到 32 位哈希，确定且无外部依赖
        std::uint32_t fnv1a(const std::string& s) {
            std::uint32_t h = 2166136261u;
            for (char c : s) {
                h ^= static_cast<std::uint32_t>(static_cast<unsigned char>(c));
                h *= 16777619u;
            }
            return h;
        }

        // UTF-8 → 宽字符
        std::wstring toWide(const std::string& str) {
            if (str.empty()) return L"";
            const int size = MultiByteToWideChar(
                CP_UTF8, 0, str.c_str(), static_cast<int>(str.size()), nullptr, 0);
            if (size <= 0) return L"";
            std::wstring result(static_cast<size_t>(size), L'\0');
            MultiByteToWideChar(CP_UTF8, 0, str.c_str(), static_cast<int>(str.size()),
                                result.data(), size);
            return result;
        }

        // 组合出互斥体名：Local\NewFogL.InstanceRun.<hash>
        std::wstring mutexName(const std::string& instanceName) {
            return L"Local\\NewFogL.InstanceRun."
                   + std::to_wstring(fnv1a(instanceName));
        }

    }

    InstanceRunLock::InstanceRunLock(const std::string& instanceName)
        : handle_(nullptr) {
        const std::wstring name = mutexName(instanceName);
        // bInitialOwner = TRUE：本进程成为所有者，
        // 探测方才能用 WaitForSingleObject 判断"被占用"（WAIT_TIMEOUT）
        HANDLE h = CreateMutexW(nullptr, TRUE, name.c_str());
        if (h != nullptr) {
            handle_ = h;
        }
    }

    InstanceRunLock::~InstanceRunLock() {
        if (handle_ != nullptr) {
            HANDLE h = static_cast<HANDLE>(handle_);
            ReleaseMutex(h);
            CloseHandle(h);
            handle_ = nullptr;
        }
    }

    bool InstanceRunLock::isRunning(const std::string& instanceName) {
        const std::wstring name = mutexName(instanceName);

        // 只请求同步访问权，用于探测
        HANDLE h = OpenMutexW(SYNCHRONIZE, FALSE, name.c_str());
        if (h == nullptr) {
            // 互斥体对象不存在 → 没有后台进程在看护 → 未运行
            return false;
        }

        // 试图立刻拿到锁：
        //   WAIT_OBJECT_0 → 锁空闲（后台已释放，竞态瞬间）→ 未运行
        //   WAIT_TIMEOUT  → 被占用 → 运行中
        const DWORD result = WaitForSingleObject(h, 0);
        CloseHandle(h);

        return result == WAIT_TIMEOUT;
    }

}
