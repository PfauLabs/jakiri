plugins {
    id("jakiri.lombok-conventions")
    `java-library`
}

dependencies {
    api(projects.engineApi)
    implementation(projects.flow)
    implementation(projects.semantic)
    implementation(libs.deslop.jvm.core)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.processResources {
    val ver = project.version.toString()
    inputs.property("version", ver)
    filesMatching("**/jakiri.properties") {
        expand("version" to ver)
    }
}

class LombokJarArgProvider(
    @get:Input
    val jarPath: Provider<String>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf("-Djakiri.lombokJar=${jarPath.get()}")
}

tasks.test {
    maxHeapSize = "2g"
    systemProperty("jakiri.repoRoot", isolated.rootProject.projectDirectory.asFile.absolutePath)
    val lombokJar = configurations.named("annotationProcessor").flatMap { cfg ->
        cfg.elements.map { elems ->
            elems.map { it.asFile }.first { it.name.startsWith("lombok-") && it.name.endsWith(".jar") }.absolutePath
        }
    }
    jvmArgumentProviders.add(LombokJarArgProvider(lombokJar))
}
