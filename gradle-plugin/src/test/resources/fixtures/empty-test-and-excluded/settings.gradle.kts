plugins {
    id("io.pfaulabs.jakiri")
}
rootProject.name = "issue39-plugin"
include(":app", ":extra", ":excluded")
jakiri {
    only.set(listOf("unwired-code"))
    exclude.add(":excluded")
}
