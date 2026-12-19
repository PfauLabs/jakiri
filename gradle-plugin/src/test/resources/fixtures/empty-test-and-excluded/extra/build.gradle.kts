plugins {
    java
}
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
}
dependencies {
    testImplementation("com.fasterxml.jackson.core:jackson-core")
}
