rootProject.name = "jakiri"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        maven {
            url = uri("https://raw.githubusercontent.com/PfauLabs/deslop-jvm-core/gh-pages/maven")
            content {
                includeGroup("io.pfaulabs")
            }
        }
    }
}

include(":engine-api", ":semantic", ":engine", ":cli", ":jakiri-gradle-plugin")
project(":jakiri-gradle-plugin").projectDir = file("gradle-plugin")
