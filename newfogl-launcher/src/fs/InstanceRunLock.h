#pragma once

#include <string>

/**
 * InstanceRunLock.h - 实例运行互斥锁
 *
 * 文档依据：04 号文档（启动器开发文档）3.2 节（单实例约束）
 *
 * 职责：
 *   · 用一个"命名互斥体"标记某个实例当前是否正在被后台启动进程看护
 *   · 后台进程在整段启动/运行流程中持有它；游戏退出、后台进程结束即释放
 *   · 界面进程用静态探测方法判断该实例是否运行中，据此置灰"启动"按钮，
 *     从根上杜绝"重复启动第二个实例"
 *
 * 不负责：
 *   · 终止进程（由 ProcessKiller 负责）
 *   · 判断应等待还是放弃（由调用方决定，本类只给出"是否被占用"的事实）
 *
 * 依赖：
 *   · <windows.h> - CreateMutexW / OpenMutexW / WaitForSingleObject
 *
 * 被依赖：
 *   · app/Daemon - 后台进程启动流程期间持有
 *   · ui/Sidebar - 探测当前实例是否运行中，控制启动按钮可用性
 *
 * 说明：
 *   · 用命名互斥体而非哨兵文件：进程被强杀时系统会自动释放互斥体，
 *     不会像残留文件那样误锁，也不会出现"锁没释放就再也进不去"的僵局
 *   · 命名空间用 Local\（当前登录会话内跨进程可见）。
 *     界面与后台进程同属一个用户会话，够用且无需管理员权限；
 *     不用 Global\（需要 SeCreateGlobalPrivilege，普通玩家会失败）
 *   · 按实例加锁：互斥体名里带实例名（取哈希），同名实例才互斥，
 *     不同版本/服务器可以各自并行启动
 *
 * @author NewFogL
 * @since 1.0.3
 */
namespace NewFogL {

    class InstanceRunLock {
    public:
        /**
         * 为指定实例创建/持有运行锁
         *
         * 说明：
         *   · 构造即持有：互斥体被创建并占用，直到本对象析构
         *   · 若已有进程持有同名互斥体，本对象仍能拿到句柄，
         *     表示"该实例已在运行"（由调用方据此拒绝重复启动）
         *
         * @param instanceName 实例名
         */
        explicit InstanceRunLock(const std::string& instanceName);

        /** 释放运行锁（析构时互斥体句柄关闭） */
        ~InstanceRunLock();

        // 不可复制、不可移动：一个锁对象独占一个互斥体句柄
        InstanceRunLock(const InstanceRunLock&) = delete;
        InstanceRunLock& operator=(const InstanceRunLock&) = delete;

        /**
         * 探测指定实例当前是否正在运行
         *
         * 界面进程用这个方法做周期性检测：
         * 互斥体已存在且被占用 → 运行中 → 置灰"启动"按钮
         *
         * @param instanceName 实例名
         * @return 运行中返回 true
         */
        static bool isRunning(const std::string& instanceName);

    private:
        /** 进程内句柄：保存以便析构时关闭；探测逻辑用静态方法重开 */
        void* handle_;
    };

}
