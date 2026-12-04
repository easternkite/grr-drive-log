package com.easternkite.grrdrivelog.overlay.render

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

private const val MAX_STDERR_LINES: Int = 64
private const val FLUSH_INTERVAL_NANOS: Long = 1_000_000_000L
private const val STDERR_JOIN_TIMEOUT_MILLIS: Long = 5_000L

/**
 * Streams raw straight-RGBA video frames directly into an `ffmpeg` subprocess producing Apple
 * ProRes 4444 (`yuva444p10le`) with preserved alpha and no intermediate PNG files.
 */
public class ProResPipeEncoder(
    output: Path,
    width: Int,
    height: Int,
    fps: Int,
    ffmpegPath: String = "ffmpeg",
) : AutoCloseable {
    private val expectedFrameBytes: Int
    private val process: Process
    private val stdin: OutputStream
    private val stderrTail: ArrayDeque<String> = ArrayDeque(MAX_STDERR_LINES)
    private val stderrThread: Thread
    private var lastFlushNanos: Long = System.nanoTime()
    private var closed: Boolean = false

    init {
        require(width > 0) { "width must be positive, got $width" }
        require(height > 0) { "height must be positive, got $height" }
        require(fps in 1..240) { "fps must be in 1..240, got $fps" }
        require(ffmpegPath.isNotBlank()) { "ffmpegPath must not be blank" }

        expectedFrameBytes = width * height * 4
        output.parent?.let { Files.createDirectories(it) }

        val command = listOf(
            ffmpegPath,
            "-hide_banner",
            "-loglevel", "error",
            "-y",
            "-f", "rawvideo",
            "-pix_fmt", "rgba",
            "-s", "${width}x${height}",
            "-r", fps.toString(),
            "-i", "-",
            "-c:v", "prores_ks",
            "-profile:v", "4444",
            "-pix_fmt", "yuva444p10le",
            "-vendor", "apl0",
            output.toAbsolutePath().toString(),
        )

        val builder = ProcessBuilder(command)
            .redirectError(ProcessBuilder.Redirect.PIPE)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)

        process = builder.start()
        stdin = process.outputStream
        stderrThread = Thread(
            {
                try {
                    BufferedReader(InputStreamReader(process.errorStream, StandardCharsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            synchronized(stderrTail) {
                                if (stderrTail.size >= MAX_STDERR_LINES) {
                                    stderrTail.removeFirst()
                                }
                                stderrTail.addLast(line)
                            }
                        }
                    }
                } catch (_: IOException) {
                    // Stream closed when process exits.
                }
            },
            "prores-ffmpeg-stderr",
        ).apply {
            isDaemon = true
            start()
        }
    }

    /** Writes one `width * height * 4` straight-RGBA frame to ffmpeg's stdin. */
    public fun writeFrame(rgba: ByteArray) {
        check(!closed) { "ProResPipeEncoder has already been closed" }
        require(rgba.size == expectedFrameBytes) {
            "Expected $expectedFrameBytes RGBA bytes per frame, got ${rgba.size}"
        }
        stdin.write(rgba)
        val now = System.nanoTime()
        if (now - lastFlushNanos >= FLUSH_INTERVAL_NANOS) {
            stdin.flush()
            lastFlushNanos = now
        }
    }

    /**
     * Closes ffmpeg's stdin, waits for encoding to finish, and throws [IllegalStateException]
     * containing the tail of ffmpeg's stderr on a non-zero exit code.
     */
    override fun close() {
        if (closed) return
        closed = true

        try {
            stdin.flush()
        } catch (_: IOException) {
            // Process may have terminated early; exit status and stderr are checked below.
        }
        try {
            stdin.close()
        } catch (_: IOException) {
            // Same as above.
        }

        val exitCode = process.waitFor()
        stderrThread.join(STDERR_JOIN_TIMEOUT_MILLIS)
        if (exitCode != 0) {
            val tail = synchronized(stderrTail) { stderrTail.joinToString("\n") }
            val detail = if (tail.isBlank()) "<no stderr output>" else tail
            throw IllegalStateException("ffmpeg exited with code $exitCode:\n$detail")
        }
    }
}
