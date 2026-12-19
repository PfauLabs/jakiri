plugins {
    id("io.pfaulabs.jakiri")
}
rootProject.name = "sample"
include(":app")
jakiri {
    only.set(listOf("unwired-code"))
}
