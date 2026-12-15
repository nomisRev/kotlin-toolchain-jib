package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.ImageFormat
import org.jetbrains.amper.plugins.Classpath
import org.jetbrains.amper.plugins.CompilationArtifact
import org.jetbrains.amper.plugins.Dependency
import org.jetbrains.amper.plugins.ModuleSources
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The `jib` settings mapping onto [JibBuild]: defaults, credentials (0005) and the target Java version (0016). */
class JibSettingsTest : TempDirTest() {
    private val self = object : Dependency.Local {
        override val modulePath: Path = tmp
    }
    private val runtimeClasspath = object : Classpath {
        override val dependencies = emptyList<Dependency>()
        override val resolvedFiles = listOf(tmp.resolve("app.jar"))
    }
    private val jar = artifact(tmp.resolve("app.jar"), CompilationArtifact.Kind.Jar)
    private val classes = artifact(tmp.resolve("classes"), CompilationArtifact.Kind.Classes)
    private val resources = object : ModuleSources {
        override val from = self
        override val sourceDirectories = emptyList<Path>()
    }

    private fun artifact(path: Path, kind: CompilationArtifact.Kind) = object : CompilationArtifact {
        override val from = self
        override val kind = kind
        override val artifact = path
    }

    private fun values(
        from: BaseImageSettings = baseImage(),
        to: TargetImageSettings = targetImage(),
        application: ApplicationSettings = applicationSettings(),
        container: ContainerSettings = containerSettings(),
        extraDirectories: ExtraDirectoriesSettings = extraDirectoriesSettings(),
        files: FilesSettings = filesSettings(),
    ) = JibSettingsValues(from, to, application, container, extraDirectories, files, outputPaths(), allowInsecureRegistries = false)

    private fun JibSettingsValues.build(moduleJdkVersion: Int = 25, moduleJavaRelease: Int? = null, moduleVersion: String? = null) =
        toBuild(runtimeClasspath, jar, classes, resources, tmp.resolve("jib").toString(), "auth-demo", moduleVersion, moduleJdkVersion, moduleJavaRelease, tmp.resolve("out"))

    @Test
    fun `defaults follow the module`() {
        val build = values().build(moduleJdkVersion = 25)

        assertEquals("eclipse-temurin:25-jre", build.from.reference)
        assertEquals("auth-demo:latest", build.to.reference)
        assertEquals(25, build.targetJavaVersion)
        assertEquals(tmp.resolve("out/jib-image.digest"), build.outputPaths.digest)
        assertEquals(ImageFormat.Docker, build.container.format)
        assertEquals(ApplicationModeSetting.Exploded, build.application.mode)
    }

    @Test
    fun `release sets the target Java version`() {
        assertEquals(21, values().build(moduleJdkVersion = 25, moduleJavaRelease = 21).targetJavaVersion)
    }

    @Test
    fun `auth maps to a host variable name, never a password`() {
        val auth = object : AuthSettings {
            override val username = "me"
            override val passwordFromHost = "GHCR_TOKEN"
        }
        val build = values(to = targetImage(image = "ghcr.io/me/app", auth = auth)).build()

        assertEquals("ghcr.io/me/app:latest", build.to.reference)
        assertEquals(RegistryCredentials(username = "me", passwordFromHost = "GHCR_TOKEN"), build.to.credentials)
        assertEquals(RegistryCredentials(), build.from.credentials)
    }

    @Test
    fun `the module's jib directory is the default extra directory, only when it exists`() {
        assertEquals(emptyList(), values().build().extraDirectories)

        tmp.resolve("jib").createDirectories()
        assertEquals(listOf(ExtraDirectory(tmp.resolve("jib"))), values().build().extraDirectories)
    }

    @Test
    fun `an empty paths list means no extra directories, not the default`() {
        tmp.resolve("jib").createDirectories()

        assertEquals(emptyList(), values(extraDirectories = extraDirectoriesSettings(paths = emptyList())).build().extraDirectories)
    }

