package io.pfaulabs.jakiri.core;

import java.util.List;
import java.util.Locale;

/// What a finding costs the people who use the program, or those who work on it.
public enum Impact {
    /// Data gets lost or into the wrong hands, a feature fails each time, or the program hangs.
    HIGH,
    /// Other bugs, such as slow pages.
    MEDIUM,
    /// The code is harder to work with than it needs to be.
    LOW;

    /// The rules of [#HIGH], the most urgent first.
    private static final List<String> URGENT = List.of(
            // Strangers get in.
            "sql-injection",
            "command-injection",
            "unsafe-deserialization",
            "unverified-token",
            "missing-owner-check",
            "unguarded-endpoint",
            "shadowed-security-rule",
            "secret-in-response",
            "xml-external-entities",
            "path-traversal",
            "untrusted-format",
            "guessable-secret",
            "disabled-certificate-check",
            "weak-password-hash",
            "hardcoded-secret",
            "endless-token",
            "open-cors",
            "logged-secret",
            // Data gets lost, or to the wrong user.
            "shared-request-state",
            "leftover-thread-local",
            "incomplete-cache-key",
            "cascade-to-shared",
            "replace-without-transaction",
            "commit-on-exception",
            "write-after-commit",
            "read-only-write",
            "lost-update",
            "racy-insert",
            "lock-before-commit",
            // Often on purpose, as when people enter the address of a server of their own.
            "request-forgery",
            // It fails each time.
            "missing-modifying",
            "update-without-transaction",
            "ineffective-annotation",
            "missing-template",
            "missing-message",
            "unknown-variable",
            "missed-eviction",
            "rollback-despite-catch",
            // It stops after a while.
            "stuck-process",
            "missing-timeout",
            "lock-order",
            "endless-recursion",
            "unprotected-schedule",
            "unclosed-resource",
            "shared-unsafe-object");

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /// The place of the rule in the order in which people should look at the findings. The least comes first.
    public static int urgency(Rules.Rule rule) {
        var place = URGENT.indexOf(rule.name());
        return place >= 0 ? place : URGENT.size() + (of(rule) == MEDIUM ? 0 : 1);
    }

    public static Impact of(Rules.Rule rule) {
        if (URGENT.contains(rule.name())) {
            return HIGH;
        }
        return rule.category().equals("Bugs") ? MEDIUM : LOW;
    }
}
