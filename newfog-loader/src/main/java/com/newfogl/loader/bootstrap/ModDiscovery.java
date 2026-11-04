package com.newfogl.loader.bootstrap;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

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
 *   · 字节码注解扫描（Forge 的 @Mod 需要读 class 常量池，本类不做）
 *
 * 支持的清单，按优先级：
 *   · newfog.json                 自有清单，entrypoint 显式声明入口类
 *   · fabric.mod.json             entrypoints.main 与 entrypoints.client 的全部值
 *   · META-INF/neoforge.mods.toml 只有 modId，无入口（NeoForge 靠注解）
 *   · META-INF/mods.toml          只有 modId，无入口（Forge 靠注解）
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

    /** main 入口可调用的初始化方法，按顺序尝试，只认无参 */
    private static final String[] MAIN_INIT_METHODS = {
            "onInitialize", "initialize", "init", "main"
    };

    /** client 入口可调用的初始化方法，按顺序尝试，只认无参 */
    private static final String[] CLIENT_INIT_METHODS = {
            "onInitializeClient", "onInitialize", "initialize", "init", "main"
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

        /** main 或 client */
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
        if (mods.isEmpty()) {
            System.out.println(PREFIX + sandboxName + " 未发现可识别的模组清单");
            return 0;
        }

        int initialized = 0;

        for (DiscoveredMod mod : mods) {
            String label = mod.modId == null ? mod.jarName : mod.modId;

            if (mod.entrypoints.isEmpty()) {
                System.out.println(PREFIX + "发现 " + label + "（" + mod.source
                        + "），未声明入口类，跳过初始化");
                continue;
            }

            int succeeded = 0;
            for (Entrypoint entrypoint : mod.entrypoints) {
                if (invokeEntrypoint(label, entrypoint, loader)) {
                    succeeded++;
                }
            }

            if (succeeded > 0) {
                initialized++;
            }
        }

        System.out.println(PREFIX + sandboxName + " 发现 " + mods.size()
                + " 个模组，初始化 " + initialized + " 个");
        return initialized;
    }

    /**
     * 调用一条入口
     *
     * @param label      日志用模组名
     * @param entrypoint 入口类型与类名
     * @param loader     本环境的类加载器
     * @return 是否成功调用
     */
    private static boolean invokeEntrypoint(String label, Entrypoint entrypoint,
                                            ClassLoader loader) {
        try {
            Class<?> entry = Class.forName(entrypoint.className, true, loader);
            Method method = findInitMethod(entry, entrypoint.type);

            if (method == null) {
                System.out.println(PREFIX + "发现 " + label + "，入口 "
                        + entrypoint.className + " 没有可调用的无参初始化方法，跳过");
                return false;
            }

            Object target = null;
            if (!Modifier.isStatic(method.getModifiers())) {
                target = entry.getDeclaredConstructor().newInstance();
            }

            method.setAccessible(true);
            method.invoke(target);

            System.out.println(PREFIX + "已初始化 " + label + "（" + entrypoint.type
                    + "：" + entrypoint.className + "）");
            return true;

        } catch (ClassNotFoundException e) {
            System.out.println(PREFIX + "发现 " + label + "，但入口类缺失: "
                    + entrypoint.className);
        } catch (NoClassDefFoundError e) {
            System.out.println(PREFIX + "发现 " + label + "，但缺少依赖类: "
                    + e.getMessage() + "（多半是没装对应加载器）");
        } catch (Throwable t) {
            System.out.println(PREFIX + "发现 " + label + "，入口 "
                    + entrypoint.className + " 初始化失败: " + describeFailure(t));
        }
        return false;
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
        return sb.toString();
    }

    /**
     * 扫描一组 jar，读出每个模组的元数据
     *
     * @param jars 沙盒里的 jar
     * @return 发现结果，无法识别清单的 jar 不返回
     */
    public static List<DiscoveredMod> scan(List<Path> jars) {
        List<DiscoveredMod> found = new ArrayList<>();
        for (Path jar : jars) {
            DiscoveredMod mod = readOne(jar);
            if (mod != null) {
                found.add(mod);
            }
        }
        return found;
    }

    /**
     * 读取单个 jar 的清单
     *
     * @param jar jar 文件
     * @return 发现结果；没有任何可识别清单时返回 null
     */
    private static DiscoveredMod readOne(Path jar) {
        String jarName = jar.getFileName().toString();

        try (ZipFile zip = new ZipFile(jar.toFile())) {
            // 1. 自有清单优先：入口类写得最明确
            String text = readEntry(zip, META_NEWFOG);
            if (text != null) {
                List<Entrypoint> entrypoints = new ArrayList<>();
                String entry = extractJsonString(text, "entrypoint");
                if (entry != null && !entry.isBlank()) {
                    entrypoints.add(new Entrypoint("main", entry.trim()));
                }
                return new DiscoveredMod(jarName,
                        extractJsonString(text, "id"),
                        extractJsonString(text, "version"),
                        entrypoints,
                        META_NEWFOG);
            }

            // 2. Fabric 清单：main 与 client 都收，交给初始化阶段分别调用
            text = readEntry(zip, META_FABRIC);
            if (text != null) {
                List<Entrypoint> entrypoints = new ArrayList<>();
                for (String className : extractEntrypoints(text, "main")) {
                    entrypoints.add(new Entrypoint("main", className));
                }
                for (String className : extractEntrypoints(text, "client")) {
                    entrypoints.add(new Entrypoint("client", className));
                }
                return new DiscoveredMod(jarName,
                        extractJsonString(text, "id"),
                        extractJsonString(text, "version"),
                        entrypoints,
                        META_FABRIC);
            }

            // 3. Forge / NeoForge：清单只声明 modId，入口靠 @Mod 注解，
            //    本类不做注解扫描，所以只报发现、不给入口
            text = readEntry(zip, META_NEOFORGE);
            if (text != null) {
                return new DiscoveredMod(jarName,
                        extractTomlModId(text), null, List.of(), META_NEOFORGE);
            }

            text = readEntry(zip, META_FORGE);
            if (text != null) {
                return new DiscoveredMod(jarName,
                        extractTomlModId(text), null, List.of(), META_FORGE);
            }

            return null;

        } catch (IOException e) {
            System.out.println(PREFIX + "读取模组失败: " + jarName + "，" + e.getMessage());
            return null;
        }
    }

    /**
     * 读 jar 内的文本条目
     *
     * @param zip  已打开的 jar
     * @param name 条目名
     * @return 文本；条目不存在返回 null
     * @throws IOException 读取失败
     */
    private static String readEntry(ZipFile zip, String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) {
            return null;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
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
        String[] names = "client".equals(type)
                ? CLIENT_INIT_METHODS : MAIN_INIT_METHODS;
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
