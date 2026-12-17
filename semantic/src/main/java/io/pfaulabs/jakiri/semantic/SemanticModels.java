package io.pfaulabs.jakiri.semantic;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Immutable, deterministic subset of library models consumed during Phase 1 ({@code :semantic})
 * extraction for {@code blocking-in-async} and {@code time-in-test}.
 *
 * <p>Changes to {@link SemanticModels} alter {@link #fingerprint()}, which is folded into the
 * {@link UnitCache} key so edits to non-semantic model sections never invalidate cached javac
 * extractions.
 */
public record SemanticModels(
        Set<String> blockingCalls,
        Set<String> nonBlockingCalls,
        Set<String> reactiveTypes,
        Set<String> asyncCallbackOwners,
        Set<String> asyncHandlerSupertypes,
        Set<String> blockingOffloadMethods,
        Set<String> blockingSchedulerMethods,
        Set<String> blockingSchedulerTokens,
        Set<String> wallClocks,
        Set<String> sleepCalls
) {
    static final SemanticModels EMPTY = new SemanticModels(
            Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of()
    );

    /** Matches exact FQCNs and trailing {@code *} wildcard prefixes deterministically. */
    public record FqMatcher(Set<String> exact, List<String> prefixes) {
        public static FqMatcher compile(Set<String> specs) {
            var exact = new TreeSet<String>();
            var prefixes = new TreeSet<String>();
            for (var s : specs) {
                if (s.endsWith("*")) {
                    prefixes.add(s.substring(0, s.length() - 1));
                } else {
                    exact.add(s);
                }
            }
            return new FqMatcher(Set.copyOf(exact), List.copyOf(prefixes));
        }

        public boolean isEmpty() {
            return exact.isEmpty() && prefixes.isEmpty();
        }

        public boolean matches(String fq) {
            if (fq == null || fq.isEmpty()) {
                return false;
            }
            if (exact.contains(fq)) {
                return true;
            }
            for (var p : prefixes) {
                if (fq.startsWith(p)) {
                    return true;
                }
            }
            return false;
        }
    }

    public SemanticModels {
        blockingCalls = sortedSet(blockingCalls);
        nonBlockingCalls = sortedSet(nonBlockingCalls);
        reactiveTypes = sortedSet(reactiveTypes);
        asyncCallbackOwners = sortedSet(asyncCallbackOwners);
        asyncHandlerSupertypes = sortedSet(asyncHandlerSupertypes);
        blockingOffloadMethods = sortedSet(blockingOffloadMethods);
        blockingSchedulerMethods = sortedSet(blockingSchedulerMethods);
        blockingSchedulerTokens = sortedSet(blockingSchedulerTokens);
        wallClocks = sortedSet(wallClocks);
        sleepCalls = sortedSet(sleepCalls);
    }

    /** Deterministic SHA-256 hex digest for {@link UnitCache} key computation. */
    String fingerprint() {
        try {
            var md = MessageDigest.getInstance("SHA-256");
            feed(md, "blockingCalls", blockingCalls);
            feed(md, "nonBlockingCalls", nonBlockingCalls);
            feed(md, "reactiveTypes", reactiveTypes);
            feed(md, "asyncCallbackOwners", asyncCallbackOwners);
            feed(md, "asyncHandlerSupertypes", asyncHandlerSupertypes);
            feed(md, "blockingOffloadMethods", blockingOffloadMethods);
            feed(md, "blockingSchedulerMethods", blockingSchedulerMethods);
            feed(md, "blockingSchedulerTokens", blockingSchedulerTokens);
            feed(md, "wallClocks", wallClocks);
            feed(md, "sleepCalls", sleepCalls);
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void feed(MessageDigest md, String label, Set<String> items) {
        md.update(label.getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        for (var item : items) {
            md.update(item.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
        }
        md.update((byte) 1);
    }

    private static Set<String> sortedSet(Set<String> in) {
        if (in == null || in.isEmpty()) {
            return Set.of();
        }
        return Collections.unmodifiableSet(new TreeSet<>(in));
    }
}
