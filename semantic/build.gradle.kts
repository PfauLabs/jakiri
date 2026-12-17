plugins {
    id("jakiri.lombok-conventions")
    `java-library`
}

dependencies {
    api(libs.deslop.jvm.core)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.launcher)
}
