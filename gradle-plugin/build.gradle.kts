import java.security.MessageDigest
import java.util.zip.ZipFile
import org.gradle.plugin.compatibility.compatibility

plugins {
    id("jakiri.java-conventions")
    id("jakiri.lombok-conventions")
    `java-gradle-plugin`
    alias(libs.plugins.plugin.publish)
}

val engineRuntime = configurations.create("engineRuntime") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    engineRuntime(projects.engine)
    testImplementation(gradleTestKit())
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.launcher)
}

// Bundle the tiny engine JARs (:engine, :semantic, :engine-api, and internal zero-dep
// io.pfaulabs:deslop-jvm-core) as opaque resources inside the plugin JAR so Gradle builds work
// completely offline without downloading from GitHub Releases, while keeping engine classes
// isolated behind ApiOnlyClassLoader inside the worker process. Also extracts only
// jakiri-model.init.gradle and stamped jakiri.properties from the engine JAR.
val bundleEngine = tasks.register("bundleEngine") {
    val runtimeFiles = engineRuntime.elements
    val outDir = layout.buildDirectory.dir("bundled-engine")
    inputs.files(engineRuntime)
    outputs.dir(outDir)
    doLast {
        val base = outDir.get().asFile
        base.deleteRecursively()
        val engineTarget = base.resolve("io/pfaulabs/jakiri/engine")
        engineTarget.mkdirs()

        val jars = runtimeFiles.get()
            .map { it.asFile }
            .filter { it.isFile && it.name.endsWith(".jar") }
            .sortedBy { it.name }
        if (jars.isEmpty()) {
            error("No engine jars resolved from engineRuntime")
        }

        val sha = MessageDigest.getInstance("SHA-256")
        val lines = jars.map { jar ->
            jar.copyTo(engineTarget.resolve(jar.name), overwrite = true)
            sha.reset()
            val hash = sha.digest(jar.readBytes()).joinToString("") { "%02x".format(it) }
            "${jar.name}=$hash"
        }
        engineTarget.resolve("manifest.txt").writeText(lines.joinToString("\n") + "\n")

        val engineJar = jars.firstOrNull { it.name.startsWith("engine-") && !it.name.startsWith("engine-api-") }
            ?: error("Could not locate engine-*.jar in ${jars.map { it.name }}")
        val requiredResources = listOf(
            "io/pfaulabs/jakiri/jakiri-model.init.gradle",
            "io/pfaulabs/jakiri/jakiri.properties",
        )
        ZipFile(engineJar).use { zip ->
            for (resPath in requiredResources) {
                val entry = zip.getEntry(resPath)
                    ?: error("Missing $resPath inside ${engineJar.name}")
                val dest = base.resolve(resPath)
                dest.parentFile.mkdirs()
                zip.getInputStream(entry).use { input ->
                    dest.writeBytes(input.readAllBytes())
                }
            }
        }
    }
}

sourceSets {
    main {
        // engine-api is not published standalone to Maven Central/Portal; compiling its small
        // Serializable DTOs directly keeps the published plugin POM self-contained.
        java.srcDir(isolated.rootProject.projectDirectory.dir("engine-api/src/main/java"))
        resources.srcDir(bundleEngine)
    }
}

gradlePlugin {
    website.set("https://github.com/PfauLabs/jakiri#readme")
    vcsUrl.set("https://github.com/PfauLabs/jakiri.git")
    plugins {
        create("jakiri") {
            id = "io.pfaulabs.jakiri"
            implementationClass = "io.pfaulabs.jakiri.gradle.JakiriPlugin"
            displayName = "jakiri Java whole-program linter"
            description = "Whole-program deterministic Java linter against AI slop."
            tags.set(listOf("java", "lint", "static-analysis", "deslop"))
            compatibility {
                features {
                    configurationCache = true
                    isolatedProjects = true
                }
            }
        }
    }
}

tasks.validatePlugins {
    enableStricterValidation.set(true)
}
