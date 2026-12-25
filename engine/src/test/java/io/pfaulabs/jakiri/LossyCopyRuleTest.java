package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class LossyCopyRuleTest {
    private static final String COPY = "Query(Query from) { this.a = from.a; this.b = from.b; this.c = from.getC(); }";

    private static List<Finding.Item> check(Path dir, String copying, String mainBody) throws IOException {
        var query = """
                package demo;
                class Query implements Cloneable {
                    private int a; private int b; private int c; private boolean sharing;
                    Query() { }
                    %s
                    void setA(int v) { a = v; } void setB(int v) { b = v; } void setC(int v) { c = v; }
                    int getC() { return c; }
                    void setSharing(boolean v) { sharing = v; }
                    boolean isSharing() { return sharing; }
                    int sum() { return a + b + c; }
                }
                """.formatted(copying);
        var main = """
                package demo;
                public final class Main {
                    public static void main(String[] args) throws Exception {
                        Query q = new Query(); q.setA(1); q.setB(2); q.setC(3); q.setSharing(true); %s
                    }
                    static void run(Query q) { if (q.isSharing()) { System.out.println(q.sum()); } }
                }
                """.formatted(mainBody);
        return TestModels.analyzeSingleProject(
                        dir, Map.of("demo/Query.java", query, "demo/Main.java", main), Map.of(), false, "lossy-copy")
                .findings();
    }

    @Test
    void reportsPropertyTheCopyConstructorMisses(@TempDir Path dir) throws IOException {
        assertThat(check(dir, COPY, "run(new Query(q));")).singleElement().satisfies(f -> {
            assertThat(f.message())
                    .isEqualTo("copy constructor `demo.Query.Query` copies 3 properties of `Query` but not `sharing`");
            assertThat(f.evidence().getFirst()).contains("`sharing` is set at", "Query.java:8:");
        });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Query copy() { Query n = new Query(); n.setA(a); n.setB(b); n.setC(c); return n; }",
                "static Query copyOf(Query q) { Query n = new Query(); n.a = q.a; n.b = q.b; n.c = q.c; return n; }",
            })
    void reportsCopyMethods(String copying, @TempDir Path dir) throws IOException {
        assertThat(check(dir, copying, copying.startsWith("static") ? "run(Query.copyOf(q));" : "run(q.copy());"))
                .hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Query copy() { Query n = new Query(); n.a = a; n.b = b; n.c = c; n.sharing = sharing; return n; }",
                "Query copy() throws Exception { Query n = (Query) super.clone(); n.a = a; n.b = b; n.c = c; return n; }",
                "Query copyWithoutSharing() { Query n = new Query(); n.a = a; n.b = b; n.c = c; return n; }",
                "Query copy() { Query n = new Query(); n.a = a; return n; }",
            })
    void staysSilentOnCompleteClonedDeliberateAndSmallCopies(String copying, @TempDir Path dir) throws IOException {
        var call = copying.contains("copyWithout") ? "run(q.copyWithoutSharing());" : "run(q.copy());";

        assertThat(check(dir, copying, call)).isEmpty();
    }

    @Test
    void staysSilentWhenEveryCallerSetsThePropertyItself(@TempDir Path dir) throws IOException {
        assertThat(check(dir, COPY, "Query n = new Query(q); n.setSharing(false); run(n);"))
                .isEmpty();
    }

    @Test
    void reportsCopyConstructorOnceWhenCopyMethodCallsIt(@TempDir Path dir) throws IOException {
        assertThat(check(dir, COPY + " Query copy() { return new Query(this); }", "run(q.copy());"))
                .singleElement()
                .satisfies(f -> assertThat(f.message()).startsWith("copy constructor"));
    }

    @Test
    void staysSilentOnStateTheClassWorksOutItself(@TempDir Path dir) throws IOException {
        var cached =
                COPY + " private String text; String text() { if (text == null) { text = \"\" + a; } return text; }";

        assertThat(check(dir, cached, "Query n = new Query(q); n.setSharing(true); run(n); n.text();"))
                .isEmpty();
    }

    private static List<Finding.Item> checkBuilder(Path dir, String copying) throws IOException {
        var request = """
                package demo;
                public final class Request {
                    private final int a, b, c, d, retries;
                    private Request(Builder b) { this.a = b.a; this.b = b.b; this.c = b.c; this.d = b.d; this.retries = b.retries; }
                    int getA() { return a; }
                    int getB() { return b; }
                    int getC() { return c; }
                    int getD() { return d; }
                    int getRetries() { return retries; }
                    static Builder builder() { return new Builder(); }
                    %s
                    static final class Builder {
                        private int a, b, c, d, retries;
                        Builder a(int v) { this.a = v; return this; }
                        Builder b(int v) { this.b = v; return this; }
                        Builder c(int v) { this.c = v; return this; }
                        Builder d(int v) { this.d = v; return this; }
                        Builder retries(int v) { this.retries = v; return this; }
                        Request build() { return new Request(this); }
                    }
                }
                """.formatted(copying);
        var main = """
                package demo;
                public final class Main {
                    public static void main(String[] args) {
                        var r = Request.builder().a(1).b(2).c(3).d(4).retries(args.length).build().mutate().build();
                        System.out.println(r.getRetries());
                    }
                }
                """;
        return TestModels.analyzeSingleProject(
                        dir,
                        Map.of("demo/Request.java", request, "demo/Main.java", main),
                        Map.of(),
                        false,
                        "lossy-copy")
                .findings();
    }

    @Test
    void reportsPropertyThatACopyThroughABuilderMisses(@TempDir Path dir) throws IOException {
        assertThat(checkBuilder(dir, "Builder mutate() { return builder().a(a).b(getB()).c(this.c).d(d); }"))
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.message())
                            .isEqualTo(
                                    "`Request.mutate` copies 4 properties of `Request` into its builder but not `retries`");
                    assertThat(f.evidence())
                            .hasSize(2)
                            .allSatisfy(e -> assertThat(e).contains("Main.java"));
                });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Builder mutate() { return builder().a(a).b(b).c(c).d(d).retries(retries); }",
                "Builder mutate() { return builder().a(a).b(b).c(c).d(d).retries(0); }",
                "Builder mutate() { return builder().a(a).b(b); }",
                "Builder mutate() { return builder().a(1).b(2).c(3).d(4); }",
            })
    void staysSilentOnCompleteAndNewBuilders(String copying, @TempDir Path dir) throws IOException {
        assertThat(checkBuilder(dir, copying)).isEmpty();
    }
}
