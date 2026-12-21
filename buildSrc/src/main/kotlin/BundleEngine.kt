import java.security.MessageDigest
import java.util.zip.ZipFile
import org.gradle.api.Project
import org.gradle.api.tasks.TaskProvider

fun Project.registerBundleEngineTask(extraEngineResources: List<String> = emptyList()): TaskProvider<*> {
    val engineRuntime = configurations.create("engineRuntime") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }
    dependencies.add(engineRuntime.name, project(":engine"))

    val requiredResources = extraEngineResources + "io/pfaulabs/jakiri/jakiri.properties"
    return tasks.register("bundleEngine") {
        val runtimeFiles = engineRuntime.elements
        val outDir = layout.buildDirectory.dir("bundled-engine")
        inputs.files(engineRuntime)
        inputs.property("requiredResources", requiredResources)
        outputs.dir(outDir)
        doLast {
            val base = outDir.get().asFile
            base.deleteRecursively()
            val engineTarget = base.resolve("io/pfaulabs/jakiri/engine")
            engineTarget.mkdirs()

            val jars = runtimeFiles.get()
                .map { it.asFile }
                .filter { it.isFile && it.name.endsWith(".jar") }
                .sortedBy { it.name }
            if (jars.isEmpty()) {
                error("No engine jars resolved from engineRuntime")
            }

            val sha = MessageDigest.getInstance("SHA-256")
            val lines = jars.map { jar ->
                jar.copyTo(engineTarget.resolve(jar.name), overwrite = true)
                sha.reset()
                val hash = sha.digest(jar.readBytes()).joinToString("") { "%02x".format(it) }
                "${jar.name}=$hash"
            }
            engineTarget.resolve("manifest.txt").writeText(lines.joinToString("\n") + "\n")

            val engineJar = jars.firstOrNull { it.name.startsWith("engine-") && !it.name.startsWith("engine-api-") }
                ?: error("Could not locate engine-*.jar in ${jars.map { it.name }}")
            ZipFile(engineJar).use { zip ->
                for (resPath in requiredResources) {
                    val entry = zip.getEntry(resPath)
                        ?: error("Missing $resPath inside ${engineJar.name}")
                    val dest = base.resolve(resPath)
                    dest.parentFile.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        dest.writeBytes(input.readAllBytes())
                    }
                }
            }
        }
    }
}
