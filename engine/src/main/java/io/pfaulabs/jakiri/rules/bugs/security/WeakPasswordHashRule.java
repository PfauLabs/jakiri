package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports passwords that are stored behind a fast hash such as MD5 or SHA-256, or as they are.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class WeakPasswordHashRule {
    private static final int MAX_STEPS = 6;
    private static final int MAX_PARTS = 30;
    private static final Pattern PASSWORD =
            Pattern.compile("(?i)(?!.*(?:hash|encoded|encrypted|file|path|url)).*(?:password|passwd|pwd)");

    /// Methods that hash one of their arguments right away.
    private static final Pattern HASHES = Pattern.compile("(?i)(?:.*#)?(?:to)?(?:md5|sha1|sha256|sha512)\\w*\\(.*"
            + "|cn\\.hutool\\.crypto\\.(?:Secure|Digest)Util#(?:md5|sha).*"
            + "|org\\.apache\\.commons\\.codec\\.digest\\.DigestUtils#(?:md5|sha).*"
            + "|java\\.security\\.MessageDigest#(?:digest|update)\\(byte\\[].*");

    private static final Pattern KEEPS = Pattern.compile("(?i).*(?:passw|pwd|encrypt|encode|hash).*");
    private static final Pattern QUERIES = Pattern.compile(".*(?:Mapper|Repository|Dao|Service|JdbcTemplate|Store)");

    private static final Set<String> ENCODERS = Set.of(
            "org.springframework.security.crypto.password.NoOpPasswordEncoder",
            "org.springframework.security.crypto.password.MessageDigestPasswordEncoder",
            "org.springframework.security.crypto.password.StandardPasswordEncoder",
            "org.springframework.security.crypto.password.Md4PasswordEncoder",
            "org.springframework.security.crypto.password.LdapShaPasswordEncoder");

    private record Use(Method method, Instruction call, String reason) {}

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new WeakPasswordHashRule(program.flow(), rule);
        // All passwords go through the same hash, which is one thing to change.
        Map<String, List<Use>> byHash = new TreeMap<>();
        for (var method : check.flow.reportableMethods()) {
            for (var i : method.code()) {
                var reason = weakness(method, i);
                if (reason != null) {
                    byHash.computeIfAbsent(i.symbol(), k -> new ArrayList<>()).add(new Use(method, i, reason));
                }
            }
        }
        return byHash.values().stream().map(check::finding).toList();
    }

    private static @Nullable String weakness(Method method, Instruction i) {
        if (!i.isCall() && i.op() != Op.NEW) {
            return null;
        }
        for (var encoder : ENCODERS) {
            if (i.symbol().startsWith(encoder + "#<init>(") || i.symbol().startsWith(encoder + "#getInstance(")) {
                return "`" + Program.simpleName(encoder) + "` "
                        + (encoder.contains("NoOp") ? "keeps passwords as they are" : "uses a fast hash");
            }
        }
        if (!HASHES.matcher(i.symbol()).matches() || isReplaced(method)) {
            return null;
        }
        for (var argument : i.args()) {
            var name = isSignature(method, argument) || !isKept(method, i) ? null : passwordIn(method, argument);
            if (name != null) {
                return "`" + name + "` goes through `" + CodeFlow.shortName(i.symbol()) + "`";
            }
        }
        return null;
    }

    /// Whether the method also uses a slow hash, as one that gives old users a new hash at their next login.
    private static boolean isReplaced(Method method) {
        return method.code().stream()
                .filter(i -> !Keys.owner(i.symbol()).equals(method.owner()))
                .anyMatch(i ->
                        i.symbol().contains("PasswordEncoder#") || i.symbol().contains("BCrypt#"));
    }

    /// Whether the hash is stored or compared, rather than sent to another system that wants it like that.
    private static boolean isKept(Method method, Instruction hash) {
        if (KEEPS.matcher(method.name()).matches()) {
            return true;
        }
        var registers = new TreeSet<Integer>(Set.of(hash.to()));
        for (var steps = 0; steps < MAX_STEPS; steps++) {
            var next = new TreeSet<>(registers);
            for (var i : method.code()) {
                if (i.args().stream().noneMatch(registers::contains)) {
                    continue;
                }
                var isCompared = i.name().startsWith("equals") || i.name().equals("isEqual");
                var isSet =
                        i.name().startsWith("set") && PASSWORD.matcher(i.name()).matches();
                var isQuery = i.op() == Op.CALL
                        && QUERIES.matcher(Keys.owner(i.symbol())).matches();
                if (i.isCall() && (isCompared || isSet || isQuery)) {
                    return true;
                }
                if (i.to() != Instruction.NONE && (i.op() == Op.MOVE || i.type().equals("java.lang.String"))) {
                    next.add(i.to());
                }
            }
            registers = next;
        }
        return false;
    }

    /// Whether the text has more in it than a password and its salt, as in a cookie that must not be forged.
    private static boolean isSignature(Method method, int register) {
        var pending = new ArrayDeque<Integer>(List.of(register));
        var parts = 0;
        for (var steps = 0; steps < MAX_PARTS && !pending.isEmpty(); steps++) {
            int next = pending.remove();
            for (var i : method.code()) {
                if (i.to() == next) {
                    if (i.symbol().startsWith("java.lang.String#getBytes(")) {
                        pending.add(i.arg(0));
                    } else if (i.op() == Op.BINARY || i.op() == Op.MOVE) {
                        pending.addAll(i.args());
                    } else if (i.op() != Op.CONSTANT) {
                        parts++;
                    }
                }
            }
            if (method.parameters().contains(next)) {
                parts++;
            }
        }
        return parts > 2;
    }

    /// The name of a password that a value is made of, or null.
    private static @Nullable String passwordIn(Method method, int register) {
        var registers = new TreeSet<Integer>(Set.of(register));
        for (var steps = 0; steps < MAX_STEPS; steps++) {
            var next = new TreeSet<>(registers);
            for (var local : method.locals()) {
                if (registers.contains(local.register())
                        && local.type().equals("java.lang.String")
                        && PASSWORD.matcher(local.name()).matches()) {
                    return local.name();
                }
            }
            for (var i : method.code()) {
                if (!registers.contains(i.to())) {
                    continue;
                }
                var name = CodeFlow.memberName(i.name());
                if ((i.op() == Op.GET_FIELD || (i.op() == Op.CALL && i.args().size() == 1))
                        && i.type().equals("java.lang.String")
                        && PASSWORD.matcher(name).matches()) {
                    return name;
                }
                if (i.op() == Op.MOVE
                        || i.op() == Op.CAST
                        || i.op() == Op.BINARY
                        || i.symbol().startsWith("java.lang.String")) {
                    next.addAll(i.args());
                }
            }
            registers = next;
        }
        return null;
    }

    private Finding.Item finding(List<Use> uses) {
        uses.sort(Comparator.comparing((Use u) -> u.method().file())
                .thenComparingInt(u -> u.call().start()));
        var first = uses.get(0);
        var evidence = new ArrayList<>(List.of(
                first.reason(), "a graphics card tries billions of passwords per second against a hash like that"));
        if (uses.size() > 1) {
            evidence.add((uses.size() - 1) + " more calls do the same, the next one"
                    + flow.at(uses.get(1).method(), uses.get(1).call()));
        }
        return Finding.Item.builder()
                .rule(rule)
                .key(first.call().symbol())
                .message("this hash does not protect passwords")
                .pos(flow.posOf(first.method(), first.call()))
                .evidence(evidence)
                .fix("use `BCryptPasswordEncoder` or Argon2, which are slow on purpose")
                .legitIf("another system asks for this format — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
