plugins {
    id("jakiri.maven-plugin-conventions")
}

dependencies {
    compileOnly(libs.maven4.api.core)
    compileOnly(libs.maven4.api.plugin)
    compileOnly(libs.maven4.api.di)
    compileOnly(libs.maven4.api.model)
    compileOnly(libs.maven4.api.xml)
    compileOnly(libs.maven4.api.annotations)

    testImplementation(libs.maven4.api.core)
    testImplementation(libs.maven4.api.plugin)
    testImplementation(libs.maven4.api.di)
    testImplementation(libs.maven4.api.model)
    testImplementation(libs.maven4.api.xml)
}

val generateMaven4Factories = tasks.register("generateMaven4Factories") {
    val pluginVersion = project.version.toString()
    val pluginGroup = project.group.toString()
    val outDir = layout.buildDirectory.dir("generated/sources/maven4/java/main")
    inputs.property("pluginVersion", pluginVersion)
    inputs.property("pluginGroup", pluginGroup)
    outputs.dir(outDir)
    doLast {
        val pkgDir = outDir.get().asFile.resolve("io/pfaulabs/jakiri/maven4")
        pkgDir.mkdirs()
        val goals = listOf(
            "check" to "JakiriCheckMojo",
            "fix" to "JakiriFixMojo",
            "baseline" to "JakiriBaselineMojo",
        )
        for ((goal, mojoClass) in goals) {
            pkgDir.resolve("${mojoClass}Factory.java").writeText(
                """
                package io.pfaulabs.jakiri.maven4;

                import org.apache.maven.api.annotations.Generated;
                import org.apache.maven.api.di.Named;

                @Named("$pluginGroup:jakiri-maven4-plugin:$pluginVersion:$goal")
                @Generated
                public final class ${mojoClass}Factory extends $mojoClass {
                    public ${mojoClass}Factory() {}
                }
                """.trimIndent().trimStart() + "\n"
            )
        }
    }
}

