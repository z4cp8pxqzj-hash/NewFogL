package com.newfogl.loader.sandbox;

import com.newfogl.loader.bootstrap.mapping.NameMapper;
import com.newfogl.loader.bootstrap.mapping.NewFogClassRemapper;
import com.newfogl.loader.jij.NestedJars;
import com.newfogl.loader.mixin.MixinEngine;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * NewFogEnvironmentClassLoader - 单个加载器环境
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、3.2 节（类加载器职责）
 *
 * 职责：
 *   · 每家一个实例，父加载器统一是 NewFogSharedClassLoader
 *   · 环境私有类子优先，共享白名单与 JDK 类父优先
 *   · 禁止定义 net.minecraft.* 与共享白名单里的类
 *   · 把本房间 jar 的内嵌 jar 也纳入查找（外层优先），类与资源都可见
 *   · 提供切换线程上下文类加载器的辅助方法
 *
 * 不负责：
 *   · 共享层定义（由 NewFogSharedClassLoader 负责）
 *   · 跨环境交互（第一阶段不做，后续走共享层类型）
 *   · 模组扫描与入口调用（由 bootstrap\ModDiscovery 负责）
 *   · Mixin 引擎的初始化与配置登记（由 mixin\MixinEngine 负责，这里只调用转换）
 *
 * 依赖：
 *   · NewFogSharedClassLoader - 唯一的父加载器
 *   · NestedJars - 读取内嵌 jar
 *   · NewFogClassRemapper - 房间命名空间转换
 *   · MixinEngine - defineClass 之前的注入
 *
 * 被依赖：
 *   · GameBootstrap - 为 Forge、NeoForge、Fabric、NewFog 各建一个实例
 *
 * 兄弟关系：
 *   · 三家环境的 parent 相同，彼此不可见
 *   · 日志名保留 NewFogSandboxClassLoader-<Forge|NeoForge|Fabric|NewFog>-1
 *
 * 第一阶段降级：
 *   · 共享父还没有共享层类路径，加载器自己的 API（Forge / NeoForge 能力包、
 *     Mixin、Fabric API）暂时允许环境从自己的库 jar 里定义
 *   · 原版类（net.minecraft / com.mojang）永远不允许环境定义，一律拦截，
 *     这就是"由 NewFog 预检决定放行或拦截"的落点
 *   · 接入共享层类路径后把 ALLOW_SHARED_FALLBACK 改为 false，
 *     届时只放行审批单里点名的类
 */
public class NewFogEnvironmentClassLoader extends URLClassLoader {

    static {
        registerAsParallelCapable();
    }

    /**
     * 第一阶段降级开关。
     *
     * 共享父加载器还没有共享层类路径，若严格禁止环境定义共享类，
     * fabric-api 的 transfer/item/lookup API 会加载失败。
     * 接入共享层后改为 false，环境加载器将只允许父加载器定义共享类。
     */
    private static final boolean ALLOW_SHARED_FALLBACK = true;

    /**
     * 文档口径允许的回退前缀：仅 Fabric API 层接口。
     *
     * 文档依据：docs/03 10.x（1292-1294 行）、docs/11（500-502 行）——
     * 仅 net.fabricmc.api.* / net.fabricmc.fabric.api.* 允许在父缺失时
     * 由本环境定义。其余共享类回退属于第一阶段降级窗口，M05-006 修复
     * 要求其必须可见（计数 + 样例），接入共享层后关闭
     * ALLOW_SHARED_FALLBACK 收口。
     */
    private static final String[] DOCUMENTED_FALLBACK_PREFIXES = {
            "net.fabricmc.api.",
            "net.fabricmc.fabric.api."
    };

    /** 转换审批决策最多逐条打印多少行，避免刷屏 */
    private static final int MAX_DECISION_REPORTS = 20;

    private final String environmentName;
    private final List<String> loadedClasses;

