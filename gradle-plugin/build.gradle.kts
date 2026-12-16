import org.gradle.plugin.compatibility.compatibility

plugins {
    id("jakiri.java-conventions")
    `java-gradle-plugin`
    alias(libs.plugins.plugin.publish)
}

val cliInstallation = configurations.create("cliInstallation") {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named("jakiri-installation"))
}

dependencies {
    cliInstallation(projects.cli)
    testImplementation(gradleTestKit())
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.launcher)
}

// Bundle the tiny zero-dependency engine JARs as opaque resources inside the plugin JAR so
// Gradle builds work completely offline without downloading from GitHub Releases, while keeping
// engine classes isolated behind ApiOnlyClassLoader inside the worker process.
val bundleEngine = tasks.register("bundleEngine") {
    val installDir = cliInstallation.elements.map { it.single().asFile }
    val outDir = layout.buildDirectory.dir("bundled-engine")
    inputs.files(cliInstallation)
    outputs.dir(outDir)
    doLast {
        val libDir = installDir.get().resolve("lib")
        val target = outDir.get().asFile.resolve("io/github/onemorelint/jakiri/engine")
        target.deleteRecursively()
        target.mkdirs()
        val jars = libDir.listFiles { f -> f.isFile && f.name.endsWith(".jar") }
            ?.sortedBy { it.name }
            ?: error("No engine jars found in $libDir")
        jars.forEach { jar ->
            jar.copyTo(target.resolve(jar.name), overwrite = true)
        }
        target.resolve("manifest.txt").writeText(jars.joinToString("\n") { it.name } + "\n")
    }
}

sourceSets {
    main {
        java.srcDir(isolated.rootProject.projectDirectory.dir("engine-api/src/main/java"))
        resources.srcDir(isolated.rootProject.projectDirectory.dir("cli/src/main/resources"))
        resources.srcDir(bundleEngine)
    }
}

tasks.processResources {
    val ver = project.version.toString()
    inputs.property("version", ver)
    filesMatching("**/jakiri.properties") {
        expand("version" to ver)
    }
}

gradlePlugin {
    website.set("https://github.com/OneMoreLint/jakiri")
    vcsUrl.set("https://github.com/OneMoreLint/jakiri")
    plugins {
        create("jakiri") {
            id = "io.github.onemorelint.jakiri"
            implementationClass = "io.github.onemorelint.jakiri.gradle.JakiriPlugin"
            displayName = "jakiri Java whole-program linter"
            description = "Whole-program deterministic Java linter against AI slop."
            tags.set(listOf("java", "lint", "static-analysis", "onemorelint"))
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