val generateMaven4Descriptor = tasks.register("generateMaven4Descriptor") {
    val pluginVersion = project.version.toString()
    val pluginGroup = project.group.toString()
    val outDir = layout.buildDirectory.dir("generated-resources/maven4-descriptor")
    inputs.property("pluginVersion", pluginVersion)
    inputs.property("pluginGroup", pluginGroup)
    outputs.dir(outDir)
    doLast {
        val base = outDir.get().asFile
        val metaMaven = base.resolve("META-INF/maven")
        val pomDir = metaMaven.resolve("$pluginGroup/jakiri-maven4-plugin")
        pomDir.mkdirs()

        pomDir.resolve("pom.properties").writeText(
            """
            groupId=$pluginGroup
            artifactId=jakiri-maven4-plugin
            version=$pluginVersion
            """.trimIndent().trimStart() + "\n"
        )

        metaMaven.resolve("org.apache.maven.api.di.Inject").writeText(
            """
            io.pfaulabs.jakiri.maven4.JakiriBaselineMojoFactory
            io.pfaulabs.jakiri.maven4.JakiriCheckMojoFactory
            io.pfaulabs.jakiri.maven4.JakiriFixMojoFactory
            """.trimIndent().trimStart() + "\n"
        )

        fun commonParams(): String = """
        <parameter>
          <name>profile</name>
          <type>java.lang.String</type>
          <required>false</required>
          <editable>true</editable>
          <description>Rule profile: slop, architecture, lombok, experimental, or all.</description>
          <expression>${'$'}{jakiri.profile}</expression>
        </parameter>
        <parameter>
          <name>ignoreProfiles</name>
          <type>java.util.List</type>
          <required>false</required>
          <editable>true</editable>
          <description>Rule profiles to skip.</description>
          <expression>${'$'}{jakiri.ignoreProfiles}</expression>
        </parameter>
        <parameter>
          <name>only</name>
          <type>java.util.List</type>
          <required>false</required>
          <editable>true</editable>
          <description>Rules to run.</description>
          <expression>${'$'}{jakiri.only}</expression>
        </parameter>
        <parameter>
          <name>ignore</name>
          <type>java.util.List</type>
          <required>false</required>
          <editable>true</editable>
          <description>Rules to skip.</description>
          <expression>${'$'}{jakiri.ignore}</expression>
        </parameter>
        <parameter>
          <name>exclude</name>
          <type>java.util.List</type>
          <required>false</required>
          <editable>true</editable>
          <description>Reactor modules to exclude by :path, path, or artifactId.</description>
          <expression>${'$'}{jakiri.exclude}</expression>
        </parameter>
        <parameter>
          <name>baseline</name>
          <type>java.lang.String</type>
          <required>false</required>
          <editable>true</editable>
          <description>Path to a jakiri baseline file.</description>
          <expression>${'$'}{jakiri.baseline}</expression>
        </parameter>
        <parameter>
          <name>timings</name>
          <type>boolean</type>
          <required>false</required>
          <editable>true</editable>
          <description>Print per-phase timing breakdown to stderr.</description>
          <expression>${'$'}{jakiri.timings}</expression>
          <defaultValue>false</defaultValue>
        </parameter>
        <parameter>
          <name>skip</name>
          <type>boolean</type>
          <required>false</required>
          <editable>true</editable>
          <description>Skip jakiri execution.</description>
          <expression>${'$'}{jakiri.skip}</expression>
          <defaultValue>false</defaultValue>
        </parameter>
        """.trimIndent()

        metaMaven.resolve("plugin.xml").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <plugin xmlns="http://maven.apache.org/PLUGIN/2.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:location="http://maven.apache.org/PLUGIN/2.0.0 https://maven.apache.org/xsd/plugin-2.0.0.xsd">
              <name>jakiri Maven 4 Plugin</name>
              <description>Whole-program deterministic Java linter against AI slop for Maven 4 builds.</description>
              <groupId>$pluginGroup</groupId>
              <artifactId>jakiri-maven4-plugin</artifactId>
              <version>$pluginVersion</version>
              <goalPrefix>jakiri</goalPrefix>
              <isolatedRealm>false</isolatedRealm>
              <inheritedByDefault>true</inheritedByDefault>
              <requiredJavaVersion>21</requiredJavaVersion>
              <requiredMavenVersion>4.0.0-rc-7</requiredMavenVersion>
              <mojos>
                <mojo>
                  <goal>check</goal>
                  <description>Analyze the Maven 4 reactor with jakiri and fail the build on findings.</description>
                  <directInvocationOnly>false</directInvocationOnly>
                  <projectRequired>true</projectRequired>
                  <aggregator>true</aggregator>
                  <onlineRequired>false</onlineRequired>
                  <inheritedByDefault>true</inheritedByDefault>
                  <phase>verify</phase>
                  <implementation>io.pfaulabs.jakiri.maven4.JakiriCheckMojo</implementation>
                  <language>java</language>
                  <parameters>
                    ${commonParams()}
                    <parameter>
                      <name>format</name>
                      <type>java.lang.String</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Output format: text, json, or sarif.</description>
                      <expression>${'$'}{jakiri.format}</expression>
                      <defaultValue>text</defaultValue>
                    </parameter>
                    <parameter>
                      <name>output</name>
                      <type>java.lang.String</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Write report to a file instead of stdout.</description>
                      <expression>${'$'}{jakiri.output}</expression>
                    </parameter>
                    <parameter>
                      <name>writeBaseline</name>
                      <type>java.lang.String</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Write current findings to a baseline file.</description>
                      <expression>${'$'}{jakiri.writeBaseline}</expression>
                    </parameter>
                    <parameter>
                      <name>failOnFindings</name>
                      <type>boolean</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Fail the Maven build when warning or error findings are reported.</description>
                      <expression>${'$'}{jakiri.failOnFindings}</expression>
                      <defaultValue>true</defaultValue>
                    </parameter>
                  </parameters>
                </mojo>
                <mojo>
                  <goal>fix</goal>
                  <description>Apply verified mechanical jakiri fixes across the Maven 4 reactor.</description>
                  <directInvocationOnly>false</directInvocationOnly>
                  <projectRequired>true</projectRequired>
                  <aggregator>true</aggregator>
                  <onlineRequired>false</onlineRequired>
                  <inheritedByDefault>true</inheritedByDefault>
                  <implementation>io.pfaulabs.jakiri.maven4.JakiriFixMojo</implementation>
                  <language>java</language>
                  <parameters>
                    ${commonParams()}
                    <parameter>
                      <name>preview</name>
                      <type>boolean</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Preview fixes without modifying source files.</description>
                      <expression>${'$'}{jakiri.preview}</expression>
                      <defaultValue>false</defaultValue>
                    </parameter>
                    <parameter>
                      <name>allowDirty</name>
                      <type>boolean</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Allow running fixes on a dirty git worktree.</description>
                      <expression>${'$'}{jakiri.allowDirty}</expression>
                      <defaultValue>false</defaultValue>
                    </parameter>
                  </parameters>
                </mojo>
                <mojo>
                  <goal>baseline</goal>
                  <description>Record current jakiri findings into a baseline file.</description>
                  <directInvocationOnly>false</directInvocationOnly>
                  <projectRequired>true</projectRequired>
                  <aggregator>true</aggregator>
                  <onlineRequired>false</onlineRequired>
                  <inheritedByDefault>true</inheritedByDefault>
                  <implementation>io.pfaulabs.jakiri.maven4.JakiriBaselineMojo</implementation>
                  <language>java</language>
                  <parameters>
                    ${commonParams()}
                    <parameter>
                      <name>writeBaseline</name>
                      <type>java.lang.String</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Output path for the baseline file (default: jakiri-baseline.json).</description>
                      <expression>${'$'}{jakiri.writeBaseline}</expression>
                      <defaultValue>jakiri-baseline.json</defaultValue>
                    </parameter>
                  </parameters>
                </mojo>
              </mojos>
            </plugin>
            """.trimIndent().trimStart() + "\n"
        )
    }
}

sourceSets.named("main") {
    java.srcDir(generateMaven4Factories)
    resources.srcDir(generateMaven4Descriptor)
}

mavenPublishing {
    coordinates(group.toString(), "jakiri-maven4-plugin", version.toString())
    pom {
        name.set("jakiri Maven 4 Plugin")
        description.set("Whole-program deterministic Java linter against AI slop for Maven 4 builds.")
    }
}
