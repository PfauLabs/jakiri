package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeSingleProject;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.FakeImplementationRule;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.Facts.BodyFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.ExternalRefs;
import io.pfaulabs.jakiri.semantic.Facts.FileFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.ProgramFacts;
import io.pfaulabs.jakiri.semantic.Facts.ResourceFacts;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Regression tests for Maven corpus FP audit fixes in `:engine`.
final class MavenAuditEngineFixesTest {

    private static Finding.Report analyze(Path dir, Map<String, String> mainFiles, String... rules) throws IOException {
        return analyzeSingleProject(dir, mainFiles, Map.of(), false, List.of(), List.of(), 21, Set.of(rules));
    }

    // #1: JLS §8.4.8.1 inherited interface overrides stay live and are not narrowed below public
    @Test
    void inheritedInterfaceOverrideKeepsBaseMethodLiveAndPublic(@TempDir Path dir) throws IOException {
        var files = Map.of(
                "demo/Api.java", """
                        package demo;
                        interface Api {
                            void handle();
                            void unusedContract();
                        }
                        """,
                "demo/Base.java", """
                        package demo;
                        class Base {
                            public void handle() {}
                            public void unusedContract() {}
                            public void samePkgPublic() {}
                            public void deadHelper() {}
                        }
                        """,
                "demo/Sub.java", """
                        package demo;
                        class Sub extends Base implements Api {}
                        """,
                "demo/BaseRunner.java", """
                        package demo;
                        class BaseRunner {
                            public void run() {}
                        }
                        """,
                "demo/SubRunner.java", """
                        package demo;
                        class SubRunner extends BaseRunner implements Runnable {}
                        """,
                "demo/App.java", """
                        package demo;
                        public class App {
                            public static void main(String[] args) {
                                Api api = new Sub();
                                api.handle();
                                new Base().samePkgPublic();
                                Runnable r = new SubRunner();
                                r.run();
                            }
                        }
                        """);

        var report = analyze(dir, files, "unwired-code", "overwide-visibility");
        assertThat(report.findings())
                .extracting(f -> f.rule().name() + ":" + f.key())
                .containsExactlyInAnyOrder(
                        "unwired-code:demo.Api#unusedContract()",
                        "unwired-code:demo.Base#unusedContract()",
                        "unwired-code:demo.Base#deadHelper()",
                        "overwide-visibility:demo.Base#samePkgPublic()");
    }

    // #2: JLS §8.4.8.3 static method hiding is not narrowed by overwide-visibility, but stays subject to unwired-code
    @Test
    void staticMethodHidingSkipsOverwideVisibilityButStillReportsDeadMethods(@TempDir Path dir) throws IOException {
        var files = Map.of(
                "demo/Parent.java", """
                        package demo;
                        public class Parent {
                            public static String create() { return "p"; }
                            public static String deadHide() { return "dp"; }
                        }
                        """,
                "demo/Child.java", """
                        package demo;
                        class Child extends Parent {
                            public static String create() { return "c"; }
                            public static String deadHide() { return "dc"; }
                            public static String nonHiding() { return "n"; }
                        }
                        """,
                "other/ExternalUse.java", """
                        package other;
                        import demo.Parent;
                        public class ExternalUse {
                            public static void main(String[] args) {
                                System.out.println(Parent.create() + Parent.deadHide());
                            }
                        }
                        """,
                "demo/App.java", """
                        package demo;
                        public class App {
                            public static void main(String[] args) {
                                System.out.println(Child.create() + Child.nonHiding());
                            }
                        }
                        """);

        var report = analyze(dir, files, "unwired-code", "overwide-visibility");
        assertThat(report.findings())
                .extracting(f -> f.rule().name() + ":" + f.key())
                .containsExactlyInAnyOrder(
                        "unwired-code:demo.Child#deadHide()", "overwide-visibility:demo.Child#nonHiding()");
    }

