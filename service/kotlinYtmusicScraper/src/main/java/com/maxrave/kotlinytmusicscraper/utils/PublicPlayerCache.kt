package com.maxrave.kotlinytmusicscraper.utils

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import kotlinx.serialization.json.*

/** Only public decoder source and its timestamp. Never visitors, challenges, tokens or media URLs. */
internal class PublicPlayerCache(private val directory: File, private val runtime: String,
    private val now: () -> Long = System::currentTimeMillis) {
    data class Prepared(val timestamp: Int, val code: String)

    private fun file(url: String): File {
        val uri = URI(url)
        require(uri.scheme == "https" && uri.host == "www.youtube.com" && uri.userInfo == null &&
            uri.port == -1 && uri.rawQuery == null && uri.fragment == null &&
            uri.path.startsWith("/s/player/") && uri.path.endsWith(".js"))
        return File(directory, "${digest("$runtime\n$url".toByteArray())}.player")
    }

    fun get(url: String): Prepared? {
        val file = file(url)
        return try {
            if (!file.isFile || file.length() !in 5..MAX_CODE.toLong() + MAX_HEADER + 4) return null
            DataInputStream(file.inputStream().buffered()).use { input ->
                val size = input.readInt()
                if (size !in 1..MAX_HEADER) return null
                val header = ByteArray(size).also(input::readFully).toString(Charsets.UTF_8)
                val metadata = Json.parseToJsonElement(header).jsonObject
                fun text(key: String) = metadata.getValue(key).jsonPrimitive.content
                if (text("schema") != "1" || text("runtime") != runtime || text("url") != url) return null
                val age = now() - text("createdAt").toLong()
                if (age !in 0..MAX_AGE) return null
                val length = (file.length() - 4 - size).toInt()
                if (length !in 1..MAX_CODE) return null
                val code = ByteArray(length).also(input::readFully)
                if (input.read() != -1 || digest(code) != text("sha256")) return null
                val timestamp = text("timestamp").toInt()
                if (timestamp !in 10_000..99_999_999) return null
                file.setLastModified(now())
                Prepared(timestamp, code.toString(Charsets.UTF_8))
            }
        } catch (_: IOException) { null }
        catch (_: IllegalArgumentException) { null }
        catch (_: NoSuchElementException) { null }
    }

    /**
     * Write the temporary file while the caller checks the program. Only a successful
     * check may publish it. The check must stay local and never wait for this worker.
     */
    fun <T> stageWhileChecking(
        worker: ExecutorService,
        url: String,
        timestamp: Int,
        code: String,
        checkProgram: () -> T,
    ): T {
        BlockingExtraction.ensureActive()
        val verified = CompletableFuture<Boolean>()
        val writer = try {
            BlockingExtraction.fork(worker) {
                try {
                    put(url, timestamp, code) {
                        val publish = verified.get()
                        BlockingExtraction.ensureActive()
                        publish
                    }
                } catch (_: Exception) {
                    // The disk cache is optional, including when the watch is full.
                }
            }
        } catch (_: IOException) {
            BlockingExtraction.ensureActive()
            return checkProgram()
        }
        writer.use {
            try {
                val result = checkProgram()
                BlockingExtraction.ensureActive()
                verified.complete(true)
                writer.await()
                return result
            } finally {
                verified.complete(false)
            }
        }
    }

    fun put(url: String, timestamp: Int, code: String, canPublish: () -> Boolean = { true }) {
        val destination = file(url)
        require(timestamp in 10_000..99_999_999)
        val bytes = code.toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..MAX_CODE)
        val metadata = buildJsonObject {
            put("schema", 1); put("runtime", runtime); put("url", url)
            put("timestamp", timestamp); put("createdAt", now()); put("sha256", digest(bytes))
        }.toString().toByteArray(Charsets.UTF_8)
        require(metadata.size <= MAX_HEADER)
        check(directory.mkdirs() || directory.isDirectory)
        val temporary = File(directory, "${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temporary).use { stream ->
                val output = DataOutputStream(stream)
                output.writeInt(metadata.size); output.write(metadata); output.write(bytes)
                output.flush(); stream.fd.sync()
            }
            if (!canPublish()) return
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            destination.setLastModified(now())
            directory.listFiles().orEmpty().filter { it.name.matches(Regex("[a-f0-9]{64}\\.player")) }
                .sortedByDescending { it.lastModified() }.filter { it != destination }.drop(1).forEach { it.delete() }
        } finally { temporary.delete() }
    }

    fun remove(url: String) { file(url).delete() }

    companion object {
        private const val MAX_CODE = 8_000_000
        private const val MAX_HEADER = 4_096
        private const val MAX_AGE = 7 * 24 * 60 * 60_000L
        fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
