import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.SourcesJar
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    id("jakiri.java-conventions")
    id("jakiri.lombok-conventions")
    id("com.vanniktech.maven.publish")
}

val engineRuntime = configurations.create("engineRuntime") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

val libsCatalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

dependencies {
    engineRuntime(project(":engine"))
    compileOnly(project(":engine-api"))
    compileOnly(project(":jakiri-maven-common"))

    testImplementation(project(":engine-api"))
    testImplementation(project(":jakiri-maven-common"))
    testImplementation(platform(libsCatalog.findLibrary("junit-bom").get()))
    testImplementation(libsCatalog.findLibrary("junit-jupiter").get())
    testImplementation(libsCatalog.findLibrary("assertj-core").get())
    testRuntimeOnly(libsCatalog.findLibrary("junit-launcher").get())
}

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
        ZipFile(engineJar).use { zip ->
            val entry = zip.getEntry("io/pfaulabs/jakiri/jakiri.properties")
                ?: error("Missing io/pfaulabs/jakiri/jakiri.properties inside ${engineJar.name}")
            val dest = base.resolve("io/pfaulabs/jakiri/jakiri.properties")
            dest.parentFile.mkdirs()
            zip.getInputStream(entry).use { input ->
                dest.writeBytes(input.readAllBytes())
            }
        }
    }
}

sourceSets.named("main") {
    resources.srcDir(bundleEngine)
}

// Inline compiled classes from internal modules (:engine-api and :jakiri-maven-common) into the
// plugin JAR so the published Maven Central POM stays completely self-contained with zero
// unpublished runtime dependencies.
val engineApiClasses = project(":engine-api").tasks.named<JavaCompile>("compileJava").map { it.destinationDirectory }
val mavenCommonClasses =
    project(":jakiri-maven-common").tasks.named<JavaCompile>("compileJava").map { it.destinationDirectory }

tasks.named<Jar>("jar") {
    from(engineApiClasses)
    from(mavenCommonClasses)
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

tasks.named<Javadoc>("javadoc") {
    options.encoding = "UTF-8"
    (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:all,-missing", "-quiet")
}

tasks.named("check") {
    dependsOn(tasks.named("javadoc"))
}

mavenPublishing {
    configure(JavaLibrary(javadocJar = JavadocJar.Javadoc(), sourcesJar = SourcesJar.Sources()))
    publishToMavenCentral(automaticRelease = true)
    signAllPublications()

    pom {
        packaging = "maven-plugin"
        inceptionYear.set("2026")
        url.set("https://github.com/PfauLabs/jakiri")
        licenses {
            license {
                name.set("MIT License")
                url.set("https://opensource.org/licenses/MIT")
                distribution.set("repo")
            }
        }
        developers {
            developer {
                id.set("pfaulabs")
                name.set("Pfau Labs")
                url.set("https://github.com/PfauLabs")
            }
        }
        scm {
            url.set("https://github.com/PfauLabs/jakiri")
            connection.set("scm:git:https://github.com/PfauLabs/jakiri.git")
            developerConnection.set("scm:git:ssh://git@github.com/PfauLabs/jakiri.git")
        }
    }
}

val hasSigningKey = providers.gradleProperty("signingInMemoryKey").isPresent
    || providers.gradleProperty("signing.keyId").isPresent
val isCentralPublish = gradle.startParameter.taskNames.any { it.contains("MavenCentral") }
val shouldSign = hasSigningKey || isCentralPublish

tasks.withType<Sign>().configureEach {
    isEnabled = shouldSign
}
