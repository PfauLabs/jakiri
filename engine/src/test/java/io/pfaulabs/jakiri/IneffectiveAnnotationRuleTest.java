package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class IneffectiveAnnotationRuleTest {
    private static List<Finding.Item> check(Path dir, String appAnnotations, String serviceBody, String callerBody)
            throws IOException {
        var files = new TreeMap<String, String>();
        annotation(
                files,
                "org.springframework.transaction.annotation",
                "Transactional",
                "Propagation propagation() default Propagation.REQUIRED;");
        files.put("org/springframework/transaction/annotation/Propagation.java", """
                package org.springframework.transaction.annotation;
                public enum Propagation { REQUIRED, REQUIRES_NEW, NOT_SUPPORTED }
                """);
        annotation(files, "org.springframework.scheduling.annotation", "Async", "");
        annotation(files, "org.springframework.scheduling.annotation", "Scheduled", "long fixedDelay() default 0;");
        annotation(files, "org.springframework.scheduling.annotation", "EnableAsync", "");
        annotation(files, "org.springframework.scheduling.annotation", "EnableScheduling", "");
        annotation(files, "org.springframework.security.access.prepost", "PreAuthorize", "String value();");
        annotation(
                files,
                "org.springframework.security.config.annotation.method.configuration",
                "EnableGlobalMethodSecurity",
                "");
        annotation(files, "org.springframework.stereotype", "Service", "");
        annotation(files, "org.springframework.boot.autoconfigure", "SpringBootApplication", "");
        var imports = """
                package demo;
                import org.springframework.transaction.annotation.*;
                import org.springframework.scheduling.annotation.*;
                import org.springframework.security.access.prepost.*;
                import org.springframework.security.config.annotation.method.configuration.*;
                import org.springframework.stereotype.*;
                import org.springframework.boot.autoconfigure.*;
                """;
        files.put(
                "demo/App.java",
                imports + "@SpringBootApplication " + appAnnotations
                        + " public class App { public static void main(String[] args) { new Caller(new Rules()).go(); } }\n");
        files.put("demo/Rules.java", imports + "@Service public class Rules {\n" + serviceBody + "\n}\n");
        files.put(
                "demo/Caller.java",
                imports + "@Service public class Caller { private final Rules rules;"
                        + " Caller(Rules rules) { this.rules = rules; } void go() { rules.runAll(); " + callerBody
                        + " } }\n");
        return TestModels.analyzeSingleProject(dir, files, Map.of(), false, "ineffective-annotation")
                .findings();
    }

    private static void annotation(Map<String, String> files, String pkg, String name, String member) {
        files.put(
                pkg.replace('.', '/') + "/" + name + ".java",
                "package " + pkg + ";\npublic @interface " + name + " { " + member + " }\n");
    }

    @Test
    void reportsTransactionalMethodCalledOnlyOnThis(@TempDir Path dir) throws IOException {
        var body = "public void runAll() { run(1); this.run(2); } @Transactional public void run(int n) { }";

        assertThat(check(dir, "", body, "")).singleElement().satisfies(f -> {
            assertThat(f.message())
                    .isEqualTo("`@Transactional` on `demo.Rules.run` never takes effect: production code"
                            + " calls it only on `this`");
            assertThat(f.evidence().getFirst()).startsWith("2 production call(s), all from inside the class");
        });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "@Transactional public void runAll() { run(1); } @Transactional public void run(int n) { }",
                "public void runAll() { run(1); } @Transactional(propagation = Propagation.NOT_SUPPORTED) public void run(int n) { }",
                "private Rules self; public void runAll() { self.run(1); } @Transactional public void run(int n) { }",
                "public void runAll() { Runnable r = this::run; r.run(); } @Transactional public void run() { }",
            })
    void staysSilentOnRedundantSuspendingAndProxiedCalls(String body, @TempDir Path dir) throws IOException {
        assertThat(check(dir, "", body, "")).isEmpty();
    }

    @Test
    void reportsNewTransactionInsideAnother(@TempDir Path dir) throws IOException {
        var body = "@Transactional public void runAll() { run(1); }"
                + " @Transactional(propagation = Propagation.REQUIRES_NEW) public void run(int n) { }";

        assertThat(check(dir, "", body, "")).hasSize(1);
    }

    @Test
    void staysSilentWhenAnotherBeanCallsItToo(@TempDir Path dir) throws IOException {
        var body = "public void runAll() { run(1); } @Transactional public void run(int n) { }";

        assertThat(check(dir, "", body, "rules.run(3);")).isEmpty();
    }

    @Test
    void reportsScheduledMethodThatNothingEnables(@TempDir Path dir) throws IOException {
        var body = "public void runAll() { } @Scheduled(fixedDelay = 5) public void tick() { }";

        assertThat(check(dir, "", body, ""))
                .singleElement()
                .satisfies(f -> assertThat(f.message())
                        .isEqualTo("`@Scheduled` on `demo.Rules.tick` never takes effect: nothing declares"
                                + " `@EnableScheduling`"));
        assertThat(check(dir.resolve("enabled"), "@EnableScheduling", body, "")).isEmpty();
    }

    @Test
    void reportsRightsThatNothingChecks(@TempDir Path dir) throws IOException {
        var called = "@PreAuthorize(\"hasRole('ADMIN')\") public void runAll() { }";
        var bypassed = "public void runAll() { wipe(); } @PreAuthorize(\"hasRole('ADMIN')\") public void wipe() { }";

        assertThat(check(dir, "", called, ""))
                .singleElement()
                .satisfies(f -> assertThat(f.message())
                        .isEqualTo("`@PreAuthorize` on `demo.Rules.runAll` never takes effect: nothing declares"
                                + " `@EnableMethodSecurity`"));
        assertThat(check(dir.resolve("enabled"), "@EnableGlobalMethodSecurity", called, ""))
                .isEmpty();
        assertThat(check(dir.resolve("bypassed"), "@EnableGlobalMethodSecurity", bypassed, ""))
                .singleElement()
                .satisfies(f -> assertThat(f.message()).contains("calls it only on `this`"));
    }
}
