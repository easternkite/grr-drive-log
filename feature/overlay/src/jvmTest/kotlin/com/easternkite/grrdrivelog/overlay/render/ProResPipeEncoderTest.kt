package com.easternkite.grrdrivelog.overlay.render

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProResPipeEncoderTest {
    @Test
    fun aMissingFfmpegNamesThePathItTried() {
        val output = Files.createTempFile("grr-prores", ".mov")
        try {
            val error = assertFailsWith<IllegalStateException> {
                ProResPipeEncoder(
                    output = output,
                    width = 16,
                    height = 16,
                    fps = 30,
                    ffmpegPath = "/nonexistent/ffmpeg-binary",
                )
            }
            val message = error.message.orEmpty()
            assertTrue(message.contains("/nonexistent/ffmpeg-binary"), message)
            assertTrue(message.contains("--ffmpeg"), message)
        } finally {
            Files.deleteIfExists(output)
        }
    }

    @Test
    fun anEncoderThatDiesMidRenderReportsItsOwnStderr() {
        // The fake encoder needs a POSIX shell to be a process at all.
        if (!File("/bin/sh").exists()) return

        val script = Files.createTempFile("grr-fake-ffmpeg", ".sh")
        val output = Files.createTempFile("grr-prores", ".mov")
        Files.writeString(script, "#!/bin/sh\necho 'boom: simulated encoder failure' >&2\nexit 1\n")
        assertTrue(script.toFile().setExecutable(true), "could not make the fake encoder executable")

        var failure: IllegalStateException? = null
        try {
            val encoder = ProResPipeEncoder(
                output = output,
                width = 16,
                height = 16,
                fps = 30,
                ffmpegPath = script.toString(),
            )
            try {
                // The process may take a moment to exit; write until the pipe reports it.
                var attempt = 0
                while (failure == null && attempt < 200) {
                    try {
                        encoder.writeFrame(ByteArray(16 * 16 * 4))
                    } catch (error: IllegalStateException) {
                        failure = error
                    }
                    Thread.sleep(5)
                    attempt += 1
                }
            } finally {
                runCatching { encoder.close() }
            }
        } finally {
            Files.deleteIfExists(script)
            Files.deleteIfExists(output)
        }

        val message = failure?.message.orEmpty()
        assertTrue(failure != null, "a dead encoder must fail the write")
        assertTrue(message.contains("stopped accepting frames"), message)
        assertTrue(message.contains("boom: simulated encoder failure"), message)
    }
}
