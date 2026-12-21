plugins {
    id("jakiri.maven-plugin-conventions")
}

dependencies {
    compileOnly(libs.maven3.plugin.api)
    compileOnly(libs.maven3.core)
    compileOnly(libs.maven3.plugin.annotations)

    testImplementation(libs.maven3.plugin.api)
    testImplementation(libs.maven3.core)
}

val generateMaven3Descriptor = registerMaven3DescriptorTask()

sourceSets.named("main") {
    resources.srcDir(generateMaven3Descriptor)
}

mavenPublishing {
    coordinates(group.toString(), "jakiri-maven-plugin", version.toString())
    pom {
        name.set("jakiri Maven 3 Plugin")
        description.set("Whole-program deterministic Java linter against AI slop for Maven 3 builds.")
    }
}
