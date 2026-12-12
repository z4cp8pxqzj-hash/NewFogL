package com.newfogl.loader.approval;

import java.util.List;

/**
 * ConflictDetectorSelfTest - 冲突三级裁决自检
 *
 * 文档依据：11 号文档 3.4 节、11.1 节（离线可验证优先）
 *
 * 职责：
 *   · 用合成修改点验证致命 / 高危 / 安全的判定边界
 *   · 退出码 0 表示全部符合预期
 *
 * 不负责：
 *   · 读取真实模组字节（由 MixinInjectionReader 负责）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ConflictDetectorSelfTest {

    private static int failures = 0;

    private ConflictDetectorSelfTest() {
    }

    public static void main(String[] args) {
        // 致命 1：同一方法两个 @Overwrite
        ConflictDetector.Result r1 = ConflictDetector.detect(List.of(
                injection("a", "Overwrite", "m()V", "OVERWRITE", "h1"),
                injection("b", "Overwrite", "m()V", "OVERWRITE", "h2")));
        check("两个 Overwrite 应致命", r1.fatal.size() == 1 && r1.hasFatal());

        // 致命 2：@Overwrite 与 @Inject 混用
        ConflictDetector.Result r2 = ConflictDetector.detect(List.of(
                injection("a", "Overwrite", "m()V", "OVERWRITE", "h1"),
                injection("b", "Inject", "m()V", "HEAD", "h2")));
        check("Overwrite 与 Inject 混用应致命", r2.fatal.size() == 1);

        // 同一加载器房间内多个 @Inject 且方法体相同（功能重复）：
        // 隔离房间内是 Forge 生态合法共存（原生 Forge 按 priority 织入可跑），
        // 只提示（WARNING），不拒绝启动
        ConflictDetector.Result r3 = ConflictDetector.detect(List.of(
                injection("a", "Inject", "m()V", "HEAD", "same"),
                injection("b", "Inject", "m()V", "HEAD", "same")));
        check("同房间相同 Inject 应仅警告", r3.fatal.isEmpty()
                && r3.warnings.size() == 1
                && r3.warnings.get(0).severity == ConflictDetector.Severity.WARNING);

        // 跨加载器房间的修改：分组键按 loader 隔离，不同房间的 mod
        // 互不混同组，绝不判定为冲突（隔离房间各自独立织入）
        ConflictDetector.Result r3x = ConflictDetector.detect(List.of(
                injectionLoader("forge", "a", "Inject", "m()V", "HEAD", "same"),
                injectionLoader("fabric", "b", "Inject", "m()V", "HEAD", "same")));
        check("跨房间相同 Inject 不应判冲突", r3x.fatal.isEmpty()
                && r3x.warnings.isEmpty());

        // 高危：同一注入点多个 @Redirect
        ConflictDetector.Result r4 = ConflictDetector.detect(List.of(
                injection("a", "Redirect", "m()V", "INVOKE:X.y()V", "h1"),
                injection("b", "Redirect", "m()V", "INVOKE:X.y()V", "h2")));
        check("同一注入点多个 Redirect 应警告", r4.fatal.isEmpty()
                && r4.warnings.size() == 1
                && r4.warnings.get(0).severity == ConflictDetector.Severity.WARNING);

        // 高危：同一注入点多个不同 @Inject
        ConflictDetector.Result r5 = ConflictDetector.detect(List.of(
                injection("a", "Inject", "m()V", "HEAD", "h1"),
                injection("b", "Inject", "m()V", "HEAD", "h2")));
        check("同一注入点不同 Inject 应警告", r5.fatal.isEmpty()
                && r5.warnings.size() == 1);

        // 安全：同一类不同方法
        ConflictDetector.Result r6 = ConflictDetector.detect(List.of(
                injection("a", "Overwrite", "m()V", "OVERWRITE", "h1"),
                injection("b", "Overwrite", "n()V", "OVERWRITE", "h2")));
        check("不同方法应放行", r6.fatal.isEmpty() && r6.warnings.isEmpty());

        // 安全：同一方法不同注入点
        ConflictDetector.Result r7 = ConflictDetector.detect(List.of(
                injection("a", "Inject", "m()V", "HEAD", "h1"),
                injection("b", "Inject", "m()V", "RETURN", "h2")));
        check("同一方法不同注入点应放行", r7.fatal.isEmpty() && r7.warnings.isEmpty());

        // 织入顺序：priority 小的在前
        ConflictDetector.Result r8 = ConflictDetector.detect(List.of(
                injection("late", "Redirect", "m()V", "HEAD", "h1", 2000),
                injection("early", "Redirect", "m()V", "HEAD", "h2", 500)));
        check("织入顺序按 priority 升序", r8.warnings.size() == 1
                && r8.warnings.get(0).weaveOrder.get(0).startsWith("early"));

        System.out.println(failures == 0
                ? "[PASS] ConflictDetectorSelfTest 8/8"
                : "[FAIL] ConflictDetectorSelfTest 失败项 " + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static MixinInjection injection(String modId, String kind, String method,
                                            String at, String hash) {
        return injection(modId, kind, method, at, hash, 1000);
    }

    private static MixinInjection injection(String modId, String kind, String method,
                                            String at, String hash, int priority) {
        return new MixinInjection(modId, "fabric", "test/Mixin",
                "net/minecraft/client/Minecraft", method, kind, at, hash, priority);
    }

    private static MixinInjection injectionLoader(String loader, String modId, String kind,
                                                  String method, String at, String hash) {
        return new MixinInjection(modId, loader, "test/Mixin",
                "net/minecraft/client/Minecraft", method, kind, at, hash, 1000);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            System.out.println("[PASS] " + name);
        } else {
            failures++;
            System.out.println("[FAIL] " + name);
        }
    }
}
