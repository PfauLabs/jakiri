plugins {
    id("jakiri.lombok-conventions")
    `java-library`
}

nullaway {
    annotatedPackages.add("io.pfaulabs.deslop.jvm")
}

// The module is written to move to deslop-jvm-core, which kotachi runs on Java 17.
tasks.compileJava {
    options.release.set(17)
}

dependencies {
    implementation(libs.deslop.jvm.core)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.launcher)
}
