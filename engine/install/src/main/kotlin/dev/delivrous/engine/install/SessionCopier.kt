package dev.delivrous.engine.install

import dev.delivrous.core.model.Sha256
import dev.delivrous.engine.verify.VerifiedPackage
import java.io.OutputStream
import java.security.MessageDigest

/** Where verified files are written: an Android install session, or a fake in tests. */
interface SessionSink {
    fun openWrite(name: String, sizeBytes: Long): OutputStream

    /** Flushes [stream] to disk before the session is committed. */
    fun fsync(stream: OutputStream)
}

/** A file changed between verification and install. */
class TamperedFileException(val fileName: String, val expected: Sha256, val actual: Sha256) :
    Exception("A file changed after it was checked")

/**
 * Copies a [VerifiedPackage] into a session, hashing every byte on the way.
 * If a file no longer has the digest taken at verification, the copy stops
 * and the session must be abandoned.
 */
object SessionCopier {
    private const val BUFFER = 64 * 1024

    /** @param onProgress bytes written so far, and the total. */
    fun copy(pkg: VerifiedPackage, sink: SessionSink, onProgress: (Long, Long) -> Unit = { _, _ -> }) {
        val total = pkg.files.sumOf { it.file.length() }
        var done = 0L
        for ((i, vf) in pkg.files.withIndex()) {
            val name = if (i == 0) "base.apk" else "split_$i.apk"
            val md = MessageDigest.getInstance("SHA-256")
            val out = sink.openWrite(name, vf.file.length())
            out.use { stream ->
                vf.file.inputStream().use { input ->
                    val buf = ByteArray(BUFFER)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                        stream.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
                val actual = Sha256.of(md.digest())
                if (actual != vf.sha256) throw TamperedFileException(vf.file.name, vf.sha256, actual)
                sink.fsync(stream)
            }
        }
    }
}
