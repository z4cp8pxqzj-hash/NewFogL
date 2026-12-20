package com.newfogl.loader.preflight;

import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * SkinModChecker - 红线4：套壳模组拦截
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.6 节
 *
 * 职责：
 *   · 计算每个 jar 内所有 .class 文件的 SHA-256 集合
 *   · 同加载器的模组两两比较 Jaccard 相似度
 *   · 相似度 > 0.85 且 modId 不同时，判定为套壳模组
 *   · 抛出 FatalArbitrationError
 *
 * 不负责：
 *   · 中止启动（由 PreFlightChecker 捕获后处理）
 *
 * 判定规则：
 *   · 相似度 = |A ∩ B| / |A ∪ B|，A/B 是 class 文件哈希集合
 *   · 相似度 > 0.85 → 判定为套壳
 *
 * 缓存：
 *   · 缓存文件：{cacheDir}/skinmod-cache.txt
 *   · 缓存键：jar 文件大小_修改时间
 *   · 未变化 → 直接用缓存，跳过重新计算
 *
 * 被依赖：
 *   · PreFlightChecker - 五道红线第四道
 */
public class SkinModChecker {

    private static final double SIMILARITY_THRESHOLD = 0.85;
    private static final String CACHE_FILE = "skinmod-cache.txt";

    /**
     * 检查是否存在套壳模组
     *
     * @param mods     所有已解析的模组
     * @param cacheDir 缓存目录
     * @throws FatalArbitrationError 检测到套壳时抛出
     */
    public static void check(List<ModDescriptor> mods, Path cacheDir) {
        // 1. 加载缓存
        Map<String, Set<String>> cache = loadCache(cacheDir);
        boolean cacheChanged = false;

        // 2. 按加载器分组（只比较同加载器）
        Map<LoaderTag, List<ModDescriptor>> byLoader = new HashMap<>();
        for (ModDescriptor mod : mods) {
            if (mod.getLoaderType() == LoaderTag.UNKNOWN) continue;
            if (mod.getJarPath() == null) continue;
            byLoader.computeIfAbsent(mod.getLoaderType(), k -> new ArrayList<>()).add(mod);
        }

        // 3. 计算（或从缓存读取）每个模组的 class 哈希集合
        Map<ModDescriptor, Set<String>> hashCache = new HashMap<>();
        // M03-009：本次实际用到的缓存键——保存时剔除未命中的旧条目，
        // 防止 skinmod-cache.txt 单调膨胀（也顺带淘汰旧格式键）
        Set<String> activeKeys = new HashSet<>();
        for (List<ModDescriptor> group : byLoader.values()) {
            for (ModDescriptor mod : group) {
                Path jarPath = mod.getJarPath();
                String key;
                try {
                    key = cacheKey(jarPath);
                } catch (IOException e) {
                    // M03-002 修复：jar 级读取失败不再静默——该 jar 不参与
                    // 相似度配对属于套壳逃逸面，必须留痕
                    System.err.println("[NewFog] 警告: 套壳检测跳过不可读 jar（"
                            + jarPath + "）: " + e);
                    continue;
                }

                Set<String> hashes = cache.get(key);
                if (hashes == null) {
                    try {
                        hashes = computeClassHashes(jarPath);
                        cache.put(key, hashes);
                        cacheChanged = true;
                    } catch (IOException e) {
                        // M03-002 修复：同上，读不出来的 jar 要有痕迹
                        System.err.println("[NewFog] 警告: 套壳检测无法读取 class 哈希（"
                                + jarPath + "）: " + e);
                        continue;
                    }
                }
                activeKeys.add(key);
                hashCache.put(mod, hashes);
            }
        }

        // 4. 同加载器内两两比较
        for (List<ModDescriptor> group : byLoader.values()) {
            for (int i = 0; i < group.size(); i++) {
                for (int j = i + 1; j < group.size(); j++) {
                    ModDescriptor a = group.get(i);
                    ModDescriptor b = group.get(j);

                    // 同 modId 不同版本，由 MultiVersionChecker 处理
                    if (a.getModId() != null && a.getModId().equals(b.getModId())) {
                        continue;
                    }

                    Set<String> ha = hashCache.get(a);
                    Set<String> hb = hashCache.get(b);
                    if (ha == null || hb == null) continue;

                    double sim = jaccard(ha, hb);
                    if (sim > SIMILARITY_THRESHOLD) {
                        // 缓存有更新，先保存再抛异常
                        if (cacheChanged) {
                            saveCache(cacheDir, cache, activeKeys);
                        }

                        List<String> affected = new ArrayList<>();
                        affected.add(a.getJarFileName());
                        affected.add(b.getJarFileName());

                        // M03-013 修复：modId 为 null 时不再出现"null 与 null"，
                        // 回退 jar 文件名，再兜底"未知模组"
                        String labelA = displayLabel(a);
                        String labelB = displayLabel(b);

                        String message = "模组 " + labelA
                                + " 与 " + labelB
                                + " 的字节码相似度达 "
                                + String.format("%.0f%%", sim * 100)
                                + "，功能高度重叠";

                        throw new FatalArbitrationError("FakeMod", message, affected);
                    }
                }
            }
        }

        // 5. 保存缓存
        if (cacheChanged) {
            saveCache(cacheDir, cache, activeKeys);
        }
    }

