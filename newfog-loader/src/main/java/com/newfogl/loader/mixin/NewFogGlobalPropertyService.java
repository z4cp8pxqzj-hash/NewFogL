package com.newfogl.loader.mixin;

import org.spongepowered.asm.service.IGlobalPropertyService;
import org.spongepowered.asm.service.IPropertyKey;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * NewFogGlobalPropertyService - Mixin 的全局属性表
 *
 * 文档依据：11 号文档 5.1 节交付 6（Mixin 试用）
 *
 * 职责：
 *   · 提供 Mixin 启动期使用的键值存储（注册状态、启动参数等）
 *
 * 不负责：
 *   · 任何业务配置（NewFog 自己的配置不走这里）
 *
 * 依赖：
 *   · sponge-mixin 的 IGlobalPropertyService - 服务接口
 *
 * 被依赖：
 *   · sponge-mixin - MixinBootstrap.init() 通过 ServiceLoader 发现本服务
 *
 * 为什么必须有：
 *   sponge-mixin 自带的实现只面向 LaunchWrapper 与 ModLauncher，
 *   在 NewFog 的环境加载器里都加载不了；缺了它 MixinBootstrap.init()
 *   会直接抛 "No mixin global property service is available"。
 *
 * 注册方式：
 *   META-INF/services/org.spongepowered.asm.service.IGlobalPropertyService
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class NewFogGlobalPropertyService implements IGlobalPropertyService {

    private final Map<String, Object> properties = new ConcurrentHashMap<>();
    private final Map<String, IPropertyKey> keys = new ConcurrentHashMap<>();

    @Override
    public IPropertyKey resolveKey(String name) {
        return keys.computeIfAbsent(name, Key::new);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> T getProperty(IPropertyKey key) {
        return key == null ? null : (T) properties.get(nameOf(key));
    }

    @Override
    public void setProperty(IPropertyKey key, Object value) {
        if (key == null) {
            return;
        }
        if (value == null) {
            properties.remove(nameOf(key));
        } else {
            properties.put(nameOf(key), value);
        }
    }

    @Override
    public <T> T getProperty(IPropertyKey key, T defaultValue) {
        T value = getProperty(key);
        return value == null ? defaultValue : value;
    }

    @Override
    public String getPropertyString(IPropertyKey key, String defaultValue) {
        Object value = getProperty(key);
        return value == null ? defaultValue : String.valueOf(value);
    }

    /**
     * 取键名
     *
     * @param key 键
     * @return 键名；不是本实现的键时用 toString
     */
    private static String nameOf(IPropertyKey key) {
        return key instanceof Key ? ((Key) key).name : String.valueOf(key);
    }

    /**
     * 属性键
     */
    private static final class Key implements IPropertyKey {

        private final String name;

        Key(String name) {
            this.name = name == null ? "" : name;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key && name.equals(((Key) other).name);
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }

        @Override
        public String toString() {
            return name;
        }
    }
}
