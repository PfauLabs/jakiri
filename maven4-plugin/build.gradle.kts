plugins {
    id("jakiri.maven-plugin-conventions")
}

dependencies {
    compileOnly(libs.maven4.api.core)
    compileOnly(libs.maven4.api.plugin)
    compileOnly(libs.maven4.api.di)
    compileOnly(libs.maven4.api.model)
    compileOnly(libs.maven4.api.xml)
    compileOnly(libs.maven4.api.annotations)

    testImplementation(libs.maven4.api.core)
    testImplementation(libs.maven4.api.plugin)
    testImplementation(libs.maven4.api.di)
    testImplementation(libs.maven4.api.model)
    testImplementation(libs.maven4.api.xml)
}

val generateMaven4Factories = registerMaven4FactoriesTask()
val generateMaven4Descriptor = registerMaven4DescriptorTask()

sourceSets.named("main") {
    java.srcDir(generateMaven4Factories)
    resources.srcDir(generateMaven4Descriptor)
}

mavenPublishing {
    coordinates(group.toString(), "jakiri-maven4-plugin", version.toString())
    pom {
        name.set("jakiri Maven 4 Plugin")
        description.set("Whole-program deterministic Java linter against AI slop for Maven 4 builds.")
    }
}