    @Test
    fun `the module version tags the image unless the reference has a tag`() {
        assertEquals("auth-demo:1.0.1", values().build(moduleVersion = "1.0.1").to.reference)
        assertEquals("ghcr.io/me/app:1.0.1", values(to = targetImage(image = "ghcr.io/me/app")).build(moduleVersion = "1.0.1").to.reference)
        assertEquals("ghcr.io/me/app:rc1", values(to = targetImage(image = "ghcr.io/me/app:rc1")).build(moduleVersion = "1.0.1").to.reference)
    }

    @Test
    fun `application and container settings are passed through`() {
        val build = values(
            application = applicationSettings(mainClass = "app.Main", mode = ApplicationModeSetting.Packaged),
            container = containerSettings(entrypoint = entrypointSettings(mode = EntrypointModeSetting.Custom, command = listOf("sh"))),
            files = filesSettings(
                modificationTime = "2026-01-01T00:00:00Z",
                rules = listOf(
                    fileRuleSettings(pattern = "/app/config/**", permissions = "600", ownership = "1000:1000"),
                ),
            ),
        ).build()

        assertEquals("app.Main", build.application.mainClass)
        assertEquals(listOf("sh"), build.container.entrypoint.command)
        assertEquals(EntrypointMode.Custom, build.container.entrypoint.mode)
        assertEquals(ApplicationModeSetting.Packaged, build.application.mode)
        assertEquals("2026-01-01T00:00:00Z", build.files.modificationTime)
        assertEquals(1, build.files.rules.size)
        assertEquals("/app/config/**", build.files.rules[0].pattern)
        assertEquals("600", build.files.rules[0].permissions?.toOctalString())
        assertEquals("1000:1000", build.files.rules[0].ownership)
        assertNull(build.container.user)
    }
}

private fun baseImage(image: String? = null) = object : BaseImageSettings {
    override val image = image
    override val javaVersion: Int? = null
    override val auth: AuthSettings? = null
    override val credHelper: CredHelperSettings? = null
    override val platforms: List<PlatformSettings> = emptyList()
}

private fun targetImage(image: String? = null, auth: AuthSettings? = null) = object : TargetImageSettings {
    override val image = image
    override val tags: List<String> = emptyList()
    override val auth = auth
    override val credHelper: CredHelperSettings? = null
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

private fun containerSettings(
    args: List<String>? = null,
    entrypoint: EntrypointSettings? = null,
    user: String? = null,
    workingDirectory: String? = null,
) = object : ContainerSettings {
    override val args = args
    override val entrypoint = entrypoint
    override val environment: Map<String, String> = emptyMap()
    override val ports: List<String> = emptyList()
    override val volumes: List<String> = emptyList()
    override val labels: Map<String, String> = emptyMap()
    override val user = user
    override val workingDirectory = workingDirectory
    override val format: ImageFormatSetting = ImageFormatSetting.Docker
    override val creationTime: String = "EPOCH"
}

private fun entrypointSettings(
    mode: EntrypointModeSetting? = null,
    command: List<String> = emptyList(),
) = object : EntrypointSettings {
    override val mode = mode
    override val command = command
}

private fun extraDirectoriesSettings(paths: List<ExtraDirectorySettings>? = null) = object : ExtraDirectoriesSettings {
    override val paths = paths
}

private fun filesSettings(
    modificationTime: String = "EPOCH_PLUS_SECOND",
    rules: List<FileRuleSettings> = emptyList(),
) = object : FilesSettings {
    override val modificationTime = modificationTime
    override val rules = rules
}

private fun fileRuleSettings(
    pattern: String,
    permissions: String? = null,
    ownership: String? = null,
    modificationTime: String? = null,
) = object : FileRuleSettings {
    override val pattern = pattern
    override val permissions = permissions
    override val ownership = ownership
    override val modificationTime = modificationTime
}

private fun outputPaths() = object : OutputPathsSettings {
    override val digest: Path? = null
    override val imageId: Path? = null
    override val imageJson: Path? = null
    override val tar: Path? = null
}
