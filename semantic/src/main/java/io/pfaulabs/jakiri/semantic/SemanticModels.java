package io.pfaulabs.jakiri.semantic;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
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

    /**
     * Built-in JDK defaults used by standalone {@code :semantic} invocations when no higher-level
     * model table is supplied.
     */
    static final SemanticModels JDK_DEFAULTS = new SemanticModels(
            Set.of(
                    "java.lang.Thread#sleep",
                    "java.util.concurrent.TimeUnit#sleep",
                    "java.nio.file.Files#*",
                    "java.sql.DriverManager#*",
                    "java.util.concurrent.Future#get",
                    "java.util.concurrent.CompletableFuture#get",
                    "java.util.concurrent.CompletableFuture#join",
                    "java.util.concurrent.CountDownLatch#await",
                    "java.util.concurrent.Semaphore#acquire",
                    "java.net.http.HttpClient#send",
                    "java.io.InputStream#read*",
                    "java.io.OutputStream#write*",
                    "java.io.Reader#read*",
                    "java.io.Writer#write*",
                    "java.io.RandomAccessFile#read*",
                    "java.io.RandomAccessFile#write*",
                    "java.net.HttpURLConnection#connect",
                    "java.net.HttpURLConnection#getResponseCode",
                    "java.net.HttpURLConnection#getInputStream",
                    "java.net.URLConnection#connect",
                    "java.net.URLConnection#getInputStream",
                    "java.net.Socket#connect",
                    "java.net.Socket#getInputStream",
                    "java.net.ServerSocket#accept",
                    "java.sql.Statement#execute*",
                    "java.sql.PreparedStatement#execute*",
                    "java.sql.CallableStatement#execute*",
                    "java.util.concurrent.BlockingQueue#take",
                    "java.util.concurrent.BlockingQueue#put"
            ),
            Set.of(
                    "java.nio.file.Files#exists",
                    "java.nio.file.Files#isDirectory"
            ),
            Set.of(),
            Set.of(),
            Set.of(),
            Set.of(),
            Set.of(),
            Set.of(),
            Set.of(
                    "java.time.Instant",
                    "java.time.LocalDateTime",
                    "java.time.LocalDate",
                    "java.time.LocalTime",
                    "java.time.ZonedDateTime",
                    "java.time.OffsetDateTime",
                    "java.time.OffsetTime",
                    "java.lang.System#currentTimeMillis"
            ),
            Set.of(
                    "java.lang.Thread#sleep",
                    "java.util.concurrent.TimeUnit#sleep",
                    "java.util.concurrent.locks.LockSupport#parkNanos",
                    "java.util.concurrent.locks.LockSupport#parkUntil"
            )
    );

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
