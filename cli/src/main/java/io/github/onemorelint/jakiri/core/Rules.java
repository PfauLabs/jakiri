package io.github.onemorelint.jakiri.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Single source of truth for all jakiri rules, driving CLI help, config validation, JSON, SARIF,
 * and documentation URLs.
 */
public final class Rules {
    public static final String DOCS_BASE = "https://github.com/OneMoreLint/jakiri/blob/main";

    private Rules() {}

    public enum Profile {
        SLOP("slop"),
        ARCHITECTURE("architecture"),
        EXPERIMENTAL("experimental");

        private final String id;

        Profile(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static Profile parse(String s) {
            for (Profile p : values()) {
                if (p.id.equals(s)) {
                    return p;
                }
            }
            return null;
        }
    }

    public enum Severity {
        ERROR("error"),
        WARNING("warning");

        private final String id;

        Severity(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }
    }

    public record Rule(
            String name,
            Profile profile,
            Severity severity,
            String category,
            String summary,
            boolean testRule
    ) {
        public String docsPath() {
            return "docs/rules/" + name + ".md";
        }

        public String docsUrl() {
            return DOCS_BASE + "/" + docsPath();
        }

        public String suppression() {
            return "// jakiri-ignore[" + name + "]: <reason>";
        }

        public String sarifName() {
            StringBuilder sb = new StringBuilder();
            for (String part : name.split("-")) {
                if (!part.isEmpty()) {
                    sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
                }
            }
            return sb.toString();
        }
    }

    public static final List<Rule> ALL = List.of(
            new Rule("unwired-code", Profile.SLOP, Severity.ERROR, "Dead code",
                    "Declarations and clusters unreachable from any entry point or public API", false),
            new Rule("single-impl-abstraction", Profile.EXPERIMENTAL, Severity.WARNING, "Hollow layers",
                    "Internal interface or abstract class with only a single implementation", false),
            new Rule("pass-through", Profile.EXPERIMENTAL, Severity.ERROR, "Hollow layers",
                    "Method that forwards its arguments unchanged to another method", false),
            new Rule("pass-through-layer", Profile.EXPERIMENTAL, Severity.WARNING, "Hollow layers",
                    "Concrete class whose public methods mostly forward unchanged to a single internal dependency", false),
            new Rule("unused-contract-member", Profile.EXPERIMENTAL, Severity.WARNING, "Overwide interfaces",
                    "Interface member implemented by classes that no code uses through the interface", false),
            new Rule("overwide-contract", Profile.EXPERIMENTAL, Severity.ERROR, "Overwide interfaces",
                    "@Nullable or Optional parameter/return that is always non-null or always present", false),
            new Rule("semantic-clone", Profile.SLOP, Severity.ERROR, "Duplication",
                    "Methods whose bodies match once local names are renamed and symbols resolve to the same declarations", false),
            new Rule("write-only-state", Profile.SLOP, Severity.ERROR, "State",
                    "Field or collection written to but never read", false),
            new Rule("fake-implementation", Profile.EXPERIMENTAL, Severity.ERROR, "Dead & hollow layers",
                    "Reachable production method with a placeholder or TODO stub body", false),
            new Rule("inert-config-field", Profile.EXPERIMENTAL, Severity.ERROR, "Dead & hollow layers",
                    "Configuration class field that is populated but never read", false),
            new Rule("silent-exception", Profile.EXPERIMENTAL, Severity.ERROR, "Error discipline",
                    "Caught exception silently dropped, logged-and-swallowed, or InterruptedException without restoring interrupt status", false),
            new Rule("exception-cause-erasure", Profile.EXPERIMENTAL, Severity.ERROR, "Error discipline",
                    "Catch block throwing a new exception without chaining the caught cause, or pointlessly re-wrapping unchecked exceptions", false),
            new Rule("stringly-matched-exception", Profile.EXPERIMENTAL, Severity.WARNING, "Error discipline",
                    "Catch branch distinguishing project exceptions by matching getMessage() text instead of types or codes", false),
            new Rule("blocking-in-async", Profile.EXPERIMENTAL, Severity.ERROR, "Async safety",
                    "Blocking I/O or sleep called synchronously inside a non-blocking async context", false),
            new Rule("time-in-test", Profile.SLOP, Severity.WARNING, "Tests",
                    "Real wall-clock time or Thread.sleep used directly in a test", true),
            new Rule("overwide-visibility", Profile.ARCHITECTURE, Severity.WARNING, "Architecture",
                    "Public declaration in a closed-world module only used within its own package or class", false),
            new Rule("package-cycle", Profile.ARCHITECTURE, Severity.WARNING, "Architecture",
                    "Circular dependency cycle between production packages", false),
            new Rule("long-file", Profile.ARCHITECTURE, Severity.WARNING, "Architecture",
                    "Production source file exceeding 800 lines of code", false),
            new Rule("wide-directory", Profile.ARCHITECTURE, Severity.WARNING, "Architecture",
                    "Package directory containing more than 30 production Java files", false)
    );

    public static final Map<String, Rule> BY_NAME = buildIndex();

    private static Map<String, Rule> buildIndex() {
        Map<String, Rule> map = new TreeMap<>();
        for (Rule r : ALL) {
            map.put(r.name(), r);
        }
        return Map.copyOf(map);
    }

    public static Rule require(String name) {
        Rule r = BY_NAME.get(name);
        if (r == null) {
            throw new ToolError("unknown rule `" + name + "`");
        }
        return r;
    }

    /**
     * Stable, line-number-independent 32-hex-char fingerprint: first 16 bytes of SHA-256(rule + NUL + key).
     */
    public static String fingerprint(String rule, String key) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(rule.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(key.getBytes(StandardCharsets.UTF_8));
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
