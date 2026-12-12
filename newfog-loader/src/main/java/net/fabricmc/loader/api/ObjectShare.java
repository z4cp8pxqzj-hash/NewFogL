package net.fabricmc.loader.api;

import java.util.function.BiConsumer;

/**
 * ObjectShare - 模组间共享对象表
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）、11 号文档 2.6 节路线甲
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.ObjectShare 同名同签名
 *   · 供模组跨加载器共享对象（Fabric API 的部分模块会用到）
 *
 * 不负责：
 *   · 持久化（只在进程内有效）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface ObjectShare {

    /**
     * 取一个共享对象
     *
     * @param key 键
     * @return 值；没有返回 null
     */
    Object get(String key);

    /**
     * 等某个键出现时回调
     *
     * 键已存在时立即回调；否则登记等待，写入时触发一次。
     *
     * @param key      键
     * @param consumer 回调，参数是键与值
     */
    void whenAvailable(String key, BiConsumer<String, Object> consumer);

    /**
     * 写入并返回旧值
     *
     * @param key   键
     * @param value 值
     * @return 旧值；没有返回 null
     */
    Object put(String key, Object value);

    /**
     * 键不存在时写入
     *
     * @param key   键
     * @param value 值
     * @return 已存在的值；没有返回 null
     */
    Object putIfAbsent(String key, Object value);

    /**
     * 删除一个键
     *
     * @param key 键
     * @return 被删除的值；没有返回 null
     */
    Object remove(String key);
}
