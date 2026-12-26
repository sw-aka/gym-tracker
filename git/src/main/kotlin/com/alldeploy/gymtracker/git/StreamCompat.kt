package com.alldeploy.gymtracker.git

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * The InputStream methods JGit uses that Android only has since 13 (API 33). The app's build
 * points JGit's calls here (see StreamCompatFactory in app/build.gradle.kts); nothing calls this
 * object by name. Each method does what the JDK documents for the method of the same name, but
 * takes 0 bytes for the end as well: JGit's stream of a cut-off answer gives that for ever.
 */
object StreamCompat {
    @JvmStatic
    fun readNBytes(input: InputStream, length: Int): ByteArray {
        require(length >= 0) { "length < 0" }
        val out = ByteArrayOutputStream(minOf(length, BUFFER))
        val buffer = ByteArray(minOf(length, BUFFER))
        var left = length
        while (left > 0) {
            val count = input.read(buffer, 0, minOf(left, buffer.size))
            if (count <= 0) break
            out.write(buffer, 0, count)
            left -= count
        }
        return out.toByteArray()
    }

    @JvmStatic
    fun readNBytes(input: InputStream, target: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || length > target.size - offset) throw IndexOutOfBoundsException()
        var done = 0
        while (done < length) {
            val count = input.read(target, offset + done, length - done)
            if (count <= 0) break
            done += count
        }
        return done
    }

    @JvmStatic
    fun readAllBytes(input: InputStream): ByteArray = readNBytes(input, Int.MAX_VALUE)

    @JvmStatic
    fun transferTo(input: InputStream, output: OutputStream): Long {
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count <= 0) return total
            output.write(buffer, 0, count)
            total += count
        }
    }

    private const val BUFFER = 8192
}
