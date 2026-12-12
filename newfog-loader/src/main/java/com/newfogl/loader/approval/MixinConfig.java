package com.newfogl.loader.approval;

import com.newfogl.loader.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * MixinConfig - 一份 mixin 配置的扫描视图
 *
 * 文档依据：11 号文档 3.3 节（请求来源：fabric.mod.json 的 mixins 字段、
 *           模组 jar 里的 *.mixins.json、mods.toml 的 [[mixins]]、清单属性 MixinConfigs）
 *
 * 职责：
 *   · 从配置 JSON 里取出要应用的混入类（mixins + client）与排序优先级
 *   · 记录 refmap 路径与 required 标记，供后续阶段判断
 *
 * 不负责：
 *   · 读取混入类的注解（由 MixinTargetReader 负责）
 *   · 名字空间换算（由 TransformScanner 用 NameMapper 完成）
 *
 * 客户端实例的取舍：
 *   · mixins 两侧都生效，client 只在客户端生效，本项目只做客户端实例，
 *     所以 mixins + client 都收，server 只计数不应用（不静默丢弃）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class MixinConfig {

    /** 配置在 jar 内的路径 */
    public final String source;
    /** 混入类所在包，可为空串 */
    public final String packageName;
    /** 要应用的混入类，全限定点分名 */
    public final List<String> classes;
    /** 只服务端生效的混入类，仅用于计数 */
    public final List<String> serverClasses;
    /** 排序优先级，数值越小越先执行 */
    public final int priority;
    /** refmap 路径，可为空串 */
    public final String refmap;
    /** 插件类名，可为空串；插件在选中时运行，抛 Error 会打断整轮选择 */
    public final String plugin;
    /** 配置是否必需；required 的配置缺类属于严重问题 */
    public final boolean required;

    private MixinConfig(String source, String packageName, List<String> classes,
                        List<String> serverClasses, int priority, String refmap,
                        String plugin, boolean required) {
        this.source = source;
        this.packageName = packageName;
        this.classes = List.copyOf(classes);
        this.serverClasses = List.copyOf(serverClasses);
        this.priority = priority;
        this.refmap = refmap;
        this.plugin = plugin;
        this.required = required;
    }

    /**
     * 解析一份配置
     *
     * @param source 配置在 jar 内的路径，用于日志与 requestId
     * @param json   配置文本
     * @return 配置视图；JSON 结构不认识时返回 null
     */
    public static MixinConfig parse(String source, String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        Map<String, Object> root;
        try {
            root = Json.asObject(Json.parse(json));
        } catch (RuntimeException e) {
            return null;
        }

        String packageName = Json.string(root, "package", "");
        int priority = Json.integer(root, "priority", 1000);
        String refmap = Json.string(root, "refmap", "");
        String plugin = Json.string(root, "plugin", "");
        boolean required = Json.bool(root, "required", false);

        List<String> classes = new ArrayList<>();
        classes.addAll(qualifiedNames(root, "mixins", packageName));
        classes.addAll(qualifiedNames(root, "client", packageName));
        List<String> serverClasses = qualifiedNames(root, "server", packageName);

        return new MixinConfig(source, packageName, classes, serverClasses,
                priority, refmap, plugin, required);
    }

    /**
     * 读一个字符串数组并补全包名
     *
     * 约定：配置里的类名相对 package；已经写成全限定名的（以 package + "." 开头）原样保留。
     *
     * @param root        配置根对象
     * @param key         字段名
     * @param packageName 包名
     * @return 全限定点分名列表
     */
    private static List<String> qualifiedNames(Map<String, Object> root, String key,
                                               String packageName) {
        List<String> result = new ArrayList<>();
        List<Object> array = Json.array(root, key);
        for (Object item : array) {
            if (!(item instanceof String)) {
                continue;
            }
            String name = ((String) item).trim();
            if (name.isEmpty()) {
                continue;
            }
            if (packageName.isEmpty() || name.startsWith(packageName + '.')) {
                result.add(name);
            } else {
                result.add(packageName + '.' + name);
            }
        }
        return result;
    }
}
