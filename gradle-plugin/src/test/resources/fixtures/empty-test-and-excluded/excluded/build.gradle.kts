plugins {
    java
}
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
}
dependencies {
    implementation("com.fasterxml.jackson.core:jackson-core")
}
