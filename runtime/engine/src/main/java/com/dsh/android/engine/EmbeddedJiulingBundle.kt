package com.dsh.android.engine

import android.content.res.AssetManager
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest

/** The native launcher stages verified bytes only. It never reads or writes profile state. */
internal object EmbeddedJiulingBundle {
    const val version = "0.2.1-dev.20261201.10"
    const val sha256 = "82c57765b82f116d00c58e3a298e276c935ad074f9edd45ec8de531271c56dd1"
    private const val size = 333815L
    private const val asset = "jiuling-link-bundle.bin"

    fun stage(assets: AssetManager, dshHome: File): File {
        val directory = File(dshHome.canonicalFile, "jiuling-link/releases")
        check(directory.mkdirs() || directory.isDirectory) { "Cannot stage embedded Jiuling Link release" }
        check(directory.absoluteFile == directory.canonicalFile) { "Unexpected Jiuling Link release directory" }
        val path = File(directory, "$version.tgz")
        val destination = AtomicFile(path)
        check(path.absoluteFile == path.canonicalFile) { "Unexpected Jiuling Link release path" }
        if (path.isFile) {
            if (path.length() == size && path.inputStream().use { verify(it) }) return path
            // A profile may reference this exact version. Never silently replace its bytes.
            error("Embedded Jiuling Link release already exists with different bytes")
        }
        val stream = destination.startWrite()
        try {
            val verified = assets.open(asset).use { verify(it, stream) }
            check(verified) { "Embedded Jiuling Link release did not match the build lock" }
            destination.finishWrite(stream)
        } catch (error: Throwable) {
            destination.failWrite(stream)
            throw error
        }
        return path
    }

    private fun verify(input: java.io.InputStream, output: java.io.OutputStream? = null): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32768)
        var bytes = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            bytes += count
            if (bytes > size) return false
            digest.update(buffer, 0, count)
            output?.write(buffer, 0, count)
        }
        return bytes == size && digest.digest().joinToString("") { "%02x".format(it) } == sha256
    }
}
