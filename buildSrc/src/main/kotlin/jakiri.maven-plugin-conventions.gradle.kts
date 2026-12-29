import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.SourcesJar
import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    id("jakiri.java-conventions")
    id("jakiri.lombok-conventions")
    id("com.vanniktech.maven.publish")
}

val libsCatalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
val bundleEngine = registerBundleEngineTask()

dependencies {
    compileOnly(project(":engine-api"))
    compileOnly(project(":jakiri-maven-common"))

    testImplementation(project(":engine-api"))
    testImplementation(project(":jakiri-maven-common"))
    testImplementation(platform(libsCatalog.findLibrary("junit-bom").get()))
    testImplementation(libsCatalog.findLibrary("junit-jupiter").get())
    testImplementation(libsCatalog.findLibrary("assertj-core").get())
    testRuntimeOnly(libsCatalog.findLibrary("junit-launcher").get())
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
    // The fonts are 4 MB of each archive on Maven Central, which limits the size of all releases in a month.
    (options as StandardJavadocDocletOptions).addBooleanOption("-no-fonts", true)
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
