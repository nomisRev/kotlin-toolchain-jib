package io.ktor.toolchain.jib

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * CI overrides transport (0022): JIB_OVERRIDES parsing, validation, resolution,
 * execution avoidance, report provenance, and JVM flag reporting.
 */
class OverridesTest : TempDirTest() {

    private fun values(
        from: BaseImageSettings = baseImage(),
        to: TargetImageSettings = targetImage(),
        application: ApplicationSettings = applicationSettings(),
        container: ContainerSettings = containerSettings(),
        extraDirectories: ExtraDirectoriesSettings = extraDirectoriesSettings(),
        allowInsecureRegistries: Boolean = false,
    ) = JibSettingsValues(from, to, application, container, extraDirectories, filesSettings(), outputPaths(), allowInsecureRegistries)

    private fun JibSettingsValues.build(
        moduleJdkVersion: Int = 25,
        moduleJavaRelease: Int? = null,
        moduleVersion: String? = null,
        overrides: JibOverrides? = null,
    ) = toBuild(
        runtimeClasspath = object : org.jetbrains.amper.plugins.Classpath {
            override val dependencies = emptyList<org.jetbrains.amper.plugins.Dependency>()
            override val resolvedFiles = listOf(tmp.resolve("app.jar"))
        },
        jar = object : org.jetbrains.amper.plugins.CompilationArtifact {
            override val from = object : org.jetbrains.amper.plugins.Dependency.Local { override val modulePath = tmp }
            override val kind = org.jetbrains.amper.plugins.CompilationArtifact.Kind.Jar
            override val artifact = tmp.resolve("app.jar")
        },
        classes = object : org.jetbrains.amper.plugins.CompilationArtifact {
            override val from = object : org.jetbrains.amper.plugins.Dependency.Local { override val modulePath = tmp }
            override val kind = org.jetbrains.amper.plugins.CompilationArtifact.Kind.Classes
            override val artifact = tmp.resolve("classes")
        },
        resources = object : org.jetbrains.amper.plugins.ModuleSources {
            override val from = object : org.jetbrains.amper.plugins.Dependency.Local { override val modulePath = tmp }
            override val sourceDirectories = emptyList<java.nio.file.Path>()
        },
        defaultExtraDirectory = tmp.resolve("jib").toString(),
        moduleName = "auth-demo",
        moduleVersion = moduleVersion,
        moduleJdkVersion = moduleJdkVersion,
        moduleJavaRelease = moduleJavaRelease,
        outputDir = tmp.resolve("out"),
        overrides = overrides,
    )

    // --- Parser & Validation Tests ---

    @Test
    fun `parseJibOverrides returns null when absent`() {
        assertNull(parseJibOverrides { null })
    }

    @Test
    fun `parseJibOverrides fails when present but blank`() {
        val err1 = assertFailsWith<IllegalArgumentException> { parseJibOverrides { "" } }
        assertContains(err1.message!!, "blank")

        val err2 = assertFailsWith<IllegalArgumentException> { parseJibOverrides { "   \n\t  " } }
        assertContains(err2.message!!, "blank")
    }

