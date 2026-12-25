import net.ltgt.gradle.errorprone.errorprone
import net.ltgt.gradle.nullaway.nullaway
import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    java
    id("net.ltgt.errorprone")
    id("net.ltgt.nullaway")
    id("com.diffplug.spotless")
}

group = providers.gradleProperty("group").get()
version = providers.gradleProperty("version").get()

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

val libsCatalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

dependencies {
    compileOnly(libsCatalog.findLibrary("jspecify").get())
    testCompileOnly(libsCatalog.findLibrary("jspecify").get())
    errorprone(libsCatalog.findLibrary("errorprone-core").get())
    errorprone(libsCatalog.findLibrary("nullaway").get())
}

nullaway {
    annotatedPackages.add("io.pfaulabs.jakiri")
    jspecifyMode.set(true)
}

spotless {
    java {
        target("src/*/java/**/*.java")
        palantirJavaFormat().style("PALANTIR").formatJavadoc(false)
        removeUnusedImports()
        forbidWildcardImports()
        formatAnnotations()
        trimTrailingWhitespace()
        endWithNewline()
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(
        listOf(
            "-Xlint:all,-processing",
            "-Werror",
            "-XDaddTypeAnnotationsToSymbol=true",
        )
    )
    options.errorprone {
        allErrorsAsWarnings.set(false)
        disable("VoidUsed")
        error(
            "DefaultCharset",
            "MissingOverride",
            "ClassCanBeStatic",
            "EqualsUnsafeCast",
            "ImmutableEnumChecker",
            "JdkObsolete",
            "MixedMutabilityReturnType",
            "MutablePublicArray",
            "OperatorPrecedence",
            "ReferenceEquality",
            "ReturnValueIgnored",
            "StringSplitter",
            "UnnecessaryAnonymousClass",
            "UnusedMethod",
            "UnusedVariable",
            "EmptyCatch",
            "FallThrough",
            "MissingCasesInEnumSwitch",
            "IntLongMath",
            "NarrowingCompoundAssignment",
            "InconsistentOverloads",
            "CatchAndPrintStackTrace",
            "WildcardImport",
            "MultipleTopLevelClasses",
            "UnnecessaryParentheses",
            "FieldCanBeFinal",
            "ClassInitializationDeadlock",
            "RedundantNullCheck",
            "DefaultLocale",
            "InterruptedExceptionSwallowed",
            "UnusedException",
            "ReturnsNullCollection",
            "ComparisonContractViolated",
            "TimeUnitMismatch",
            "EqualsBrokenForNull",
            "CheckedExceptionNotThrown",
            "RedundantThrows",
            "ConstantPatternCompile",
            "FieldCanBeLocal",
            "FieldCanBeStatic",
            "MethodCanBeStatic",
            "UnnecessaryBoxedVariable",
            "UnnecessaryBoxedAssignment",
            "UnnecessaryOptionalGet",
            "RedundantOverride",
            "UngroupedOverloads",
            "UnnecessarilyFullyQualified",
            "UnnecessaryDefaultInEnumSwitch",
            "YodaCondition",
            "InterfaceWithOnlyStatics",
            "TryWithResourcesVariable",
            "SystemExitOutsideMain",
            "Varifier",
        )
        nullaway {
            error()
            checkOptionalEmptiness.set(true)
            checkContracts.set(true)
            handleTestAssertionLibraries.set(true)
            acknowledgeRestrictiveAnnotations.set(true)
            treatGeneratedAsUnannotated.set(true)
        }
    }
}

tasks.withType<Javadoc>().configureEach {
    // Older versions of the tool do not see Markdown comments and write empty pages.
    javadocTool.set(javaToolchains.javadocToolFor { languageVersion.set(JavaLanguageVersion.of(25)) })
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.withType<ProcessResources>().configureEach {
    exclude("**/.DS_Store")
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
