package io.pfaulabs.jakiri.semantic;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.deslop.jvm.model.SemanticModels;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import io.pfaulabs.jakiri.semantic.Facts.AsyncContext;
import io.pfaulabs.jakiri.semantic.Facts.BodyFact;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.assertj.core.groups.Tuple;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SemanticAuditFixesTest {

    private static UnitFacts extractMain(Path root, Map<String, String> files, SemanticModels models)
            throws IOException {
        return extractUnit(root, files, false, models, null);
    }

    private static UnitFacts extractTest(Path root, Map<String, String> files, SemanticModels models)
            throws IOException {
        return extractUnit(root, files, true, models, null);
    }

    private static UnitFacts extractUnit(
            Path root, Map<String, String> files, boolean isTest, SemanticModels models, @Nullable Path cacheDir)
            throws IOException {
        var srcDir = root.resolve(isTest ? "src/test/java" : "src/main/java");
        for (var e : files.entrySet()) {
            var file = srcDir.resolve(e.getKey());
            var parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, e.getValue(), StandardCharsets.UTF_8);
        }
        var unit = UnitModel.builder()
                .unitId(isTest ? ":/test" : ":/main")
                .projectPath(":")
                .sourceSet(isTest ? "test" : "main")
                .isTest(isTest)
                .release(21)
                .sourceCompatibility("21")
                .targetCompatibility("21")
                .encoding("UTF-8")
                .javaDirs(List.of(srcDir))
                .build();
        var model = new BuildModel(root, List.of(unit), Set.of(), List.of(), List.of());
        var cache = cacheDir != null ? UnitCache.at(cacheDir) : UnitCache.at(null);
        return JavacExtractor.extractWithCache(model, Map.of(), Set.of(), cache, models)
                .units()
                .getFirst();
    }

    private static DeclFact decl(UnitFacts uf, String key) {
        return uf.declarations().stream()
                .filter(d -> d.key().equals(key))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing decl: " + key));
    }

    private static BodyFact bodyOf(UnitFacts uf, String key) {
        return Objects.requireNonNull(decl(uf, key).body(), "Missing body: " + key);
    }

    @Test
    void emitsInheritedInterfaceOverrideEdgesAndRoundTripsCache(@TempDir Path root) throws IOException {
        var src = """
                package demo;
                interface RootApi {
                    void inherited();
                    void direct();
                }
                interface SubApi extends RootApi {}
                class Base {
                    public void inherited() {}
                    public void direct() {}
                }
                class Sub extends Base implements SubApi {
                    @Override
                    public void direct() {}
                }
                class AlreadyImpl implements RootApi {
                    @Override public void inherited() {}
                    @Override public void direct() {}
                }
                class ChildOfAlreadyImpl extends AlreadyImpl {}
                """;
        var cacheDir = root.resolve("cache");
        var first = extractUnit(root, Map.of("demo/Inherited.java", src), false, SemanticModels.EMPTY, cacheDir);
        var cached = extractUnit(root, Map.of("demo/Inherited.java", src), false, SemanticModels.EMPTY, cacheDir);

        for (var uf : List.of(first, cached)) {
            var inheritedRefs = uf.references().stream()
                    .filter(r -> r.kind() == RefKind.INHERITED_OVERRIDE)
                    .toList();
            assertThat(inheritedRefs).hasSize(1);
            var ref = inheritedRefs.getFirst();
            assertThat(ref.fromDeclKey()).isEqualTo("demo.Base#inherited()");
            assertThat(ref.targetKey()).isEqualTo("demo.RootApi#inherited()");
            assertThat(ref.targetOwnerFqName()).isEqualTo("demo.RootApi");
        }
    }

    @Test
    void detectsStaticMethodHidingWithoutMarkingOverride(@TempDir Path root) throws IOException {
        var src = """
                package demo;
                class Base {
                    public static void pub() {}
                    protected static int prot(String s) { return s.length(); }
                    private static void priv() {}
                }
                class Sub extends Base {
                    public static void pub() {}
                    protected static int prot(String s) { return 0; }
                    private static void priv() {}
                    public static void pub(int x) {}
                    public static void own() {}
                }
                """;
        var cacheDir = root.resolve("cache");
        var first = extractUnit(root, Map.of("demo/Hiding.java", src), false, SemanticModels.EMPTY, cacheDir);
        var cached = extractUnit(root, Map.of("demo/Hiding.java", src), false, SemanticModels.EMPTY, cacheDir);

        for (var uf : List.of(first, cached)) {
            var pub = decl(uf, "demo.Sub#pub()");
            assertThat(pub.hidesSuperMethod()).isTrue();
            assertThat(pub.isOverride()).isFalse();
            assertThat(pub.overriddenKeys()).isEmpty();

            var prot = decl(uf, "demo.Sub#prot(java.lang.String)");
            assertThat(prot.hidesSuperMethod()).isTrue();
            assertThat(prot.isOverride()).isFalse();
            assertThat(prot.overriddenKeys()).isEmpty();

            assertThat(decl(uf, "demo.Sub#priv()").hidesSuperMethod()).isFalse();
            assertThat(decl(uf, "demo.Sub#pub(int)").hidesSuperMethod()).isFalse();
            assertThat(decl(uf, "demo.Sub#own()").hidesSuperMethod()).isFalse();
        }
    }

    @Test
    void detectsMethodHandlesLookupReflectiveMethodCalls(@TempDir Path root) throws IOException {
        var src = """
                package demo;
                import java.lang.invoke.MethodHandles;
                import java.lang.invoke.MethodType;
                class Base {
                    protected void specialOp() {}
                }
                class Target extends Base {
                    static int compute(String s) { return s.length(); }
                    static int compute(int x) { return x; }
                    void work(String s) {}
                    void work(int x) {}
                    static void work(double d) {}
                    private static void localStatic() {}

                    static Class<?> cls(Class<?> c) { return c; }

                    void wire(MethodType dynamicMt) throws Throwable {
                        var lookup = MethodHandles.lookup();
                        lookup.findStatic(Target.class, "compute", MethodType.methodType(int.class, String.class));
                        Class<?> viaVar = cls(Target.class);
                        lookup.findVirtual(viaVar, "work", dynamicMt);
                        lookup.findSpecial(Base.class, "specialOp", MethodType.methodType(void.class), Target.class);
                        lookup.findStatic(lookup.lookupClass(), "localStatic", MethodType.methodType(void.class));
                    }
                }
                """;
        var uf = extractMain(root, Map.of("demo/LookupDemo.java", src), SemanticModels.EMPTY);
        var callTargets = uf.references().stream()
                .filter(r -> r.kind() == RefKind.CALL
                        && Objects.equals(r.fromDeclKey(), "demo.Target#wire(java.lang.invoke.MethodType)"))
                .map(Facts.RefFact::targetKey)
                .toList();

        assertThat(callTargets)
                .contains(
                        "demo.Target#compute(java.lang.String)",
                        "demo.Target#work(java.lang.String)",
                        "demo.Target#work(int)",
                        "demo.Base#specialOp()",
                        "demo.Target#localStatic()")
                .doesNotContain("demo.Target#compute(int)", "demo.Target#work(double)");
    }

    @Test
    void excludesSuperPassThroughWhenOverriddenInHierarchy(@TempDir Path root) throws IOException {
        var src = """
                package demo;
                class Base {
                    String render(int x) { return "base:" + x; }
                    String plain(int x) { return "plain:" + x; }
                }
                class Sub extends Base {
                    @Override
                    String render(int x) { return "sub:" + x; }
                    String renderBase(int x) { return super.render(x); }
                    String plainAlias(int x) { return super.plain(x); }
                }
                """;
        var uf = extractMain(root, Map.of("demo/SuperPass.java", src), SemanticModels.EMPTY);
        var renderBaseBody = decl(uf, "demo.Sub#renderBase(int)").body();
        assertThat(renderBaseBody).isNotNull();
        assertThat(renderBaseBody.isPassThrough()).isFalse();

        var plainAliasBody = decl(uf, "demo.Sub#plainAlias(int)").body();
        assertThat(plainAliasBody).isNotNull();
        assertThat(plainAliasBody.isPassThrough()).isTrue();
        assertThat(plainAliasBody.passThroughTargetKey()).isEqualTo("demo.Base#plain(int)");
    }

    @Test
    void doesNotTreatAtomicFieldUpdaterAsMutableContainer(@TempDir Path root) throws IOException {
        var src = """
                package demo;
                import java.util.concurrent.atomic.AtomicReference;
                import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
                class Updaters {
                    private static final AtomicReferenceFieldUpdater<Updaters, String> UPDATER =
                            AtomicReferenceFieldUpdater.newUpdater(Updaters.class, String.class, "value");
                    private volatile String value;
                    private final AtomicReference<String> ref = new AtomicReference<>();

                    void update(String v) {
                        UPDATER.set(this, v);
                        ref.set(v);
                    }
                }
                """;
        var uf = extractMain(root, Map.of("demo/Updaters.java", src), SemanticModels.EMPTY);
        var updaterRefs = uf.references().stream()
                .filter(r -> r.targetKey().equals("demo.Updaters#UPDATER"))
                .map(Facts.RefFact::kind)
                .toList();
        assertThat(updaterRefs).contains(RefKind.READ).doesNotContain(RefKind.MUTATE_COLLECTION);

        var atomicRefKinds = uf.references().stream()
                .filter(r -> r.targetKey().equals("demo.Updaters#ref"))
                .map(Facts.RefFact::kind)
                .toList();
        assertThat(atomicRefKinds).contains(RefKind.MUTATE_COLLECTION);
    }

    @Test
    void refinesFakeImplementationStringLiteralsAndDeprecatedAndReason(@TempDir Path root) throws IOException {
        var src = """
                package demo;
                class NotImplementedException extends RuntimeException {}
                class FakeCases {
                    void binaryIntentional(String op) {
                        throw new UnsupportedOperationException("Operation not supported: " + op);
                    }
                    void formattedIntentional(String op) {
                        throw new UnsupportedOperationException("Read-only mode: %s".formatted(op));
                    }
                    void stringFormatIntentional(String op) {
                        throw new UnsupportedOperationException(String.format("Unsupported op: %s", op));
                    }
                    void vagueCannot(String op) {
                        throw new UnsupportedOperationException("cannot do " + op);
                    }
                    void bareUoe() {
                        throw new UnsupportedOperationException();
                    }
                    void formattedNotImpl(String op) {
                        throw new UnsupportedOperationException("Not implemented: %s".formatted(op));
                    }
                    @Deprecated
                    void deprecatedBare() {
                        throw new UnsupportedOperationException();
                    }
                    @Deprecated
                    void deprecatedTodo() {
                        throw new UnsupportedOperationException("TODO: " + "finish");
                    }
                    @Deprecated
                    void deprecatedNie() {
                        throw new NotImplementedException();
                    }
                }
                """;
        var uf = extractMain(root, Map.of("demo/FakeCases.java", src), SemanticModels.EMPTY);

        assertThat(bodyOf(uf, "demo.FakeCases#binaryIntentional(java.lang.String)")
                        .isFakeImpl())
                .isFalse();
        assertThat(bodyOf(uf, "demo.FakeCases#formattedIntentional(java.lang.String)")
                        .isFakeImpl())
                .isFalse();
        assertThat(bodyOf(uf, "demo.FakeCases#stringFormatIntentional(java.lang.String)")
                        .isFakeImpl())
                .isFalse();
        assertThat(bodyOf(uf, "demo.FakeCases#deprecatedBare()").isFakeImpl()).isFalse();

        assertThat(bodyOf(uf, "demo.FakeCases#vagueCannot(java.lang.String)").isFakeImpl())
                .isTrue();

        var bareBody = bodyOf(uf, "demo.FakeCases#bareUoe()");
        assertThat(bareBody.isFakeImpl()).isTrue();
        assertThat(bareBody.fakeReason()).isEqualTo("throws UnsupportedOperationException placeholder");

        var notImplBody = bodyOf(uf, "demo.FakeCases#formattedNotImpl(java.lang.String)");
        assertThat(notImplBody.isFakeImpl()).isTrue();
        assertThat(notImplBody.fakeReason()).isEqualTo("throws UnsupportedOperationException (not implemented)");

        var depTodo = bodyOf(uf, "demo.FakeCases#deprecatedTodo()");
        assertThat(depTodo.isFakeImpl()).isTrue();
        assertThat(depTodo.fakeReason()).contains("(not implemented)");

        assertThat(bodyOf(uf, "demo.FakeCases#deprecatedNie()").isFakeImpl()).isTrue();
    }

    @Test
    void scopesVertxAsyncContextToCallbacksAndFiltersNettyNonHandlers(@TempDir Path root) throws IOException {
        var models = new SemanticModels(
                Set.of("java.lang.Thread#sleep", "demo.AsyncCases#blockingRef"),
                Set.of(),
                Set.of(),
                Set.of("io.vertx.core.*"),
                Set.of("io.netty.channel.*"),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of());
        var files = Map.of(
                "io/vertx/core/Handler.java",
                """
                package io.vertx.core;
                public interface Handler<E> { void handle(E event); }
                """,
                "io/vertx/core/VertxClient.java",
                """
                package io.vertx.core;
                public class VertxClient {
                    public void send(String payload, Handler<String> cb) {}
                    public void onSuccess(Handler<Void> cb) {}
                }
                """,
                "io/netty/channel/ChannelHandler.java",
                """
                package io.netty.channel;
                public interface ChannelHandler {}
                """,
                "io/netty/channel/SimpleChannelInboundHandler.java",
                """
                package io.netty.channel;
                public abstract class SimpleChannelInboundHandler<I> implements ChannelHandler {
                    protected abstract void channelRead0(I msg) throws Exception;
                }
                """,
                "io/netty/channel/IoHandler.java",
                """
                package io.netty.channel;
                public interface IoHandler {
                    void run() throws Exception;
                }
                """,
                "io/netty/channel/AbstractChannel.java",
                """
                package io.netty.channel;
                public abstract class AbstractChannel {
                    protected abstract void doWrite() throws Exception;
                }
                """,
                "demo/AsyncCases.java",
                """
                package demo;
                import io.netty.channel.AbstractChannel;
                import io.netty.channel.IoHandler;
                import io.netty.channel.SimpleChannelInboundHandler;
                import io.vertx.core.Handler;
                import io.vertx.core.VertxClient;

                class AsyncCases {
                    static String eagerPayload() {
                        try { Thread.sleep(1); } catch (InterruptedException ignored) {}
                        return "ok";
                    }
                    static VertxClient eagerClient() {
                        try { Thread.sleep(1); } catch (InterruptedException ignored) {}
                        return new VertxClient();
                    }
                    static void blockingRef(Void v) {}

                    void callVertx(VertxClient client) {
                        eagerClient().send(eagerPayload(), res -> {
                            try { Thread.sleep(2); } catch (InterruptedException ignored) {}
                        });
                        client.onSuccess(AsyncCases::blockingRef);
                        client.onSuccess(new Handler<Void>() {
                            @Override
                            public void handle(Void v) {
                                try { Thread.sleep(3); } catch (InterruptedException ignored) {}
                            }
                        });
                    }
                    static class RealNettyHandler extends SimpleChannelInboundHandler<String> {
                        @Override
                        protected void channelRead0(String msg) throws Exception {
                            Thread.sleep(4);
                        }
                    }
                    static class NotAHandlerIo implements IoHandler {
                        @Override
                        public void run() throws Exception {
                            Thread.sleep(5);
                        }
                    }
                    static class NotAHandlerChannel extends AbstractChannel {
                        @Override
                        protected void doWrite() throws Exception {
                            Thread.sleep(6);
                        }
                    }
                }
                """);

        var uf = extractMain(root, files, models);
        // Only the 3 deferred Vert.x callbacks (lambda + method ref + anon class) and RealNettyHandler.channelRead0
        // should be flagged; eager Vert.x receiver/args and non-ChannelHandler Netty types must NOT be flagged.
        assertThat(uf.blockingCalls())
                .extracting(Facts.BlockingCallFact::fromDeclKey, Facts.BlockingCallFact::asyncContext)
                .containsExactlyInAnyOrder(
                        Tuple.tuple("demo.AsyncCases#callVertx(io.vertx.core.VertxClient)", AsyncContext.VERTX),
                        Tuple.tuple("demo.AsyncCases#callVertx(io.vertx.core.VertxClient)", AsyncContext.VERTX),
                        Tuple.tuple("demo.AsyncCases#callVertx(io.vertx.core.VertxClient)", AsyncContext.VERTX),
                        Tuple.tuple(
                                "demo.AsyncCases.RealNettyHandler#channelRead0(java.lang.String)", AsyncContext.NETTY));
    }

    @Test
    void refinesSilentExceptionCatchAnalysis(@TempDir Path root) throws IOException {
        var src = """
                package demo;
                import static java.lang.Thread.currentThread;
                import java.io.IOException;
                import java.nio.charset.Charset;
                import java.nio.charset.IllegalCharsetNameException;
                import java.nio.charset.UnsupportedCharsetException;

                class CatchCases {
                    interface ThrowingRunnable<E extends Throwable> { void run() throws E; }

                    @SuppressWarnings("unchecked")
                    static <E extends Throwable> void sneakyThrow(Throwable t) throws E {
                        throw (E) t;
                    }

                    static <E extends Throwable> void runWith(Throwable t, ThrowingRunnable<E> r) throws E {
                        r.run();
                    }

                    String handleError(Throwable t) { return t.toString(); }
                    String recordFailure(Throwable t) { return "recorded"; }
                    void risky() throws IOException, ClassNotFoundException, IllegalAccessException {}
                    String compute(Object o) { return o.toString(); }

                    String returnObservable() {
                        try { risky(); return "ok"; } catch (IOException | ClassNotFoundException | IllegalAccessException e) {
                            return handleError(e);
                        }
                    }

                    String varObservable() {
                        try { risky(); return "ok"; } catch (IOException | ClassNotFoundException | IllegalAccessException e) {
                            var r = recordFailure(e);
                            return null;
                        }
                    }

                    String varStringConcatNotObservable() {
                        try { risky(); return "ok"; } catch (IOException | ClassNotFoundException | IllegalAccessException e) {
                            String s = "err: " + e;
                            return null;
                        }
                    }

                    void sneakyRethrow() {
                        try { risky(); } catch (IOException | ClassNotFoundException | IllegalAccessException e) {
                            sneakyThrow(e);
                        }
                    }

                    void throwingRunnableNotSneaky() {
                        try { risky(); } catch (IOException | ClassNotFoundException | IllegalAccessException e) {
                            runWith(e, () -> {});
                        }
                    }

                    void staticImportInterrupt() {
                        try { Thread.sleep(1); } catch (InterruptedException e) {
                            currentThread().interrupt();
                        }
                    }

                    Charset charsetProbe(String name) {
                        try { return Charset.forName(name); }
                        catch (IllegalCharsetNameException | UnsupportedCharsetException e) {
                            return null;
                        }
                    }

                    Class<?> reflectiveCompanionMultiCatch(String name) {
                        try { return Class.forName(name); }
                        catch (ClassNotFoundException | LinkageError | SecurityException e) {
                            return null;
                        }
                    }

                    Object standaloneSecurityNotProbe() {
                        try { return System.getProperty("foo"); }
                        catch (SecurityException e) {
                            return null;
                        }
                    }

                    String singleCastReturn(Object o) {
                        try { return (String) o; }
                        catch (ClassCastException e) {
                            return null;
                        }
                    }

                    String singleCastAssign(Object o) {
                        String out = null;
                        try { out = (String) o; }
                        catch (ClassCastException e) {
                            return null;
                        }
                        return out;
                    }

                    String arbitraryCastTry(Object o) {
                        try { return compute(o); }
                        catch (ClassCastException e) {
                            return null;
                        }
                    }

                    String multiStmtCastTry(Object o) {
                        try {
                            var s = (String) o;
                            return compute(s);
                        } catch (ClassCastException e) {
                            return null;
                        }
                    }
                }
                """;
        var uf = extractMain(root, Map.of("demo/CatchCases.java", src), SemanticModels.EMPTY);
        var byMethod = new TreeMap<String, CatchFact>();
        for (var cf : uf.catches()) {
            if (cf.fromDeclKey() != null) {
                byMethod.put(cf.fromDeclKey(), cf);
            }
        }

        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#returnObservable()"))
                        .hasErrorHandlerCall())
                .isTrue();
        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#varObservable()"))
                        .hasErrorHandlerCall())
                .isTrue();
        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#varStringConcatNotObservable()"))
                        .hasErrorHandlerCall())
                .isFalse();

        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#sneakyRethrow()"))
                        .rethrows())
                .isTrue();
        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#throwingRunnableNotSneaky()"))
                        .rethrows())
                .isFalse();

        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#staticImportInterrupt()"))
                        .restoresInterrupt())
                .isTrue();

        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#charsetProbe(java.lang.String)"))
                        .inParseProbeHelper())
                .isTrue();
        assertThat(Objects.requireNonNull(
                                byMethod.get("demo.CatchCases#reflectiveCompanionMultiCatch(java.lang.String)"))
                        .inParseProbeHelper())
                .isTrue();
        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#standaloneSecurityNotProbe()"))
                        .inParseProbeHelper())
                .isFalse();

        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#singleCastReturn(java.lang.Object)"))
                        .inParseProbeHelper())
                .isTrue();
        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#singleCastAssign(java.lang.Object)"))
                        .inParseProbeHelper())
                .isTrue();
        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#arbitraryCastTry(java.lang.Object)"))
                        .inParseProbeHelper())
                .isFalse();
        assertThat(Objects.requireNonNull(byMethod.get("demo.CatchCases#multiStmtCastTry(java.lang.Object)"))
                        .inParseProbeHelper())
                .isFalse();
    }

    @Test
    void refinesTimeInTestPollingAndNullnessAndArityChecks(@TempDir Path root) throws IOException {
        var models = new SemanticModels(
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of("java.time.Instant", "java.lang.System#currentTimeMillis", "java.util.Date#<init>"),
                Set.of("java.lang.Thread#sleep"));
        var src = """
                package demo;
                import java.time.Instant;
                import java.util.Date;

                class TimeCasesTest {
                    static void assertTrue(boolean b) {}
                    static void assertNotNull(Object o) {}
                    static void assertNull(Object o) {}
                    static void assertEquals(Object a, Object b) {}
                    static Instant toInstant(Instant i) { return i; }

                    void testPollingCurrentTimeMillis(boolean ready, long deadline) {
                        while (!ready) {
                            assertTrue(System.currentTimeMillis() < deadline);
                        }
                    }

                    void testDirectCurrentTimeMillis() {
                        assertTrue(System.currentTimeMillis() > 0);
                    }

                    void testNullnessAndOneArgToInstant(Instant expected) {
                        assertNotNull(Instant.now());
                        assertNull(Instant.now());
                        assertNotNull(toInstant(Instant.now()));
                        assertEquals(expected, toInstant(Instant.now()));
                    }

                    void testZeroArgToInstantAndDirectEquals(Instant expected) {
                        assertEquals(expected, new Date().toInstant());
                        assertEquals(Instant.now(), expected);
                    }
                }
                """;
        var uf = extractTest(root, Map.of("demo/TimeCasesTest.java", src), models);
        var flaggedMethods =
                uf.timeCalls().stream().map(Facts.TimeCallFact::fromDeclKey).toList();

        assertThat(flaggedMethods)
                .containsExactlyInAnyOrder(
                        "demo.TimeCasesTest#testDirectCurrentTimeMillis()",
                        "demo.TimeCasesTest#testZeroArgToInstantAndDirectEquals(java.time.Instant)",
                        "demo.TimeCasesTest#testZeroArgToInstantAndDirectEquals(java.time.Instant)");
    }
}