    /** 房间加载器键；内嵌 jar 按它过滤掉别的加载器变体 */
    private final String loaderKey;

    /**
     * Fabric 命名空间是否由本房间自己解析
     *
     * Fabric 房间跑官方 fabric-loader，net.fabricmc.api / loader.api 必须来自
     * 房间自己的 jar；其余房间保持父优先，继续用系统类路径上的转接实现。
     */
    private final boolean fabricNamespaceLocal;

    private final Object decisionLock = new Object();
    private int decisionReported = 0;

    /** 本房间的类名翻译器；为空表示这个房间不做重映射 */
    private final NewFogClassRemapper remapper;

    /**
     * 内嵌 jar 的全部条目：条目名 → 字节
     *
     * 顶层 jar 优先于内嵌 jar（查找时先查 getURLs），
     * 多个内嵌 jar 之间按 jar 顺序与声明顺序先到先得。
     */
    private final Map<String, byte[]> nestedEntries = new LinkedHashMap<>();

    /** 内嵌 jar 数（去重后） */
    private int nestedJarCount;
    /** 内嵌 jar 提供的 class 条目数 */
    private int nestedClassCount;
    /** 内嵌 jar 去重样例，最多 5 条 */
    private final List<String> nestedSamples = new ArrayList<>();
    /**
     * 从内嵌 jar 定义的类数。
     * M05-009 修复：本加载器并行能力开启后 defineClass 可能并行进入，
     * 统计计数改原子量，避免多线程下计数偏小
     */
    private final java.util.concurrent.atomic.AtomicInteger nestedDefinedClasses =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 过 Mixin 成功的类数 */
    private final java.util.concurrent.atomic.AtomicInteger mixinApplied =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 过 Mixin 失败的类数 */
    private final java.util.concurrent.atomic.AtomicInteger mixinFailures =
            new java.util.concurrent.atomic.AtomicInteger();
    /** M05-006：文档口径外的共享类回退计数（第一阶段降级窗口整改清单） */
    private final java.util.concurrent.atomic.AtomicInteger outsideDocumentedFallback =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 口径外回退样例，最多 5 条 */
    private final java.util.List<String> fallbackSamples = new ArrayList<>();
    /** M05-007：同包跨层（共享父已定义该包，本环境又定义同包类）计数 */
    private final java.util.concurrent.atomic.AtomicInteger crossLayerPackages =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 同包跨层样例，最多 5 条 */
    private final java.util.List<String> crossLayerSamples = new ArrayList<>();

    /**
     * @param environmentName 日志名，例如 NewFogSandboxClassLoader-Forge-1
     * @param urls            本环境的模组与私有库路径
     * @param parent          共享父加载器，三家环境必须传同一个实例
     */
    public NewFogEnvironmentClassLoader(String environmentName,
                                        URL[] urls,
                                        NewFogSharedClassLoader parent) {
        this(environmentName, urls, parent, null);
    }

    /**
     * 带重映射的环境加载器
     *
     * @param environmentName 日志名
     * @param urls            本环境的模组与私有库路径
     * @param parent          共享父加载器
     * @param mapper          本房间的名字翻译表；null 表示不重映射
     */
    public NewFogEnvironmentClassLoader(String environmentName,
                                        URL[] urls,
                                        NewFogSharedClassLoader parent,
                                        NameMapper mapper) {
        this(environmentName, urls, parent, mapper, null);
    }

    /**
     * 带重映射与加载器键的环境加载器
     *
     * @param environmentName 日志名
     * @param urls            本环境的模组与私有库路径
     * @param parent          共享父加载器
     * @param mapper          本房间的名字翻译表；null 表示不重映射
     * @param loaderKey       房间加载器键（fabric / forge / neoforge）；为空不过滤内嵌变体
     */
    public NewFogEnvironmentClassLoader(String environmentName,
                                        URL[] urls,
                                        NewFogSharedClassLoader parent,
                                        NameMapper mapper,
                                        String loaderKey) {
        super(urls, parent);
        this.environmentName = environmentName;
        this.loaderKey = loaderKey;
        this.fabricNamespaceLocal = "fabric".equalsIgnoreCase(loaderKey);
        this.loadedClasses = Collections.synchronizedList(new ArrayList<>());
        this.remapper = mapper == null ? null : new NewFogClassRemapper(mapper);
        loadNestedJars(urls);
    }

