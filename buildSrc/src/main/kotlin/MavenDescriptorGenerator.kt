import java.io.File
import org.gradle.api.Project
import org.gradle.api.tasks.TaskProvider

private data class MojoParam(
    val name: String,
    val type: String,
    val description: String,
    val property: String? = null,
    val defaultValue: String? = null,
    val required: Boolean = false,
    val editable: Boolean = true,
)

private data class MojoGoal(
    val goal: String,
    val className: String,
    val description: String,
    val phase: String? = null,
    val extraParams: List<MojoParam>,
)

private val MAVEN3_SESSION_PARAM = MojoParam(
    name = "session",
    type = "org.apache.maven.execution.MavenSession",
    description = "Current Maven session.",
    defaultValue = "\${session}",
    required = true,
    editable = false,
)

private val COMMON_PARAMS = listOf(
    MojoParam("profile", "java.lang.String", "Rule profile: slop, architecture, lombok, experimental, or all.", "jakiri.profile"),
    MojoParam("ignoreProfiles", "java.util.List", "Rule profiles to skip.", "jakiri.ignoreProfiles"),
    MojoParam("only", "java.util.List", "Rules to run.", "jakiri.only"),
    MojoParam("ignore", "java.util.List", "Rules to skip.", "jakiri.ignore"),
    MojoParam("exclude", "java.util.List", "Reactor modules to exclude by :path, path, or artifactId.", "jakiri.exclude"),
    MojoParam("baseline", "java.lang.String", "Path to a jakiri baseline file.", "jakiri.baseline"),
    MojoParam("timings", "boolean", "Print per-phase timing breakdown to stderr.", "jakiri.timings", "false"),
    MojoParam("skip", "boolean", "Skip jakiri execution.", "jakiri.skip", "false"),
)

private val MOJO_GOALS = listOf(
    MojoGoal(
        goal = "check",
        className = "JakiriCheckMojo",
        description = "Analyze the Maven reactor with jakiri and fail the build on findings.",
        phase = "verify",
        extraParams = listOf(
            MojoParam("format", "java.lang.String", "Output format: text, json, or sarif.", "jakiri.format", "text"),
            MojoParam("output", "java.lang.String", "Write report to a file instead of stdout.", "jakiri.output"),
            MojoParam("writeBaseline", "java.lang.String", "Write current findings to a baseline file.", "jakiri.writeBaseline"),
            MojoParam(
                "failOnFindings",
                "java.lang.Boolean",
                "Fail the Maven build when warning or error findings are reported.",
                "jakiri.failOnFindings",
                "true",
            ),
        ),
    ),
    MojoGoal(
        goal = "fix",
        className = "JakiriFixMojo",
        description = "Apply verified mechanical jakiri fixes across the Maven reactor.",
        extraParams = listOf(
            MojoParam("preview", "boolean", "Preview fixes without modifying source files.", "jakiri.preview", "false"),
            MojoParam("allowDirty", "boolean", "Allow running fixes on a dirty git worktree.", "jakiri.allowDirty", "false"),
        ),
    ),
    MojoGoal(
        goal = "baseline",
        className = "JakiriBaselineMojo",
        description = "Record current jakiri findings into a baseline file.",
        extraParams = listOf(
            MojoParam(
                "writeBaseline",
                "java.lang.String",
                "Output path for the baseline file (default: jakiri-baseline.json).",
                "jakiri.writeBaseline",
                "jakiri-baseline.json",
            ),
        ),
    ),
)

private val MAVEN3_REQUIREMENTS = listOf(
    "org.apache.maven.project.ProjectDependenciesResolver" to "dependenciesResolver",
    "org.eclipse.aether.RepositorySystem" to "repositorySystem",
)

fun Project.registerMaven3DescriptorTask(): TaskProvider<*> =
    tasks.register("generateMaven3Descriptor") {
        val pluginVersion = project.version.toString()
        val pluginGroup = project.group.toString()
        val outDir = layout.buildDirectory.dir("generated-resources/maven-descriptor")
        inputs.property("pluginVersion", pluginVersion)
        inputs.property("pluginGroup", pluginGroup)
        outputs.dir(outDir)
        doLast {
            val metaMaven = outDir.get().asFile.resolve("META-INF/maven")
            writePomProperties(metaMaven, pluginGroup, "jakiri-maven-plugin", pluginVersion)
            metaMaven.resolve("plugin.xml").writeText(renderMaven3PluginXml(pluginGroup, pluginVersion))
        }
    }

