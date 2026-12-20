package com.newfogl.loader.bootstrap;

import com.newfogl.loader.jij.NestedJars;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import net.fabricmc.loader.api.FabricLoader;

/**
 * ModDiscovery - 模组发现与初始化
 *
 * 文档依据：03 号文档 11.2 节（沙盒隔离）
 *
 * 职责：
 *   · 逐个读取沙盒里的 jar，识别模组清单与入口类
 *   · 用该沙盒自己的类加载器加载入口类，反射调用初始化方法
 *   · 发现与初始化结果全部打到 stdout，由加载器转发进日志
 *
 * 不负责：
 *   · 创建沙盒类加载器（由 GameBootstrap 负责）
 *   · 扫描 mods 目录、预检、部署（由加载器侧各阶段负责）
 *   · 注解内容的解析（由 ModAnnotationScanner 只判断有无 @Mod）
 *
 * 支持的清单，按房间选择优先级：
 *   · newfog.json                 自有清单，entrypoint 显式声明入口类
 *   · fabric.mod.json             entrypoints.main / client / preLaunch 的全部值
 *   · META-INF/neoforge.mods.toml 只有 modId，入口由 @Mod 注解扫描得来
 *   · META-INF/mods.toml          只有 modId，入口由 @Mod 注解扫描得来
 *
 * 房间与清单的对应：
 *   · fabric 房间优先 fabric.mod.json；forge 房间优先 mods.toml；
 *     neoforge 房间优先 neoforge.mods.toml，通用 jar（三套清单都有）因此各回各家
 *
 * 内嵌 jar：
 *   · META-INF/jars/ 与 META-INF/jarjar/ 里的模组同样参与发现与初始化，
 *     标签写成 "外层.jar!/META-INF/jars/x.jar"；同 modId 只保留先出现的
 *
 * 入口类型：
 *   · main / client  Fabric 风格入口，调无参初始化方法
 *   · mod            Forge / NeoForge 的 @Mod 类，无参构造器实例化
 *
 * 已知限制：
 *   · 入口类 implements 第三方加载器接口时，缺少对应 API 类会加载失败
 *   · main 与 client 入口分开调用，同一模组只计一次初始化，不按入口条数累加
 *   · 失败只记日志，不阻断游戏启动
 *
 * 被依赖：
 *   · GameBootstrap - 建好沙盒后调用
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ModDiscovery {

    private static final String PREFIX = "[NewFog] ";

    private static final String META_NEWFOG = "newfog.json";
    private static final String META_FABRIC = "fabric.mod.json";
    private static final String META_NEOFORGE = "META-INF/neoforge.mods.toml";
    private static final String META_FORGE = "META-INF/mods.toml";

    /** 清单查找顺序：默认（未知房间） */
    private static final String[] DEFAULT_MANIFEST_ORDER = {
            META_NEWFOG, META_FABRIC, META_NEOFORGE, META_FORGE
    };
    /** 清单查找顺序：fabric 房间 */
    private static final String[] FABRIC_MANIFEST_ORDER = {
            META_NEWFOG, META_FABRIC, META_NEOFORGE, META_FORGE
    };
    /** 清单查找顺序：forge 房间 */
    private static final String[] FORGE_MANIFEST_ORDER = {
            META_NEWFOG, META_FORGE, META_NEOFORGE, META_FABRIC
    };
    /** 清单查找顺序：neoforge 房间 */
    private static final String[] NEOFORGE_MANIFEST_ORDER = {
            META_NEWFOG, META_NEOFORGE, META_FORGE, META_FABRIC
    };

    /** main 入口可调用的初始化方法，按顺序尝试，只认无参 */
    private static final String[] MAIN_INIT_METHODS = {
            "onInitialize", "initialize", "init", "main"
    };

    /** client 入口可调用的初始化方法，按顺序尝试，只认无参 */
    private static final String[] CLIENT_INIT_METHODS = {
            "onInitializeClient", "onInitialize", "initialize", "init", "main"
    };

    /** preLaunch 入口可调用的初始化方法，按顺序尝试，只认无参 */
    private static final String[] PRE_LAUNCH_INIT_METHODS = {
            "onPreLaunch", "initialize", "init"
    };

    /** 形如 com.foo.Bar 的类名，用来从 entrypoints 数组里挑入口 */
    private static final Pattern CLASS_NAME =
            Pattern.compile("\"([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)+)\"");

    /** JSON 的 "key":"value" */
    private static final Pattern JSON_STRING =
            Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"([^\"]*)\"");

    /** TOML 的 modId = "x" */
    private static final Pattern TOML_MOD_ID =
            Pattern.compile("(?m)^\\s*modId\\s*=\\s*\"([^\"]+)\"");

    private ModDiscovery() {
    }

    /**
     * 一条入口声明
     */
    public static final class Entrypoint {

        /** main / client / mod */
        public final String type;
        /** 入口类名 */
        public final String className;

        public Entrypoint(String type, String className) {
            this.type = type;
            this.className = className;
        }
    }

    /**
     * 一条发现结果
     */
    public static final class DiscoveredMod {

        /** 部署后的 jar 文件名 */
        public final String jarName;
        /** 模组 id，解析不出时为 null */
        public final String modId;
        /** 模组版本，解析不出时为 null */
        public final String version;
        /** 入口列表，清单没声明时为空 */
        public final List<Entrypoint> entrypoints;
        /** 来源清单文件名，用于日志 */
        public final String source;

        public DiscoveredMod(String jarName, String modId, String version,
                             List<Entrypoint> entrypoints, String source) {
            this.jarName = jarName;
            this.modId = modId;
            this.version = version;
            this.entrypoints = entrypoints == null
                    ? List.of() : List.copyOf(entrypoints);
            this.source = source;
        }
    }

    /**
     * 在沙盒里发现并初始化模组
     *
     * @param sandboxName 沙盒名，仅用于日志
     * @param loader      该沙盒的类加载器
     * @param jars        该沙盒里的 jar 文件
     * @return 成功初始化的模组数
     */
    public static int discoverAndInit(String sandboxName, ClassLoader loader, List<Path> jars) {
        return initMods(sandboxName, loader, scan(jars));
    }

    /**
     * 对已扫描出的模组执行初始化
     *
     * 与 scan 分开的理由：所有沙盒必须先扫完，才能把模组清单注入
     * FabricLoader；否则模组在入口里查自己的容器会查不到
     *
     * @param sandboxName 沙盒名，仅用于日志
     * @param loader      该沙盒的类加载器
     * @param mods        已扫描出的模组
     * @return 成功初始化的模组数
     */
    public static int initMods(String sandboxName, ClassLoader loader,
                               List<DiscoveredMod> mods) {
        return initMods(sandboxName, loader, mods, null);
    }

    /**
     * 对已扫描出的模组执行初始化，并记录动态顺序
     *
     * @param sandboxName 沙盒名，仅用于日志与报告
     * @param loader      该沙盒的类加载器
     * @param mods        已扫描出的模组
     * @param recorder    动态顺序记录器，可为空
     * @return 成功初始化的模组数
     */
    public static int initMods(String sandboxName, ClassLoader loader,
                               List<DiscoveredMod> mods,
                               LoadOrderRecorder recorder) {
        if (mods.isEmpty()) {
            System.out.println(PREFIX + sandboxName + " 未发现可识别的模组清单");
            return 0;
        }

        int initialized = 0;

        // preLaunch 必须早于其他入口，先单独跑一批（Fabric 的约定）
        runPreLaunch(sandboxName, loader, mods);

        for (DiscoveredMod mod : mods) {
            String label = mod.modId == null ? mod.jarName : mod.modId;
            long startedAt = System.nanoTime();

            // 没有入口的模组（资源包、纯库、Fabric API 这类）不算失败，
            // 只是不需要初始化，单独记成 no-entry 便于统计
            if (mod.entrypoints.isEmpty()) {
                System.out.println(PREFIX + "发现 " + label + "（" + mod.source
                        + "），未声明入口类，跳过初始化");
                record(recorder, sandboxName, mod, "no-entry", "未声明入口类", startedAt);
                continue;
            }

            int succeeded = 0;
            String detail = null;
            for (Entrypoint entrypoint : mod.entrypoints) {
                // preLaunch 已在前面单独跑过，这里不重复调用
                if ("preLaunch".equals(entrypoint.type)) {
                    continue;
                }
                String failure = invokeEntrypoint(label, entrypoint, loader);
                if (failure == null) {
                    succeeded++;
                } else {
                    detail = failure;
                }
            }

            if (succeeded > 0) {
                initialized++;
                record(recorder, sandboxName, mod, "ok", null, startedAt);
            } else {
                record(recorder, sandboxName, mod, "failed", detail, startedAt);
            }
        }

        System.out.println(PREFIX + sandboxName + " 发现 " + mods.size()
                + " 个模组，初始化 " + initialized + " 个");
        return initialized;
    }

    /**
     * 先跑所有模组的 preLaunch 入口
     *
     * 文档依据：Fabric 的 preLaunch 早于游戏主类与其他入口，必须单独一批。
     *
     * @param sandboxName 房间名
     * @param loader      环境加载器
     * @param mods        已扫描的模组
     * @return 成功条数
     */
    private static int runPreLaunch(String sandboxName, ClassLoader loader,
                                    List<DiscoveredMod> mods) {
        int ok = 0;
        for (DiscoveredMod mod : mods) {
            String label = mod.modId == null ? mod.jarName : mod.modId;
            for (Entrypoint entrypoint : mod.entrypoints) {
                if (!"preLaunch".equals(entrypoint.type)) {
                    continue;
                }
                if (invokeEntrypoint(label, entrypoint, loader) == null) {
                    ok++;
                }
            }
        }
        if (ok > 0) {
            System.out.println(PREFIX + sandboxName + " preLaunch 完成 " + ok + " 个");
        }
        return ok;
    }

    /**
     * 记一条动态顺序
     *
     * @param recorder  记录器，可为空
     * @param room      房间名
     * @param mod       模组
     * @param result    结果
     * @param detail    失败原因，可为空
     * @param startedAt 开始时间（纳秒）
     */
    private static void record(LoadOrderRecorder recorder, String room,
                               DiscoveredMod mod, String result, String detail,
                               long startedAt) {
        if (recorder == null) {
            return;
        }
        long millis = (System.nanoTime() - startedAt) / 1_000_000L;
        recorder.record(room, mod.modId, mod.version, mod.jarName,
                result, detail, millis);
    }

    /**
     * 调用一条入口
     *
     * @param label      日志用模组名
     * @param entrypoint 入口类型与类名
     * @param loader     本环境的类加载器
     * @return 成功返回 null；失败返回失败原因
     */
    private static String invokeEntrypoint(String label, Entrypoint entrypoint,
                                           ClassLoader loader) {
        try {
            if ("mod".equals(entrypoint.type)) {
                return instantiateModEntry(label, entrypoint, loader);
            }

            Class<?> entry = Class.forName(entrypoint.className, true, loader);
            Method method = findInitMethod(entry, entrypoint.type);

            if (method == null) {
                String reason = "入口 " + entrypoint.className + " 没有可调用的无参初始化方法";
                System.out.println(PREFIX + "发现 " + label + "，" + reason + "，跳过");
                return reason;
            }

            Object target = null;
            if (!Modifier.isStatic(method.getModifiers())) {
                target = entry.getDeclaredConstructor().newInstance();
            }

            // 先回填实例再调用初始化：模组在自己的 onInitialize 里
            // 调 getEntrypoints 时必须拿到同一个对象，而不是第二份副本
            if (target != null) {
                FabricLoader.getInstance().newfoglRegisterEntrypointInstance(
                        entrypoint.type, entrypoint.className, target);
            }

            method.setAccessible(true);
            method.invoke(target);

            System.out.println(PREFIX + "已初始化 " + label + "（" + entrypoint.type
                    + "：" + entrypoint.className + "）");
            return null;

        } catch (ClassNotFoundException e) {
            String reason = "入口类缺失: " + entrypoint.className;
            System.out.println(PREFIX + "发现 " + label + "，但" + reason);
            return reason;
        } catch (NoClassDefFoundError e) {
            // M07-005 修复：NoClassDefFoundError 除缺前置外也可能是房间
            // 隔离 / 接线缺口（类被错误房间加载、API 类不可见）——
            // 标注环境/接线嫌疑并输出完整堆栈到 stderr 供对账
            String reason = "缺少依赖类（环境/接线嫌疑，见 stderr）: " + e.getMessage();
            System.out.println(PREFIX + "发现 " + label + "，但" + reason
                    + "（多半是没装对应加载器）");
            System.err.println(PREFIX + "[NEWFOG_ENV?] " + label
                    + " NoClassDefFoundError，完整堆栈:");
            e.printStackTrace(System.err);
            return reason;
        } catch (LinkageError e) {
            // M07-005：链接失败（verify / 初始化错乱）按环境/接线嫌疑口径留痕
            String reason = "入口链接失败（环境/接线嫌疑，见 stderr）: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage();
            System.out.println(PREFIX + "发现 " + label + "，" + reason);
            System.err.println(PREFIX + "[NEWFOG_ENV?] " + label
                    + " " + e.getClass().getSimpleName() + "，完整堆栈:");
            e.printStackTrace(System.err);
            return reason;
        } catch (Throwable t) {
            // ExceptionInInitializerError 同属环境/接线嫌疑（静态块失败
            // 可能来自缺前置，也可能来自跨房间类不可见），完整堆栈留痕
            if (t instanceof ExceptionInInitializerError) {
                System.err.println(PREFIX + "[NEWFOG_ENV?] " + label
                        + " ExceptionInInitializerError，完整堆栈:");
                t.printStackTrace(System.err);
            }
            String reason = "入口 " + entrypoint.className + " 初始化失败: " + describeFailure(t);
            System.out.println(PREFIX + "发现 " + label + "，" + reason);
            return reason;
        }
    }

    /**
     * 实例化一个 @Mod 入口类
     *
     * 文档依据：11 号文档 3.11 节（Forge 扫描 @Mod、第一阶段实现最小生命周期）
     *
     * 最大兼容策略：
     *   · 按参数个数从多到少尝试构造器，能凑齐参数就用最"完整"的那个
     *   · 目前能提供的参数只有 IEventBus（来自 Forge/NeoForge 自带的事件总线）
     *   · 需要 ModContainer 等其他参数的构造器暂不支持，计数并给样例
     *
     * @param label      日志用模组名
     * @param entrypoint 入口
     * @param loader     本环境的类加载器
     * @return 成功返回 null；失败返回失败原因
     */
    private static String instantiateModEntry(String label, Entrypoint entrypoint,
                                              ClassLoader loader) {
        try {
            Class<?> entry = Class.forName(entrypoint.className, true, loader);

            Constructor<?>[] constructors = entry.getDeclaredConstructors();
            java.util.Arrays.sort(constructors,
                    java.util.Comparator
                            .comparingInt((Constructor<?> c) -> c.getParameterCount())
                            .reversed());

            for (Constructor<?> ctor : constructors) {
                Object[] args = fillArguments(ctor, loader);
                if (args == null) {
                    continue;
                }
                ctor.setAccessible(true);
                ctor.newInstance(args);
                System.out.println(PREFIX + "已实例化 " + label
                        + "（@Mod：" + entrypoint.className
                        + "，参数 " + args.length + " 个）");
                return null;
            }

            String reason = "@Mod 入口 " + entrypoint.className
                    + " 的构造参数无法提供（当前只支持 IEventBus）";
            System.out.println(PREFIX + "发现 " + label + "，" + reason + "，跳过");
            return reason;

        } catch (ClassNotFoundException e) {
            String reason = "@Mod 入口类缺失: " + entrypoint.className;
            System.out.println(PREFIX + "发现 " + label + "，但" + reason);
            return reason;
        } catch (NoClassDefFoundError e) {
            String reason = "缺少依赖类: " + e.getMessage();
            System.out.println(PREFIX + "发现 " + label + "，但" + reason
                    + "（多半是没装对应加载器）");
            return reason;
        } catch (Throwable t) {
            String reason = "@Mod 入口 " + entrypoint.className
                    + " 实例化失败: " + describeFailure(t);
            System.out.println(PREFIX + "发现 " + label + "，" + reason);
            return reason;
        }
    }

    /**
     * 按构造器参数类型准备实参
     *
     * @param ctor   构造器
     * @param loader 环境加载器
     * @return 实参数组；有任一参数无法提供时返回 null
     */
    private static Object[] fillArguments(Constructor<?> ctor, ClassLoader loader) {
        Class<?>[] types = ctor.getParameterTypes();
        Object[] args = new Object[types.length];

        for (int i = 0; i < types.length; i++) {
            String typeName = types[i].getName();
            if (typeName.endsWith(".IEventBus")) {
                Object bus = createEventBus(loader);
                if (bus == null || !types[i].isInstance(bus)) {
                    return null;
                }
                args[i] = bus;
            } else {
                // 暂不支持的参数类型，放弃这个构造器
                return null;
            }
        }
        return args;
    }

    /**
     * 用加载器自带的事件总线创建实例
     *
     * 说明：Forge 与 NeoForge 都提供 BusBuilder，优先用环境里的真实实现，
     * 不自己造替身，避免和后续事件派发对不上。
     *
     * @param loader 环境加载器
     * @return 事件总线；不可用返回 null
     */
    private static Object createEventBus(ClassLoader loader) {
        String[] builders = {
                "net.minecraftforge.eventbus.api.BusBuilder",
                "net.neoforged.bus.api.BusBuilder"
        };
        for (String name : builders) {
            try {
                Class<?> builderType = Class.forName(name, true, loader);
                Object builder = builderType.getMethod("builder").invoke(null);
                return builder.getClass().getMethod("build").invoke(builder);
            } catch (Throwable ignored) {
                // 换下一家；都没有就返回 null，由调用方放弃该构造器
            }
        }
        return null;
    }

    /**
     * 展开异常的 cause 链
     *
     * 反射调用失败时顶层通常是 InvocationTargetException，真正的错误在 cause 里。
     * 只展开前四层，避免异常互相引用导致死循环。
     *
     * @param t 捕获到的异常
     * @return 适合写进日志的描述
     */
    private static String describeFailure(Throwable t) {
        Throwable current = t;
        if (current instanceof InvocationTargetException
                && current.getCause() != null) {
            current = current.getCause();
        }

        StringBuilder sb = new StringBuilder();
        Throwable root = current;
        int depth = 0;
        while (current != null && depth < 4) {
            if (depth > 0) {
                sb.append(" <- ");
            }
            sb.append(current.getClass().getName());
            String message = current.getMessage();
            if (message != null && !message.isEmpty()) {
                sb.append(": ").append(message);
            }
            current = current.getCause();
            depth++;
        }

        // 只补最靠近现场的两帧：够定位根因，又不会在玩家日志里刷一屏堆栈。
        // 反射与 JDK 内部帧没有诊断价值，直接跳过
        if (root != null) {
            int appended = 0;
            for (StackTraceElement frame : root.getStackTrace()) {
                if (appended >= 2) {
                    break;
                }
                String cls = frame.getClassName();
                if (cls.startsWith("java.base.")
                        || cls.startsWith("jdk.internal.reflect.")
                        || cls.startsWith("java.lang.reflect.")) {
                    continue;
                }
                sb.append(appended == 0 ? " @ " : " <- ")
                        .append(cls).append('.').append(frame.getMethodName())
                        .append(':').append(frame.getLineNumber());
                appended++;
            }
        }
        return sb.toString();
    }

    /**
     * 扫描一组 jar，读出每个模组的元数据
     *
     * @param jars 沙盒里的 jar
     * @return 发现结果，无法识别清单的 jar 不返回
     */
    public static List<DiscoveredMod> scan(List<Path> jars) {
        return scan(jars, null);
    }

    /**
     * 扫描一组 jar，按房间选择清单，并把内嵌 jar 里的模组一并纳入
     *
     * 文档依据：Fabric 的 jar-in-jar 规范、Forge / NeoForge 的 jarjar 约定、
     *           11 号文档 3.3 节（请求来源）
     *
     * 房间与清单的对应：
     *   · fabric   优先 fabric.mod.json，让通用 jar 走 Fabric 入口
     *   · forge    优先 mods.toml
     *   · neoforge 优先 neoforge.mods.toml
     *   · 其余     保持原顺序（新清单 → fabric → neoforge → forge）
     * 通用 jar（一份 jar 带三套清单）因此能各回各家，不会被先命中的清单抢走。
     *
     * 内嵌 jar：
     *   · 与顶层一样解析清单与入口，标签写成 "外层.jar!/META-INF/jars/x.jar"
     *   · 同 modId 只保留先出现的（顶层先于内嵌），跳过数写进 ScanResult
     *
     * @param jars    沙盒里的 jar
     * @param roomKey 房间键：fabric / forge / neoforge / newfog；可为空
     * @return 发现结果
     */
    public static List<DiscoveredMod> scan(List<Path> jars, String roomKey) {
        return scanDetailed(jars, roomKey).mods;
    }

    /**
     * 扫描并返回统计
     *
     * @param jars    沙盒里的 jar
     * @param roomKey 房间键，可为空
     * @return 发现结果与统计
     */
    public static ScanResult scanDetailed(List<Path> jars, String roomKey) {
        Deduper deduper = new Deduper();
        int nestedJars = 0;
        int nestedFound = 0;

        for (Path jar : jars) {
            String jarName = jar.getFileName().toString();
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                DiscoveredMod top = readOne(new ZipAccess(zip), jarName, roomKey);
                if (top != null && !blockCrossLoaderEmbedder(top)) {
                    deduper.add(top);
                }

                NestedJars.Result nested = NestedJars.load(zip);
                nestedJars += nested.jars.size();
                for (NestedJars.NestedJar child : nested.jars) {
                    DiscoveredMod mod = readOne(new MapAccess(child.entries),
                            jarName + "!/" + child.path, roomKey);
                    if (mod != null) {
                        nestedFound++;
                        if (!blockCrossLoaderEmbedder(mod)) {
                            deduper.add(mod);
                        }
                    }
                }
            } catch (IOException e) {
                System.out.println(PREFIX + "读取模组失败: " + jarName + "，" + e.getMessage());
            }
        }

        int nestedKept = 0;
        for (DiscoveredMod mod : deduper.mods) {
            if (mod.jarName.contains("!/")) {
                nestedKept++;
            }
        }
        if (deduper.duplicates > 0) {
            System.out.println(PREFIX + "内嵌模组发现 " + nestedFound
                    + " 个，按「顶层优先、同层取高版本」保留 " + nestedKept
                    + " 个（替换 " + deduper.replaced + "，跳过 "
                    + deduper.nestedSkipped + "）");
        }

        return new ScanResult(deduper.mods, nestedJars, nestedKept,
                deduper.nestedSkipped, deduper.duplicates, deduper.samples);
    }

    /**
     * 拦截跨加载器嵌入型模组
     *
     * 文档依据：11 号文档 2.6 节路线甲（只做入口/事件/接口翻译，
     *           不在一个房间里再装一套另一家的加载器）
     *
     * 多加载器同源 jar（Architectury 那类一份代码适配多家）照常加载；
     * Sinytra Connector（NeoForge 里装 Fabric）、Kilt（Fabric 里装 Forge）
     * 这类会再引入一整套加载器实现，直接拦截并明确记录。
     *
     * @param mod 发现的模组
     * @return 命中拦截返回 true
     */
    private static boolean blockCrossLoaderEmbedder(DiscoveredMod mod) {
        if (mod == null) {
            return false;
        }
        String id = mod.modId == null ? "" : mod.modId.toLowerCase(java.util.Locale.ROOT);
        String jar = mod.jarName == null ? "" : mod.jarName.toLowerCase(java.util.Locale.ROOT);
        boolean embedder = id.equals("connectormod") || id.equals("sinytraconnector")
                || id.equals("sinytra") || id.equals("kilt")
                || jar.contains("sinytra-connector") || jar.contains("kilt")
                || jar.contains("connector-mod");
        if (embedder) {
            System.out.println(PREFIX + "拦截跨加载器嵌入模组: " + mod.modId
                    + "（" + mod.jarName + "）");
        }
        return embedder;
    }

    /**
     * 按 modId 去重
     *
     * 文档依据：Fabric 的 jar-in-jar 规范——外层已提供的模组不再从内嵌 jar 加载；
     *           内嵌之间同 id 取版本更高者（本项目文档 3.3 的"目标名统一"同理，
     *           同一个 mod 只能有一份实现）。
     *
     * 规则：
     *   · 新的是顶层、旧的是内嵌 → 用顶层替换内嵌
     *   · 旧的是顶层 → 跳过新的（无论新旧版本）
     *   · 两者都是内嵌 → 版本高者胜，版本相同保留先出现的
     */
    private static final class Deduper {

        final List<DiscoveredMod> mods = new ArrayList<>();
        final Map<String, Integer> indexById = new LinkedHashMap<>();
        final List<String> samples = new ArrayList<>();
        int duplicates;
        int nestedSkipped;
        int replaced;

        /**
         * 加入一个模组
         *
         * @param mod 模组
         */
        void add(DiscoveredMod mod) {
            String id = mod.modId;
            if (id == null || id.isEmpty()) {
                mods.add(mod);
                return;
            }
            Integer at = indexById.get(id);
            if (at == null) {
                indexById.put(id, mods.size());
                mods.add(mod);
                return;
            }

            DiscoveredMod existing = mods.get(at);
            boolean newTop = !isNested(mod);
            boolean oldTop = !isNested(existing);
            duplicates++;

            if (oldTop) {
                skip(mod, id, "保留顶层 " + existing.jarName);
                return;
            }
            if (!newTop) {
                if (compareVersion(mod.version, existing.version) > 0) {
                    mods.set(at, mod);
                    replaced++;
                    sample("同 id 保留高版本: " + id + " " + existing.version
                            + " → " + mod.version + "（" + mod.jarName + "）");
                } else {
                    skip(mod, id, "版本不高于已保留的 " + existing.version);
                }
                return;
            }

            // 新的是顶层、旧的是内嵌：顶层永远压过内嵌
            mods.set(at, mod);
            replaced++;
            sample("同 id 用顶层替换内嵌: " + id + "（" + existing.jarName + " → "
                    + mod.jarName + "）");
        }

        /**
         * 记一次跳过
         *
         * @param mod    被跳过的模组
         * @param id     modId
         * @param reason 原因
         */
        private void skip(DiscoveredMod mod, String id, String reason) {
            if (isNested(mod)) {
                nestedSkipped++;
            }
            sample("跳过重复模组 id: " + id + "（" + mod.jarName + "，" + reason + "）");
            System.out.println(PREFIX + "跳过重复模组 id: " + id + "（" + mod.jarName + "）");
        }

        /**
         * 记一条样例
         *
         * @param text 描述
         */
        private void sample(String text) {
            if (samples.size() < 5) {
                samples.add(text);
            }
        }

        /**
         * 是否来自内嵌 jar
         *
         * @param mod 模组
         * @return 内嵌返回 true
         */
        private static boolean isNested(DiscoveredMod mod) {
            return mod.jarName != null && mod.jarName.contains("!/");
        }

        /**
         * 比较版本，高者胜
         *
         * @param left  新版本
         * @param right 旧版本
         * @return 正数表示新版本更高
         */
        private static int compareVersion(String left, String right) {
            try {
                return com.newfogl.loader.version.ModVersion.parse(left)
                        .compareTo(com.newfogl.loader.version.ModVersion.parse(right));
            } catch (RuntimeException e) {
                return String.valueOf(left).compareTo(String.valueOf(right));
            }
        }
    }

    /**
     * 一次扫描的统计
     */
    public static final class ScanResult {

        /** 发现结果（已按 modId 去重） */
        public final List<DiscoveredMod> mods;
        /** 内嵌 jar 数 */
        public final int nestedJars;
        /** 保留下来的内嵌模组数 */
        public final int nestedMods;
        /** 因 modId 重复被跳过的内嵌模组数 */
        public final int nestedSkipped;
        /** 因 modId 重复被跳过的总数（含顶层） */
        public final int duplicates;
        /** 跳过样例，最多 5 条 */
        public final List<String> samples;

        ScanResult(List<DiscoveredMod> mods, int nestedJars, int nestedMods,
                   int nestedSkipped, int duplicates, List<String> samples) {
            this.mods = List.copyOf(mods);
            this.nestedJars = nestedJars;
            this.nestedMods = nestedMods;
            this.nestedSkipped = nestedSkipped;
            this.duplicates = duplicates;
            this.samples = List.copyOf(samples);
        }
    }

    /**
     * 读取单个 jar 的清单
     *
     * @param access  条目访问器（顶层 jar 或内嵌 jar）
     * @param jarName 日志用的标签
     * @param roomKey 房间键，可为空
     * @return 发现结果；没有任何可识别清单时返回 null
     */
    private static DiscoveredMod readOne(JarAccess access, String jarName, String roomKey) {
        for (String manifest : manifestOrder(roomKey)) {
            String text;
            try {
                text = access.read(manifest);
            } catch (IOException e) {
                System.out.println(PREFIX + "读取清单失败: " + jarName + "/" + manifest
                        + "，" + e.getMessage());
                return null;
            }
            if (text == null) {
                continue;
            }
            return modOf(manifest, text, access, jarName);
        }
        return null;
    }

    /**
     * 按清单生成模组记录
     *
     * @param manifest 清单名
     * @param text     清单文本
     * @param access   条目访问器
     * @param jarName  标签
     * @return 模组记录
     */
    private static DiscoveredMod modOf(String manifest, String text,
                                       JarAccess access, String jarName) {
        if (META_NEWFOG.equals(manifest)) {
            List<Entrypoint> entrypoints = new ArrayList<>();
            String entry = extractJsonString(text, "entrypoint");
            if (entry != null && !entry.isBlank()) {
                entrypoints.add(new Entrypoint("main", entry.trim()));
            }
            return new DiscoveredMod(jarName,
                    extractJsonString(text, "id"),
                    extractJsonString(text, "version"),
                    entrypoints, META_NEWFOG);
        }

        if (META_FABRIC.equals(manifest)) {
            List<Entrypoint> entrypoints = new ArrayList<>();
            for (String className : extractEntrypoints(text, "preLaunch")) {
                entrypoints.add(new Entrypoint("preLaunch", className));
            }
            for (String className : extractEntrypoints(text, "main")) {
                entrypoints.add(new Entrypoint("main", className));
            }
            for (String className : extractEntrypoints(text, "client")) {
                entrypoints.add(new Entrypoint("client", className));
            }
            return new DiscoveredMod(jarName,
                    extractJsonString(text, "id"),
                    extractJsonString(text, "version"),
                    entrypoints, META_FABRIC);
        }

        // Forge / NeoForge：清单只声明 modId，入口类靠 @Mod 注解
        return new DiscoveredMod(jarName,
                extractTomlModId(text), null,
                scanModAnnotations(access), manifest);
    }

    /**
     * 清单的查找顺序
     *
     * @param roomKey 房间键，可为空
     * @return 清单名数组
     */
    private static String[] manifestOrder(String roomKey) {
        if (roomKey == null || roomKey.isEmpty()) {
            return DEFAULT_MANIFEST_ORDER;
        }
        switch (roomKey.toLowerCase(java.util.Locale.ROOT)) {
            case "fabric":
                return FABRIC_MANIFEST_ORDER;
            case "forge":
                return FORGE_MANIFEST_ORDER;
            case "neoforge":
                return NEOFORGE_MANIFEST_ORDER;
            default:
                return DEFAULT_MANIFEST_ORDER;
        }
    }

    /**
     * 扫一个 jar 里所有 class，找出被 @Mod 标注的入口类
     *
     * 只认类级别注解，不看方法注解：入口类由加载器实例化，事件订阅方法不用我们调。
     *
     * @param access 条目访问器
     * @return 入口列表，类型为 mod；一个都没有时返回空列表
     */
    private static List<Entrypoint> scanModAnnotations(JarAccess access) {
        List<Entrypoint> entrypoints = new ArrayList<>();
        for (String name : access.classEntries()) {
            byte[] bytes;
            try {
                bytes = access.readBytes(name);
            } catch (IOException e) {
                continue;
            }
            if (bytes == null || !ModAnnotationScanner.hasModAnnotation(bytes)) {
                continue;
            }
            entrypoints.add(new Entrypoint("mod",
                    name.substring(0, name.length() - ".class".length())
                            .replace('/', '.')));
        }
        return entrypoints;
    }

    /**
     * 条目访问器：把顶层 jar 与内嵌 jar 统一成同一套读取方式
     */
    private interface JarAccess {

        /**
         * 读文本条目
         *
         * @param name 条目名
         * @return 文本；不存在返回 null
         * @throws IOException 读取失败
         */
        String read(String name) throws IOException;

        /**
         * 读字节条目
         *
         * @param name 条目名
         * @return 字节；不存在返回 null
         * @throws IOException 读取失败
         */
        byte[] readBytes(String name) throws IOException;

        /**
         * 类文件条目
         *
         * @return 以 .class 结尾的条目名
         */
        List<String> classEntries();
    }

    /**
     * 顶层 jar 的访问器
     */
    private static final class ZipAccess implements JarAccess {

        private final ZipFile zip;

        ZipAccess(ZipFile zip) {
            this.zip = zip;
        }

        @Override
        public String read(String name) throws IOException {
            byte[] bytes = readBytes(name);
            return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
        }

        @Override
        public byte[] readBytes(String name) throws IOException {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null || entry.isDirectory()) {
                return null;
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return in.readAllBytes();
            }
        }

        @Override
        public List<String> classEntries() {
            List<String> names = new ArrayList<>();
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory() && entry.getName().endsWith(".class")) {
                    names.add(entry.getName());
                }
            }
            return names;
        }
    }

    /**
     * 内嵌 jar 的访问器（条目已在内存里）
     */
    private static final class MapAccess implements JarAccess {

        private final Map<String, byte[]> entries;

        MapAccess(Map<String, byte[]> entries) {
            this.entries = entries;
        }

        @Override
        public String read(String name) {
            byte[] bytes = entries.get(name);
            return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
        }

        @Override
        public byte[] readBytes(String name) {
            return entries.get(name);
        }

        @Override
        public List<String> classEntries() {
            List<String> names = new ArrayList<>();
            for (String name : entries.keySet()) {
                if (name.endsWith(".class")) {
                    names.add(name);
                }
            }
            return names;
        }
    }

    /**
     * 取 JSON 顶层 "key":"value" 的值
     *
     * @param json JSON 文本
     * @param key  字段名
     * @return 字段值；找不到返回 null
     */
    private static String extractJsonString(String json, String key) {
        Matcher m = JSON_STRING.matcher(json);
        while (m.find()) {
            if (m.group(1).equals(key)) {
                return m.group(2);
            }
        }
        return null;
    }

    /**
     * 取 entrypoints 里某一类的全部入口类名
     *
     * 结构形如：
     *   "entrypoints": { "main": [ "com.foo.Bar", "com.foo.Baz" ] }
     *   "entrypoints": { "main": [ { "value": "com.foo.Bar", "adapter": "default" } ] }
     * 两种写法都收数组里所有形如包名的字符串
     *
     * @param json JSON 文本
     * @param key  entrypoints 下的分组名，如 main
     * @return 入口类名列表，按出现顺序；找不到返回空列表
     */
    private static List<String> extractEntrypoints(String json, String key) {
        List<String> result = new ArrayList<>();
        int entrypoints = json.indexOf("\"entrypoints\"");
        if (entrypoints < 0) {
            return result;
        }

        // key 后面必须紧跟数组，避免命中间隔里的同名字符串（例如 environment 的值）
        Pattern pattern = Pattern.compile(
                "\"" + Pattern.quote(key) + "\"\\s*:\\s*\\[");
        Matcher matcher = pattern.matcher(json);
        if (!matcher.find(entrypoints)) {
            return result;
        }

        int open = json.indexOf('[', matcher.start());
        if (open < 0) {
            return result;
        }

        int close = json.indexOf(']', open);
        if (close < 0) {
            return result;
        }

        // 只认带点的类名，"value"/"default" 这类无点字符串自然被排除
        Matcher name = CLASS_NAME.matcher(json.substring(open + 1, close));
        while (name.find()) {
            String className = name.group(1);
            if (!result.contains(className)) {
                result.add(className);
            }
        }
        return result;
    }

    /**
     * 取 TOML 里的 modId
     *
     * @param toml TOML 文本
     * @return modId；找不到返回 null
     */
    private static String extractTomlModId(String toml) {
        Matcher m = TOML_MOD_ID.matcher(toml);
        return m.find() ? m.group(1) : null;
    }

    /**
     * 找入口类上的无参初始化方法
     *
     * 不按接口判断，只看方法名是否存在，避免依赖第三方加载器 API 类。
     * main 与 client 使用不同的方法名顺序，避免客户端入口误调服务端方法。
     *
     * @param entry 入口类
     * @param type  main 或 client
     * @return 可调用的方法；没有返回 null
     */
    private static Method findInitMethod(Class<?> entry, String type) {
        String[] names;
        if ("client".equals(type)) {
            names = CLIENT_INIT_METHODS;
        } else if ("preLaunch".equals(type)) {
            names = PRE_LAUNCH_INIT_METHODS;
        } else {
            names = MAIN_INIT_METHODS;
        }
        for (String name : names) {
            try {
                Method method = entry.getDeclaredMethod(name);
                if (method.getParameterCount() == 0) {
                    return method;
                }
            } catch (NoSuchMethodException ignored) {
                // 继续试下一个名字
            }
        }
        return null;
    }
}
