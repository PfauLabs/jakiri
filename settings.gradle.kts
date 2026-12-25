rootProject.name = "jakiri"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
    }
}

include(
    ":engine-api",
    ":flow",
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