    /**
     * 载入本房间所有 jar 的内嵌 jar
     *
     * 文档依据：Fabric 的 jar-in-jar 规范、11 号文档 3.3 节。
     * 外层的类仍然优先：findClass 先查 getURLs，再查这里。
     *
     * @param urls 本房间的 jar
     */
    private void loadNestedJars(URL[] urls) {
        if (urls == null) {
            return;
        }
        for (URL url : urls) {
            Path jar = toPath(url);
            if (jar == null) {
                continue;
            }
            try {
                NestedJars.Result result = NestedJars.load(jar);
                if (result.jars.isEmpty()) {
                    continue;
                }
                int accepted = 0;
                for (NestedJars.NestedJar nested : result.jars) {
                    if (isForeignNested(nested)) {
                        // 混合 jar 里另一家的内嵌模块：它的服务文件会污染本房间的 SPI，
                        // 类也会和本平台实现重名，整份不接收
                        continue;
                    }
                    accepted++;
                    nestedClassCount += nested.classCount();
                    for (Map.Entry<String, byte[]> entry : nested.entries.entrySet()) {
                        // 先到先得：外层 jar 顺序 → 内嵌 jar 声明顺序
                        nestedEntries.putIfAbsent(entry.getKey(), entry.getValue());
                    }
                }
                nestedJarCount += accepted;
                for (String sample : result.samples) {
                    if (nestedSamples.size() < 5) {
                        nestedSamples.add(sample);
                    }
                }
            } catch (IOException e) {
                // 模组 jar 本身读不开：属于模组侧问题，计数并跳过这个 jar
                System.out.println("[NewFog] " + environmentName + " 内嵌 jar 读取失败 "
                        + jar.getFileName() + ": " + e.getMessage());
            } catch (RuntimeException e) {
                // 解析代码自身抛异常：L4 内部错误，不降级
                throw new IllegalStateException(
                        environmentName + " 内嵌 jar 解析失败: " + jar.getFileName(), e);
            }
        }
        if (nestedJarCount > 0) {
            System.out.println("[NewFog] " + environmentName + " 内嵌 jar "
                    + nestedJarCount + " 个，类 " + nestedClassCount + " 个");
            for (String sample : nestedSamples) {
                System.out.println("[NewFog]   去重: " + sample);
            }
        }
    }

    /**
     * 内嵌 jar 摘要
     *
     * @return 形如 "内嵌 jar 53 个 / 类 2841 个 / 已定义 12 个"
     */
    public String nestedSummary() {
        return "内嵌 jar " + nestedJarCount + " 个 / 类 " + nestedClassCount
                + " 个 / 已定义 " + nestedDefinedClasses.get() + " 个";
    }

    /**
     * 内嵌 jar 是否属于别的加载器
     *
     * 文档依据：11 号文档 2.2 节（房间隔离）、3.8 节（命名空间一致）
     *
     * 混合 jar 常把 fabric / forge / neoforge 三份子模块放在一起；
     * 本房间只接收本平台的子模块，否则服务文件与同名实现会互相污染。
     *
     * @param nested 内嵌 jar
     * @return 属于别家返回 true
     */
    private boolean isForeignNested(NestedJars.NestedJar nested) {
        if (loaderKey == null || "newfog".equalsIgnoreCase(loaderKey)) {
            return false;
        }
        boolean fabric = nested.entries.containsKey("fabric.mod.json");
        boolean neoforge = nested.entries.containsKey("META-INF/neoforge.mods.toml");
        boolean forge = nested.entries.containsKey("META-INF/mods.toml");
        int kinds = (fabric ? 1 : 0) + (neoforge ? 1 : 0) + (forge ? 1 : 0);
        if (kinds != 1) {
            // 没有清单或同时带多份：判不出来就不拦，交给类加载去暴露
            return false;
        }
        String platform = fabric ? "fabric" : neoforge ? "neoforge" : "forge";
        return !loaderKey.equalsIgnoreCase(platform);
    }

