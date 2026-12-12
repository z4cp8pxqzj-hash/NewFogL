package net.fabricmc.loader.api.metadata;

import java.util.Map;

/**
 * CustomValue - fabric.mod.json 里的自定义字段值
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）
 *
 * 职责：与官方同名同签名，供模组读取清单自定义字段
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface CustomValue {

    /** 值类型 */
    enum CvType {
        OBJECT, ARRAY, STRING, NUMBER, BOOLEAN, NULL
    }

    /**
     * 值类型
     *
     * @return 类型
     */
    CvType getType();

    /**
     * 当对象读
     *
     * @return 对象视图
     */
    CvObject getAsObject();

    /**
     * 当数组读
     *
     * @return 数组视图
     */
    CvArray getAsArray();

    /**
     * 当字符串读
     *
     * @return 字符串
     */
    String getAsString();

    /**
     * 当数字读
     *
     * @return 数字
     */
    Number getAsNumber();

    /**
     * 当布尔读
     *
     * @return 布尔
     */
    boolean getAsBoolean();

    /** 对象视图 */
    interface CvObject extends Iterable<Map.Entry<String, CustomValue>>, CustomValue {

        int size();

        boolean containsKey(String key);

        CustomValue get(String key);
    }

    /** 数组视图 */
    interface CvArray extends Iterable<CustomValue>, CustomValue {

        int size();

        CustomValue get(int index);
    }
}
