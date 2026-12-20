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
 *   · 互斥体名 = Local\NewFogL.InstanceRun.<规范化实例名>
 *     （M09-011：由 32 位哈希改为实例名本身——命名对象名支持中文
 *     与空格，不同实例名必然对应不同锁，不再有哈希碰撞误锁）
 *   · 探测原理：OpenMutexW 失败（对象不存在）→ 未运行；
 *     成功且 WaitForSingleObject 返回 WAIT_TIMEOUT → 被占用 → 运行中
 *
 * @author NewFogL
 * @since 1.0.3
 */

namespace NewFogL {

    namespace {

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

        /**
         * 组合出互斥体名：Local\NewFogL.InstanceRun.<规范化实例名>
         *
         * M09-011 修复：此前互斥体名只用 32 位 FNV-1a 哈希，两个不同
         * 实例名哈希到同一值时会互相误锁。命名对象名本身支持中文与
         * 空格，直接放规范化后的实例名最稳：不同实例名必然不同锁；
         * 实例名已由 InstanceManager 集中校验排除反斜杠与控制字符，
         * 这里仍过滤一遍控制字符与反斜杠作为兜底
         */
        std::wstring mutexName(const std::string& instanceName) {
            std::wstring safe;
            for (wchar_t c : toWide(instanceName)) {
                if (c < 0x20 || c == L'\\') continue;
                safe.push_back(c);
            }
            if (safe.empty()) {
                // 全被过滤（理论不可能）：退回宽字符码位串保底
                for (wchar_t c : toWide(instanceName)) {
                    safe += std::to_wstring(static_cast<unsigned>(c));
                    safe.push_back(L'_');
                }
            }
            return L"Local\\NewFogL.InstanceRun." + safe;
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
        if (result == WAIT_OBJECT_0) {
            // M09-011 修复：探测拿到所有权后必须 ReleaseMutex 再关闭，
            // 否则所有权会一直挂在本线程上，期间其他探测者会把空闲锁
            // 误判成"被占用"
            ReleaseMutex(h);
        }
        CloseHandle(h);

        return result == WAIT_TIMEOUT;
    }

}