    /**
     * URL 转本地 jar 路径
     *
     * @param url 类路径
     * @return 文件路径；不是 file 协议或不是 jar 时返回 null
     */
    private static Path toPath(URL url) {
        if (url == null || !"file".equals(url.getProtocol())) {
            return null;
        }
        try {
            Path path = Path.of(url.toURI());
            String name = path.getFileName() == null ? ""
                    : path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
            return name.endsWith(".jar") ? path : null;
        } catch (java.net.URISyntaxException | RuntimeException e) {
            return null;
        }
    }

    /**
     * 本房间的重映射统计
     *
     * @return 形如 "重映射 241 个类 / 3167 处名字"；没接映射时返回空串
     */
    public String remapSummary() {
        if (remapper == null) {
            return "";
        }
        StringBuilder summary = new StringBuilder("重映射 ").append(remapper.remappedClasses())
                .append(" 个类 / ").append(remapper.remappedNames()).append(" 处名字");
        // M05-004：未解析引用进摘要，不再等链接期报错
        int unmapped = remapper.unmappedReferences();
        if (unmapped > 0) {
            summary.append(" / 未解析 ").append(unmapped).append(" 处（样例: ");
            java.util.List<String> samples = remapper.unmappedSamples();
            for (int i = 0; i < samples.size(); i++) {
                if (i > 0) {
                    summary.append("; ");
                }
                summary.append(samples.get(i));
            }
            summary.append(')');
        }
        return summary.toString();
    }

    public String getEnvironmentName() {
        return environmentName;
    }

    /**
     * 本环境自己加载的类列表（调试用）
     */
    public List<String> getLoadedClasses() {
        synchronized (loadedClasses) {
            return new ArrayList<>(loadedClasses);
        }
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve)
            throws ClassNotFoundException {

        synchronized (getClassLoadingLock(name)) {

            // 1. 已经加载过 → 直接返回
            Class<?> loaded = findLoadedClass(name);
            if (loaded != null) {
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }

            // 2. 共享类与 JDK 类 → 父优先，环境不能自己定义。
            //    Fabric 房间例外：net.fabricmc.* 由官方 fabric-loader 提供，
            //    必须本房间优先，否则官方加载器与模组会绑定到两份同名接口
            boolean parentFirst = NewFogSharedClassLoader.isParentFirst(name)
                    || isSharedByParent(name)
                    || (!fabricNamespaceLocal
                    && NewFogSharedClassLoader.isLegacyFabricInterface(name));
            if (parentFirst
                    && !(fabricNamespaceLocal
                    && NewFogSharedClassLoader.isFabricNamespace(name))) {
                return loadFromParentOrFallback(name, resolve);
            }

            // 3. 环境私有类 → 子优先，本环境先找
            try {
                Class<?> c = findClass(name);
                loadedClasses.add(name);
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            } catch (ClassNotFoundException e) {
                // 4. 本环境没有 → 交给共享父加载器
                return loadFromParent(name, resolve);
            }
        }
    }

    /**
     * 这个类是否被共享父的精确白名单点名
     *
     * 文档依据：11 号文档 3.1 节（白名单按签名闭包展开）
     *
     * 说明：闭包结果是一批具体类名，不在静态前缀里；房间必须父优先，
     * 否则同一份 Forge 类型会在房间和共享层各定义一次
     *
     * @param name 点分名
     * @return 被点名返回 true
     */
    private boolean isSharedByParent(String name) {
        ClassLoader parent = getParent();
        if (parent instanceof NewFogSharedClassLoader) {
            return ((NewFogSharedClassLoader) parent).isShared(name);
        }
        return false;
    }

