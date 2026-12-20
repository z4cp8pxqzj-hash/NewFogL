package com.newfogl.loader.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * DeployManifest - 部署清单
 *
 * 文档依据：03 号文档（mod加载器开发文档）5.5 节
 *
 * 职责：
 *   · 记录源文件到部署文件的映射关系
 *   · 持久化为 deploy-manifest.json
 *   · 供下次启动时做增量部署判断
 *
 * 不负责：
 *   · 执行部署（由 ModDeployer 负责）
 *   · 计算哈希（由 FingerprintGenerator 负责）
 *
 * 集合口径（M01-005 修复，依据 01 号审计 M01-005、03 号文档 5.5 节）：
 *   · getMappings 返回不可变视图，外部增删会抛 UnsupportedOperationException
 *   · 追加映射走 addMapping；setMappings 拒绝 null 并做防御性拷贝
 *
 * 被依赖：
 *   · ModDeployer - 部署完成后写入
 *   · DeployManifestWriter - 序列化为 JSON
 */
public class DeployManifest {

    private List<Mapping> mappings;

    public DeployManifest() {
        this.mappings = new ArrayList<>();
    }

    public List<Mapping> getMappings() {
        return Collections.unmodifiableList(mappings);
    }

    public void setMappings(List<Mapping> mappings) {
        if (mappings == null) {
            throw new IllegalArgumentException("DeployManifest.mappings 不允许为 null");
        }
        this.mappings = new ArrayList<>(mappings);
    }

    public void addMapping(Mapping mapping) {
        if (mapping != null) {
            this.mappings.add(mapping);
        }
    }

    /**
     * Mapping - 单条部署映射
     *
     * 记录一个源文件对应到哪个部署文件。
     */
    public static class Mapping {

        private String source;
        private String target;
        private String loader;
        private String shortId;
        private String modId;
        private String hash;

        public Mapping() {
        }

        public String getSource() {
            return source;
        }

        public void setSource(String source) {
            this.source = source;
        }

        public String getTarget() {
            return target;
        }

        public void setTarget(String target) {
            this.target = target;
        }

        public String getLoader() {
            return loader;
        }

        public void setLoader(String loader) {
            this.loader = loader;
        }

        public String getShortId() {
            return shortId;
        }

        public void setShortId(String shortId) {
            this.shortId = shortId;
        }

        public String getModId() {
            return modId;
        }

        public void setModId(String modId) {
            this.modId = modId;
        }

        public String getHash() {
            return hash;
        }

        public void setHash(String hash) {
            this.hash = hash;
        }
    }
}