package com.newfogl.loader.model;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * ModDescriptor - 模组描述符
 *
 * 文档依据：03 号文档（mod加载器开发文档）5.1 节
 *
 * 职责：
 *   · 描述一个已解析的模组的完整信息
 *   · 承载扫描器解析出来的元数据
 *   · 作为预检、解析、部署各阶段的输入
 *
 * 不负责：
 *   · 解析 jar 文件（由 MetadataScanner 负责）
 *   · 校验字段合法性（由 PreFlightChecker 负责）
 *
 * 被依赖：
 *   · MetadataScanner - 扫描后产出
 *   · PreFlightChecker - 预检时逐条检查
 *   · DependencyGraph - 构建依赖图时用
 *   · ModDeployer - 部署时读取字段决定文件名
 */
public class ModDescriptor {

    private String jarFileName;
    private String modId;
    private String version;
    private String displayName;
    private LoaderTag loaderType;
    private String shortId;
    private Set<String> featureTags;
    private List<Dependency> hardDeps;
    private List<Dependency> softDeps;
    private List<String> conflicts;
    private String fileHash;

    public ModDescriptor() {
        this.loaderType = LoaderTag.UNKNOWN;
        this.featureTags = new HashSet<>();
        this.hardDeps = new ArrayList<>();
        this.softDeps = new ArrayList<>();
        this.conflicts = new ArrayList<>();
    }

    public String getJarFileName() {
        return jarFileName;
    }

    public void setJarFileName(String jarFileName) {
        this.jarFileName = jarFileName;
    }

    public String getModId() {
        return modId;
    }

    public void setModId(String modId) {
        this.modId = modId;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public LoaderTag getLoaderType() {
        return loaderType;
    }

    public void setLoaderType(LoaderTag loaderType) {
        this.loaderType = loaderType;
    }

    public String getShortId() {
        return shortId;
    }

    public void setShortId(String shortId) {
        this.shortId = shortId;
    }

    public Set<String> getFeatureTags() {
        return featureTags;
    }

    public void setFeatureTags(Set<String> featureTags) {
        this.featureTags = featureTags;
    }

    public List<Dependency> getHardDeps() {
        return hardDeps;
    }

    public void setHardDeps(List<Dependency> hardDeps) {
        this.hardDeps = hardDeps;
    }

    public List<Dependency> getSoftDeps() {
        return softDeps;
    }

    public void setSoftDeps(List<Dependency> softDeps) {
        this.softDeps = softDeps;
    }

    public List<String> getConflicts() {
        return conflicts;
    }

    public void setConflicts(List<String> conflicts) {
        this.conflicts = conflicts;
    }

    public String getFileHash() {
        return fileHash;
    }

    public void setFileHash(String fileHash) {
        this.fileHash = fileHash;
    }
}