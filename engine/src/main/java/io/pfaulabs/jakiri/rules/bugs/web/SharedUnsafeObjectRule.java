package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.Effects;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports objects that requests use at the same time although they can only serve one thread.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class SharedUnsafeObjectRule {
    /// Types that keep the state of a computation from one call to the next.
    private static final Set<String> ONE_AT_A_TIME = Set.of(
            "java.security.MessageDigest",
            "java.security.Signature",
            "java.text.DateFormat",
            "java.text.DecimalFormat",
            "java.text.NumberFormat",
            "java.text.SimpleDateFormat",
            "java.util.Calendar",
            "java.util.regex.Matcher",
            "javax.crypto.Cipher",
            "javax.crypto.Mac",
            "javax.xml.parsers.DocumentBuilder",
            "javax.xml.transform.Transformer",
            "javax.xml.xpath.XPath",
            "jakarta.xml.bind.Marshaller",
            "jakarta.xml.bind.Unmarshaller",
            "javax.xml.bind.Marshaller",
            "javax.xml.bind.Unmarshaller");

    /// Calls that only read what never changes.
    private static final Set<String> HARMLESS =
            Set.of("clone", "getAlgorithm", "getProvider", "getBlockSize", "getMacLength", "getDigestLength");

    private static final List<String> COLLECTIONS = List.of(
            "java.util.ArrayList",
            "java.util.HashMap",
            "java.util.HashSet",
            "java.util.LinkedHashMap",
            "java.util.LinkedHashSet",
            "java.util.LinkedList",
            "java.util.ArrayDeque",
            "java.util.PriorityQueue",
            "java.util.TreeMap",
            "java.util.TreeSet");

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Set<String> reported = new TreeSet<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new SharedUnsafeObjectRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            if (check.flow.components().runsPerRequest(method)) {
                check.check(method, findings);
            }
        }
        return findings;
    }

    private void check(Method method, List<Finding.Item> findings) {
        for (var i : method.code()) {
            if (i.op() != Op.CALL || i.isImplicit()) {
                continue;
            }
            var origin = flow.onlyOrigin(method, i.arg(0));
            if (origin == null
                    || origin.op() != Op.GET_FIELD
                    || !isShared(origin.symbol())
                    || isLocked(method, origin)) {
                continue;
            }
            var isCollection = Effects.isCollectionChange(i) && isPlainCollection(origin.symbol());
            var isUnsafe = ONE_AT_A_TIME.contains(origin.type()) && !HARMLESS.contains(i.name());
            if ((isCollection || isUnsafe) && reported.add(origin.symbol())) {
                findings.add(finding(method, i, origin, isCollection));
            }
        }
    }

    private boolean isShared(String field) {
        var info = flow.program().field(field);
        return info != null && (info.isStatic() || flow.components().isSingleton(Keys.owner(field)));
    }

    private boolean isPlainCollection(String field) {
        var written = flow.functions().writtenTo(field);
        return !written.isEmpty() && written.stream().allMatch(o -> o.op() == Op.NEW && COLLECTIONS.contains(o.type()));
    }

    private boolean isLocked(Method method, Instruction read) {
        return flow.locks().accesses().getOrDefault(read.symbol(), List.of()).stream()
                .anyMatch(a -> a.method().equals(method)
                        && a.instruction().equals(read)
                        && !a.held().isEmpty());
    }

    private Finding.Item finding(Method method, Instruction call, Instruction read, boolean isCollection) {
        var name = "`" + Keys.member(read.symbol()) + "`";
        var type = Program.simpleName(
                isCollection ? flow.functions().writtenTo(read.symbol()).get(0).type() : read.type());
        return Finding.Item.builder()
                .rule(rule)
                .key(read.symbol())
                .message(
                        "requests change " + name + " at the same time, but a `" + type + "` can only serve one thread")
                .pos(flow.posOf(method, call))
                .evidence(List.of(
                        "`" + flow.nameOf(method) + "` runs for each request, and holds no lock here",
                        "all requests share the one `" + Program.simpleName(Keys.owner(read.symbol())) + "`",
                        isCollection
                                ? "two changes at once lose an entry or break the collection"
                                : "two calls at once mix up their results without an exception"))
                .fix(
                        isCollection
                                ? "use a collection from `java.util.concurrent`, or guard each use with one lock"
                                : "make a new `" + type + "` for each use")
                .legitIf("requests never come at the same time — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
