// jakiri-ignore-file[long-file]: one table with a row for each rule
package io.pfaulabs.jakiri.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Single source of truth for all jakiri rules, driving CLI help, config validation, JSON, SARIF,
/// and documentation URLs.
@UtilityClass
public final class Rules {
    public static final String DOCS_BASE = "https://github.com/PfauLabs/jakiri/blob/main";

    public static final String UNWIRED_CODE = "unwired-code";
    public static final String WRITE_ONLY_STATE = "write-only-state";
    public static final String OVERWIDE_CONTRACT = "overwide-contract";
    public static final String OVERWIDE_VISIBILITY = "overwide-visibility";
    public static final String WIDE_DIRECTORY = "wide-directory";

    public enum Profile {
        SLOP("slop"),
        ARCHITECTURE("architecture"),
        LOMBOK("lombok"),
        EXPERIMENTAL("experimental");

        private final String id;

        Profile(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static @Nullable Profile parse(String s) {
            for (Profile p : values()) {
                if (p.id.equals(s)) {
                    return p;
                }
            }
            return null;
        }
    }

    public enum Severity {
        ERROR("error", "error"),
        WARNING("warning", "warning"),
        INFO("info", "note");

        private final String id;
        private final String sarifLevel;

        Severity(String id, String sarifLevel) {
            this.id = id;
            this.sarifLevel = sarifLevel;
        }

        public String id() {
            return id;
        }

        public String sarifLevel() {
            return sarifLevel;
        }
    }

    public record Rule(String name, Profile profile, Severity severity, String category, String summary) {
        public String docsPath() {
            return "docs/rules/" + name + ".md";
        }

        public String docsUrl() {
            return DOCS_BASE + "/" + docsPath();
        }

        public String suppression() {
            return "// jakiri-ignore[" + name + "]: <reason>";
        }

        public String fileSuppression() {
            return "// jakiri-ignore-file[" + name + "]: <reason>";
        }

        public String sarifName() {
            var sb = new StringBuilder();
            for (var part : name.split("-", -1)) {
                if (!part.isEmpty()) {
                    sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
                }
            }
            return sb.toString();
        }
    }

