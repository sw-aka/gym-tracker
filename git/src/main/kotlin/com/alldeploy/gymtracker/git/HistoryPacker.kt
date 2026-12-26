package com.alldeploy.gymtracker.git

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.internal.storage.file.ObjectDirectory
import org.eclipse.jgit.internal.storage.pack.PackWriter
import org.eclipse.jgit.lib.NullProgressMonitor
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevObject
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.storage.pack.PackConfig
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/**
 * Keeps the repository small. Every change adds a full copy of the data file, each in a file of its
 * own. This puts such files together in one pack, where a copy only holds what differs from another.
 *
 * It is not git's own clean-up, which also writes the older packs and the branches anew and then
 * deletes the old ones. Here nothing that is in a pack is ever touched, and an object's own file goes
 * only when its new copy was read back, compared by its id and put on the disk. Stopped at any
 * moment, every object is still in at least one place.
 */
internal object HistoryPacker {
    /** About 250 changes. */
    const val ENOUGH = 1000

    private val FOLDER = Regex("[0-9a-f]{2}")
    private val FILE = Regex("[0-9a-f]{38}")
    private val PACK = Regex("pack-[0-9a-f]{40}\\.pack")

    /** Files that were being written when the app was stopped: by this, by a fetch and by a commit. */
    private val LEFTOVER = Regex("incoming_.*|noz.*\\.tmp")

    /**
     * Packs up to [ENOUGH] of the oldest objects that have a file of their own, when there are at
     * least [ENOUGH]. An object that cannot be read stays where it is.
     *
     * @return whether anything was packed.
     */
    fun pack(dir: File, enough: Int = ENOUGH): Boolean {
        val objects = File(dir, ".git/objects")
        val loose = files(objects)
        if (loose.size < enough) return false
        // Always in the same order: a run that was stopped is then done again, not added to.
        val oldest = loose.map { it to it.lastModified() }.sortedWith(compareBy({ it.second }, { it.first.path })).take(enough).map { it.first }
        val temp = File.createTempFile("incoming_", ".loose", objects)
        try {
            val packed = Git.open(dir).use { git ->
                val good = oldest.filter { reads(git.repository, idOf(it)) }
                if (good.isEmpty()) return false
                neverCopyFromDamagedPacks(git.repository)
                write(git.repository, good.map { idOf(it) }, temp)
                // This checks every object against its id, as it does for a download.
                BufferedInputStream(Files.newInputStream(temp.toPath())).use { input ->
                    git.repository.newObjectInserter().use { inserter ->
                        inserter.newPackParser(input).parse(NullProgressMonitor.INSTANCE)
                        inserter.flush()
                    }
                }
                good
            }
            // Opened again, so that this sees what is on the disk.
            Git.open(dir).use { git ->
                val packs = (git.repository.objectDatabase as ObjectDirectory).packs
                val new = packs.firstOrNull { pack -> packed.all { pack.hasObject(idOf(it)) } } ?: return false
                val folder = File(objects, "pack")
                val name = new.packName
                val written = folder.listFiles { f -> f.name.startsWith("pack-$name.") }.orEmpty()
                written.forEach { force(it.toPath()) }
                force(folder.toPath())
                // It can be the one of an earlier run that was stopped, which was not read just now.
                if (!written.filter { it.extension == "pack" || it.extension == "idx" }.all { isWhole(it) }) return false
            }
            packed.forEach { Files.deleteIfExists(it.toPath()) }
            return true
        } finally {
            temp.delete()
        }
    }

    /** Deletes what was half written when the app was stopped. Only for a start: nothing may be writing. */
    fun removeLeftovers(dir: File) {
        val objects = File(dir, ".git/objects")
        runCatching { setHalfPacksAside(File(objects, "pack")) }
        val folders = listOf(objects) + objects.listFiles { f -> FOLDER.matches(f.name) || f.name == "pack" }.orEmpty()
        for (folder in folders) for (file in folder.listFiles { f -> LEFTOVER.matches(f.name) }.orEmpty()) {
            if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete()
        }
    }

    /**
     * To send an object, git copies it as it is from any pack that has it. When that copy is damaged
     * it picks the same one again and again, for ever, however many good copies there are. So with a
     * damaged pack this makes [repository], as long as it is open, read what it sends instead: then
     * git goes on to a good copy. That is slower and sends more, so it is not done without need.
     */
    fun neverCopyFromDamagedPacks(repository: Repository) {
        val folder = File(repository.directory, "objects/pack")
        val packs = folder.listFiles { f -> f.name.startsWith("pack-") && f.extension in listOf("pack", "idx") }.orEmpty()
        if (packs.all { isWhole(it) }) return
        repository.config.setBoolean("pack", null, "reuseobjects", false)
        repository.config.setBoolean("pack", null, "reusedeltas", false)
    }

    /**
     * Git writes a pack first and what finds things in it second. Stopped between the two, git takes
     * the pack for there and never makes the second. What was packed still has its own files then.
     */
    private fun setHalfPacksAside(folder: File) {
        for (pack in folder.listFiles { f -> PACK.matches(f.name) }.orEmpty()) {
            if (File(folder, pack.nameWithoutExtension + ".idx").exists()) continue
            Files.move(pack.toPath(), File(folder, pack.name + ".half").toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Both files of a pack end with the SHA-1 of all that is before it. One that cannot be read is damaged too. */
    private fun isWhole(file: File): Boolean = try {
        endsWithItsSum(file)
    } catch (_: java.io.IOException) {
        false
    }

    private fun endsWithItsSum(file: File): Boolean {
        val digest = MessageDigest.getInstance("SHA-1")
        val size = digest.digestLength
        var left = file.length() - size
        if (left <= 0) return false
        DataInputStream(BufferedInputStream(Files.newInputStream(file.toPath()))).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (left > 0) {
                val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (count < 0) return false
                digest.update(buffer, 0, count)
                left -= count
            }
            return digest.digest().contentEquals(ByteArray(size).also { input.readFully(it) })
        }
    }

    private fun files(objects: File): List<File> =
        objects.listFiles { f -> FOLDER.matches(f.name) }.orEmpty()
            .flatMap { folder -> folder.listFiles { f -> FILE.matches(f.name) }.orEmpty().toList() }

    private fun idOf(file: File): ObjectId = ObjectId.fromString(file.parentFile!!.name + file.name)

    private fun reads(repository: Repository, id: ObjectId): Boolean = try {
        repository.open(id).openStream().use { it.copyTo(org.eclipse.jgit.util.io.NullOutputStream.INSTANCE) }
        true
    } catch (_: java.io.IOException) {
        false
    }

    private fun write(repository: Repository, ids: List<ObjectId>, target: File) {
        // A phone has little memory, and copies that are alike have nearly the same size: git compares neighbours.
        val config = PackConfig(repository).apply {
            threads = 1
            deltaSearchWindowSize = 4
            deltaSearchMemoryLimit = 32L * 1024 * 1024
            isBuildBitmaps = false
        }
        RevWalk(repository).use { walk ->
            PackWriter(config, repository.newObjectReader()).use { pack ->
                pack.isIndexDisabled = true
                pack.preparePack(ids.map<ObjectId, RevObject> { walk.parseAny(it) }.iterator())
                BufferedOutputStream(Files.newOutputStream(target.toPath())).use {
                    pack.writePack(NullProgressMonitor.INSTANCE, NullProgressMonitor.INSTANCE, it)
                }
            }
        }
    }

    private fun force(path: Path) {
        FileChannel.open(path, StandardOpenOption.READ).use { it.force(true) }
    }
}
