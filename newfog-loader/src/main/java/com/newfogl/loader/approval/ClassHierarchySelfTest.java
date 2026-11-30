package com.newfogl.loader.approval;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * ClassHierarchySelfTest - 类层级解析的离线自检
 *
 * 文档依据：JVMS 5.4.3.2（字段解析）、5.4.3.3（方法解析）
 *
 * 职责：
 *   · 校验层级表的规模分布（类、父类、接口、成员）
 *   · 祖先抽样：成员取自任意祖先（父类链或接口闭包），用子类起点解析
 *   · 字段顺序专项：只声明在接口上的字段必须解析到接口（5.4.3.2 接口优先）
 *   · 方法顺序专项：父类与接口同名同描述符时方法必须解析到父类（5.4.3.3）
 *   · 否定用例：不存在的成员必须解析为 null
 *
 * 不负责：
 *   · 命名空间换算
 *   · 真实游戏启动
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.approval.ClassHierarchySelfTest &lt;基线 jar&gt;
 *
 * 说明：
 *   · 抽样用固定种子 42，结果可复现
 *   · 输出分布而不是只给通过/失败：命中声明类 / 命中更近的重写类 / 失败
 *   · 每一项跳过的样本都计数并给理由，不静默丢弃
 *   · 退出码 0 表示全部断言通过
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ClassHierarchySelfTest {

    /** 每类抽样的目标条数 */
    private static final int SAMPLE_SIZE = 300;
    /** 固定随机种子 */
    private static final long SEED = 42L;
    /** 抽样尝试上限，防止低命中时死循环 */
    private static final int MAX_ATTEMPTS = SAMPLE_SIZE * 200;
    /** 冲突样例最多收集条数 */
    private static final int CONFLICT_LIMIT = 50;

    private static int passed;
    private static int failed;

    private ClassHierarchySelfTest() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 1) {
            System.out.println("用法: ClassHierarchySelfTest <基线 jar>");
            System.exit(1);
        }

        long startedAt = System.nanoTime();
        Map<String, ClassHierarchy.Node> table = ClassHierarchy.load(Path.of(args[0]));
        long millis = (System.nanoTime() - startedAt) / 1_000_000L;

        int withSuper = 0;
        int withInterfaces = 0;
        int interfaces = 0;
        int fields = 0;
        int methods = 0;
        for (ClassHierarchy.Node node : table.values()) {
            if (node.superName != null) {
                withSuper++;
            }
            if (!node.interfaces.isEmpty()) {
                withInterfaces++;
            }
            interfaces += node.interfaces.size();
            fields += node.fields.size();
            methods += node.methods.size();
        }

        System.out.println(String.format(Locale.ROOT,
                "[规模] 类 %d（有父类 %d，有接口 %d，接口边 %d），字段 %d，方法 %d，耗时 %d ms",
                table.size(), withSuper, withInterfaces, interfaces, fields, methods, millis));
        check("层级表非空", !table.isEmpty());
        if (table.isEmpty()) {
            System.out.println("[结论] 失败（传进来的 jar 没有可用类）");
            System.exit(1);
        }

        List<String> names = new ArrayList<>(table.keySet());
        Random random = new Random(SEED);

        sampleAncestors(table, names, random);
        sampleInterfaceOnly(table, names, random);
        sampleSuperBeatsInterface(table, names, random);
        sampleNegative(table, names, random);

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 祖先抽样：成员取自任意祖先，用子类作起点解析
     *
     * 结果分三类：命中取样的声明类、命中更近的重写类、失败。
     * "命中更近的重写类"是合法的，因为取样的祖先可能被子类或中间类重写。
     *
     * @param table  层级表
     * @param names  全部类名
     * @param random 随机源
     */
    private static void sampleAncestors(Map<String, ClassHierarchy.Node> table,
                                        List<String> names, Random random) {
        int sampled = 0;
        int hitOwner = 0;
        int hitDeclaring = 0;
        int hitCloser = 0;
        int miss = 0;
        int skipNoAncestor = 0;
        int skipAncestorWithoutMember = 0;
        List<String> failures = new ArrayList<>();

        int attempts = 0;
        while (sampled < SAMPLE_SIZE && attempts < MAX_ATTEMPTS) {
            attempts++;
            String owner = names.get(random.nextInt(names.size()));
            List<String> ancestors = ancestorsOf(table, owner);
            if (ancestors.isEmpty()) {
                skipNoAncestor++;
                continue;
            }

            // 从随机位置起找第一个带成员的祖先，避免总取直接父类
            String source = null;
            List<String> pool = null;
            boolean field = false;
            int start = random.nextInt(ancestors.size());
            for (int k = 0; k < ancestors.size(); k++) {
                String candidate = ancestors.get((start + k) % ancestors.size());
                ClassHierarchy.Node node = table.get(candidate);
                if (node == null) {
                    continue;
                }
                boolean takeField = !node.fields.isEmpty()
                        && (node.methods.isEmpty() || random.nextBoolean());
                Set<String> members = takeField ? node.fields : node.methods;
                if (members.isEmpty()) {
                    continue;
                }
                source = candidate;
                pool = new ArrayList<>(members);
                field = takeField;
                break;
            }
            if (source == null) {
                skipAncestorWithoutMember++;
                continue;
            }

            String member = pool.get(random.nextInt(pool.size()));
            int colon = member.lastIndexOf(':');
            String name = member.substring(0, colon);
            String desc = member.substring(colon + 1);

            sampled++;
            String declared = field
                    ? ClassHierarchy.resolveField(table, owner, name, desc)
                    : ClassHierarchy.resolveMethod(table, owner, name, desc);

            if (declared == null) {
                miss++;
                addFailure(failures, owner + " → " + name + desc + "（解析不到，来源 " + source + "）");
            } else if (declared.equals(owner)) {
                // 本类重写了取自祖先的成员，按规范第 1 步就应该命中本类
                hitOwner++;
            } else if (!isAncestor(table, owner, declared)) {
                miss++;
                addFailure(failures, owner + " → " + name + desc + "（命中非祖先 " + declared + "）");
            } else if (declared.equals(source)) {
                hitDeclaring++;
            } else {
                hitCloser++;
            }
        }

        System.out.println(String.format(Locale.ROOT,
                "[祖先抽样] 样本 %d：本类重写 %d，命中声明类 %d，命中更近重写类 %d，失败 %d"
                        + "（跳过：无祖先 %d，祖先无成员 %d，尝试 %d）",
                sampled, hitOwner, hitDeclaring, hitCloser, miss,
                skipNoAncestor, skipAncestorWithoutMember, attempts));
        check("祖先抽样全部命中祖先", miss == 0);
        for (String failure : failures) {
            System.out.println("        " + failure);
        }
    }

    /**
     * 字段顺序专项：只声明在接口上的成员必须解析到接口
     *
     * 依据：JVMS 5.4.3.2 要求字段解析先搜直接接口，再搜父类。
     * 若实现按"父类优先"，这类样例会错误地返回父类或解析不到。
     *
     * @param table  层级表
     * @param names  全部类名
     * @param random 随机源
     */
    private static void sampleInterfaceOnly(Map<String, ClassHierarchy.Node> table,
                                            List<String> names, Random random) {
        int fieldSampled = 0;
        int fieldOnInterface = 0;
        int fieldMiss = 0;
        int methodSampled = 0;
        int methodOnInterface = 0;
        int methodMiss = 0;
        int skipNoInterfaceMember = 0;
        List<String> failures = new ArrayList<>();

        int attempts = 0;
        while ((fieldSampled < SAMPLE_SIZE || methodSampled < SAMPLE_SIZE)
                && attempts < MAX_ATTEMPTS) {
            attempts++;
            String owner = names.get(random.nextInt(names.size()));
            List<String> ancestors = ancestorsOf(table, owner);
            if (ancestors.isEmpty()) {
                continue;
            }

            // 只在接口祖先上找成员，且该成员不能出现在本类或父类链上
            String member = null;
            boolean field = false;
            for (String candidate : ancestors) {
                ClassHierarchy.Node node = table.get(candidate);
                if (node == null || !node.isInterface) {
                    continue;
                }
                boolean takeField = !node.fields.isEmpty()
                        && (node.methods.isEmpty() || random.nextBoolean());
                Set<String> members = takeField ? node.fields : node.methods;
                if (members.isEmpty()) {
                    continue;
                }
                List<String> pool = new ArrayList<>(members);
                String pick = pool.get(random.nextInt(pool.size()));
                if (classChainDeclares(table, owner, takeField, pick)) {
                    continue;
                }
                member = pick;
                field = takeField;
                break;
            }
            if (member == null) {
                skipNoInterfaceMember++;
                continue;
            }

            int colon = member.lastIndexOf(':');
            String name = member.substring(0, colon);
            String desc = member.substring(colon + 1);
            String declared = field
                    ? ClassHierarchy.resolveField(table, owner, name, desc)
                    : ClassHierarchy.resolveMethod(table, owner, name, desc);
            ClassHierarchy.Node declaredNode = declared == null ? null : table.get(declared);
            boolean onInterface = declaredNode != null && declaredNode.isInterface;

            if (field) {
                fieldSampled++;
                if (onInterface) {
                    fieldOnInterface++;
                } else {
                    fieldMiss++;
                    addFailure(failures, owner + " 字段 " + name + desc
                            + " 应解析到接口，实际 " + declared);
                }
            } else {
                methodSampled++;
                if (onInterface) {
                    methodOnInterface++;
                } else {
                    methodMiss++;
                    addFailure(failures, owner + " 方法 " + name + desc
                            + " 应解析到接口，实际 " + declared);
                }
            }
        }

        System.out.println(String.format(Locale.ROOT,
                "[接口专项] 字段 样本 %d：落接口 %d，失败 %d；方法 样本 %d：落接口 %d，失败 %d"
                        + "（跳过：接口无可用成员 %d）",
                fieldSampled, fieldOnInterface, fieldMiss,
                methodSampled, methodOnInterface, methodMiss,
                skipNoInterfaceMember));
        check("接口字段解析落在接口", fieldSampled == 0 || fieldMiss == 0);
        check("接口方法解析落在接口", methodSampled == 0 || methodMiss == 0);
        for (String failure : failures) {
            System.out.println("        " + failure);
        }
    }

    /**
     * 方法顺序专项：父类与接口同名同描述符时，方法必须解析到父类
     *
     * 依据：JVMS 5.4.3.3 要求方法解析先走父类链，超类链穷尽后才看接口。
     * 若实现按"接口优先"，这类样例会错误地返回接口。
     *
     * @param table  层级表
     * @param names  全部类名
     * @param random 随机源
     */
    private static void sampleSuperBeatsInterface(Map<String, ClassHierarchy.Node> table,
                                                  List<String> names, Random random) {
        int conflicts = 0;
        int onOwner = 0;
        int onClass = 0;
        int onInterface = 0;
        List<String> failures = new ArrayList<>();

        int attempts = 0;
        while (conflicts < CONFLICT_LIMIT && attempts < MAX_ATTEMPTS) {
            attempts++;
            String owner = names.get(random.nextInt(names.size()));
            List<String> ancestors = ancestorsOf(table, owner);
            if (ancestors.isEmpty()) {
                continue;
            }

            String member = null;
            for (String candidate : ancestors) {
                ClassHierarchy.Node node = table.get(candidate);
                if (node == null || !node.isInterface || node.methods.isEmpty()) {
                    continue;
                }
                List<String> pool = new ArrayList<>(node.methods);
                String pick = pool.get(random.nextInt(pool.size()));
                if (classChainDeclares(table, owner, false, pick)) {
                    member = pick;
                    break;
                }
            }
            if (member == null) {
                continue;
            }

            int colon = member.lastIndexOf(':');
            String name = member.substring(0, colon);
            String desc = member.substring(colon + 1);
            String declared = ClassHierarchy.resolveMethod(table, owner, name, desc);
            ClassHierarchy.Node declaredNode = declared == null ? null : table.get(declared);

            conflicts++;
            if (declaredNode == null) {
                failures.add(owner + " 方法 " + name + desc + " 解析不到（父类与接口都声明了）");
            } else if (declared.equals(owner)) {
                // 本类自己重写，规范第 1 步就该命中本类
                onOwner++;
            } else if (declaredNode.isInterface) {
                onInterface++;
                addFailure(failures, owner + " 方法 " + name + desc
                        + " 应优先父类，实际落到接口 " + declared);
            } else {
                onClass++;
            }
        }

        System.out.println(String.format(Locale.ROOT,
                "[父类优先] 冲突样例 %d：本类重写 %d，落父类 %d，落接口（违例）%d（尝试 %d）",
                conflicts, onOwner, onClass, onInterface, attempts));
        if (conflicts == 0) {
            System.out.println("        本轮未抽到父类与接口同名同描述符的样例，不构成失败");
        }
        check("父类与接口冲突时方法落在父类", onInterface == 0 && failures.isEmpty());
        for (String failure : failures) {
            System.out.println("        " + failure);
        }
    }

    /**
     * 否定抽样：不存在的成员必须解析为 null
     *
     * @param table  层级表
     * @param names  全部类名
     * @param random 随机源
     */
    private static void sampleNegative(Map<String, ClassHierarchy.Node> table,
                                       List<String> names, Random random) {
        int sampled = SAMPLE_SIZE;
        int correctNull = 0;
        for (int i = 0; i < sampled; i++) {
            String owner = names.get(random.nextInt(names.size()));
            String fake = "nf$absent_" + random.nextInt(1000);
            if (ClassHierarchy.resolveField(table, owner, fake, "I") == null
                    && ClassHierarchy.resolveMethod(table, owner, fake, "()V") == null) {
                correctNull++;
            }
        }
        System.out.println(String.format(Locale.ROOT,
                "[否定抽样] 样本 %d：正确返回 null %d，误命中 %d",
                sampled, correctNull, sampled - correctNull));
        check("不存在的成员未误命中", correctNull == sampled);
    }

    /**
     * 收集一个类的外部祖先
     *
     * 顺序：父类链由近到远，再接接口闭包（含父类链上的接口）。
     * 只返回外部类：目标类自身不在结果里。
     *
     * @param table 层级表
     * @param owner 起始类
     * @return 祖先内部名列表
     */
    private static List<String> ancestorsOf(Map<String, ClassHierarchy.Node> table, String owner) {
        List<String> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        seen.add(owner);

        Deque<String> interfaceQueue = new ArrayDeque<>();
        ClassHierarchy.Node node = table.get(owner);
        if (node == null) {
            return result;
        }
        interfaceQueue.addAll(node.interfaces);

        String superName = node.superName;
        while (superName != null && seen.add(superName)) {
            result.add(superName);
            ClassHierarchy.Node parent = table.get(superName);
            if (parent == null) {
                break;
            }
            interfaceQueue.addAll(parent.interfaces);
            superName = parent.superName;
        }

        while (!interfaceQueue.isEmpty()) {
            String itf = interfaceQueue.poll();
            if (!seen.add(itf)) {
                continue;
            }
            result.add(itf);
            ClassHierarchy.Node itfNode = table.get(itf);
            if (itfNode != null) {
                interfaceQueue.addAll(itfNode.interfaces);
            }
        }
        return result;
    }

    /**
     * 判断成员是否由本类或父类链声明
     *
     * 用途：构造"只声明在接口上"的样例。父类链上的声明会让解析合法地
     * 返回父类（方法）或提前命中（字段），因此必须先排除。
     *
     * @param table 层级表
     * @param owner 起始类
     * @param field true 查字段，false 查方法
     * @param key   名字:描述符
     * @return 本类或任一父类声明了该成员返回 true
     */
    private static boolean classChainDeclares(Map<String, ClassHierarchy.Node> table,
                                              String owner, boolean field, String key) {
        String current = owner;
        Set<String> visited = new HashSet<>();
        while (current != null && visited.add(current)) {
            ClassHierarchy.Node node = table.get(current);
            if (node == null) {
                return false;
            }
            if ((field ? node.fields : node.methods).contains(key)) {
                return true;
            }
            current = node.superName;
        }
        return false;
    }

    /**
     * 判断 declared 是否是 owner 的祖先
     *
     * @param table    层级表
     * @param owner    起始类
     * @param declared 命中的声明类
     * @return 是祖先返回 true
     */
    private static boolean isAncestor(Map<String, ClassHierarchy.Node> table,
                                      String owner, String declared) {
        return ancestorsOf(table, owner).contains(declared);
    }

    /**
     * 记录一条失败样例，最多保留 5 条
     *
     * @param failures 样例列表
     * @param text     描述
     */
    private static void addFailure(List<String> failures, String text) {
        if (failures.size() < 5) {
            failures.add(text);
        }
    }

    /**
     * 记录一条断言
     *
     * @param message 描述
     * @param ok      是否通过
     */
    private static void check(String message, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("[通过] " + message);
        } else {
            failed++;
            System.out.println("[失败] " + message);
        }
    }
}