    /**
     * 父优先类的加载入口
     *
     * 第一阶段允许共享类回退到本环境定义，但原版类绝不回退：
     * 那是 coremod 改写的入口，必须由预检决定放行还是拦截。
     * JDK 类缺失属于运行环境问题，同样原样抛出。
     */
    private Class<?> loadFromParentOrFallback(String name, boolean resolve)
            throws ClassNotFoundException {
        try {
            return loadFromParent(name, resolve);
        } catch (ClassNotFoundException e) {
            // 原版类只能由共享父定义：模组 jar 里带一份改写过的原版类时，
            // 这里就是预检的拦截点，第一阶段一律拦截
            if (NewFogSharedClassLoader.isVanillaClass(name)) {
                reportDecision(false, name);
                throw e;
            }

            if (!ALLOW_SHARED_FALLBACK) {
                throw e;
            }

            // M05-006：文档口径只允许 Fabric API 前缀回退（见上方文档依据）。
            // 口径外的共享类回退不砍断第一阶段启动路径，但必须计数留样：
            // 多个环境各定义一份会造成类型身份不同、跨环境传引用时
            // 触发 loader constraint violation——接入共享层并关开关前，
            // 这些回退就是共享库归属的整改清单
            if (!isDocumentedFallback(name)) {
                outsideDocumentedFallback.incrementAndGet();
                synchronized (fallbackSamples) {
                    if (fallbackSamples.size() < 5) {
                        fallbackSamples.add(name);
                    }
                }
            }
            reportDecision(true, name);
            Class<?> c = findClass(name);
            loadedClasses.add(name);
            if (resolve) {
                resolveClass(c);
            }
            return c;
        }
    }

    /**
     * 记录一次转换审批决策
     *
     * 与 11 号文档 3.3 节的审批单对应：第一阶段没有审批单，
     * 规则固定为"原版类拦截、加载器 API 放行"，只把决策打到日志里，
     * 供排查"某个模组为什么没生效"
     *
     * @param allowed 是否放行
     * @param name    类名
     */
    private void reportDecision(boolean allowed, String name) {
        synchronized (decisionLock) {
            decisionReported++;
            if (decisionReported > MAX_DECISION_REPORTS) {
                return;
            }
            if (decisionReported == MAX_DECISION_REPORTS) {
                System.out.println("[NewFog] " + environmentName
                        + " 审批记录已达 " + MAX_DECISION_REPORTS + " 条，后续不再逐条打印");
                return;
            }
        }
        System.out.println("[NewFog] 预检" + (allowed ? "放行" : "拦截") + " "
                + name + "（" + environmentName + "）");
    }

    /**
     * 交给共享父加载器解析
     */
    private Class<?> loadFromParent(String name, boolean resolve)
            throws ClassNotFoundException {
        ClassLoader parent = getParent();
        if (parent == null) {
            parent = ClassLoader.getSystemClassLoader();
        }
        Class<?> c = parent.loadClass(name);
        if (resolve) {
            resolveClass(c);
        }
        return c;
    }

    /**
     * 第一阶段允许回退的共享类范围
     *
     * 原版类、Mixin 与加载器能力包都要先在父里找，父里没有才回到本环境：
     *   · net.minecraft / com.mojang：永远不回退，由共享父唯一提供
     *   · org.spongepowered.asm、Forge / NeoForge 能力包、Fabric API：
     *     这些类住在加载器自己的库 jar 里，第一阶段允许环境定义
     *
     * 接入共享层类路径后，这里会改成读取审批单。
     */
    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        // 即使有调用方绕过 loadClass 直接 findClass，也不能在这里定义原版类
        if (NewFogSharedClassLoader.isVanillaClass(name)) {
            reportDecision(false, name);
            throw new ClassNotFoundException(
                    name + "（原版类只能由共享父加载器定义）");
        }

