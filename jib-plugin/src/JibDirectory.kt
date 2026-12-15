package io.ktor.toolchain.jib

import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.io.OutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

/**
 * The first line locates the source for Jib. The remaining lines let the Toolchain fingerprint
 * names, empty directories and file contents without staging a second copy of the tree.
 * URI encoding keeps spaces and newlines in filenames unambiguous.
 */
@TaskAction
fun indexJibDirectory(@Input directory: Path, @Output index: Path) {
    Files.createDirectories(index.parent)
    Files.newBufferedWriter(index).use { writer ->
        writer.appendLine(directory.toUri().toASCIIString())
        if (!Files.isDirectory(directory)) return
        val digest = MessageDigest.getInstance("SHA-256")
        Files.walk(directory).use { paths ->
            paths.filter { it != directory }.sorted().forEach { path ->
                writer.append(path.toUri().toASCIIString())
                if (Files.isSymbolicLink(path)) {
                    // Track retargeting. Internal files are already hashed at their own paths.
                    val link = Files.readSymbolicLink(path).toString().toByteArray()
                    writer.append(" link ").append(HexFormat.of().formatHex(digest.digest(link)))
                } else if (Files.isRegularFile(path)) {
                    DigestInputStream(Files.newInputStream(path), digest).use { it.transferTo(OutputStream.nullOutputStream()) }
                    writer.append(" ").append(HexFormat.of().formatHex(digest.digest()))
                }
                writer.newLine()
            }
        }
    }
}

internal fun readJibDirectory(index: Path): Path =
    Files.newBufferedReader(index).use { Path.of(URI(it.readLine())) }