    // #3: Externalizable public no-arg constructors on live concrete classes are rooted and not narrowed
    @Test
    void externalizablePublicNoArgConstructorIsLiveAndNotNarrowed(@TempDir Path dir) throws IOException {
        var files = Map.of(
                "demo/LivePayload.java", """
                        package demo;
                        import java.io.Externalizable;
                        import java.io.ObjectInput;
                        import java.io.ObjectOutput;
                        class LivePayload implements Externalizable {
                            private String value;
                            public LivePayload() {}
                            LivePayload(String value) { this.value = value; }
                            public LivePayload(int deadArg) { this.value = Integer.toString(deadArg); }
                            @Override public void writeExternal(ObjectOutput out) { System.out.println(value); }
                            @Override public void readExternal(ObjectInput in) {}
                        }
                        """,
                "demo/NonPublicNoArgPayload.java", """
                        package demo;
                        import java.io.Externalizable;
                        import java.io.ObjectInput;
                        import java.io.ObjectOutput;
                        class NonPublicNoArgPayload implements Externalizable {
                            NonPublicNoArgPayload() {}
                            NonPublicNoArgPayload(String v) { System.out.println(v); }
                            @Override public void writeExternal(ObjectOutput out) {}
                            @Override public void readExternal(ObjectInput in) {}
                        }
                        """,
                "demo/DeadPayload.java", """
                        package demo;
                        import java.io.Externalizable;
                        import java.io.ObjectInput;
                        import java.io.ObjectOutput;
                        class DeadPayload implements Externalizable {
                            public DeadPayload() {}
                            @Override public void writeExternal(ObjectOutput out) {}
                            @Override public void readExternal(ObjectInput in) {}
                        }
                        """,
                "demo/App.java", """
                        package demo;
                        public class App {
                            public static void main(String[] args) {
                                System.out.println(new LivePayload("a"));
                                System.out.println(new NonPublicNoArgPayload("b"));
                            }
                        }
                        """);

        var report = analyze(dir, files, "unwired-code", "overwide-visibility");
        assertThat(report.findings())
                .extracting(f -> f.rule().name() + ":" + f.key())
                .containsExactlyInAnyOrder(
                        "unwired-code:demo.LivePayload#<init>(int)",
                        "unwired-code:demo.NonPublicNoArgPayload#<init>()",
                        "unwired-code:demo.DeadPayload");
    }

