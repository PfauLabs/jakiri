rootProject.name = "jakiri"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
    }
}

include(":engine-api", ":semantic", ":engine", ":cli", ":jakiri-gradle-plugin")
project(":jakiri-gradle-plugin").projectDir = file("gradle-plugin")
