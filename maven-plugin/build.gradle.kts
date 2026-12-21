plugins {
    id("jakiri.maven-plugin-conventions")
}

dependencies {
    compileOnly(libs.maven3.plugin.api)
    compileOnly(libs.maven3.core)
    compileOnly(libs.maven3.plugin.annotations)

    testImplementation(libs.maven3.plugin.api)
    testImplementation(libs.maven3.core)
}

val generateMaven3Descriptor = tasks.register("generateMaven3Descriptor") {
    val pluginVersion = project.version.toString()
    val pluginGroup = project.group.toString()
    val outDir = layout.buildDirectory.dir("generated-resources/maven-descriptor")
    inputs.property("pluginVersion", pluginVersion)
    inputs.property("pluginGroup", pluginGroup)
    outputs.dir(outDir)
    doLast {
        val base = outDir.get().asFile
        val metaMaven = base.resolve("META-INF/maven")
        val pomDir = metaMaven.resolve("$pluginGroup/jakiri-maven-plugin")
        pomDir.mkdirs()

        pomDir.resolve("pom.properties").writeText(
            """
            groupId=$pluginGroup
            artifactId=jakiri-maven-plugin
            version=$pluginVersion
            """.trimIndent().trimStart() + "\n"
        )

        fun commonParams(): String = """
        <parameter>
          <name>session</name>
          <type>org.apache.maven.execution.MavenSession</type>
          <required>true</required>
          <editable>false</editable>
          <description>Current Maven session.</description>
        </parameter>
        <parameter>
          <name>profile</name>
          <type>java.lang.String</type>
          <required>false</required>
          <editable>true</editable>
          <description>Rule profile: slop, architecture, lombok, experimental, or all.</description>
        </parameter>
        <parameter>
          <name>ignoreProfiles</name>
          <type>java.util.List</type>
          <required>false</required>
          <editable>true</editable>
          <description>Rule profiles to skip.</description>
        </parameter>
        <parameter>
          <name>only</name>
          <type>java.util.List</type>
          <required>false</required>
          <editable>true</editable>
          <description>Rules to run.</description>
        </parameter>
        <parameter>
          <name>ignore</name>
          <type>java.util.List</type>
          <required>false</required>
          <editable>true</editable>
          <description>Rules to skip.</description>
        </parameter>
        <parameter>
          <name>exclude</name>
          <type>java.util.List</type>
          <required>false</required>
          <editable>true</editable>
          <description>Reactor modules to exclude by :path, path, or artifactId.</description>
        </parameter>
        <parameter>
          <name>baseline</name>
          <type>java.lang.String</type>
          <required>false</required>
          <editable>true</editable>
          <description>Path to a jakiri baseline file.</description>
        </parameter>
        <parameter>
          <name>timings</name>
          <type>boolean</type>
          <required>false</required>
          <editable>true</editable>
          <description>Print per-phase timing breakdown to stderr.</description>
        </parameter>
        <parameter>
          <name>skip</name>
          <type>boolean</type>
          <required>false</required>
          <editable>true</editable>
          <description>Skip jakiri execution.</description>
        </parameter>
        """.trimIndent()

        fun commonConfig(): String = """
        <session implementation="org.apache.maven.execution.MavenSession" default-value="${'$'}{session}"/>
        <profile implementation="java.lang.String">${'$'}{jakiri.profile}</profile>
        <ignoreProfiles implementation="java.util.List">${'$'}{jakiri.ignoreProfiles}</ignoreProfiles>
        <only implementation="java.util.List">${'$'}{jakiri.only}</only>
        <ignore implementation="java.util.List">${'$'}{jakiri.ignore}</ignore>
        <exclude implementation="java.util.List">${'$'}{jakiri.exclude}</exclude>
        <baseline implementation="java.lang.String">${'$'}{jakiri.baseline}</baseline>
        <timings implementation="boolean" default-value="false">${'$'}{jakiri.timings}</timings>
        <skip implementation="boolean" default-value="false">${'$'}{jakiri.skip}</skip>
        """.trimIndent()

        fun requirements(): String = """
      <requirements>
        <requirement>
          <role>org.apache.maven.project.ProjectDependenciesResolver</role>
          <field-name>dependenciesResolver</field-name>
        </requirement>
        <requirement>
          <role>org.eclipse.aether.RepositorySystem</role>
          <field-name>repositorySystem</field-name>
        </requirement>
      </requirements>
        """.trimIndent()

        metaMaven.resolve("plugin.xml").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <plugin>
              <name>jakiri Maven 3 Plugin</name>
              <description>Whole-program deterministic Java linter against AI slop for Maven 3 builds.</description>
              <groupId>$pluginGroup</groupId>
              <artifactId>jakiri-maven-plugin</artifactId>
              <version>$pluginVersion</version>
              <goalPrefix>jakiri</goalPrefix>
              <isolatedRealm>false</isolatedRealm>
              <inheritedByDefault>true</inheritedByDefault>
              <requiredJavaVersion>21</requiredJavaVersion>
              <requiredMavenVersion>3.9.0</requiredMavenVersion>
              <mojos>
                <mojo>
                  <goal>check</goal>
                  <description>Analyze the Maven reactor with jakiri and fail the build on findings.</description>
                  <requiresDirectInvocation>false</requiresDirectInvocation>
                  <requiresProject>true</requiresProject>
                  <requiresReports>false</requiresReports>
                  <aggregator>true</aggregator>
                  <requiresOnline>false</requiresOnline>
                  <inheritedByDefault>true</inheritedByDefault>
                  <phase>verify</phase>
                  <implementation>io.pfaulabs.jakiri.maven3.JakiriCheckMojo</implementation>
                  <language>java</language>
                  <instantiationStrategy>per-lookup</instantiationStrategy>
                  <executionStrategy>once-per-session</executionStrategy>
                  <threadSafe>true</threadSafe>
                  <parameters>
                    ${commonParams()}
                    <parameter>
                      <name>format</name>
                      <type>java.lang.String</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Output format: text, json, or sarif.</description>
                    </parameter>
                    <parameter>
                      <name>output</name>
                      <type>java.lang.String</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Write report to a file instead of stdout.</description>
                    </parameter>
                    <parameter>
                      <name>writeBaseline</name>
                      <type>java.lang.String</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Write current findings to a baseline file.</description>
                    </parameter>
                    <parameter>
                      <name>failOnFindings</name>
                      <type>boolean</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Fail the Maven build when warning or error findings are reported.</description>
                    </parameter>
                  </parameters>
                  <configuration>
                    ${commonConfig()}
                    <format implementation="java.lang.String" default-value="text">${'$'}{jakiri.format}</format>
                    <output implementation="java.lang.String">${'$'}{jakiri.output}</output>
                    <writeBaseline implementation="java.lang.String">${'$'}{jakiri.writeBaseline}</writeBaseline>
                    <failOnFindings implementation="boolean" default-value="true">${'$'}{jakiri.failOnFindings}</failOnFindings>
                  </configuration>
                  ${requirements()}
                </mojo>
                <mojo>
                  <goal>fix</goal>
                  <description>Apply verified mechanical jakiri fixes across the Maven reactor.</description>
                  <requiresDirectInvocation>false</requiresDirectInvocation>
                  <requiresProject>true</requiresProject>
                  <requiresReports>false</requiresReports>
                  <aggregator>true</aggregator>
                  <requiresOnline>false</requiresOnline>
                  <inheritedByDefault>true</inheritedByDefault>
                  <implementation>io.pfaulabs.jakiri.maven3.JakiriFixMojo</implementation>
                  <language>java</language>
                  <instantiationStrategy>per-lookup</instantiationStrategy>
                  <executionStrategy>once-per-session</executionStrategy>
                  <threadSafe>true</threadSafe>
                  <parameters>
                    ${commonParams()}
                    <parameter>
                      <name>preview</name>
                      <type>boolean</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Preview fixes without modifying source files.</description>
                    </parameter>
                    <parameter>
                      <name>allowDirty</name>
                      <type>boolean</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Allow running fixes on a dirty git worktree.</description>
                    </parameter>
                  </parameters>
                  <configuration>
                    ${commonConfig()}
                    <preview implementation="boolean" default-value="false">${'$'}{jakiri.preview}</preview>
                    <allowDirty implementation="boolean" default-value="false">${'$'}{jakiri.allowDirty}</allowDirty>
                  </configuration>
                  ${requirements()}
                </mojo>
                <mojo>
                  <goal>baseline</goal>
                  <description>Record current jakiri findings into a baseline file.</description>
                  <requiresDirectInvocation>false</requiresDirectInvocation>
                  <requiresProject>true</requiresProject>
                  <requiresReports>false</requiresReports>
                  <aggregator>true</aggregator>
                  <requiresOnline>false</requiresOnline>
                  <inheritedByDefault>true</inheritedByDefault>
                  <implementation>io.pfaulabs.jakiri.maven3.JakiriBaselineMojo</implementation>
                  <language>java</language>
                  <instantiationStrategy>per-lookup</instantiationStrategy>
                  <executionStrategy>once-per-session</executionStrategy>
                  <threadSafe>true</threadSafe>
                  <parameters>
                    ${commonParams()}
                    <parameter>
                      <name>writeBaseline</name>
                      <type>java.lang.String</type>
                      <required>false</required>
                      <editable>true</editable>
                      <description>Output path for the baseline file (default: jakiri-baseline.json).</description>
                    </parameter>
                  </parameters>
                  <configuration>
                    ${commonConfig()}
                    <writeBaseline implementation="java.lang.String" default-value="jakiri-baseline.json">${'$'}{jakiri.writeBaseline}</writeBaseline>
                  </configuration>
                  ${requirements()}
                </mojo>
              </mojos>
            </plugin>
            """.trimIndent().trimStart() + "\n"
        )
    }
}

sourceSets.named("main") {
    resources.srcDir(generateMaven3Descriptor)
}

mavenPublishing {
    coordinates(group.toString(), "jakiri-maven-plugin", version.toString())
    pom {
        name.set("jakiri Maven 3 Plugin")
        description.set("Whole-program deterministic Java linter against AI slop for Maven 3 builds.")
    }
}