fun Project.registerMaven4FactoriesTask(): TaskProvider<*> =
    tasks.register("generateMaven4Factories") {
        val pluginVersion = project.version.toString()
        val pluginGroup = project.group.toString()
        val outDir = layout.buildDirectory.dir("generated/sources/maven4/java/main")
        inputs.property("pluginVersion", pluginVersion)
        inputs.property("pluginGroup", pluginGroup)
        outputs.dir(outDir)
        doLast {
            val pkgDir = outDir.get().asFile.resolve("io/pfaulabs/jakiri/maven4")
            pkgDir.mkdirs()
            for (g in MOJO_GOALS) {
                pkgDir.resolve("${g.className}Factory.java").writeText(
                    buildString {
                        appendLine("package io.pfaulabs.jakiri.maven4;")
                        appendLine()
                        appendLine("import org.apache.maven.api.annotations.Generated;")
                        appendLine("import org.apache.maven.api.di.Named;")
                        appendLine()
                        appendLine("@Named(\"$pluginGroup:jakiri-maven4-plugin:$pluginVersion:${g.goal}\")")
                        appendLine("@Generated")
                        appendLine("public final class ${g.className}Factory extends ${g.className} {")
                        appendLine("    public ${g.className}Factory() {}")
                        appendLine("}")
                    }
                )
            }
        }
    }

fun Project.registerMaven4DescriptorTask(): TaskProvider<*> =
    tasks.register("generateMaven4Descriptor") {
        val pluginVersion = project.version.toString()
        val pluginGroup = project.group.toString()
        val outDir = layout.buildDirectory.dir("generated-resources/maven4-descriptor")
        inputs.property("pluginVersion", pluginVersion)
        inputs.property("pluginGroup", pluginGroup)
        outputs.dir(outDir)
        doLast {
            val metaMaven = outDir.get().asFile.resolve("META-INF/maven")
            writePomProperties(metaMaven, pluginGroup, "jakiri-maven4-plugin", pluginVersion)
            val diLines = MOJO_GOALS
                .map { "io.pfaulabs.jakiri.maven4.${it.className}Factory" }
                .sorted()
                .joinToString("\n") + "\n"
            metaMaven.resolve("org.apache.maven.api.di.Inject").writeText(diLines)
            metaMaven.resolve("plugin.xml").writeText(renderMaven4PluginXml(pluginGroup, pluginVersion))
        }
    }

private fun writePomProperties(metaMaven: File, groupId: String, artifactId: String, version: String) {
    val pomDir = metaMaven.resolve("$groupId/$artifactId")
    pomDir.mkdirs()
    pomDir.resolve("pom.properties").writeText("groupId=$groupId\nartifactId=$artifactId\nversion=$version\n")
}

private fun renderMaven3PluginXml(groupId: String, version: String): String = buildString {
    appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
    appendLine("<plugin>")
    appendLine("  <name>jakiri Maven 3 Plugin</name>")
    appendLine("  <description>Whole-program deterministic Java linter against AI slop for Maven 3 builds.</description>")
    appendLine("  <groupId>$groupId</groupId>")
    appendLine("  <artifactId>jakiri-maven-plugin</artifactId>")
    appendLine("  <version>$version</version>")
    appendLine("  <goalPrefix>jakiri</goalPrefix>")
    appendLine("  <isolatedRealm>false</isolatedRealm>")
    appendLine("  <inheritedByDefault>true</inheritedByDefault>")
    appendLine("  <requiredJavaVersion>21</requiredJavaVersion>")
    appendLine("  <requiredMavenVersion>3.9.0</requiredMavenVersion>")
    appendLine("  <mojos>")
    for (g in MOJO_GOALS) {
        val params = listOf(MAVEN3_SESSION_PARAM) + COMMON_PARAMS + g.extraParams
        appendLine("    <mojo>")
        appendLine("      <goal>${g.goal}</goal>")
        appendLine("      <description>${g.description}</description>")
        appendLine("      <requiresDirectInvocation>false</requiresDirectInvocation>")
        appendLine("      <requiresProject>true</requiresProject>")
        appendLine("      <requiresReports>false</requiresReports>")
        appendLine("      <aggregator>true</aggregator>")
        appendLine("      <requiresOnline>false</requiresOnline>")
        appendLine("      <inheritedByDefault>true</inheritedByDefault>")
        if (g.phase != null) {
            appendLine("      <phase>${g.phase}</phase>")
        }
        appendLine("      <implementation>io.pfaulabs.jakiri.maven3.${g.className}</implementation>")
        appendLine("      <language>java</language>")
        appendLine("      <instantiationStrategy>per-lookup</instantiationStrategy>")
        appendLine("      <executionStrategy>once-per-session</executionStrategy>")
        appendLine("      <threadSafe>true</threadSafe>")
        appendLine("      <parameters>")
        for (p in params) {
            appendParamCommon(p)
            appendLine("        </parameter>")
        }
        appendLine("      </parameters>")
        appendLine("      <configuration>")
        for (p in params) {
            val defaultAttr = if (p.defaultValue != null) " default-value=\"${p.defaultValue}\"" else ""
            if (p.property != null) {
                appendLine("        <${p.name} implementation=\"${p.type}\"$defaultAttr>\${${p.property}}</${p.name}>")
            } else {
                appendLine("        <${p.name} implementation=\"${p.type}\"$defaultAttr/>")
            }
        }
        appendLine("      </configuration>")
        appendLine("      <requirements>")
        for ((role, fieldName) in MAVEN3_REQUIREMENTS) {
            appendLine("        <requirement>")
            appendLine("          <role>$role</role>")
            appendLine("          <field-name>$fieldName</field-name>")
            appendLine("        </requirement>")
        }
        appendLine("      </requirements>")
        appendLine("    </mojo>")
    }
    appendLine("  </mojos>")
    appendLine("</plugin>")
}

