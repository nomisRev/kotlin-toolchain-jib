package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.AbsoluteUnixPath
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FilePatternMatcherTest : TempDirTest() {
    private fun matches(pattern: String, path: String) =
        FilePatternMatcher(pattern).matches(AbsoluteUnixPath.get(path))

    @Test
    fun `globs distinguish Unicode spellings just like literal Unix paths`() {
        val decomposed = "/app/cafe\u0301.txt"
        assertTrue(matches("/app/café.*", "/app/café.txt"))
        assertFalse(matches("/app/café.txt", decomposed))
        assertFalse(matches("/app/café.*", decomposed))
    }

    @Test
    fun `matching is case sensitive and accepts Unix filenames on every host`() {
        assertTrue(matches("app\\*.txt", "/app/a:b.txt"))
        assertFalse(matches("/app/*.txt", "/app/FILE.TXT"))
        assertTrue(matches("/app/data/", "/app/data"))
        assertTrue(matches("/app/a+b.(x)*", "/app/a+b.(x)1"))
        assertFalse(matches("/app/a+b.(x)*", "/app/aaab.x1"))
    }

    @Test
    fun `only double star crosses directories and a subtree excludes its root`() {
        assertFalse(matches("/app/*", "/app/sub/file"))
        assertFalse(matches("/app/a?b", "/app/a/b"))
        assertTrue(matches("/app/**", "/app/sub/file"))
        assertTrue(matches("/app/**", "/app/file"))
        assertFalse(matches("/app/**", "/app"))
    }

    @Test
    fun `alternatives and character classes match within path components`() {
        val glob = "/app/{bin,lib}/v[0-9][!x]?.*"
        assertTrue(matches(glob, "/app/bin/v3ab.sh"))
        assertTrue(matches(glob, "/app/lib/v9zy.jar"))
        assertFalse(matches(glob, "/app/lib/v9xy.jar"))
        assertFalse(matches(glob, "/app/lib/v9/y.jar"))
    }

    @Test
    fun `malformed patterns identify the offending rule`() {
        for (pattern in listOf("/app/[", "/app/[z-a]", "/app/{one,two", "/app/{a,{b,c}}")) {
            val rules = listOf(FileRule("/app/bin/*"), FileRule(pattern))
            val error = assertFailsWith<IllegalArgumentException> {
                jibBuild(files = JibFilesConfig(rules = rules)).plan()
            }
            assertContains(error.message!!, "files.rules[1].pattern")
            assertContains(error.message!!, pattern)
        }
    }
}
