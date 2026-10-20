package io.github.wellnoted.batchwise.server.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A CLI child process with line-oriented stdout. It runs in its own temporary
 * directory, which is deleted afterwards along with anything written there
 * (images, the MCP config).
 */
class CliProcess private constructor(
    private val process: Process,
    val dir: Path,
) : AutoCloseable {
    /** stdout lines; closed when the process exits. */
    val lines = Channel<String>(Channel.UNLIMITED)
    private val stderr = StringBuilder()
    private val stdin: BufferedWriter = process.outputStream.bufferedWriter()

    init {
        thread(isDaemon = true, name = "assistant-stdout") {
            process.inputStream.bufferedReader().useLines { seq -> seq.forEach { lines.trySend(it) } }
            lines.close()
        }
    }

    private val stderrReader = thread(isDaemon = true, name = "assistant-stderr") {
        process.errorStream.bufferedReader().forEachLine { l ->
            synchronized(stderr) {
                stderr.appendLine(l)
                if (stderr.length > 8_000) stderr.delete(0, stderr.length - 8_000)
            }
        }
    }

    /**
     * Writes one line to stdin. Returns false if the process has already
     * exited (e.g. not signed in); the caller then reports its stderr.
     */
    fun send(line: String): Boolean = try {
        stdin.write(line); stdin.newLine(); stdin.flush(); true
    } catch (_: java.io.IOException) {
        false
    }

    fun closeInput() = runCatching { stdin.close() }

    /** The last few KB of stderr, for error messages. */
    fun stderrTail(): String = synchronized(stderr) { stderr.toString().trim().takeLast(1_500) }

    /** Waits for the exit, then briefly for the last of stderr so [stderrTail] is complete. */
    suspend fun waitFor(seconds: Long = 5): Int? = withContext(Dispatchers.IO) {
        if (process.waitFor(seconds, TimeUnit.SECONDS)) process.exitValue().also { stderrReader.join(1_000) } else null
    }

    /** Kills the process and anything it spawned, then removes its directory. */
    override fun close() {
        runCatching { process.descendants().forEach { it.destroyForcibly() } }
        runCatching { process.destroyForcibly() }
        runCatching { dir.toFile().deleteRecursively() }
    }

    companion object {
        /** Makes a private (owner-only where supported) temp directory for one turn. */
        fun tempDir(): Path = runCatching {
            Files.createTempDirectory("bw-assistant-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        }.getOrElse { Files.createTempDirectory("bw-assistant-") }

        /** Writes a file readable only by the owner where the OS supports it. */
        fun writePrivate(file: Path, bytes: ByteArray): Path {
            Files.write(file, bytes)
            runCatching { Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------")) }
            return file
        }

        /**
         * Variables that mark "you're running inside another Claude Code
         * session". If the server was started from such a terminal, a child
         * CLI would otherwise attach to that session instead of its own.
         * Sign-in variables are left alone.
         */
        private val SESSION_VARS = listOf(
            "CLAUDECODE", "CLAUDE_CODE_SESSION_ID", "CLAUDE_CODE_REMOTE_SESSION_ID", "CLAUDE_CODE_CHILD_SESSION", "CLAUDE_CODE_ENTRYPOINT", "CLAUDE_PID",
        )

        fun start(command: List<String>, dir: Path, env: Map<String, String> = emptyMap()): CliProcess {
            val pb = ProcessBuilder(command).directory(dir.toFile())
            SESSION_VARS.forEach { pb.environment().remove(it) }
            pb.environment().putAll(env)
            val p = runCatching { pb.start() }.getOrElse {
                runCatching { dir.toFile().deleteRecursively() }
                throw AssistantException("couldn't start ${command.first()}: ${it.message}", status = 503)
            }
            return CliProcess(p, dir)
        }
    }
}