        String entry = name.replace('.', '/') + ".class";
        ClassSource own = readOwnClass(entry);
        byte[] original = own == null ? null : own.bytes;
        boolean fromNested = false;
        if (original == null) {
            // 顶层 jar 没有才查内嵌 jar，保证"外层优先"
            original = nestedEntries.get(entry);
            fromNested = original != null;
        }
        if (original == null) {
            throw new ClassNotFoundException(name);
        }

        byte[] bytes = original;
        if (remapper != null) {
            try {
                bytes = remapper.remap(original);
            } catch (IOException e) {
                // 重映射器是我们自己的代码，翻不动说明实现有缺口（L4），
                // 用原始字节继续只会把错误藏到运行期，这里直接失败
                throw new IllegalStateException(
                        environmentName + " 重映射失败: " + name, e);
            }
        }

        if (fromNested) {
            nestedDefinedClasses.incrementAndGet();
        }

        // 只有审批单点名要改的类才过 Mixin；名单为空时这段不生效
        String internalName = name.replace('.', '/');
        if (MixinEngine.shouldTransform(internalName)) {
            try {
                bytes = MixinEngine.transform(internalName, bytes);
                mixinApplied.incrementAndGet();
            } catch (Throwable t) {
                // 已通过审批的目标在运行期注入失败，说明试用/接线有缺口，
                // 属于我们自己的问题（L4）：不定义半成品，直接失败
                mixinFailures.incrementAndGet();
                throw new IllegalStateException(
                        environmentName + " Mixin 失败: " + name, t);
            }
        }

        // M05-007：同包跨层观测——本环境要定义的类，其包名若已由共享父
        // 定义，包内包私有成员跨层访问会 IllegalAccessError。规划侧已按
        // 签名闭包收敛，这里不拒绝定义（Fabric API 回退等场景合法），
        // 只计数留样供核对规划闭包是否漏项
        int lastDot = name.lastIndexOf('.');
        if (lastDot > 0) {
            String packageName = name.substring(0, lastDot);
            ClassLoader parent = getParent();
            if (parent instanceof NewFogSharedClassLoader
                    && ((NewFogSharedClassLoader) parent).isPackageDefined(packageName)) {
                crossLayerPackages.incrementAndGet();
                synchronized (crossLayerSamples) {
                    if (crossLayerSamples.size() < 5) {
                        crossLayerSamples.add(packageName + " / " + name);
                    }
                }
            }
        }

