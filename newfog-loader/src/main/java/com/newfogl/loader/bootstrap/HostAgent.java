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
            System.out.println(PREFIX + "计划文件不存在，宿主不挂载额外房间: " + planFile);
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
                    // 挂载失败不能拖垮游戏：宿主本身仍要能正常启动
                    System.out.println(PREFIX + "宿主挂载失败: " + t);
                }
            }, "NewFog-Host-Attach");
            worker.setDaemon(true);
            worker.start();
        }
    }
}
