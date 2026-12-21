import org.gradle.plugin.compatibility.compatibility

plugins {
    id("jakiri.java-conventions")
    id("jakiri.lombok-conventions")
    `java-gradle-plugin`
    alias(libs.plugins.plugin.publish)
}

dependencies {
    testImplementation(gradleTestKit())
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.launcher)
}

// Bundle the tiny engine JARs (:engine, :semantic, :engine-api, and internal zero-dep
// io.pfaulabs:deslop-jvm-core) as opaque resources inside the plugin JAR so Gradle builds work
// completely offline without downloading from GitHub Releases, while keeping engine classes
// isolated behind ApiOnlyClassLoader inside the worker process. Also extracts
// jakiri-model.init.gradle and stamped jakiri.properties from the engine JAR.
val bundleEngine = registerBundleEngineTask(listOf("io/pfaulabs/jakiri/jakiri-model.init.gradle"))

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
