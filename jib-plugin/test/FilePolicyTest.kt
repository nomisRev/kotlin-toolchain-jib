package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.FilePermissions
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FilePolicyTest : TempDirTest() {
    private val time = Instant.ofEpochSecond(100)

    @Test
    fun `first-match-per-field precedence combines independent fields across matching rules`() {
        val extra = tmp.resolve("extra").also {
            it.resolve("config/private.key").write("secret")
            it.resolve("config/public.crt").write("cert")
        }

        val build = jibBuild(
            extraDirectories = listOf(ExtraDirectory(extra, into = "/app")),
            files = JibFilesConfig(
                modificationTime = "2026-01-01T00:00:00Z",
                rules = listOf(
                    // Rule 0: Specific rule supplies permissions and ownership for private.key
                    FileRule(pattern = "/app/config/private.key", permissions = FilePermissions.fromOctalString("600"), ownership = "1001:1001"),
                    // Rule 1: Broad rule supplies permissions and modificationTime for all config files
                    FileRule(pattern = "/app/config/**", permissions = FilePermissions.fromOctalString("640"), modificationTime = Instant.ofEpochSecond(500)),
                    // Rule 2: Root rule supplies fallback permissions
                    FileRule(pattern = "/app/**", permissions = FilePermissions.fromOctalString("444")),
                ),
            ),
        )
        val plan = build.plan()

        val privateKey = plan.entry("/app/config/private.key")
        // Rule 0 won permissions (600), Rule 0 won ownership (1001:1001), Rule 1 supplied modificationTime (500)
        assertEquals("600", privateKey.permissions.toOctalString())
        assertEquals("1001:1001", privateKey.ownership)
        assertEquals(Instant.ofEpochSecond(500), privateKey.modificationTime)

        val publicCrt = plan.entry("/app/config/public.crt")
        // Rule 1 won permissions (640), Rule 1 won modificationTime (500), baseline ownership ("")
        assertEquals("640", publicCrt.permissions.toOctalString())
        assertEquals("", publicCrt.ownership)
        assertEquals(Instant.ofEpochSecond(500), publicCrt.modificationTime)
    }

    @Test
    fun `directory rules affect the directory entry itself and not recursively descendants`() {
        val extra = tmp.resolve("extra").also {
            it.resolve("secure").createDirectories()
            it.resolve("secure/item.txt").write("item")
        }

        val build = jibBuild(
            extraDirectories = listOf(ExtraDirectory(extra, into = "/srv")),
            files = JibFilesConfig(
                rules = listOf(
                    FileRule(pattern = "/srv/secure", permissions = FilePermissions.fromOctalString("700"), ownership = "0:0"),
                ),
            ),
        )
        val plan = build.plan()

        val dir = plan.entry("/srv/secure")
        assertEquals("700", dir.permissions.toOctalString())
        assertEquals("0:0", dir.ownership)

        val file = plan.entry("/srv/secure/item.txt")
        assertEquals("644", file.permissions.toOctalString())
        assertEquals("", file.ownership)
    }

    @Test
    fun `application files and argument files are covered uniformly by file rules`() {
        tmp.resolve("module/classes/app/MainKt.class").write("class")

        val build = jibBuild(
            files = JibFilesConfig(
                modificationTime = "2026-01-01T00:00:00Z",
                rules = listOf(
                    FileRule(pattern = "/app/jib-classpath-file", permissions = FilePermissions.fromOctalString("400"), ownership = "500:500"),
                    FileRule(pattern = "/app/classes/**", permissions = FilePermissions.fromOctalString("555"), ownership = "600:600"),
                ),
            ),
        )
        val plan = build.plan()

        val classpathFile = plan.entry("/app/jib-classpath-file")
        assertEquals("400", classpathFile.permissions.toOctalString())
        assertEquals("500:500", classpathFile.ownership)

        val classFile = plan.entry("/app/classes/app/MainKt.class")
        assertEquals("555", classFile.permissions.toOctalString())
        assertEquals("600:600", classFile.ownership)
    }

    @Test
    fun `tar output reflects numeric UID and GID and modification time from file rules`() {
        val extra = tmp.resolve("extra").also {
            it.resolve("secrets/token.txt").write("secret-token")
        }

        val build = jibBuild(
            extraDirectories = listOf(ExtraDirectory(extra, into = "/etc")),
            files = JibFilesConfig(
                modificationTime = "2026-01-01T00:00:00Z",
                rules = listOf(
                    FileRule(pattern = "/etc/secrets/token.txt", permissions = FilePermissions.fromOctalString("600"), ownership = "1005:2005", modificationTime = Instant.ofEpochSecond(12345)),
                ),
            ),
        )

        val tar = tmp.resolve("output.tar")
        build.containerize(JibTarget.Tar(tar))
        val image = ImageTar.read(tar)

        val entry = image.layerEntries.getValue("/etc/secrets/token.txt")
        assertEquals("600", entry.mode.toString(8))
        assertEquals(1005L, entry.uid)
        assertEquals(2005L, entry.gid)
        assertEquals(12345L, entry.mtime)
    }

    @Test
    fun `Jib writes names into separate tar fields and leaves the corresponding IDs at zero`() {
        val extra = tmp.resolve("extra")
        val owners = listOf("demo:staff", "demo:2002", "1001:staff", "demo", "1001", "1001:2002")
        val rules = owners.mapIndexed { index, owner ->
            extra.resolve("file$index").write("data")
            FileRule("/file$index", FilePermissions.fromOctalString("600"), owner)
        }
        val build = jibBuild(extraDirectories = listOf(ExtraDirectory(extra)), files = JibFilesConfig(rules = rules))
        val tar = tmp.resolve("owners.tar")
        build.containerize(JibTarget.Tar(tar))
        val entries = ImageTar.read(tar).layerEntries

        fun checkOwner(index: Int, uid: Long, gid: Long, user: String, group: String) {
            val entry = entries.getValue("/file$index")
            assertEquals(uid, entry.uid, owners[index])
            assertEquals(gid, entry.gid, owners[index])
            assertEquals(user, entry.uname, owners[index])
            assertEquals(group, entry.gname, owners[index])
        }
        checkOwner(0, 0, 0, "demo", "staff")
        checkOwner(1, 0, 2002, "demo", "")
        checkOwner(2, 1001, 0, "", "staff")
        checkOwner(3, 0, 0, "demo", "")
        checkOwner(4, 1001, 0, "", "")
        checkOwner(5, 1001, 2002, "", "")
    }

    @Test
    fun `later layers preserve explicit ancestor metadata when adding files below it`() {
        val first = tmp.resolve("first")
        first.resolve("secure/config/a.txt").write("a")
        first.resolve("unrelated").createDirectories()
        val second = tmp.resolve("second")
        second.resolve("b.txt").write("b")
        second.resolve("c.txt").write("c")
        val build = jibBuild(
            extraDirectories = listOf(
                ExtraDirectory(first, into = "/srv"),
                ExtraDirectory(second, into = "/srv/secure/config"),
            ),
            files = JibFilesConfig(
                rules = listOf(
                    FileRule("/srv/secure", FilePermissions.fromOctalString("700"), "1001:1002", time),
                    FileRule("/srv/secure/config", FilePermissions.fromOctalString("750")),
                ),
            ),
        )

        val tar = tmp.resolve("image.tar")
        build.containerize(JibTarget.Tar(tar))
        val image = ImageTar.read(tar)
        assertEquals(1, image.entriesInLayerOrder.count { it.name.trimEnd('/') == "srv/unrelated" })
        val headers = image.entriesInLayerOrder.filter { it.name.trimEnd('/') == "srv/secure" }
        assertEquals(listOf("700", "700"), headers.map { it.mode.toString(8) })
        for (header in headers) {
            assertEquals(1001L, header.uid)
            assertEquals(1002L, header.gid)
            assertEquals(time.epochSecond, header.mtime)
        }
        assertEquals("750", image.layerEntries.getValue("/srv/secure/config").mode.toString(8))
        for (name in listOf("a", "b", "c")) {
            val file = image.layerEntries.getValue("/srv/secure/config/$name.txt")
            assertEquals(name, file.content.decodeToString())
            assertEquals("644", file.mode.toString(8))
        }
    }

    @Test
    fun `duplicate extraction path across layers is rejected with clear error`() {
        val extra1 = tmp.resolve("extra1").also { it.resolve("config.yaml").write("1") }
        val extra2 = tmp.resolve("extra2").also { it.resolve("config.yaml").write("2") }

        val build = jibBuild(
            extraDirectories = listOf(
                ExtraDirectory(extra1, into = "/app"),
                ExtraDirectory(extra2, into = "/app"),
            ),
        )

        val error = assertFailsWith<IllegalArgumentException> {
            build.plan()
        }
        assertContains(error.message!!, "Conflicting duplicate extraction path '/app/config.yaml'")
    }

    @Test
    fun `validation rejects invalid rule patterns, permissions, ownership and timestamps with rule index`() {
        val values = JibSettingsValues(
            from = object : BaseImageSettings {
                override val image = null
                override val javaVersion = null
                override val auth = null
                override val credHelper = null
                override val platforms = emptyList<PlatformSettings>()
            },
            to = object : TargetImageSettings {
                override val image = null
                override val tags = emptyList<String>()
                override val auth = null
                override val credHelper = null
            },
            application = object : ApplicationSettings {
                override val layout = ApplicationLayoutSetting.Jvm
                override val mode = ApplicationModeSetting.Exploded
                override val root = "/app"
                override val mainClass = null
                override val jvmFlags = emptyList<String>()
                override val extraClasspath = emptyList<String>()
            },
            container = object : ContainerSettings {
                override val args = null
                override val entrypoint = null
                override val environment = emptyMap<String, String>()
                override val ports = emptyList<String>()
                override val volumes = emptyList<String>()
                override val labels = emptyMap<String, String>()
                override val user = null
                override val workingDirectory = null
                override val format = ImageFormatSetting.Docker
                override val creationTime = "EPOCH"
            },
            extraDirectories = object : ExtraDirectoriesSettings {
                override val paths = null
            },
            files = object : FilesSettings {
                override val modificationTime = "EPOCH_PLUS_SECOND"
                override val rules = listOf(
                    object : FileRuleSettings {
                        override val pattern = "   "
                        override val permissions = null
                        override val ownership = null
                        override val modificationTime = null
                    },
                )
            },
            outputPaths = object : OutputPathsSettings {
                override val digest = null
                override val imageId = null
                override val imageJson = null
                override val tar = null
            },
            allowInsecureRegistries = false,
        )

        val blankPatternErr = assertFailsWith<IllegalArgumentException> {
            values.toBuild(
                ModuleOutputs(emptyList(), tmp.resolve("app.jar"), tmp.resolve("classes"), emptyList()),
                tmp.resolve("jib"),
                "app",
                null,
                21,
                null,
                tmp.resolve("out"),
            )
        }
        assertContains(blankPatternErr.message!!, "files.rules[0].pattern cannot be blank")

        val invalidOctalValues = JibSettingsValues(
            from = values.from, to = values.to, application = values.application,
            container = values.container, extraDirectories = values.extraDirectories,
            files = object : FilesSettings {
                override val modificationTime = "EPOCH_PLUS_SECOND"
                override val rules = listOf(
                    object : FileRuleSettings {
                        override val pattern = "/app/**"
                        override val permissions = "999"
                        override val ownership = null
                        override val modificationTime = null
                    },
                )
            },
            outputPaths = values.outputPaths,
            allowInsecureRegistries = false,
        )
        val octalErr = assertFailsWith<IllegalArgumentException> {
            invalidOctalValues.toBuild(
                ModuleOutputs(emptyList(), tmp.resolve("app.jar"), tmp.resolve("classes"), emptyList()),
                tmp.resolve("jib"),
                "app",
                null,
                21,
                null,
                tmp.resolve("out"),
            )
        }
        assertContains(octalErr.message!!, "files.rules[0].permissions")

        val invalidOwnerValues = JibSettingsValues(
            from = values.from, to = values.to, application = values.application,
            container = values.container, extraDirectories = values.extraDirectories,
            files = object : FilesSettings {
                override val modificationTime = "EPOCH_PLUS_SECOND"
                override val rules = listOf(
                    object : FileRuleSettings {
                        override val pattern = "/app/**"
                        override val permissions = null
                        override val ownership = "invalid:owner:format"
                        override val modificationTime = null
                    },
                )
            },
            outputPaths = values.outputPaths,
            allowInsecureRegistries = false,
        )
        val ownerErr = assertFailsWith<IllegalArgumentException> {
            invalidOwnerValues.toBuild(
                ModuleOutputs(emptyList(), tmp.resolve("app.jar"), tmp.resolve("classes"), emptyList()),
                tmp.resolve("jib"),
                "app",
                null,
                21,
                null,
                tmp.resolve("out"),
            )
        }
        assertContains(ownerErr.message!!, "files.rules[0].ownership")

        val invalidTimeValues = JibSettingsValues(
            from = values.from, to = values.to, application = values.application,
            container = values.container, extraDirectories = values.extraDirectories,
            files = object : FilesSettings {
                override val modificationTime = "EPOCH_PLUS_SECOND"
                override val rules = listOf(
                    object : FileRuleSettings {
                        override val pattern = "/app/**"
                        override val permissions = null
                        override val ownership = null
                        override val modificationTime = "invalid-date"
                    },
                )
            },
            outputPaths = values.outputPaths,
            allowInsecureRegistries = false,
        )
        val timeErr = assertFailsWith<IllegalArgumentException> {
            invalidTimeValues.toBuild(
                ModuleOutputs(emptyList(), tmp.resolve("app.jar"), tmp.resolve("classes"), emptyList()),
                tmp.resolve("jib"),
                "app",
                null,
                21,
                null,
                tmp.resolve("out"),
            )
        }
        assertContains(timeErr.message!!, "files.rules[0].modificationTime")
    }
}
