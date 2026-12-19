plugins {
    id("io.pfaulabs.jakiri")
}
rootProject.name = "models-sample"
include(":app")
jakiri {
    profile.set("slop")
    modelsFiles.add("custom-models.toml")
    disableModels.add("hibernate")
    metaAnnotations.set("project")
}