        if (own != null) {
            // 带上来源 jar：官方 fabric-loader 需要从 CodeSource 定位自己的 jar
            return defineClass(name, bytes, 0, bytes.length,
                    new java.security.CodeSource(own.url,
                            (java.security.cert.Certificate[]) null));
        }
        return defineClass(name, bytes, 0, bytes.length);
    }

    /**
     * Mixin 处理摘要
     *
     * 文档依据：11 号文档 3.6 节（运行期按审批单执行）
     *
     * @return 形如 "Mixin 应用 12 个 / 失败 1 个"；未启用时返回空串
     */
    public String mixinSummary() {
        if (mixinApplied.get() == 0 && mixinFailures.get() == 0) {
            return "";
        }
        return "Mixin 应用 " + mixinApplied.get() + " 个 / 失败 " + mixinFailures.get() + " 个";
    }

    /**
     * M05-007：同包跨层摘要
     *
     * @return 形如 "同包跨层 2 个（样例: p.k / p.k.Cls; ...）"；无返回空串
     */
    public String crossLayerSummary() {
        int count = crossLayerPackages.get();
        if (count == 0) {
            return "";
        }
        StringBuilder summary = new StringBuilder("同包跨层 ").append(count)
                .append(" 个（样例: ");
        synchronized (crossLayerSamples) {
            for (int i = 0; i < crossLayerSamples.size(); i++) {
                if (i > 0) {
                    summary.append("; ");
                }
                summary.append(crossLayerSamples.get(i));
            }
        }
        return summary.append('）').toString();
    }

    /**
     * 文档口径内回退前缀判定
     *
     * @param name 点分类名
     * @return 命中 Fabric API 前缀返回 true
     */
    private static boolean isDocumentedFallback(String name) {
        for (String prefix : DOCUMENTED_FALLBACK_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * M05-006：口径外共享类回退摘要
     *
     * @return 形如 "口径外回退 3 个（样例: a.b.C; ...）"；无回退返回空串
     */
    public String fallbackSummary() {
        int outside = outsideDocumentedFallback.get();
        if (outside == 0) {
            return "";
        }
        StringBuilder summary = new StringBuilder("口径外回退 ").append(outside)
                .append(" 个（样例: ");
        synchronized (fallbackSamples) {
            for (int i = 0; i < fallbackSamples.size(); i++) {
                if (i > 0) {
                    summary.append("; ");
                }
                summary.append(fallbackSamples.get(i));
            }
        }
        return summary.append('）').toString();
    }

    /**
     * 运行期往本房间追加一个 jar
     *
     * 文档依据：11 号文档 2.6 路线甲（兼容层提供另一家的接口）、
     *           Fabric 规范里 FabricLauncher.addToClassPath 的语义
     *
     * 用途：CustomSkinLoader 这类引导 jar 会在 Mixin 插件里把公共 jar
     * 释放到磁盘再登记进类路径，官方 Fabric 由 Knot 完成这一步。
     *
     * @param jar jar 路径
     * @return 已加入返回 true；路径非法或不可读返回 false
     */
    public boolean addRuntimeJar(Path jar) {
        if (jar == null || !Files.isRegularFile(jar)) {
            // 模组释放出来的 jar 不存在 = 它接下来的功能全缺，直接炸
            throw new IllegalStateException(environmentName
                    + " 运行期 jar 不存在: " + jar);
        }
        try {
            addURL(jar.toUri().toURL());
        } catch (java.net.MalformedURLException e) {
            throw new IllegalStateException(environmentName
                    + " 运行期 jar 路径非法: " + jar, e);
        }
        try {
            NestedJars.Result nested = NestedJars.load(jar);
            for (NestedJars.NestedJar child : nested.jars) {
                for (Map.Entry<String, byte[]> entry : child.entries.entrySet()) {
                    nestedEntries.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
        } catch (IOException | RuntimeException e) {
            // 追加的 jar 读不开，后续类会缺，不能当作"加进来了"
            throw new IllegalStateException(environmentName
                    + " 运行期 jar 读取失败: " + jar.getFileName(), e);
        }
        System.out.println("[NewFog] " + environmentName
                + " 运行期加入类路径: " + jar.getFileName());
        return true;
    }

    /**
     * 只从本环境的 jar 里读类字节，不碰父加载器
     *
     * 用 getResourceAsStream 会把父加载器也搜进来，
     * 那样会把父已有的类在本环境再定义一份，反而破坏隔离
     *
     * 同时带回来源 URL：官方 fabric-loader 会读类的 CodeSource
     * 来定位自己所在的 jar，没有来源会让它直接 NPE
     *
     * @param entry jar 内路径，形如 net/minecraft/class_1297.class
     * @return 字节与来源；本环境没有这个类时返回 null
     */
    private ClassSource readOwnClass(String entry) {
        for (URL url : getURLs()) {
            try {
                URL target = new URL("jar:" + url.toExternalForm() + "!/" + entry);
                try (InputStream in = target.openStream()) {
                    return new ClassSource(in.readAllBytes(), url);
                } catch (IOException ignored) {
                    // 这个 jar 里没有，继续下一个
                }
            } catch (MalformedURLException ignored) {
                // 不是 jar URL，跳过
            }
        }
        return null;
    }

    /**
     * 一次类读取的结果：字节 + 来源 jar
     */
    private static final class ClassSource {

        final byte[] bytes;
        final URL url;

        ClassSource(byte[] bytes, URL url) {
            this.bytes = bytes;
            this.url = url;
        }
    }

    /**
     * 找资源：父与顶层 jar 优先，没有再查内嵌 jar
     *
     * 文档依据：Fabric 的 jar-in-jar 规范——内嵌 jar 里的资源（fabric.mod.json、
     * mixin 配置、assets）对外层同样可见，但同名的外层资源优先。
     *
     * @param name 资源名
     * @return 资源 URL；没有返回 null
     */
    @Override
    public URL getResource(String name) {
        URL top = super.getResource(name);
        if (top != null || name == null) {
            return top;
        }
        byte[] data = nestedEntries.get(name);
        return data == null ? null : nestedUrl(name, data);
    }

    /**
     * 以流的方式找资源，行为同 getResource
     *
     * @param name 资源名
     * @return 输入流；没有返回 null
     */
    @Override
    public InputStream getResourceAsStream(String name) {
        InputStream top = super.getResourceAsStream(name);
        if (top != null || name == null) {
            return top;
        }
        byte[] data = nestedEntries.get(name);
        return data == null ? null : new ByteArrayInputStream(data);
    }

    /**
     * 找全部同名资源：顶层在前，内嵌 jar 在后
     *
     * ServiceLoader 会走这里，缺了它内嵌 jar 里的 META-INF/services 就看不到。
     *
     * @param name 资源名
     * @return 资源 URL 枚举
     * @throws IOException 父加载器读取失败
     */
    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        List<URL> urls = new ArrayList<>();
        Enumeration<URL> top = super.getResources(name);
        while (top.hasMoreElements()) {
            urls.add(top.nextElement());
        }
        if (name != null) {
            byte[] data = nestedEntries.get(name);
            if (data != null) {
                URL nested = nestedUrl(name, data);
                if (nested != null) {
                    urls.add(nested);
                }
            }
        }
        return Collections.enumeration(urls);
    }

    /**
     * 把内存里的资源包成 URL
     *
     * @param name 资源名
     * @param data 字节
     * @return URL；构造失败返回 null
     */
    private static URL nestedUrl(String name, byte[] data) {
        try {
            return new URL(null, "newfog-nested:/" + name, new BytesHandler(data));
        } catch (MalformedURLException e) {
            return null;
        }
    }

    /**
     * 内存字节的 URL 处理器
     */
    private static final class BytesHandler extends URLStreamHandler {

        private final byte[] data;

        BytesHandler(byte[] data) {
            this.data = data;
        }

        @Override
        protected URLConnection openConnection(URL url) {
            return new URLConnection(url) {
                @Override
                public void connect() {
                    connected = true;
                }

                @Override
                public InputStream getInputStream() {
                    return new ByteArrayInputStream(data);
                }

                @Override
                public int getContentLength() {
                    return data.length;
                }
            };
        }
    }

    /**
     * 把本环境设为当前线程的上下文类加载器
     *
     * 模组初始化前调用，保证模组里的 ServiceLoader、反射和资源查找
     * 优先落到本环境。
     *
     * @return 切换前的上下文类加载器，供恢复使用
     */
    public ClassLoader applyContextClassLoader() {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(this);
        return previous;
    }

    /**
     * 恢复线程上下文类加载器
     *
     * @param previous applyContextClassLoader 返回的旧值；可以为 null
     */
    public static void restoreContextClassLoader(ClassLoader previous) {
        Thread.currentThread().setContextClassLoader(previous);
    }

    @Override
    public String toString() {
        return environmentName;
    }
}
