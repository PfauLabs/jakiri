rootProject.name = "jakiri"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
    }
}

if (providers.gradleProperty("localCore").isPresent) {
    val localCoreDir = file("../deslop-jvm-core")
    check(localCoreDir.exists()) {
        "-PlocalCore was set, but ${localCoreDir.absolutePath} does not exist"
    }
    includeBuild(localCoreDir)
}

include(
    ":engine-api",
    ":semantic",
    ":engine",
    ":cli",
    ":jakiri-gradle-plugin",
    ":jakiri-maven-common",
    ":jakiri-maven-plugin",
    ":jakiri-maven4-plugin",
)
project(":jakiri-gradle-plugin").projectDir = file("gradle-plugin")
project(":jakiri-maven-common").projectDir = file("maven-plugin-common")
project(":jakiri-maven-plugin").projectDir = file("maven-plugin")
project(":jakiri-maven4-plugin").projectDir = file("maven4-plugin")
