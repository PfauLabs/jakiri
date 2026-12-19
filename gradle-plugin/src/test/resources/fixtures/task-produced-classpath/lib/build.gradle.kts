plugins {
    `java-library`
}
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
}
tasks.named<JavaCompile>("compileJava") {
    doFirst {
        throw GradleException(":lib:compileJava must not run during jakiriModel")
    }
}