    @Test
    fun `parseJibOverrides fails on invalid JSON or non-object root`() {
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("{invalid") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("[]") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("\"string\"") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("123") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("true") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("null") }
    }

    @Test
    fun `parseJibOverrides rejects null values at any level`() {
        val err1 = assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"to": null}""") }
        assertContains(err1.message!!, "Null values are not allowed")

        val err2 = assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"to": {"image": null}}""") }
        assertContains(err2.message!!, "Null values are not allowed")

        val err3 = assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"to": {"tags": [null]}}""") }
        assertContains(err3.message!!, "Null values are not allowed")
    }

    @Test
    fun `parseJibOverrides rejects unknown or unsupported fields`() {
        val err1 = assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"unknown": 1}""") }
        assertContains(err1.message!!, "Unknown or unsupported field in JIB_OVERRIDES: 'unknown'")

        val err2 = assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"to": {"auth": {}}}""") }
        assertContains(err2.message!!, "Unknown or unsupported field in JIB_OVERRIDES: 'to.auth'")

        val err3 = assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"from": {"credHelper": "helper"}}""") }
        assertContains(err3.message!!, "Unknown or unsupported field in JIB_OVERRIDES: 'from.credHelper'")

        val err4 = assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"application": {"mainClass": "foo"}}""") }
        assertContains(err4.message!!, "Unknown or unsupported field in JIB_OVERRIDES: 'application.mainClass'")

        val err5 = assertFailsWith<IllegalArgumentException> {
            parseJibOverridesJson("""{"from": {"platforms": [{"os": "linux", "arch": "amd64"}]}}""")
        }
        assertContains(err5.message!!, "Unknown or unsupported field in JIB_OVERRIDES platform: 'from.platforms.arch'")
    }

    @Test
    fun `parseJibOverrides rejects malformed types and blank strings`() {
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"to": "string"}""") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"to": {"image": ""}}""") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"to": {"image": "  "}}""") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"to": {"image": 123}}""") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"to": {"tags": "latest"}}""") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"to": {"tags": [""]}}""") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"from": {"javaVersion": "21"}}""") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"from": {"javaVersion": -1}}""") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"allowInsecureRegistries": "true"}""") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"allowInsecureRegistries": 1}""") }
        assertFailsWith<IllegalArgumentException> { parseJibOverridesJson("""{"application": {"jvmFlags": "-Xmx512m"}}""") }
    }

    @Test
    fun `parseJibOverrides rejects target image with digest`() {
        val err = assertFailsWith<IllegalArgumentException> {
            parseJibOverridesJson("""{"to": {"image": "repo/app@sha256:12345678901234567890123456789012"}}""")
        }
        assertContains(err.message!!, "has a digest")
    }

    // --- Resolution & Merging Semantics ---

    @Test
    fun `overrides replace configured fields and preserve spaces and commas in JVM flags`() {
        val json = """
            {
              "to": {
                "image": "registry.example.com/team/service:sha-123",
                "tags": ["pr-42", "v1.2,build.3"]
              },
              "from": {
                "image": "custom-base:latest",
                "platforms": [{"os": "linux", "architecture": "arm64"}]
              },
              "allowInsecureRegistries": true,
              "application": {
                "jvmFlags": ["-Xmx512m", "-Dmessage=hello world, welcome!"]
              }
            }
        """.trimIndent()

        val parsed = parseJibOverridesJson(json)
        assertNotNull(parsed)

        val build = values(
            to = targetImage(image = "docker.io/original/app:1.0.0", tags = listOf("old-tag")),
            from = baseImage(image = "old-base:latest"),
            application = applicationSettings(jvmFlags = listOf("-Xmx256m")),
            allowInsecureRegistries = false,
        ).build(overrides = parsed)

        assertEquals("registry.example.com/team/service:sha-123", build.to.reference)
        assertEquals(listOf("pr-42", "v1.2,build.3"), build.tags)
        assertEquals("custom-base:latest", build.from.reference)
        assertEquals(listOf(JibPlatform("linux", "arm64")), build.platforms)
        assertTrue(build.allowInsecureRegistries)
        assertEquals(listOf("-Xmx512m", "-Dmessage=hello world, welcome!"), build.application.jvmFlags)
        assertEquals("from JIB_OVERRIDES, tags from JIB_OVERRIDES", build.toOrigin)
        assertEquals("from JIB_OVERRIDES", build.fromOrigin)
        assertEquals("from JIB_OVERRIDES", build.platformsOrigin)
    }

    @Test
    fun `empty lists clear tags and jvmFlags and reset platforms to default`() {
        val json = """
            {
              "to": {"tags": []},
              "from": {"platforms": []},
              "application": {"jvmFlags": []}
            }
        """.trimIndent()

        val parsed = parseJibOverridesJson(json)
        val build = values(
            to = targetImage(image = "docker.io/team/app:1.0.0", tags = listOf("v1", "v2")),
            from = baseImage(platforms = listOf(platformSetting("linux", "arm64"))),
            application = applicationSettings(jvmFlags = listOf("-Xmx1g")),
        ).build(overrides = parsed)

        assertEquals(emptyList(), build.tags)
        assertEquals(listOf(JibPlatform("linux", "amd64")), build.platforms)
        assertEquals(emptyList(), build.application.jvmFlags)
        assertEquals("tags from JIB_OVERRIDES", build.toOrigin)
        assertEquals("from JIB_OVERRIDES", build.platformsOrigin)
    }

    @Test
    fun `overrides deduplicate platforms and reject blank platform fields`() {
        val parsed = parseJibOverridesJson("""
            {
              "from": {
                "platforms": [
                  {"os": "linux", "architecture": "arm64"},
                  {"os": "linux", "architecture": "arm64"}
                ]
              }
            }
        """.trimIndent())
        val build = values().build(overrides = parsed)
        assertEquals(listOf(JibPlatform("linux", "arm64")), build.platforms)

        val errBlankOs = assertFailsWith<IllegalArgumentException> {
            parseJibOverridesJson("""{"from": {"platforms": [{"os": "  "}]}}""")
        }
        assertContains(errBlankOs.message!!, "cannot be blank")

        val errBlankArch = assertFailsWith<IllegalArgumentException> {
            parseJibOverridesJson("""{"from": {"platforms": [{"architecture": ""}]}}""")
        }
        assertContains(errBlankArch.message!!, "cannot be blank")
    }

    private val auth = object : AuthSettings {
        override val username = "ci"
        override val passwordFromHost = "REGISTRY_TOKEN"
    }

    @Test
    fun `a target override cannot redirect push credentials to another registry`() {
        val settings = values(to = targetImage("ghcr.io/team/app", auth = auth))
        val error = assertFailsWith<IllegalArgumentException> {
            settings.build(overrides = JibOverrides(toImage = "registry.example.com/team/app"))
        }
        assertContains(error.message!!, "to.image")
        assertContains(error.message!!, "ghcr.io")
        assertContains(error.message!!, "registry.example.com")
        assertFalse("REGISTRY_TOKEN" in error.message!!)
    }

    @Test
    fun `a base override cannot redirect pull credentials to another port`() {
        val settings = values(from = baseImage("localhost:5000/base", auth = auth))
        val error = assertFailsWith<IllegalArgumentException> {
            settings.build(overrides = JibOverrides(fromImage = "localhost:5001/base"))
        }
        assertContains(error.message!!, "from.image")
    }

    @Test
    fun `a target with only a helper uses the default registry as its boundary`() {
        val helper = object : CredHelperSettings {
            override val helper = "desktop"
        }
        val settings = values(to = targetImage(credHelper = helper))
        assertFailsWith<IllegalArgumentException> {
            settings.build(overrides = JibOverrides(toImage = "ghcr.io/team/app"))
        }
        val hub = settings.build(overrides = JibOverrides(toImage = "docker.io/team/app"))
        assertEquals("desktop", hub.to.credentials.credHelper)
    }

    @Test
    fun `same registry overrides retain credentials across repositories and Docker Hub aliases`() {
        val settings = values(from = baseImage(auth = auth), to = targetImage("ghcr.io/team/app", auth = auth))
        val build = settings.build(overrides = JibOverrides(
            fromImage = "docker.io/library/eclipse-temurin:25-jre",
            toImage = "ghcr.io/team/other:ci",
        ))
        assertEquals("REGISTRY_TOKEN", build.from.credentials.passwordFromHost)
        assertEquals("REGISTRY_TOKEN", build.to.credentials.passwordFromHost)
    }

    @Test
    fun `untagged to image override receives module version or latest default`() {
        val parsed = parseJibOverridesJson("""{"to": {"image": "registry.example.com/team/service"}}""")

        val buildWithVersion = values().build(moduleVersion = "2.0.0", overrides = parsed)
        assertEquals("registry.example.com/team/service:2.0.0", buildWithVersion.to.reference)
        assertEquals("name from JIB_OVERRIDES, tag from settings.publishing.version", buildWithVersion.toOrigin)

        val buildWithoutVersion = values().build(moduleVersion = null, overrides = parsed)
        assertEquals("registry.example.com/team/service:latest", buildWithoutVersion.to.reference)
        assertEquals("name from JIB_OVERRIDES, latest: no settings.publishing.version", buildWithoutVersion.toOrigin)
    }

    @Test
    fun `override alone satisfies publishImage push target requirement`() {
        val parsed = parseJibOverridesJson("""{"to": {"image": "registry.example.com/team/service:1.0.0"}}""")
        // module.yaml has to.image == null
        val build = values(to = targetImage(image = null)).build(overrides = parsed)

        assertEquals("registry.example.com/team/service:1.0.0", build.to.reference)
        assertEquals("registry.example.com/team/service:1.0.0", build.resolvedExplicitToImage)
        // requirePushTarget should succeed without throwing
        requirePushTarget(build.resolvedExplicitToImage, "auth-demo", "to.image")
    }

    @Test
    fun `from javaVersion override selects base image and validates compatibility`() {
        val parsed = parseJibOverridesJson("""{"from": {"javaVersion": 21}}""")
        val build = values().build(moduleJdkVersion = 21, overrides = parsed)

        assertEquals("eclipse-temurin:21-jre", build.from.reference)
        assertEquals("from JIB_OVERRIDES", build.fromOrigin)

        // Incompatible Java version fails
        val incompatible = parseJibOverridesJson("""{"from": {"javaVersion": 17}}""")
        val err = assertFailsWith<IllegalArgumentException> {
            values().build(moduleJdkVersion = 21, overrides = incompatible)
        }
        assertContains(err.message!!, "You're trying to build an image with Java 17 while the module targets Java 21")
    }

    // --- Redaction & Reporting Tests ---

    @Test
    fun `imageConfig shows JVM flags and keeps environment values and raw overrides private`() {
        val rawJson = """
            {
              "to": {
                "image": "docker.io/myteam/secret-app:1.2.3",
                "tags": ["ci-branch-42"]
              },
              "application": {
                "jvmFlags": ["-Xmx512m", "-Dmessage=hello world"]
              }
            }
        """.trimIndent()
        val parsed = parseJibOverridesJson(rawJson)

        val build = jibBuild(
            application = JibApplicationConfig(
                mainClass = "app.MainKt",
                jvmFlags = requireNotNull(parsed.applicationJvmFlags),
            ),
            container = JibContainerConfig(
                environment = mapOf("PASSWORD" to "hidden-val"),
            ),
        ).copy(
            to = JibImage("docker.io/myteam/secret-app:1.2.3", RegistryCredentials(username = "ci_user", passwordFromHost = "SECRET_TOKEN")),
            tags = listOf("ci-branch-42"),
            toOrigin = "from JIB_OVERRIDES, tags from JIB_OVERRIDES",
            jvmFlagsOrigin = "JIB_OVERRIDES",
        )

        val config = build.describeConfig()

        // Shows provenance and structure
        assertContains(config, "docker.io/myteam/secret-app:1.2.3 +ci-branch-42  (from JIB_OVERRIDES, tags from JIB_OVERRIDES)")
        assertContains(config, "Entrypoint java -Xmx512m -Dmessage=hello world -cp @/app/jib-classpath-file app.MainKt")
        assertContains(config, "JVM flags  configured in JIB_OVERRIDES")
        assertContains(config, "PASSWORD  (names only)")
        assertContains(config, "username 'ci_user', token from host variable \$SECRET_TOKEN")

        assertFalse("hidden-val" in config)
        assertFalse(rawJson in config)
    }

    // --- End-to-End Tar Build Invalidation Tests ---

    @Test
    fun `changing overrides between consecutive tar builds updates image tar without stale state`() {
        val jarFile = jar("module/app.jar", mainClass = "app.MainKt")
        val classesDir = tmp.resolve("classes").also { Files.createDirectories(it) }

        // First build: image reference v1
        val overrides1 = parseJibOverridesJson("""{"to": {"image": "test/image:v1"}}""")
        val build1 = values(to = targetImage(image = "test/image:default")).build(overrides = overrides1).copy(
            module = ModuleOutputs(listOf(jarFile), jarFile, classesDir, emptyList()),
            from = JibImage("scratch"),
        )
        val tar1 = tmp.resolve("out/image1.tar")
        build1.containerize(JibTarget.Tar(tar1))
        val imageTar1 = ImageTar.read(tar1)
        assertContains(imageTar1.manifest, "\"test/image:v1\"")
        assertContains(Files.readString(build1.outputPaths.imageJson), "\"test/image:v1\"")

        // Second build: image reference v2
        val overrides2 = parseJibOverridesJson("""{"to": {"image": "test/image:v2"}}""")
        val build2 = values(to = targetImage(image = "test/image:default")).build(overrides = overrides2).copy(
            module = ModuleOutputs(listOf(jarFile), jarFile, classesDir, emptyList()),
            from = JibImage("scratch"),
            outputPaths = OutputPaths(tmp.resolve("out2")),
        )
        val tar2 = tmp.resolve("out/image2.tar")
        build2.containerize(JibTarget.Tar(tar2))
        val imageTar2 = ImageTar.read(tar2)
        assertContains(imageTar2.manifest, "\"test/image:v2\"")
        assertContains(Files.readString(build2.outputPaths.imageJson), "\"test/image:v2\"")

        // Third build: no overrides (revert to default)
        val build3 = values(to = targetImage(image = "test/image:default")).build(overrides = null).copy(
            module = ModuleOutputs(listOf(jarFile), jarFile, classesDir, emptyList()),
            from = JibImage("scratch"),
            outputPaths = OutputPaths(tmp.resolve("out3")),
        )
        val tar3 = tmp.resolve("out/image3.tar")
        build3.containerize(JibTarget.Tar(tar3))
        val imageTar3 = ImageTar.read(tar3)
        assertContains(imageTar3.manifest, "\"test/image:default\"")
        assertContains(Files.readString(build3.outputPaths.imageJson), "\"test/image:default\"")
    }

    // --- Delivery through Environment Test ---

    @Test
    fun `environment delivery through parseJibOverrides`() {
        val env = mapOf("JIB_OVERRIDES" to """{"to": {"tags": ["env-tag"]}}""")
        val parsed = parseJibOverrides { env[it] }
        assertNotNull(parsed)
        assertEquals(listOf("env-tag"), parsed.toTags)
    }
}

private fun baseImage(
    image: String? = null,
    platforms: List<PlatformSettings> = emptyList(),
    auth: AuthSettings? = null,
) = object : BaseImageSettings {
    override val image = image
    override val javaVersion: Int? = null
    override val auth = auth
    override val credHelper: CredHelperSettings? = null
    override val platforms = platforms
}

private fun targetImage(
    image: String? = null,
    tags: List<String> = emptyList(),
    auth: AuthSettings? = null,
    credHelper: CredHelperSettings? = null,
) = object : TargetImageSettings {
    override val image = image
    override val tags = tags
    override val auth = auth
    override val credHelper = credHelper
}

private fun applicationSettings(
    layout: ApplicationLayoutSetting = ApplicationLayoutSetting.Jvm,
    mode: ApplicationModeSetting = ApplicationModeSetting.Exploded,
    root: String = "/app",
    mainClass: String? = null,
    jvmFlags: List<String> = emptyList(),
    extraClasspath: List<String> = emptyList(),
) = object : ApplicationSettings {
    override val layout = layout
    override val mode = mode
    override val root = root
    override val mainClass = mainClass
    override val jvmFlags = jvmFlags
    override val extraClasspath = extraClasspath
}

private fun containerSettings() = object : ContainerSettings {
    override val args: List<String>? = null
    override val entrypoint: EntrypointSettings? = null
    override val environment: Map<String, String> = emptyMap()
    override val ports: List<String> = emptyList()
    override val volumes: List<String> = emptyList()
    override val labels: Map<String, String> = emptyMap()
    override val user: String? = null
    override val workingDirectory: String? = null
    override val format: ImageFormatSetting = ImageFormatSetting.Docker
    override val creationTime: String = "EPOCH"
}

private fun extraDirectoriesSettings(paths: List<ExtraDirectorySettings>? = null) = object : ExtraDirectoriesSettings {
    override val paths = paths
}

private fun filesSettings() = object : FilesSettings {}

private fun outputPaths() = object : OutputPathsSettings {
    override val digest: java.nio.file.Path? = null
    override val imageId: java.nio.file.Path? = null
    override val imageJson: java.nio.file.Path? = null
    override val tar: java.nio.file.Path? = null
}

private fun platformSetting(os: String = "linux", architecture: String = "amd64") = object : PlatformSettings {
    override val os = os
    override val architecture = architecture
}
