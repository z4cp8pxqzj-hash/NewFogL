package com.newfogl.loader.bootstrap;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * HostAgent - 官方宿主进程里的挂载入口
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、03 号文档 12.3 节（启动路径接管）
 *
 * 【重要】这个类运行在游戏进程侧，通过 -javaagent 的 premain 进入。
 *
 * 职责：
 *   · premain 只做两件事：校验计划文件、装一个"主类加载监视器"
 *   · 等原版主类 net.minecraft.client.main.Main 真正被加载时，才在独立线程里挂载房间
 *
 * 不负责：
 *   · Fabric 房间（宿主自己会加载，重复初始化会出事）
 *   · 写计划文件（由启动器侧的 LaunchStage 负责）
 *   · 生成代理 jar（由 AgentJarWriter 负责）
 *
 * 失败口径（07 号文档补充文档-2 1.5 节 L4 + "注入失败即中止"拍板）：
 *   · 挂载属性已注入但计划文件缺失、或挂载过程抛任何异常，
 *     都按 L4 处理：完整堆栈到 stderr、退出码 5、立即中止
 *   · 不允许静默降级成"宿主照常启动、额外房间没挂载"的假成功
 *
 * 被依赖：
 *   · AgentJarWriter - 生成的 MANIFEST 里把 Premain-Class 指向本类
 *
 * 为什么不在 premain 里直接建房间：
 *   · premain 早于主类，此时宿主还没完成初始化，游戏目录、Mixin 服务都没就绪
 *   · 在类加载回调里做重活容易和宿主的类加载抢锁，所以只记一个标记，
 *     真正的挂载丢到独立线程，并且不改写任何字节码
 *   · 等原版主类加载，是最接近"宿主初始化完成"的可观测时机
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class HostAgent {

    /** 计划文件路径的系统属性名 */
    public static final String PLAN_PROPERTY = "newfogl.plan";

    /** L4 内部错误的进程退出码（07 号文档 1.5 节、第二部分退出码对照表） */
    private static final int EXIT_L4_INTERNAL = 5;

    /** 原版主类的内部名，等它被加载就说明宿主初始化完成了 */
    private static final String MAIN_CLASS_INTERNAL = "net/minecraft/client/main/Main";

    private static final String PREFIX = "[NewFog] ";

    /** 只触发一次，避免主类被多次加载时重复挂载 */
    private static final AtomicBoolean TRIGGERED = new AtomicBoolean(false);

    private HostAgent() {
    }

    /**
     * 代理入口：只校验计划并装监视器，不建房间
     *
     * @param agentArgs premain 参数，本代理不用
     * @param inst      插桩实例，只用它的 addTransformer
     */
    public static void premain(String agentArgs, Instrumentation inst) {
        String plan = System.getProperty(PLAN_PROPERTY);
        if (plan == null || plan.isEmpty()) {
            return;
        }

        Path planFile = Path.of(plan);
        if (!Files.isRegularFile(planFile)) {
            // 挂载属性已注入但计划文件缺失 = 挂载链注入失败。07 号文档
            // 1.5 节："由我们自己写出的文件读不回来"属 L4。按拍板口径
            // "注入失败即中止"：原因到 stderr、退出码 5、立即中止，
            // 不让宿主在"额外房间没挂载"的假成功状态下启动
            System.err.println(PREFIX + "FATAL 计划文件不存在，无法挂载额外房间，"
                    + "按 L4 中止（退出码 5）: " + planFile);
            System.exit(EXIT_L4_INTERNAL);
            return;
        }

        System.out.println(PREFIX + "宿主代理已就绪，等待原版主类加载后挂载: "
                + planFile.getFileName());
        inst.addTransformer(new MainLoadWatcher(planFile));
    }

    /**
     * 主类加载监视器
     *
     * 只观察，不改字节码：命中目标类后起一个独立线程做挂载
     */
    private static final class MainLoadWatcher implements ClassFileTransformer {

        private final Path planFile;

        MainLoadWatcher(Path planFile) {
            this.planFile = planFile;
        }

        @Override
        public byte[] transform(ClassLoader loader, String className,
                                Class<?> classBeingRedefined,
                                ProtectionDomain protectionDomain,
                                byte[] classfileBuffer) {
            trigger(className);
            return null;
        }

        @Override
        public byte[] transform(java.lang.Module module, ClassLoader loader,
                                String className, Class<?> classBeingRedefined,
                                ProtectionDomain protectionDomain,
                                byte[] classfileBuffer) {
            trigger(className);
            return null;
        }

        /**
         * 命中主类时挂载一次
         *
         * @param className 内部名，形如 net/minecraft/client/main/Main
         */
        private void trigger(String className) {
            if (className == null
                    || !MAIN_CLASS_INTERNAL.equals(className)
                    || !TRIGGERED.compareAndSet(false, true)) {
                return;
            }

            // 不能在类加载回调里建类加载器：会和宿主抢系统类加载器的锁
            Thread worker = new Thread(() -> {
                try {
                    if (!GameBootstrap.attachExtraRooms(planFile)) {
                        System.out.println(PREFIX + "宿主模式下没有需要挂载的房间");
                    }
                } catch (Throwable t) {
                    // M07-001 修复：计划 / 审批单 / 映射等由我们写出的
                    // 产物读不回来、挂载接线缺口，按 07 号文档 1.5 节
                    // 均属 L4——完整堆栈到 stderr、退出码 5、立即中止。
                    // 旧实现只打一行 toString 继续跑，把"额外房间没挂上"
                    // 藏进正常启动的假象。按拍板口径"注入失败即中止"
                    System.err.println(PREFIX + "FATAL 宿主挂载额外房间失败，"
                            + "按 L4 中止（退出码 5）: " + t);
                    t.printStackTrace(System.err);
                    System.exit(EXIT_L4_INTERNAL);
                }
            }, "NewFog-Host-Attach");
            worker.setDaemon(true);
            worker.start();
        }
    }
}
