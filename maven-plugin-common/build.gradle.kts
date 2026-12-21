plugins {
    id("jakiri.java-conventions")
    id("jakiri.lombok-conventions")
}

dependencies {
    implementation(projects.engineApi)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.launcher)
}