    // #4 & #6: native methods on live classes stay live and keep concrete return-type constructors live
    @Test
    void nativeMethodsOnLiveClassStayLiveAndKeepConcreteReturnConstructorsLive(@TempDir Path dir) throws IOException {
        var files = Map.of(
                "demo/NativeHandle.java", """
                        package demo;
                        final class NativeHandle {
                            private final long ptr;
                            NativeHandle(long ptr) { this.ptr = ptr; }
                            long ptr() { return ptr; }
                            void deadMethod() {}
                        }
                        """,
                "demo/GenericHandle.java", """
                        package demo;
                        final class GenericHandle {
                            GenericHandle(int id) { System.out.println(id); }
                        }
                        """,
                "demo/AbstractHandle.java", """
                        package demo;
                        abstract class AbstractHandle {
                            AbstractHandle() {}
                        }
                        """,
                "demo/DeadReturn.java", """
                        package demo;
                        final class DeadReturn {
                            DeadReturn() {}
                        }
                        """,
                "demo/LiveNative.java", """
                        package demo;
                        import java.util.List;
                        final class LiveNative {
                            static native NativeHandle openHandle();
                            static native List<GenericHandle> openAll();
                            static native AbstractHandle openAbstract();
                            static void deadJavaMethod() {}
                        }
                        """,
                "demo/DeadNative.java", """
                        package demo;
                        final class DeadNative {
                            static native DeadReturn create();
                        }
                        """,
                "demo/App.java", """
                        package demo;
                        public class App {
                            public static void main(String[] args) {
                                System.out.println(LiveNative.class.getName());
                                NativeHandle h = null;
                                if (h != null) System.out.println(h.ptr());
                            }
                        }
                        """);

        var report = analyze(dir, files, "unwired-code");
        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.LiveNative#deadJavaMethod()",
                        "demo.NativeHandle#deadMethod()",
                        "demo.AbstractHandle#<init>()",
                        "demo.DeadNative",
                        "demo.DeadReturn");
    }

    // #5: package-info.java and module-info.java annotations/type refs seed live roots
    @Test
    void packageInfoAndModuleInfoReferencesSeedLiveRoots(@TempDir Path dir) throws IOException {
        var files = Map.of(
                "demo/PkgAnno.java", """
                        package demo;
                        import java.lang.annotation.ElementType;
                        import java.lang.annotation.Target;
                        @Target(ElementType.PACKAGE)
                        public @interface PkgAnno {
                            Class<?> value() default Object.class;
                        }
                        """,
                "demo/PkgTarget.java", """
                        package demo;
                        public class PkgTarget {}
                        """,
                "demo/ModAnno.java", """
                        package demo;
                        import java.lang.annotation.ElementType;
                        import java.lang.annotation.Target;
                        @Target(ElementType.MODULE)
                        public @interface ModAnno {}
                        """,
                "demo/ModService.java", """
                        package demo;
                        public interface ModService {}
                        """,
                "demo/DeadAnno.java", """
                        package demo;
                        @interface DeadAnno {}
                        """,
                "demo/package-info.java", """
                        @PkgAnno(PkgTarget.class)
                        package demo;
                        """,
                "module-info.java", """
                        @demo.ModAnno
                        module demo.mod {
                            uses demo.ModService;
                        }
                        """);

        var report = analyze(dir, files, "unwired-code");
        assertThat(report.findings()).extracting(Finding.Item::key).containsExactly("demo.DeadAnno");
    }

    // #15, #16, #17: pass-through precision fixes
    @Test
    void passThroughSkipsCrossPkgProtectedBridgeJdkInternalAndEncapsulatedFieldDelegates(@TempDir Path dir)
            throws IOException {
        var files = Map.of(
                "pkga/Base.java", """
                        package pkga;
                        public class Base {
                            protected int compute(int x) { return x + 1; }
                        }
                        """,
                "pkga/SamePkgSub.java", """
                        package pkga;
                        public class SamePkgSub extends Base {
                            int samePkgRedundant(int x) { return compute(x); }
                        }
                        """,
                "pkgb/CrossPkgSub.java", """
                        package pkgb;
                        import pkga.Base;
                        public class CrossPkgSub extends Base {
                            int bridgePackage(int x) { return compute(x); }
                            protected int bridgeProtected(int x) { return compute(x); }
                            private int redundantPrivate(int x) { return compute(x); }
                            public int trigger(int x) { return bridgePackage(x) + bridgeProtected(x) + redundantPrivate(x); }
                        }
                        """,
                "pkga/Buf.java", """
                        package pkga;
                        public class Buf {
                            public void reset() {}
                            public void flush() {}
                            public void write(int n) { System.out.println(n); }
                        }
                        """,
                "pkga/MultiHolder.java", """
                        package pkga;
                        public class MultiHolder {
                            Buf dataBuffer = new Buf();
                            protected Buf protBuffer = new Buf();
                            public Buf pubBuffer = new Buf();
                            void reset() { dataBuffer.reset(); }
                            public void flush() { dataBuffer.flush(); }
                            void clearBuffer() { dataBuffer.reset(); }
                            void wipeProtected() { protBuffer.reset(); }
                            void writeData(int n) { dataBuffer.write(n); }
                            void writeProt(int n) { protBuffer.write(n); }
                            void clearPublic() { pubBuffer.reset(); }
                        }
                        """,
                "pkga/SingleHolder.java", """
                        package pkga;
                        public class SingleHolder {
                            Buf buf = new Buf();
                            void clearBuf() { buf.reset(); }
                        }
                        """,
                "pkga/JdkInternalWrapper.java", """
                        package pkga;
                        import sun.misc.Unsafe;
                        public class JdkInternalWrapper {
                            public Unsafe unsafe;
                            public String text = "";
                            public int addressSize() { return unsafe.addressSize(); }
                            public boolean isEmpty() { return text.isEmpty(); }
                        }
                        """,
                "pkga/PkgACaller.java", """
                        package pkga;
                        import pkgb.CrossPkgSub;
                        public class PkgACaller {
                            public static void main(String[] args) {
                                new SamePkgSub().samePkgRedundant(1);
                                new CrossPkgSub().trigger(2);
                                var mh = new MultiHolder();
                                mh.reset();
                                mh.clearBuffer();
                                mh.wipeProtected();
                                mh.writeData(1);
                                mh.writeProt(2);
                                mh.clearPublic();
                                new SingleHolder().clearBuf();
                                var w = new JdkInternalWrapper();
                                w.addressSize();
                                w.isEmpty();
                                pkgb.PkgBCaller.useCrossPkg(mh);
                            }
                        }
                        """,
                "pkgb/PkgBCaller.java", """
                        package pkgb;
                        import pkga.MultiHolder;
                        public class PkgBCaller {
                            public static void useCrossPkg(MultiHolder mh) {
                                mh.flush();
                            }
                        }
                        """);

        var report = analyze(dir, files, "pass-through");
        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "pkga.SamePkgSub#samePkgRedundant(int)",
                        "pkgb.CrossPkgSub#redundantPrivate(int)",
                        "pkga.MultiHolder#reset()",
                        "pkga.MultiHolder#writeData(int)",
                        "pkga.MultiHolder#writeProt(int)",
                        "pkga.MultiHolder#clearPublic()",
                        "pkga.SingleHolder#clearBuf()",
                        "pkga.JdkInternalWrapper#isEmpty()");
    }

    // #19 & #20: write-only-state exemptions for JFR events, direct @SuppressWarnings, and JDK serialization proxies
    @Test
    void writeOnlyStateExemptsJfrEventsDirectSuppressWarningsAndSerializationProxies(@TempDir Path dir)
            throws IOException {
        var files = Map.of(
                "demo/HttpEvent.java", """
                        package demo;
                        import jdk.jfr.Event;
                        class HttpEvent extends Event {
                            String path;
                            static int deadStaticCounter;
                        }
                        """,
                "demo/ChildHttpEvent.java", """
                        package demo;
                        class ChildHttpEvent extends HttpEvent {
                            int status;
                        }
                        """,
                "demo/SuppressedFields.java", """
                        package demo;
                        class SuppressedFields {
                            @SuppressWarnings("unused")
                            private Object keepAlive;
                            @SuppressWarnings("FieldCanBeLocal")
                            private int localish;
                            @SuppressWarnings("UnusedVariable")
                            private int uVar;
                            @SuppressWarnings("UnusedDeclaration")
                            private int uDecl;
                            @SuppressWarnings("unchecked")
                            private int unrelatedSuppress;
                            void assign(Object o, int n) {
                                keepAlive = o;
                                localish = n;
                                uVar = n;
                                uDecl = n;
                                unrelatedSuppress = n;
                            }
                        }
                        """,
                "demo/ClassLevelSuppress.java", """
                        package demo;
                        @SuppressWarnings("unused")
                        class ClassLevelSuppress {
                            private int classSuppressedField;
                            void assign(int n) { classSuppressedField = n; }
                        }
                        """,
                "demo/SerProxy.java", """
                        package demo;
                        import java.io.Serializable;
                        final class SerProxy implements Serializable {
                            private static final long serialVersionUID = 1L;
                            private final String payload;
                            private transient int temp;
                            private static int stat;
                            SerProxy(String payload, int temp) {
                                this.payload = payload;
                                this.temp = temp;
                                stat = temp;
                            }
                            private Object readResolve() {
                                return new Object();
                            }
                        }
                        """,
                "demo/CustomWriteProxy.java", """
                        package demo;
                        import java.io.IOException;
                        import java.io.ObjectOutputStream;
                        import java.io.Serializable;
                        final class CustomWriteProxy implements Serializable {
                            private static final long serialVersionUID = 1L;
                            private final String unreadCustom;
                            CustomWriteProxy(String s) { this.unreadCustom = s; }
                            private void writeObject(ObjectOutputStream out) throws IOException {
                                out.writeInt(1);
                            }
                            private Object readResolve() { return new Object(); }
                        }
                        """,
                "demo/PlainSer.java", """
                        package demo;
                        import java.io.Serializable;
                        final class PlainSer implements Serializable {
                            private static final long serialVersionUID = 1L;
                            private final String unreadPlain;
                            PlainSer(String s) { this.unreadPlain = s; }
                        }
                        """,
                "demo/App.java", """
                        package demo;
                        public class App {
                            public static void main(String[] args) {
                                var e = new ChildHttpEvent();
                                e.path = "/ok";
                                e.status = 200;
                                HttpEvent.deadStaticCounter = 1;
                                e.commit();
                                new SuppressedFields().assign("x", 1);
                                new ClassLevelSuppress().assign(2);
                                System.out.println(new SerProxy("a", 1));
                                System.out.println(new CustomWriteProxy("b"));
                                System.out.println(new PlainSer("c"));
                            }
                        }
                        """);

        var report = analyze(dir, files, "write-only-state");
        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.HttpEvent#deadStaticCounter",
                        "demo.SuppressedFields#unrelatedSuppress",
                        "demo.ClassLevelSuppress#classSuppressedField",
                        "demo.SerProxy#temp",
                        "demo.SerProxy#stat",
                        "demo.CustomWriteProxy#unreadCustom",
                        "demo.PlainSer#unreadPlain");
    }

    // #21a: fake-implementation skips java.* and jdk.* boot-reserved packages (never javax.*)
    @Test
    void fakeImplementationSkipsJdkReservedPackagesOnly() {
        var pos = new Pos("Stub.java", 0, 10, 1, 1, 1, 10);
        var fakeBody = BodyFact.builder()
                .hasBody(true)
                .isFakeImpl(true)
                .fakeReason("throws UnsupportedOperationException placeholder")
                .build();
        var decls = List.of(
                fakeMethod("java", "java.Stub#m()", pos, fakeBody),
                fakeMethod("java.lang", "java.lang.Stub#m()", pos, fakeBody),
                fakeMethod("jdk", "jdk.Stub#m()", pos, fakeBody),
                fakeMethod("jdk.internal.misc", "jdk.internal.misc.Stub#m()", pos, fakeBody),
                fakeMethod("javax.xml", "javax.xml.Stub#m()", pos, fakeBody),
                fakeMethod("javapkg", "javapkg.Stub#m()", pos, fakeBody),
                fakeMethod("jdkpkg", "jdkpkg.Stub#m()", pos, fakeBody));
        var unit = UnitFacts.builder()
                .unitId(":/main")
                .projectPath(":")
                .sourceSet("main")
                .isLibrary(true)
                .files(List.of(new FileFact("Stub.java", "", 10, false, false, List.of(), List.of(), List.of(0))))
                .declarations(decls)
                .build();
        var program = Program.build(
                new ProgramFacts(
                        List.of(unit),
                        Set.of(),
                        List.of(),
                        List.of(),
                        ExternalRefs.builder().build(),
                        List.of(),
                        ResourceFacts.EMPTY,
                        List.of()),
                Config.resolveModels(null, Configuration.EMPTY));
        var rule = Objects.requireNonNull(Rules.BY_NAME.get("fake-implementation"));

        var findings = FakeImplementationRule.check(program, rule);
        assertThat(findings)
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder("javax.xml.Stub#m()", "javapkg.Stub#m()", "jdkpkg.Stub#m()");
    }

    private static DeclFact fakeMethod(String pkg, String key, Pos pos, BodyFact body) {
        return DeclFact.builder()
                .key(key)
                .kind(DeclKind.METHOD)
                .name("m")
                .fqName(pkg + ".Stub.m")
                .packageName(pkg)
                .pos(pos)
                .declPos(pos)
                .visibility(Visibility.PUBLIC)
                .body(body)
                .build();
    }

    // #21c: fake-implementation skips private/protected bare-UOE helpers called exclusively by @Override methods
    @Test
    void fakeImplementationSkipsOverrideOnlyBareUoeHelpersOnly(@TempDir Path dir) throws IOException {
        var files = Map.of(
                "demo/NotImplementedException.java", """
                        package demo;
                        class NotImplementedException extends RuntimeException {}
                        """,
                "demo/Mutator.java", """
                        package demo;
                        interface Mutator {
                            void a();
                            void b();
                            void c();
                            void d();
                            void e();
                            void f();
                        }
                        """,
                "demo/View.java", """
                        package demo;
                        class View implements Mutator {
                            @Override public void a() { throw privUoe(); }
                            @Override public void b() { throw protUoe(); }
                            @Override public void c() { throw pubUoe(); }
                            @Override public void d() { throw todoUoe(); }
                            @Override public void e() { throw mixedCallerUoe(); }
                            @Override public void f() { throw nieHelper(); }
                            void nonOverrideCaller() { throw mixedCallerUoe(); }
                            private RuntimeException privUoe() { throw new UnsupportedOperationException(); }
                            protected RuntimeException protUoe() { throw new UnsupportedOperationException(); }
                            public RuntimeException pubUoe() { throw new UnsupportedOperationException(); }
                            private RuntimeException todoUoe() { throw new UnsupportedOperationException("not implemented"); }
                            private RuntimeException mixedCallerUoe() { throw new UnsupportedOperationException(); }
                            private RuntimeException nieHelper() { throw new NotImplementedException(); }
                        }
                        """,
                "demo/App.java", """
                        package demo;
                        public class App {
                            public static void main(String[] args) {
                                var v = new View();
                                Mutator m = v;
                                m.a(); m.b(); m.c(); m.d(); m.e(); m.f();
                                v.nonOverrideCaller();
                            }
                        }
                        """);

        var report = analyze(dir, files, "fake-implementation");
        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.View#pubUoe()",
                        "demo.View#todoUoe()",
                        "demo.View#mixedCallerUoe()",
                        "demo.View#nieHelper()");
    }

    // #23: semantic-clone prefers non-@Deprecated canonical (checking enclosing class chain) and advises delegation for
    // external API
    @Test
    void semanticClonePrefersNonDeprecatedCanonicalAndAdvisesDelegationForExternalApi(@TempDir Path dir)
            throws IOException {
        var files = Map.of(
                "demo/DeprecatedFuncs.java", """
                        package demo;
                        @Deprecated
                        public class DeprecatedFuncs {
                            public static String format(String input, int limit) {
                                var trimmed = input.trim();
                                var upper = trimmed.toUpperCase();
                                var out = upper.length() > limit ? upper.substring(0, limit) : upper;
                                return "[" + out + "]";
                            }
                        }
                        """,
                "demo/ModernFuncs.java", """
                        package demo;
                        public class ModernFuncs {
                            public static String format(String s, int max) {
                                var t = s.trim();
                                var u = t.toUpperCase();
                                var res = u.length() > max ? u.substring(0, max) : u;
                                return "[" + res + "]";
                            }
                        }
                        """,
                "demo/MethodDep.java", """
                        package demo;
                        public class MethodDep {
                            @Deprecated
                            public static int alpha(int a, int b) {
                                var sum = a + b;
                                var prod = a * b;
                                var diff = prod - sum;
                                return diff * 2;
                            }
                            public static int zeta(int x, int y) {
                                var s = x + y;
                                var p = x * y;
                                var d = p - s;
                                return d * 2;
                            }
                        }
                        """);

        var libReport = analyzeSingleProject(dir, files, Map.of(), true, "semantic-clone");
        assertThat(libReport.findings()).hasSize(2);
        var clsDep = libReport.findings().stream()
                .filter(f -> f.key().equals("demo.DeprecatedFuncs#format(java.lang.String,int)"))
                .findFirst()
                .orElseThrow();
        assertThat(clsDep.message()).contains("demo.ModernFuncs.format");
        assertThat(clsDep.fix())
                .contains("delegate `demo.DeprecatedFuncs.format` to `demo.ModernFuncs.format`")
                .doesNotContain("and remove");

        var methodDep = libReport.findings().stream()
                .filter(f -> f.key().equals("demo.MethodDep#alpha(int,int)"))
                .findFirst()
                .orElseThrow();
        assertThat(methodDep.message()).contains("demo.MethodDep.zeta");
        assertThat(methodDep.fix())
                .contains("delegate `demo.MethodDep.alpha` to `demo.MethodDep.zeta`")
                .doesNotContain("and remove");
    }

    // #25g: stringly-matched-exception does not traverse project overrides of external/JDK methods
    @Test
    void stringlyMatchedExceptionDoesNotTraverseProjectOverridesOfExternalMethods(@TempDir Path dir)
            throws IOException {
        var files = Map.of(
                "demo/CustomStream.java", """
                        package demo;
                        import java.io.IOException;
                        import java.io.InputStream;
                        public class CustomStream extends InputStream {
                            @Override
                            public int read() throws IOException {
                                throw new IOException("external stream marker");
                            }
                        }
                        """,
                "demo/ProjectStream.java", """
                        package demo;
                        import java.io.IOException;
                        interface ProjectStream {
                            int read() throws IOException;
                        }
                        """,
                "demo/ProjectStreamImpl.java", """
                        package demo;
                        import java.io.IOException;
                        class ProjectStreamImpl implements ProjectStream {
                            @Override
                            public int read() throws IOException {
                                throw new IOException("project stream marker");
                            }
                        }
                        """,
                "demo/Caller.java", """
                        package demo;
                        import java.io.IOException;
                        import java.io.InputStream;
                        public class Caller {
                            public static int readExternal(InputStream in) {
                                try {
                                    return in.read();
                                } catch (IOException e) {
                                    if (e.getMessage() != null && e.getMessage().contains("external stream marker")) {
                                        return -1;
                                    }
                                    return -2;
                                }
                            }
                            public static int readProject(ProjectStream in) {
                                try {
                                    return in.read();
                                } catch (IOException e) {
                                    if (e.getMessage() != null && e.getMessage().contains("project stream marker")) {
                                        return -1;
                                    }
                                    return -2;
                                }
                            }
                            public static void main(String[] args) {
                                readExternal(new CustomStream());
                                readProject(new ProjectStreamImpl());
                            }
                        }
                        """);

        var report = analyze(dir, files, "stringly-matched-exception");
        assertThat(report.findings())
                .singleElement()
                .satisfies(f -> assertThat(f.key()).contains("readProject").contains("project stream marker"));
    }

    // #25h-ii: time-in-test skips Maven Failsafe IT* / *IT / *ITCase names without exempting ItemTest, BitTest, etc.
    @Test
    void timeInTestSkipsMavenFailsafeItNamesButFlagsNormalTests(@TempDir Path dir) throws IOException {
        var mainFiles = Map.of("org/junit/jupiter/api/Test.java", """
                package org.junit.jupiter.api;
                public @interface Test {}
                """);
        var testFiles = Map.ofEntries(
                Map.entry("demo/ITClient.java", sleepTest("ITClient")),
                Map.entry("demo/ParserIT.java", sleepTest("ParserIT")),
                Map.entry("demo/Http2IT.java", sleepTest("Http2IT")),
                Map.entry("demo/ParserITCase.java", sleepTest("ParserITCase")),
                Map.entry("demo/Http2ITCase.java", sleepTest("Http2ITCase")),
                Map.entry("demo/ItemTest.java", sleepTest("ItemTest")),
                Map.entry("demo/IteratorTest.java", sleepTest("IteratorTest")),
                Map.entry("demo/BitTest.java", sleepTest("BitTest")),
                Map.entry("demo/WaitTest.java", sleepTest("WaitTest")),
                Map.entry("demo/LimitTest.java", sleepTest("LimitTest")),
                Map.entry("demo/WAIT.java", sleepTest("WAIT")));

        var report = analyzeSingleProject(dir, mainFiles, testFiles, false, "time-in-test");
        assertThat(report.findings())
                .extracting(f -> f.pos().file().replace('\\', '/'))
                .containsExactlyInAnyOrder(
                        "src/test/java/demo/ItemTest.java",
                        "src/test/java/demo/IteratorTest.java",
                        "src/test/java/demo/BitTest.java",
                        "src/test/java/demo/WaitTest.java",
                        "src/test/java/demo/LimitTest.java",
                        "src/test/java/demo/WAIT.java");
    }

    private static String sleepTest(String className) {
        return """
                package demo;
                import org.junit.jupiter.api.Test;
                class %s {
                    @Test
                    void sleeps() throws Exception {
                        Thread.sleep(50);
                        assert true;
                    }
                }
                """.formatted(className);
    }

    @Test
    void graalvmAnnotationsAndFeatureSupertypeKeepSubstitutionsLive(@TempDir Path dir) throws IOException {
        var files = Map.of(
                "com/oracle/svm/core/annotate/AutomaticFeature.java", """
                        package com.oracle.svm.core.annotate;
                        public @interface AutomaticFeature {}
                        """,
                "com/oracle/svm/core/annotate/TargetClass.java", """
                        package com.oracle.svm.core.annotate;
                        public @interface TargetClass {
                            Class<?> value();
                        }
                        """,
                "com/oracle/svm/core/annotate/Alias.java", """
                        package com.oracle.svm.core.annotate;
                        public @interface Alias {}
                        """,
                "com/oracle/svm/core/annotate/Substitute.java", """
                        package com.oracle.svm.core.annotate;
                        public @interface Substitute {}
                        """,
                "org/graalvm/nativeimage/hosted/Feature.java", """
                        package org.graalvm.nativeimage.hosted;
                        public interface Feature {
                            default void beforeAnalysis() {}
                        }
                        """,
                "demo/NettyFeature.java", """
                        package demo;
                        import com.oracle.svm.core.annotate.AutomaticFeature;
                        import org.graalvm.nativeimage.hosted.Feature;
                        @AutomaticFeature
                        final class NettyFeature implements Feature {
                            @Override
                            public void beforeAnalysis() {}
                        }
                        """,
                "demo/TargetSub.java", """
                        package demo;
                        import com.oracle.svm.core.annotate.Alias;
                        import com.oracle.svm.core.annotate.Substitute;
                        import com.oracle.svm.core.annotate.TargetClass;
                        @TargetClass(String.class)
                        final class TargetSub {
                            @Alias
                            private int aliasedField = 1;
                            @Substitute
                            private String substitutedMethod() {
                                return "";
                            }
                            private void deadSiblingMethod() {}
                        }
                        """,
                "demo/DeadClass.java", """
                        package demo;
                        final class DeadClass {
                            private void unused() {}
                        }
                        """);

        var report = analyze(dir, files, "unwired-code", "write-only-state");
        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .contains("demo.TargetSub#deadSiblingMethod()", "demo.DeadClass")
                .doesNotContain(
                        "demo.NettyFeature",
                        "demo.NettyFeature#beforeAnalysis()",
                        "demo.TargetSub",
                        "demo.TargetSub#aliasedField",
                        "demo.TargetSub#substitutedMethod()");
    }

    @Test
    void nativeImageMetadataKeepsListedNonPublicMembersLiveAndExemptFromWriteOnlyState(@TempDir Path dir)
            throws IOException {
        var mainSrc = dir.resolve("src/main/java");
        var resDir = dir.resolve("src/main/resources");
        var files = Map.of(
                "demo/QuicCodec.java", """
                        package demo;
                        final class QuicCodec {
                            private int nativeHandle;
                            private int deadField;
                            private QuicCodec(int h) {
                                this.nativeHandle = h;
                                this.deadField = h;
                            }
                            private void nativeCallback() {}
                            private void unusedHelper() {}
                        }
                        """,
                "demo/AllFieldsHolder.java", """
                        package demo;
                        final class AllFieldsHolder {
                            private int reflectedField;
                            AllFieldsHolder(int v) {
                                this.reflectedField = v;
                            }
                        }
                        """);
        for (var e : files.entrySet()) {
            var p = mainSrc.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue(), StandardCharsets.UTF_8);
        }
        var jniConfig = resDir.resolve("META-INF/native-image/io.netty/codec-native-quic/jni-config.json");
        Files.createDirectories(jniConfig.getParent());
        Files.writeString(jniConfig, """
                [
                  {
                    "name": "demo.QuicCodec",
                    "fields": [{"name": "nativeHandle"}],
                    "methods": [
                      {"name": "<init>", "parameterTypes": ["int"]},
                      {"name": "nativeCallback", "parameterTypes": []}
                    ]
                  },
                  {
                    "name": "demo.AllFieldsHolder",
                    "allDeclaredFields": true
                  }
                ]
                """, StandardCharsets.UTF_8);
        var unit = TestModels.unitBuilder(":", "main")
                .javaDirs(List.of(mainSrc))
                .resourceDirs(List.of(resDir))
                .release(21)
                .sourceCompatibility("21")
                .targetCompatibility("21")
                .build();
        var model = new BuildModel(dir, List.of(unit), Set.of(), List.of(), List.of());

        var report = Analyzer.analyze(
                        model,
                        Configuration.EMPTY,
                        new TreeSet<>(Set.of("unwired-code", "write-only-state")),
                        null,
                        Map.of(),
                        Set.of())
                .report();

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .contains("demo.QuicCodec#unusedHelper()", "demo.QuicCodec#deadField")
                .doesNotContain(
                        "demo.QuicCodec",
                        "demo.QuicCodec#<init>(int)",
                        "demo.QuicCodec#nativeHandle",
                        "demo.QuicCodec#nativeCallback()",
                        "demo.AllFieldsHolder",
                        "demo.AllFieldsHolder#reflectedField");
    }
}
