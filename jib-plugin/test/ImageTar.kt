package io.ktor.toolchain.jib

import java.io.InputStream
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.io.path.inputStream

/** One entry of a tar archive: header fields the tests assert on. */
data class TarEntry(
    val name: String,
    val mode: Int,
    val isDirectory: Boolean,
    val mtime: Long,
    val content: ByteArray,
    val uid: Long = 0,
    val gid: Long = 0,
    val uname: String = "",
    val gname: String = "",
)

/**
 * A Jib image tarball (`docker load` format): `manifest.json`, `config.json` and gzipped layer tars.
 * A minimal reader so tests need no extra dependency (Commons Compress is only a runtime dependency of jib-core).
 */
class ImageTar(private val files: Map<String, ByteArray>) {
    val config: String get() = files.getValue(Regex("\"Config\":\"([^\"]+)\"").find(manifest)!!.groupValues[1]).decodeToString()
    val manifest: String get() = files.getValue("manifest.json").decodeToString()

    /** Preserve repeated directory headers in manifest order. */
    val entriesInLayerOrder: List<TarEntry> by lazy {
        Regex("\"Layers\":\\[([^]]*)]").find(manifest)!!.groupValues[1].split(",")
            .map { it.trim('"') }
            .flatMap { layer -> readTar(GZIPInputStream(files.getValue(layer).inputStream())) }
    }

    /** The last header for each absolute path in the image. */
    val layerEntries: Map<String, TarEntry> by lazy {
        entriesInLayerOrder.associateBy { "/" + it.name.trimEnd('/') }
    }

    companion object {
        fun read(tar: Path): ImageTar = ImageTar(tar.inputStream().use(::readTar).associate { it.name to it.content })
    }
}

private fun readTar(input: InputStream): List<TarEntry> = buildList {
    val header = ByteArray(512)
    while (input.readNBytes(header, 0, 512) == 512 && header.any { it != 0.toByte() }) {
        fun field(offset: Int, length: Int) = header.copyOfRange(offset, offset + length).decodeToString().trimEnd('\u0000', ' ')
        fun octal(offset: Int, length: Int) = field(offset, length).trim().ifEmpty { "0" }.toLong(8)
        val prefix = field(345, 155)
        val name = field(0, 100).let { if (prefix.isEmpty()) it else "$prefix/$it" }
        val size = octal(124, 12)
        val content = input.readNBytes(size.toInt())
        input.skipNBytes((512 - size % 512) % 512)
        val mode = octal(100, 8).toInt() and 0b111_111_111
        val uid = octal(108, 8)
        val gid = octal(116, 8)
        val mtime = octal(136, 12)
        val isDirectory = header[156] == '5'.code.toByte()
        val uname = field(265, 32)
        val gname = field(297, 32)
        add(TarEntry(name, mode, isDirectory, mtime, content, uid, gid, uname, gname))
    }
}
