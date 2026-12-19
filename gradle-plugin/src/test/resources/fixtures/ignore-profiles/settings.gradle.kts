plugins {
    id("io.pfaulabs.jakiri")
}
rootProject.name = "ignore-profiles-sample"
include(":app")
jakiri {
    ignoreProfiles.add("lombok")
    ignoreProfiles.add("architecture")
    ignoreProfiles.add("experimental")
}