    /**
     * 报错展示名：modId → jar 文件名 → 未知模组（M03-013）
     *
     * @param mod 模组描述符
     * @return 可读的展示名
     */
    private static String displayLabel(ModDescriptor mod) {
        if (mod.getModId() != null && !mod.getModId().isEmpty()) {
            return mod.getModId();
        }
        if (mod.getJarFileName() != null && !mod.getJarFileName().isEmpty()) {
            return mod.getJarFileName();
        }
        return "未知模组";
    }

    /**
     * 生成缓存键：jar 文件大小_修改时间_规范化路径
     *
     * M03-009 修复：追加路径，两个不同 jar 恰好大小与修改时间相同时
     * 不再共用缓存键，避免把 A 的哈希集合套到 B 上造成误判 / 漏判
     */
    private static String cacheKey(Path jarPath) throws IOException {
        long size = Files.size(jarPath);
        long mtime = Files.getLastModifiedTime(jarPath).toMillis();
        return size + "_" + mtime + "_" + jarPath.toAbsolutePath().normalize();
    }

    /**
     * 从缓存目录读取缓存
     *
     * 格式：每行 <key>|<hash1>,<hash2>,...
     */
    private static Map<String, Set<String>> loadCache(Path cacheDir) {
        Map<String, Set<String>> cache = new HashMap<>();
        if (cacheDir == null) {
            return cache;
        }

        Path cacheFile = cacheDir.resolve(CACHE_FILE);
        if (!Files.exists(cacheFile)) {
            return cache;
        }

        try {
            for (String line : Files.readAllLines(cacheFile, StandardCharsets.UTF_8)) {
                if (line.isEmpty()) continue;
                int pipe = line.indexOf('|');
                if (pipe < 0) continue;

                String key = line.substring(0, pipe);
                String body = line.substring(pipe + 1);
                Set<String> hashes = new HashSet<>();
                if (!body.isEmpty()) {
                    hashes.addAll(Arrays.asList(body.split(",")));
                }
                cache.put(key, hashes);
            }
        } catch (IOException e) {
            // M03-002 修复：缓存读取失败必须留痕——空缓存意味着全量重算，
            // 排查时需要能区分"缓存没建过"与"缓存坏了"
            System.err.println("[NewFog] 警告: 套壳缓存读取失败，按空缓存处理（"
                    + cacheFile + "）: " + e);
        }

        return cache;
    }

    /**
     * 保存缓存到磁盘
     *
     * M03-009 修复：只保留本次命中的活跃键——未命中的旧条目
     * 随保存被剔除，缓存文件不再单调增长（旧格式键一并淘汰）
     */
    private static void saveCache(Path cacheDir, Map<String, Set<String>> cache,
                                   Set<String> activeKeys) {
        if (cacheDir == null) {
            return;
        }

        try {
            if (!Files.exists(cacheDir)) {
                Files.createDirectories(cacheDir);
            }

            Path cacheFile = cacheDir.resolve(CACHE_FILE);
            List<String> lines = new ArrayList<>();

            for (Map.Entry<String, Set<String>> entry : cache.entrySet()) {
                if (!activeKeys.contains(entry.getKey())) {
                    continue;
                }
                StringBuilder sb = new StringBuilder();
                sb.append(entry.getKey()).append('|');
                sb.append(String.join(",", entry.getValue()));
                lines.add(sb.toString());
            }

            Files.write(cacheFile, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            // M03-002 修复：缓存写入失败不再静默——失败意味着每次预检
            // 都要全量重算 class 哈希，性能劣化要有痕迹
            System.err.println("[NewFog] 警告: 套壳缓存写入失败，下次将全量重算（"
                    + cacheDir + "）: " + e);
        }
    }

    /**
     * 计算 jar 里所有 .class 文件的 SHA-256 哈希集合
     */
    private static Set<String> computeClassHashes(Path jarPath) throws IOException {
        Set<String> hashes = new HashSet<>();

        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            zip.stream()
                    .filter(e -> !e.isDirectory())
                    .filter(e -> e.getName().endsWith(".class"))
                    .forEach(entry -> {
                        try (InputStream in = zip.getInputStream(entry)) {
                            String hash = sha256(in.readAllBytes());
                            hashes.add(hash);
                        } catch (IOException e) {
                            // 单个 class 读取失败，跳过
                        }
                    });
        }

        return hashes;
    }

    /**
     * 计算字节数组的 SHA-256（十六进制字符串）
     */
    private static String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 不可用", e);
        }
    }

    /**
     * 计算两个集合的 Jaccard 相似度
     * Jaccard = |A ∩ B| / |A ∪ B|
     */
    private static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() && b.isEmpty()) return 0;

        Set<String> intersection = new HashSet<>(a);
        intersection.retainAll(b);
        int interSize = intersection.size();

        int unionSize = a.size() + b.size() - interSize;

        if (unionSize == 0) return 0;
        return (double) interSize / unionSize;
    }
}