    public static final List<Rule> ALL = List.of(
            new Rule(
                    "unwired-code",
                    Profile.SLOP,
                    Severity.ERROR,
                    "Dead code",
                    "Declarations and clusters unreachable from any entry point or public API"),
            new Rule(
                    "test-only-code",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Dead code",
                    "Production class or method that only tests use"),
            new Rule(
                    "unproduced-variant",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Dead code",
                    "Enum constant or class that production code checks for but never produces"),
            new Rule(
                    "single-impl-abstraction",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Hollow layers",
                    "Internal interface or abstract class with only a single implementation"),
            new Rule(
                    "pass-through",
                    Profile.EXPERIMENTAL,
                    Severity.ERROR,
                    "Hollow layers",
                    "Method that forwards its arguments unchanged to another method"),
            new Rule(
                    "pass-through-layer",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Hollow layers",
                    "Concrete class whose public methods mostly forward unchanged to a single internal dependency"),
            new Rule(
                    "injected-methods",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Hollow layers",
                    "Constructor injecting multiple methods of the same collaborator as separate function parameters"),
            new Rule(
                    "unused-contract-member",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Overwide interfaces",
                    "Interface member implemented by classes that no code uses through the interface"),
            new Rule(
                    "overwide-contract",
                    Profile.EXPERIMENTAL,
                    Severity.ERROR,
                    "Overwide interfaces",
                    "@Nullable or Optional parameter/return that is always non-null or always present"),
            new Rule(
                    "constant-parameter",
                    Profile.SLOP,
                    Severity.WARNING,
                    "Overwide interfaces",
                    "Parameter a method branches on that has the same constant value at every call, tests included"),
            new Rule(
                    "semantic-clone",
                    Profile.SLOP,
                    Severity.ERROR,
                    "Duplication",
                    "Methods whose bodies match once local names are renamed and symbols resolve to the same declarations"),
            new Rule(
                    "repeated-logic",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Duplication",
                    "Code that was copied and then changed, or that writes out what a method already does"),
            new Rule(
                    "write-only-state",
                    Profile.SLOP,
                    Severity.ERROR,
                    "State",
                    "Field or collection written to but never read"),
            new Rule(
                    "lossy-copy",
                    Profile.EXPERIMENTAL,
                    Severity.ERROR,
                    "State",
                    "Copy constructor or copy method that misses a property production code sets and reads"),
            new Rule(
                    "never-assigned-field",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "State",
                    "Field that production code reads but nothing in the build assigns"),
            new Rule(
                    "unread-property",
                    Profile.SLOP,
                    Severity.WARNING,
                    "State",
                    "Record component or Lombok field that production code fills in but never reads"),
            new Rule(
                    "fake-implementation",
                    Profile.EXPERIMENTAL,
                    Severity.ERROR,
                    "Dead & hollow layers",
                    "Reachable production method with a placeholder or TODO stub body"),
            new Rule(
                    "ineffective-annotation",
                    Profile.EXPERIMENTAL,
                    Severity.ERROR,
                    "Dead & hollow layers",
                    "Spring annotation that never takes effect because calls bypass the proxy or nothing enables it"),
            new Rule(
                    "inert-config-field",
                    Profile.EXPERIMENTAL,
                    Severity.ERROR,
                    "Dead & hollow layers",
                    "Configuration class field that is populated but never read"),
            new Rule(
                    "unprotected-schedule",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Periodic task that an exception stops for good"),
            new Rule(
                    "immutable-modified",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Change of a collection that rejects changes with an exception"),
            new Rule(
                    "impossible-condition",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Condition that comes out the same way each time"),
            new Rule(
                    "unused-result",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Call that only computes a result nothing uses"),
            new Rule(
                    "modified-while-iterating",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Loop over a collection that calls a method which changes it"),
            new Rule(
                    "wrong-delegate",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Wrapper method that calls another method of the wrapped object than its name says"),
            new Rule(
                    "exact-class-key",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Lookup by getClass() that misses subclasses"),
            new Rule(
                    "inconsistent-lock",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Field that is used without the lock that guards it elsewhere"),
            new Rule(
                    "unclosed-resource",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "File, connection or thread pool that nothing closes"),
            new Rule(
                    "lock-order",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Two locks that are taken in both orders"),
            new Rule(
                    "lost-update",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Thread-safe value that is read, changed and written back in separate steps"),
            new Rule(
                    "stale-flag",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Loop that waits for a field without volatile to change"),
            new Rule(
                    "log-placeholders",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Log message with more or fewer placeholders than values"),
            new Rule(
                    "wrong-argument-checked",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Check of one parameter with a message about another"),
            new Rule(
                    "incomplete-mapping",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Method that copies an object to another type and misses a property that both have"),
            new Rule(
                    "sql-injection",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "text from a request becomes a part of an SQL statement"),
            new Rule(
                    "path-traversal",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "text from a request or an archive decides which file is read or written"),
            new Rule(
                    "command-injection",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "text from a request becomes a part of a command or script"),
            new Rule(
                    "request-forgery",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "text from a request decides which server the program asks"),
            new Rule(
                    "query-in-loop",
                    Profile.SLOP,
                    Severity.WARNING,
                    "Bugs",
                    "a loop sends a query or a request for each element"),
            new Rule(
                    "call-in-transaction",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a transaction waits for another server"),
            new Rule(
                    "missing-timeout",
                    Profile.SLOP,
                    Severity.WARNING,
                    "Bugs",
                    "a request to another server may wait forever"),
            new Rule(
                    "growing-collection",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "requests add to a collection that nothing ever empties"),
            new Rule(
                    "commit-on-exception",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a transaction commits half of its work when a checked exception ends it"),
            new Rule(
                    "shared-unsafe-object",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "requests share an object that only serves one thread"),
            new Rule(
                    "endless-recursion",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "methods call each other in a circle on every way through them"),
            new Rule(
                    "unrounded-division",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a BigDecimal division throws when the result has no end"),
            new Rule(
                    "identity-lookup",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a lookup with a new object of a class without equals"),
            new Rule(
                    "never-equal-comparator",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a comparison never says that two elements are equal"),
            new Rule(
                    "uninjected-instance",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "an object made with new whose fields only the framework fills"),
            new Rule(
                    "secret-in-response",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a handler returns a class with a password or key in it"),
            new Rule(
                    "unchecked-constraints",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "constraints of a request body that nothing checks without @Valid"),
            new Rule(
                    "unguarded-endpoint",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a handler without the check of rights that its neighbors have"),
            new Rule(
                    "load-all",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a request loads a whole table to keep a few rows"),
            new Rule(
                    "read-only-write",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a read-only transaction changes the database"),
            new Rule(
                    "incomplete-cache-key",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a cache key leaves out a parameter that the result depends on"),
            new Rule(
                    "guessable-secret",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a token or code made with a predictable random number"),
            new Rule(
                    "logged-secret",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a password or key ends up in the log"),
            new Rule(
                    "lost-thread-context",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a task in another thread asks for data of the request"),
            new Rule(
                    "unsubscribed-publisher",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "reactive work that nothing subscribes to never runs"),
            new Rule(
                    "crossed-mapping",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "a property is set from another one than its own"),
            new Rule(
                    "shadowed-security-rule",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Path in the Spring Security configuration whose rule never applies"),
            new Rule(
                    "open-redirect",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Request that decides where the browser of the user goes next"),
            new Rule(
                    "hardcoded-secret",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Password or key that is written into the code"),
            new Rule(
                    "disabled-certificate-check",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Code that accepts any TLS certificate"),
            new Rule(
                    "weak-password-hash",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Password behind a fast hash such as MD5 or SHA-256"),
            new Rule(
                    "write-after-commit",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Change of the database that runs after the commit and gets lost"),
            new Rule(
                    "unknown-config-key",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Key in application.yml that no property takes"),
            new Rule(
                    "cascade-to-shared",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Many-to-many relation that deletes what others still use"),
            new Rule(
                    "call-under-lock",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Request to another server under a lock that all requests need"),
            new Rule(
                    "lazy-outside-transaction",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Lazy JPA relation that is used without a session"),
            new Rule(
                    "blocked-event-loop",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Reactive handler that waits on a thread of the event loop"),
            new Rule(
                    "lock-before-commit",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A lock is given back before the transaction with its change commits, so the next thread reads old data"),
            new Rule(
                    "rollback-despite-catch",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A caught exception has already marked the transaction for a rollback, and the commit fails"),
            new Rule(
                    "missing-modifying",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A @Query changes data without @Modifying, so each call throws an exception"),
            new Rule(
                    "update-without-transaction",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "An update query of a repository runs without a transaction and throws an exception"),
            new Rule(
                    "in-memory-paging",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A query for one page loads the whole table, since it also fetches a collection"),
            new Rule(
                    "modified-cache",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Code changes an object that the cache hands out to everybody"),
            new Rule(
                    "endless-relation",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Two entities point at each other, so writing one as JSON or as text never ends"),
            new Rule(
                    "leftover-thread-local",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A thread local keeps the data of one request for the next one on the same thread"),
            new Rule(
                    "shared-request-state",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A field that all requests share carries the data of one of them"),
            new Rule(
                    "wrong-date-pattern",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A pattern for dates has a letter that means something else, such as hh for HH"),
            new Rule(
                    "open-cors",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Any site can send requests with the cookies of the users and read the answers"),
            new Rule(
                    "unverified-token",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "The program believes a token from the request without a look at its signature"),
            new Rule(
                    "xml-external-entities",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "XML from outside can read files of the server"),
            new Rule(
                    "unsafe-deserialization",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Data from outside chooses which classes are created"),
            new Rule(
                    "stale-cache",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A cache that nothing empties keeps old data, although the program changes it"),
            new Rule(
                    "blocked-scheduler",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A scheduled method waits for another server on the one thread that all of them share"),
            new Rule(
                    "leftover-temp-file",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A temporary file that nothing deletes"),
            new Rule(
                    "missing-owner-check",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A request gets to any record by its number, although other code compares the owner"),
            new Rule(
                    "missed-eviction",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A @CacheEvict whose key no entry of the cache can have"),
            new Rule(
                    "unheard-event",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "An event that the program publishes and nothing listens to"),
            new Rule(
                    "unknown-variable",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "An expression or a path names a variable that the method does not have"),
            new Rule(
                    "missing-template",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A handler answers with a page that does not exist"),
            new Rule(
                    "missing-message",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "The code asks for a message that no file has"),
            new Rule(
                    "replace-without-transaction",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "The old rows are deleted before the new ones are inserted, without a transaction around both"),
            new Rule(
                    "racy-insert",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A request looks whether a row exists and then inserts it, and no unique key stops two at once"),
            new Rule(
                    "stuck-process",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "An external program is waited for in an order in which it can hang forever"),
            new Rule(
                    "unchecked-status",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "The body of an HTTP response is used, and nothing looks at the status"),
            new Rule(
                    "early-exit-comparison",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A secret is compared with equals, whose time tells how much of a guess is right"),
            new Rule(
                    "endless-token",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "A signed token has no time at which it ends"),
            new Rule(
                    "untrusted-format",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Bugs",
                    "Text from a user is read as a format string, where a `%` breaks the call"),
            new Rule(
                    "silent-exception",
                    Profile.EXPERIMENTAL,
                    Severity.ERROR,
                    "Error discipline",
                    "Caught exception silently dropped, printed/logged without the throwable, or InterruptedException without restoring interrupt"),
            new Rule(
                    "exception-cause-erasure",
                    Profile.EXPERIMENTAL,
                    Severity.ERROR,
                    "Error discipline",
                    "Catch block throwing a new exception without chaining the caught cause, or pointlessly re-wrapping unchecked exceptions"),
            new Rule(
                    "stringly-matched-exception",
                    Profile.EXPERIMENTAL,
                    Severity.WARNING,
                    "Error discipline",
                    "Catch branch distinguishing project exceptions by matching getMessage() text instead of types or codes"),
            new Rule(
                    "blocking-in-async",
                    Profile.EXPERIMENTAL,
                    Severity.ERROR,
                    "Async safety",
                    "Blocking I/O or sleep called synchronously inside a non-blocking async context"),
            new Rule(
                    "time-in-test",
                    Profile.SLOP,
                    Severity.WARNING,
                    "Tests",
                    "Real wall-clock time or Thread.sleep used directly in a test"),
            new Rule(
                    "test-without-subject",
                    Profile.EXPERIMENTAL,
                    Severity.ERROR,
                    "Tests",
                    "Tests that never reach production code, so no change to it can make them fail"),
            new Rule(
                    "skipped-test",
                    Profile.EXPERIMENTAL,
                    Severity.ERROR,
                    "Tests",
                    "Test that JUnit or Maven passes over while the build stays green"),
            new Rule(
                    "overwide-visibility",
                    Profile.ARCHITECTURE,
                    Severity.WARNING,
                    "Architecture",
                    "Public declaration in a closed-world module only used within its own package or class"),
            new Rule(
                    "package-cycle",
                    Profile.ARCHITECTURE,
                    Severity.WARNING,
                    "Architecture",
                    "Circular dependency cycle between production packages"),
            new Rule(
                    "long-file",
                    Profile.ARCHITECTURE,
                    Severity.WARNING,
                    "Architecture",
                    "Production source file exceeding 800 lines of code"),
            new Rule(
                    "wide-directory",
                    Profile.ARCHITECTURE,
                    Severity.WARNING,
                    "Architecture",
                    "Package directory containing more than 30 production Java files"),
            new Rule(
                    "class-could-be-record",
                    Profile.SLOP,
                    Severity.WARNING,
                    "Boilerplate",
                    "Immutable data-carrier class with no subclasses that can be replaced with a Java record"),
            new Rule(
                    "lombok-utility-class",
                    Profile.LOMBOK,
                    Severity.WARNING,
                    "Lombok",
                    "Static-only utility class that can be replaced with Lombok @UtilityClass"),
            new Rule(
                    "lombok-logger",
                    Profile.LOMBOK,
                    Severity.WARNING,
                    "Lombok",
                    "Hand-written static logger field that can be replaced with a Lombok logger annotation"),
            new Rule(
                    "lombok-data-class",
                    Profile.LOMBOK,
                    Severity.WARNING,
                    "Lombok",
                    "Boilerplate data-carrier class that can be replaced with Lombok @Value or @Data"),
            new Rule(
                    "lombok-constructor",
                    Profile.LOMBOK,
                    Severity.WARNING,
                    "Lombok",
                    "Hand-written field-assignment or empty constructor that can be replaced with a Lombok constructor annotation"),
            new Rule(
                    "lombok-accessor",
                    Profile.LOMBOK,
                    Severity.INFO,
                    "Lombok",
                    "Hand-written trivial getter or setter methods that can be replaced with Lombok @Getter/@Setter"),
            new Rule(
                    "lombok-standard-methods",
                    Profile.LOMBOK,
                    Severity.INFO,
                    "Lombok",
                    "Hand-written boilerplate equals/hashCode or toString that can be replaced with Lombok @EqualsAndHashCode/@ToString"),
            new Rule(
                    "lombok-builder",
                    Profile.LOMBOK,
                    Severity.INFO,
                    "Lombok",
                    "Hand-written nested static Builder class that can be replaced with Lombok @Builder"));

    public static final Map<String, Rule> BY_NAME = buildIndex();

    private static Map<String, Rule> buildIndex() {
        var map = new TreeMap<String, Rule>();
        for (var r : ALL) {
            map.put(r.name(), r);
        }
        return Collections.unmodifiableMap(map);
    }

    public static Rule require(String name) {
        var r = BY_NAME.get(name);
        if (r == null) {
            throw new ToolError("unknown rule `" + name + "`");
        }
        return r;
    }

    /// Stable, line-number-independent 32-hex-char fingerprint: first 16 bytes of SHA-256(rule + NUL + key).
    public static String fingerprint(String rule, String key) {
        try {
            var md = MessageDigest.getInstance("SHA-256");
            md.update(rule.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest(), 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
