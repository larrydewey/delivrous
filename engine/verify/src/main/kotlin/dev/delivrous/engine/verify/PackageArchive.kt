package dev.delivrous.engine.verify

import java.io.File
import java.io.IOException
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Why an archive cannot be opened. */
sealed interface ArchiveError {
    data object NotAZip : ArchiveError

    /** APKMirror's newer encrypted `.apkm` files need its own installer. */
    data object Encrypted : ArchiveError

    data object NoApks : ArchiveError

    /** Games that ship OBB data files beside the APK. */
    data object NeedsObbFiles : ArchiveError

    /** More entries or bytes than any real app ships: refused before it fills the disk. */
    data object TooLarge : ArchiveError
}

/**
 * The APK files that came from one checked download: the download itself, or
 * the APKs extracted from it. Only [PackageArchive.open] makes one.
 */
class CheckedApks internal constructor(val origin: DigestMatch, val files: List<File>)

sealed interface ArchiveOpen {
    data class Ok(val apks: CheckedApks) : ArchiveOpen

    data class Failed(val error: ArchiveError) : ArchiveOpen
}

/** Opens a checked download: a single APK, or a `.apks`, `.xapk` or `.apkm` archive. */
object PackageArchive {
    private const val MAX_APKS = 200
    private const val MAX_TOTAL_BYTES = 4L * 1024 * 1024 * 1024
    private val SAFE_NAME = Regex("""[A-Za-z0-9._-]+\.apk""")

    /** @param isArchive false for a plain `.apk`, which is used as is. */
    fun open(download: DigestMatch, isArchive: Boolean, workDir: File): ArchiveOpen {
        if (!isArchive) return ArchiveOpen.Ok(CheckedApks(download, listOf(download.file)))
        workDir.mkdirs()
        val zip = try {
            ZipFile(download.file)
        } catch (e: ZipException) {
            val encrypted = e.message?.contains("encrypt", ignoreCase = true) == true
            return ArchiveOpen.Failed(if (encrypted) ArchiveError.Encrypted else ArchiveError.NotAZip)
        }
        zip.use {
            val entries = zip.entries().toList().filterNot { it.isDirectory }
            if (entries.any { it.name.endsWith(".obb", ignoreCase = true) }) return ArchiveOpen.Failed(ArchiveError.NeedsObbFiles)
            val apks = entries.filter {
                it.name.endsWith(".apk", ignoreCase = true) && !it.name.startsWith("standalones/")
            }
            if (apks.isEmpty()) return ArchiveOpen.Failed(ArchiveError.NoApks)
            if (apks.size > MAX_APKS) return ArchiveOpen.Failed(ArchiveError.TooLarge)
            val out = mutableListOf<File>()
            val used = mutableSetOf<String>()
            var total = 0L
            for ((i, entry) in apks.withIndex()) {
                // Never trust the entry's path: keep a plain file name inside workDir.
                var name = entry.name.substringAfterLast('/')
                if (!SAFE_NAME.matches(name)) name = "split$i.apk"
                if (!used.add(name)) name = "${i}_$name".also { used += it }
                val target = File(workDir, name)
                try {
                    zip.getInputStream(entry).use { input ->
                        target.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                total += n
                                if (total > MAX_TOTAL_BYTES) throw TooLargeException()
                                output.write(buf, 0, n)
                            }
                        }
                    }
                } catch (_: TooLargeException) {
                    workDir.listFiles()?.forEach { f -> f.delete() }
                    return ArchiveOpen.Failed(ArchiveError.TooLarge)
                } catch (e: ZipException) {
                    workDir.listFiles()?.forEach { f -> f.delete() }
                    val encrypted = e.message?.contains("encrypt", ignoreCase = true) == true
                    return ArchiveOpen.Failed(if (encrypted) ArchiveError.Encrypted else ArchiveError.NotAZip)
                }
                out += target
            }
            return ArchiveOpen.Ok(CheckedApks(download, out))
        }
    }

    private class TooLargeException : IOException()
}
