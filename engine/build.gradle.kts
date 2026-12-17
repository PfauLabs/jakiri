plugins {
    id("jakiri.lombok-conventions")
    `java-library`
}

dependencies {
    api(projects.engineApi)
    implementation(projects.semantic)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.launcher)
}

val modelIndex = tasks.register("generateModelIndex") {
    val modelsDir = layout.projectDirectory.dir("src/main/resources/io/pfaulabs/jakiri/models")
    val outDir = layout.buildDirectory.dir("generated-resources/models")
    inputs.dir(modelsDir)
    outputs.dir(outDir)
    doLast {
        val names = modelsDir.asFile.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".toml") }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
        val indexFile = outDir.get().file("io/pfaulabs/jakiri/models/index.txt").asFile
        indexFile.parentFile.mkdirs()
        indexFile.writeText(names.joinToString("\n") + if (names.isNotEmpty()) "\n" else "")
    }
}

sourceSets.named("main") {
    resources.srcDir(modelIndex)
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
