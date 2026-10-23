package com.newfogl.loader.installer;

import java.nio.file.Path;

/**
 * InstallResult - 安装器执行结果
 */
public final class InstallResult {

    /** 是否成功 */
    public final boolean success;
    /** 生成/命中的版本目录名 */
    public final String  versionId;
    /** 版本 json 路径 */
    public final Path    versionJson;
    /** 失败原因或成功说明 */
    public final String  message;

    public InstallResult(boolean success, String versionId, Path versionJson, String message) {
        this.success = success;
        this.versionId = versionId;
        this.versionJson = versionJson;
        this.message = message;
    }

    /**
     * 构造失败结果
     *
     * @param message 失败原因
     * @return 结果对象
     */
    public static InstallResult failed(String message) {
        return new InstallResult(false, null, null, message);
    }

    /**
     * 构造成功结果
     *
     * @param versionId   版本目录名
     * @param versionJson 版本 json
     * @param message     说明
     * @return 结果对象
     */
    public static InstallResult ok(String versionId, Path versionJson, String message) {
        return new InstallResult(true, versionId, versionJson, message);
    }
}
