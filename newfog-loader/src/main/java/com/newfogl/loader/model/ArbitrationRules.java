package com.newfogl.loader.model;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * ArbitrationRules - 仲裁规则缓存
 *
 * 文档依据：03 号文档（mod加载器开发文档）5.6 节
 *
 * 职责：
 *   · 保存本次仲裁的指纹、生成时间、模组数量
 *   · 保存加载器优先级、长 ID 到短编号的映射
 *   · 持久化为 newfog-rules.json（注：启动器侧的 newfog-rules.json 是同一份数据）
 *
 * 不负责：
 *   · 计算指纹（由 FingerprintGenerator 负责）
 *   · 分配短编号（由 MetadataScanner 负责）
 *
 * 集合口径（M01-005 修复，依据 01 号审计 M01-005、03 号文档 5.6 节）：
 *   · getLoaderPriority 返回数组副本、getShortIdMap 返回不可变视图，
 *     外部拿到后改元素不会影响仲裁规则
 *   · setter 拒绝 null，并对传入数组 / 映射做防御性拷贝
 *
 * 被依赖：
 *   · CacheValidator - 比对指纹
 *   · ScriptGenerator - 读取 shortIdMap
 */
public class ArbitrationRules {

    private String fingerprint;
    private String generatedAt;
    private int modCount;
    private String[] loaderPriority;
    private Map<String, String> shortIdMap;

    public ArbitrationRules() {
        this.loaderPriority = new String[0];
        this.shortIdMap = new HashMap<>();
    }

    public String getFingerprint() {
        return fingerprint;
    }

    public void setFingerprint(String fingerprint) {
        this.fingerprint = fingerprint;
    }

    public String getGeneratedAt() {
        return generatedAt;
    }

    public void setGeneratedAt(String generatedAt) {
        this.generatedAt = generatedAt;
    }

    public int getModCount() {
        return modCount;
    }

    public void setModCount(int modCount) {
        this.modCount = modCount;
    }

    public String[] getLoaderPriority() {
        return loaderPriority.clone();
    }

    public void setLoaderPriority(String[] loaderPriority) {
        if (loaderPriority == null) {
            throw new IllegalArgumentException("ArbitrationRules.loaderPriority 不允许为 null");
        }
        this.loaderPriority = loaderPriority.clone();
    }

    public Map<String, String> getShortIdMap() {
        return Collections.unmodifiableMap(shortIdMap);
    }

    public void setShortIdMap(Map<String, String> shortIdMap) {
        if (shortIdMap == null) {
            throw new IllegalArgumentException("ArbitrationRules.shortIdMap 不允许为 null");
        }
        this.shortIdMap = new HashMap<>(shortIdMap);
    }
}