private fun renderMaven4PluginXml(groupId: String, version: String): String = buildString {
    appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
    appendLine(
        "<plugin xmlns=\"http://maven.apache.org/PLUGIN/2.0.0\" " +
            "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" " +
            "xsi:schemaLocation=\"http://maven.apache.org/PLUGIN/2.0.0 https://maven.apache.org/xsd/plugin-2.0.0.xsd\">"
    )
    appendLine("  <name>jakiri Maven 4 Plugin</name>")
    appendLine("  <description>Whole-program deterministic Java linter against AI slop for Maven 4 builds.</description>")
    appendLine("  <groupId>$groupId</groupId>")
    appendLine("  <artifactId>jakiri-maven4-plugin</artifactId>")
    appendLine("  <version>$version</version>")
    appendLine("  <goalPrefix>jakiri</goalPrefix>")
    appendLine("  <isolatedRealm>false</isolatedRealm>")
    appendLine("  <inheritedByDefault>true</inheritedByDefault>")
    appendLine("  <requiredJavaVersion>21</requiredJavaVersion>")
    appendLine("  <requiredMavenVersion>4.0.0-rc-7</requiredMavenVersion>")
    appendLine("  <mojos>")
    for (g in MOJO_GOALS) {
        val params = COMMON_PARAMS + g.extraParams
        appendLine("    <mojo>")
        appendLine("      <goal>${g.goal}</goal>")
        appendLine("      <description>${g.description}</description>")
        appendLine("      <directInvocationOnly>false</directInvocationOnly>")
        appendLine("      <projectRequired>true</projectRequired>")
        appendLine("      <aggregator>true</aggregator>")
        appendLine("      <onlineRequired>false</onlineRequired>")
        appendLine("      <inheritedByDefault>true</inheritedByDefault>")
        if (g.phase != null) {
            appendLine("      <phase>${g.phase}</phase>")
        }
        appendLine("      <implementation>io.pfaulabs.jakiri.maven4.${g.className}</implementation>")
        appendLine("      <language>java</language>")
        appendLine("      <parameters>")
        for (p in params) {
            appendParamCommon(p)
            if (p.property != null) {
                appendLine("          <expression>\${${p.property}}</expression>")
            }
            if (p.defaultValue != null) {
                appendLine("          <defaultValue>${p.defaultValue}</defaultValue>")
            }
            appendLine("        </parameter>")
        }
        appendLine("      </parameters>")
        appendLine("    </mojo>")
    }
    appendLine("  </mojos>")
    appendLine("</plugin>")
}

private fun StringBuilder.appendParamCommon(p: MojoParam) {
    appendLine("        <parameter>")
    appendLine("          <name>${p.name}</name>")
    appendLine("          <type>${p.type}</type>")
    appendLine("          <required>${p.required}</required>")
    appendLine("          <editable>${p.editable}</editable>")
    appendLine("          <description>${p.description}</description>")
}
