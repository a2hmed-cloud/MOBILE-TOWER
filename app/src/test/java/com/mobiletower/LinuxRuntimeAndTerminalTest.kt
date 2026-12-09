package com.mobiletower

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LinuxRuntimeAndTerminalTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var rootfs: File
    private lateinit var runtime: LinuxRuntimeManager
    private lateinit var terminal: TerminalProcessManager

    @Before
    fun setup() {
        rootfs = tempFolder.newFolder("linux-rootfs")
        File(rootfs, "home/tower/docs").mkdirs()
        File(rootfs, "home/tower/notes.md").writeText("hello")
        File(rootfs, "tmp").mkdirs()
        runtime = LinuxRuntimeManager(
            rootfsDir = rootfs,
            nativeLibDir = null,
            systemShellPath = "/bin/sh",
            deviceAbis = listOf("arm64-v8a")
        )
        terminal = TerminalProcessManager(runtime, rootfs)
    }

    @Test
    fun `executes uname and MOBILE_TOWER_READY self test`() {
        val selfTest = runtime.runSelfTest()
        assertTrue("Expected self test to pass: ${selfTest.stderr}", selfTest.passed)
        assertEquals(0, selfTest.exitCode)
        assertTrue(selfTest.stdout.contains("MOBILE_TOWER_READY"))
    }

    @Test
    fun `enforces command timeout and captures stderr`() {
        val res = runtime.executeCommand("sleep 3", "/home/tower", timeoutMs = 500L)
        assertTrue(res.timedOut)
        assertEquals(124, res.exitCode)

        val errRes = runtime.executeCommand("echo oops >&2; exit 7", "/home/tower")
        assertEquals(7, errRes.exitCode)
        assertTrue(errRes.stderr.contains("oops"))
    }

    @Test
    fun `terminal tracks sessions, cd, pwd, autocomplete, and refuses pwsh when missing`() {
        val s1 = terminal.createSession("Work", "/home/tower")
        val cdRes = terminal.execute(s1.id, "cd docs")
        assertEquals(0, cdRes.exitCode)
        assertEquals("/home/tower/docs", cdRes.cwd)

        val pwdRes = terminal.execute(s1.id, "pwd")
        assertEquals("/home/tower/docs", pwdRes.stdout.trim())

        val badCd = terminal.execute(s1.id, "cd /nonexistent_dir_xyz")
        assertEquals(1, badCd.exitCode)
        assertFalse(badCd.stderr.isBlank())

        val completions = terminal.suggestCompletions(s1.id, "cat ")
        assertTrue(completions.isEmpty())

        terminal.execute(s1.id, "cd /home/tower")
        val rootCompletions = terminal.suggestCompletions(s1.id, "cat no")
        assertTrue(rootCompletions.contains("notes.md"))

        var pwshThrew = false
        try {
            terminal.createSession("PowerShell", "/home/tower", shellPreference = "pwsh")
        } catch (_: IllegalStateException) {
            pwshThrew = true
        }
        assertTrue("Must refuse pwsh session unless binary is actually installed", pwshThrew)
    }

    @Test
    fun `interactive shell streams real stdin and stdout`() {
        val session = terminal.createSession("Interactive", "/home/tower", startInteractive = true)
        terminal.writeInteractiveInput(session.id, "echo STREAM_OK_123\n")
        var collected = ""
        val deadline = System.currentTimeMillis() + 3000L
        var offset = 0
        while (System.currentTimeMillis() < deadline && !collected.contains("STREAM_OK_123")) {
            val chunk = terminal.readInteractiveOutput(session.id, offset)
            offset = chunk.nextOffset
            collected += chunk.data
            if (!collected.contains("STREAM_OK_123")) Thread.sleep(50)
        }
        assertTrue("Expected interactive output, got: $collected", collected.contains("STREAM_OK_123"))
        assertTrue(terminal.closeSession(session.id))
    }

    @Test
    fun `detects PROOT_ALPINE mode when proot binary and alpine rootfs are present`() {
        val libDir = tempFolder.newFolder("native-libs")
        val proot = File(libDir, "libproot.so").apply {
            writeText("#!/bin/sh\necho mock-not-executed")
            setExecutable(true)
        }
        val loader = File(libDir, "libproot_loader.so").apply {
            writeText("")
            setExecutable(true)
        }
        File(rootfs, "bin").mkdirs()
        File(rootfs, "bin/sh").apply {
            writeText("")
            setExecutable(true)
        }
        File(rootfs, ".mobile-tower-installed").writeText("alpine-minirootfs-3.21.3-aarch64")

        val prootRuntime = LinuxRuntimeManager(
            rootfsDir = rootfs,
            nativeLibDir = libDir,
            systemShellPath = "/bin/sh",
            deviceAbis = listOf("arm64-v8a")
        )
        val st = prootRuntime.status()
        assertTrue(proot.exists() && loader.exists())
        assertEquals(RuntimeMode.PROOT_ALPINE, st.mode)
        assertTrue(st.prootBundled)
        assertTrue(st.prootLoaderBundled)
        assertTrue(st.alpineInstalled)
    }
}
