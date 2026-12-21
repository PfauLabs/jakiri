plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(libs.lombok.gradle.plugin)
    implementation(libs.errorprone.gradle.plugin)
    implementation(libs.nullaway.gradle.plugin)
    implementation(libs.spotless.gradle.plugin)
    implementation(libs.maven.publish.gradle.plugin)
}
