plugins {
    application
}
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
}
val vendor = sourceSets.create("vendor")
val vendorJar = tasks.register<Jar>("vendorJar") {
    archiveFileName.set("vendor.jar")
    destinationDirectory.set(layout.projectDirectory.dir(".gradle/vendor-cache"))
    from(vendor.output)
}
val mapped = sourceSets.create("mapped")
val mappedJarFile = layout.projectDirectory.file(".gradle/mapped-cache/mapped.jar")
val setupMapped = tasks.register<Jar>("setupMapped") {
    archiveFileName.set("mapped.jar")
    destinationDirectory.set(layout.projectDirectory.dir(".gradle/mapped-cache"))
    from(mapped.output)
}
val testVendor = sourceSets.create("testVendor")
val testVendorJar = tasks.register<Jar>("testVendorJar") {
    archiveFileName.set("test-vendor.jar")
    destinationDirectory.set(layout.projectDirectory.dir(".gradle/test-vendor-cache"))
    from(testVendor.output)
}
dependencies {
    implementation(project(":lib"))
    compileOnly(files(vendorJar))
    runtimeOnly(files(vendorJar))
    compileOnly(files(mappedJarFile).builtBy(setupMapped))
    testCompileOnly(files(testVendorJar))
}
application {
    mainClass.set("demo.app.Main")
}
tasks.named<JavaCompile>("compileJava") {
    doFirst {
        throw GradleException(":app:compileJava must not run during jakiriModel")
    }
}
