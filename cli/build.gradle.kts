plugins {
    id("jakiri.lombok-conventions")
    application
}

dependencies {
    implementation(projects.engineApi)
    implementation(projects.semantic)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.launcher)
}

application {
    mainClass.set("io.pfaulabs.jakiri.Main")
    applicationName = "jakiri"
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

val runtimeFiles = configurations.runtimeClasspath.flatMap { it.elements }
val jarNames: Provider<List<String>> = tasks.jar.flatMap { it.archiveFileName }.zip(runtimeFiles) { jar, runtime ->
    (listOf(jar) + runtime.map { it.asFile.name }).sorted()
}

val classpathJar = tasks.register<Jar>("classpathJar") {
    archiveBaseName.set("jakiri-classpath")
    archiveVersion.set("")
    val names = jarNames
    inputs.property("classpath", names)
    doFirst {
        (this as Jar).manifest.attributes("Class-Path" to names.get().joinToString(" "))
    }
}

val launchers = tasks.register("launchers") {
    val names = jarNames
    val templates = layout.projectDirectory.dir("src/launcher")
    val out = layout.buildDirectory.dir("launchers")
    inputs.property("classpath", names)
    inputs.dir(templates)
    outputs.dir(out)
    doLast {
        val list = names.get()
        val dir = out.get().asFile
        dir.mkdirs()
        val unix = list.joinToString(":") { "\$JAKIRI_HOME_DIR/lib/$it" }
        dir.resolve("jakiri").writeText(
            templates.file("jakiri.sh").asFile.readText().replace("@CLASSPATH@", unix),
        )
        dir.resolve("jakiri.bat").writeText(
            templates.file("jakiri.bat").asFile.readText().replace("\r\n", "\n").replace("\n", "\r\n"),
        )
    }
}

tasks.startScripts { enabled = false }

distributions {
    main {
        contents {
            from(launchers) {
                into("bin")
                filePermissions { unix("rwxr-xr-x") }
            }
            from(classpathJar) {
                into("lib")
            }
            from(isolated.rootProject.projectDirectory.file("LICENSE"))
            from(isolated.rootProject.projectDirectory.file("README.md"))
        }
    }
}

tasks.named<Tar>("distTar") {
    compression = Compression.GZIP
    archiveExtension.set("tar.gz")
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

val installation = configurations.consumable("installation") {
    attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named("jakiri-installation"))
}
artifacts.add(installation.name, tasks.installDist.map { it.destinationDir }) { builtBy(tasks.installDist) }
