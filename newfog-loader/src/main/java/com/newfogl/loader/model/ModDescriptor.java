package com.newfogl.loader.model;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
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
 *   · 记录 jar-in-jar 里捆绑的嵌套 mod
 *   · 作为预检、解析、部署各阶段的输入
 *
 * 不负责：
 *   · 解析 jar 文件（由 MetadataScanner 负责）
 *   · 校验字段合法性（由 PreFlightChecker 负责）
 *
 * 集合口径（M01-005 修复，依据 01 号审计 M01-005、03 号文档 5.1 节）：
 *   · 六个集合 getter 返回不可变视图，外部拿到引用后增删会抛
 *     UnsupportedOperationException，不能再就地改写描述符
 *   · 解析期写入统一走 addFeatureTag / addHardDep / addSoftDep /
 *     addConflict / addBundledModId / addAliasModId 六个受控添加方法
 *   · 集合 setter 只允许在"整批替换"语义下使用：null 直接拒绝，
 *     传入的集合做防御性拷贝，之后调用方改自己的集合不影响描述符
 *
 * 被依赖：
 *   · MetadataScanner - 扫描后产出
 *   · PreFlightChecker - 预检时逐条检查
 *   · DependencyGraph - 构建依赖图时用
 *   · ModDeployer - 部署时读取字段决定文件名
 *   · SkinModChecker - 读取 jar 计算字节码相似度
 */
public class ModDescriptor {

    private Path jarPath;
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
    private Set<String> bundledModIds;
    private Set<String> aliasModIds;

    public ModDescriptor() {
        this.loaderType = LoaderTag.UNKNOWN;
        this.featureTags = new HashSet<>();
        this.hardDeps = new ArrayList<>();
        this.softDeps = new ArrayList<>();
        this.conflicts = new ArrayList<>();
        this.bundledModIds = new HashSet<>();
        this.aliasModIds = new HashSet<>();
    }

    public Path getJarPath() {
        return jarPath;
    }

    public void setJarPath(Path jarPath) {
        this.jarPath = jarPath;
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
        return Collections.unmodifiableSet(featureTags);
    }

    public void setFeatureTags(Set<String> featureTags) {
        this.featureTags = requireSet(featureTags, "featureTags");
    }

    public void addFeatureTag(String featureTag) {
        if (featureTag != null) {
            this.featureTags.add(featureTag);
        }
    }

    public List<Dependency> getHardDeps() {
        return Collections.unmodifiableList(hardDeps);
    }

    public void setHardDeps(List<Dependency> hardDeps) {
        this.hardDeps = requireList(hardDeps, "hardDeps");
    }

    public void addHardDep(Dependency dep) {
        if (dep != null) {
            this.hardDeps.add(dep);
        }
    }

    public List<Dependency> getSoftDeps() {
        return Collections.unmodifiableList(softDeps);
    }

    public void setSoftDeps(List<Dependency> softDeps) {
        this.softDeps = requireList(softDeps, "softDeps");
    }

    public void addSoftDep(Dependency dep) {
        if (dep != null) {
            this.softDeps.add(dep);
        }
    }

    public List<String> getConflicts() {
        return Collections.unmodifiableList(conflicts);
    }

    public void setConflicts(List<String> conflicts) {
        this.conflicts = requireList(conflicts, "conflicts");
    }

    public void addConflict(String conflictId) {
        if (conflictId != null) {
            this.conflicts.add(conflictId);
        }
    }

    public String getFileHash() {
        return fileHash;
    }

    public void setFileHash(String fileHash) {
        this.fileHash = fileHash;
    }

    public Set<String> getBundledModIds() {
        return Collections.unmodifiableSet(bundledModIds);
    }

    public void setBundledModIds(Set<String> bundledModIds) {
        this.bundledModIds = requireSet(bundledModIds, "bundledModIds");
    }

    public void addBundledModId(String bundledModId) {
        if (bundledModId != null) {
            this.bundledModIds.add(bundledModId);
        }
    }

    public Set<String> getAliasModIds() {
        return Collections.unmodifiableSet(aliasModIds);
    }

    public void setAliasModIds(Set<String> aliasModIds) {
        this.aliasModIds = requireSet(aliasModIds, "aliasModIds");
    }

    public void addAliasModId(String aliasModId) {
        if (aliasModId != null) {
            this.aliasModIds.add(aliasModId);
        }
    }

    /**
     * 集合 setter 的非空校验 + 防御性拷贝（M01-005 修复）
     *
     * null 属于调用方编程错误，按 07 号文档补充文档-2 1.5 节的 L4 口径
     * 直接抛出、不降级，让内部错误暴露到顶层。
     */
    private static <T> Set<T> requireSet(Set<T> source, String fieldName) {
        if (source == null) {
            throw new IllegalArgumentException("ModDescriptor." + fieldName + " 不允许为 null");
        }
        return new HashSet<>(source);
    }

    private static <T> List<T> requireList(List<T> source, String fieldName) {
        if (source == null) {
            throw new IllegalArgumentException("ModDescriptor." + fieldName + " 不允许为 null");
        }
        return new ArrayList<>(source);
    }
}