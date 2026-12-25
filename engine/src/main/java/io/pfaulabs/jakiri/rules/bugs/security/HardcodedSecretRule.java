package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports passwords and keys that are written into the code.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class HardcodedSecretRule {
    private static final int MIN_LENGTH = 6;

    /// Keys that say by their form what they are.
    private static final Pattern KNOWN = Pattern.compile(
            "(?:AKIA|ASIA)[0-9A-Z]{16}" // AWS
                    + "|gh[pousr]_[0-9A-Za-z]{36,}"
                    + "|github_pat_\\w{60,}"
                    + "|glpat-[\\w-]{20,}"
                    + "|sk_live_[0-9A-Za-z]{16,}"
                    + "|xox[abprs]-[\\w-]{20,}"
                    + "|AIza[\\w-]{35}"
                    + "|-----BEGIN (?:RSA |EC )?PRIVATE KEY-----[\\s\\S]{40,}");

    /// Calls that sign or encrypt with the text that they get.
    private static final Pattern USES = Pattern.compile(
            "com\\.auth0\\.jwt\\.algorithms\\.Algorithm#HMAC\\d+\\(java\\.lang\\.String.*"
                    + "|io\\.jsonwebtoken\\.JwtBuilder#signWith\\(io\\.jsonwebtoken\\.SignatureAlgorithm,java\\.lang\\.String.*"
                    + "|io\\.jsonwebtoken\\.JwtParser(?:Builder)?#setSigningKey\\(java\\.lang\\.String.*"
                    + "|java\\.sql\\.DriverManager#getConnection\\(java\\.lang\\.String,java\\.lang\\.String,java\\.lang\\.String.*");

    /// Texts that only stand for a secret: a name, a placeholder, a message, an address.
    private static final Pattern NO_SECRET = Pattern.compile(
            "(?i).*(?:\\s|\\$\\{|#\\{|://|<|\\{}|%s|password|passwd|secret|token|example|change_?me|xxx|\\*\\*|\\.\\.\\.|your).*"
                    + "|\\^.*\\$|.*(?:\\(\\?|\\\\\\w).*" // a regular expression
                    + "|\\[.*]|\\$2[aby]?\\$.*" // a mark, a hash
                    + "|[a-z]+(?:[._:/-][a-z]+)+[._:/-]?|[A-Z]+(?:_[A-Z]+)*|[a-z]+(?:[A-Z][a-z]+)+");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new HardcodedSecretRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var occurrences = new OccurrenceCounter();
            for (var i : method.code()) {
                var reason = check.reason(method, i);
                if (reason != null) {
                    findings.add(check.finding(method, i, reason, occurrences));
                }
            }
        }
        return findings;
    }

    /// Why the instruction gives a secret away, or null.
    private @Nullable String reason(Method method, Instruction i) {
        if (i.op() == Op.CONSTANT && KNOWN.matcher(i.symbol()).matches()) {
            return "the text has the form of a real key";
        }
        if (i.op() == Op.SET_FIELD
                && isSecretName(asName(Keys.member(i.symbol())))
                && isSecretText(method, i.arg(i.args().size() - 1))) {
            return "`" + Keys.member(i.symbol()) + "` gets its value here";
        }
        if (i.op() == Op.CALL
                && i.args().size() == 2
                && i.name().startsWith("set")
                && isSecretName(CodeFlow.memberName(i.name()))
                && isSecretText(method, i.arg(1))) {
            return "`" + i.name() + "` gets the secret as text";
        }
        if (i.isCall()
                && USES.matcher(i.symbol()).matches()
                && isSecretText(method, i.arg(i.args().size() - 1))) {
            return "`" + CodeFlow.shortName(i.symbol()) + "` uses the text as its key";
        }
        return null;
    }

    /// A salt is no secret, although it should not be the same for all.
    private static boolean isSecretName(String name) {
        return SecretNames.isSecret(name) && !name.toLowerCase(Locale.ROOT).endsWith("salt");
    }

    /// `jwtSecret` for `JWT_SECRET`.
    private static String asName(String member) {
        if (!member.equals(member.toUpperCase(Locale.ROOT))) {
            return member;
        }
        var result = new StringBuilder();
        for (var part : List.of(member.split("_", -1))) {
            var word = part.toLowerCase(Locale.ROOT);
            result.append(
                    result.isEmpty() || word.isEmpty()
                            ? word
                            : Character.toUpperCase(word.charAt(0)) + word.substring(1));
        }
        return result.toString();
    }

    private boolean isSecretText(Method method, int register) {
        var origin = flow.onlyOrigin(method, register);
        return origin != null
                && origin.op() == Op.CONSTANT
                && origin.type().equals("java.lang.String")
                && origin.symbol().length() >= MIN_LENGTH
                && !NO_SECRET.matcher(origin.symbol()).matches();
    }

    private Finding.Item finding(Method method, Instruction i, String reason, OccurrenceCounter occurrences) {
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key()))
                .message("this secret is written into the code")
                .pos(flow.posOf(method, i))
                .evidence(List.of(
                        reason, "everyone who gets the source or the jar has it, and it stays in the history of Git"))
                .fix("read it from the environment or a secret store, and replace the one that is known now")
                .legitIf("it protects nothing, as in a demo — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
