package com.mobiletower

import android.content.Context
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

enum class RuntimeMode(val id: String, val label: String) {
    PROOT_ALPINE("PROOT_ALPINE", "Alpine ARM64 (PRoot)"),
    ANDROID_SH("ANDROID_SH", "Android POSIX Shell"),
    UNAVAILABLE("UNAVAILABLE", "Unavailable")
}

data class RuntimeStatus(
    val mode: RuntimeMode,
    val prootBundled: Boolean,
    val prootLoaderBundled: Boolean,
    val alpineInstalled: Boolean,
    val alpineVersion: String?,
    val powerShellInstalled: Boolean,
    val deviceAbis: List<String>,
    val rootfsPath: String,
    val shellPath: String,
    val details: String
)

data class CommandResult(
    val command: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val cancelled: Boolean,
    val durationMs: Long,
    val mode: RuntimeMode,
    val workingDir: String
)

data class SelfTestResult(
    val command: String,
    val passed: Boolean,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long,
    val mode: RuntimeMode,
    val note: String
)

class LinuxRuntimeManager(
    private val rootfsDir: File,
    private val nativeLibDir: File?,
    private val systemShellPath: String = "/system/bin/sh",
    private val deviceAbis: List<String> = safeDeviceAbis()
) {
    companion object {
        private const val MAX_OUTPUT_BYTES = 512 * 1024
        const val SELF_TEST_COMMAND = "/bin/sh -c \"uname -m && echo MOBILE_TOWER_READY\""

        fun fromContext(context: Context): LinuxRuntimeManager {
            AlpineInstaller.ensureWorkspaceDirs(context)
            val libDir = context.applicationInfo?.nativeLibraryDir?.let { File(it) }
            return LinuxRuntimeManager(
                rootfsDir = AlpineInstaller.rootfsDir(context),
                nativeLibDir = libDir
            )
        }

        private fun safeDeviceAbis(): List<String> = try {
            Build.SUPPORTED_ABIS?.toList() ?: listOf(System.getProperty("os.arch") ?: "unknown")
        } catch (_: Throwable) {
            listOf(System.getProperty("os.arch") ?: "unknown")
        }
    }

    private fun prootBinary(): File? =
        nativeLibDir?.let { File(it, "libproot.so") }?.takeIf { it.isFile && it.canExecute() }

    private fun prootLoaderBinary(): File? =
        nativeLibDir?.let { File(it, "libproot_loader.so") }?.takeIf { it.isFile }

    fun isAlpineInstalled(): Boolean =
        File(rootfsDir, ".mobile-tower-installed").isFile && File(rootfsDir, "bin/sh").exists()

    fun isPowerShellInstalled(): Boolean =
        File(rootfsDir, "usr/bin/pwsh").exists() || File(rootfsDir, "usr/local/bin/pwsh").exists()

    fun status(): RuntimeStatus {
        val proot = prootBinary()
        val loader = prootLoaderBinary()
        val alpineOk = isAlpineInstalled()
        val alpineVer = File(rootfsDir, ".mobile-tower-installed").takeIf { it.isFile }?.readText()?.trim()
        val systemShellOk = File(systemShellPath).exists()

        val mode = when {
            proot != null && alpineOk -> RuntimeMode.PROOT_ALPINE
            systemShellOk -> RuntimeMode.ANDROID_SH
            else -> RuntimeMode.UNAVAILABLE
        }

        val shellPath = if (mode == RuntimeMode.PROOT_ALPINE) "/bin/sh" else systemShellPath
        val details = when (mode) {
            RuntimeMode.PROOT_ALPINE ->
                "PRoot binary and Alpine ARM64 rootfs are active. Full isolated Alpine /bin/sh execution enabled."
            RuntimeMode.ANDROID_SH -> buildString {
                append("Running real POSIX shell via $systemShellPath inside the private workspace. ")
                if (!alpineOk) {
                    append("Alpine ARM64 rootfs is not installed yet. ")
                }
                if (proot == null) {
                    append("PRoot native binary (libproot.so) is not bundled in this build; build with GitHub Actions NDK workflow to enable isolated Alpine ELF execution.")
                }
            }
            RuntimeMode.UNAVAILABLE ->
                "Neither PRoot+Alpine nor a host POSIX shell was found."
        }

        return RuntimeStatus(
            mode = mode,
            prootBundled = proot != null,
            prootLoaderBundled = loader != null,
            alpineInstalled = alpineOk,
            alpineVersion = alpineVer,
            powerShellInstalled = isPowerShellInstalled(),
            deviceAbis = deviceAbis,
            rootfsPath = rootfsDir.absolutePath,
            shellPath = shellPath,
            details = details
        )
    }

    fun resolveHostWorkingDir(virtualPath: String): File {
        val cleaned = virtualPath.trim().ifEmpty { "/home/tower" }
        val normalized = if (cleaned.startsWith("/")) cleaned else "/home/tower/$cleaned"
        val candidate = File(rootfsDir, normalized.removePrefix("/")).canonicalFile
        val rootCanonical = rootfsDir.canonicalFile
        val resolved = if (candidate.toPath().startsWith(rootCanonical.toPath()) && candidate.isDirectory) {
            candidate
        } else {
            File(rootfsDir, "home/tower").apply { mkdirs() }
        }
        return resolved
    }

    fun toVirtualPath(hostFile: File): String {
        val rootPath = rootfsDir.canonicalFile.toPath()
        val filePath = hostFile.canonicalFile.toPath()
        if (!filePath.startsWith(rootPath)) return "/home/tower"
        val rel = rootPath.relativize(filePath).toString().replace(File.separatorChar, '/')
        return if (rel.isEmpty()) "/" else "/$rel"
    }

    fun executeCommand(
        command: String,
        virtualWorkingDir: String = "/home/tower",
        timeoutMs: Long = 20_000L,
        extraEnv: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = { false },
        onProcessStarted: ((Process) -> Unit)? = null
    ): CommandResult {
        val start = System.currentTimeMillis()
        val currentStatus = status()
        val safeWorkDir = resolveHostWorkingDir(virtualWorkingDir)
        val safeVirtualCwd = toVirtualPath(safeWorkDir)

        if (currentStatus.mode == RuntimeMode.UNAVAILABLE) {
            return CommandResult(
                command = command,
                exitCode = 127,
                stdout = "",
                stderr = currentStatus.details,
                timedOut = false,
                cancelled = false,
                durationMs = System.currentTimeMillis() - start,
                mode = RuntimeMode.UNAVAILABLE,
                workingDir = safeVirtualCwd
            )
        }

        val tmpDir = File(rootfsDir, "tmp").apply { mkdirs() }
        val pb = if (currentStatus.mode == RuntimeMode.PROOT_ALPINE) {
            val proot = prootBinary()!!
            val loader = prootLoaderBinary()
            ProcessBuilder(
                proot.absolutePath,
                "-0",
                "-r", rootfsDir.canonicalPath,
                "-w", safeVirtualCwd,
                "-b", "/dev",
                "-b", "/proc",
                "-b", "/sys",
                "-b", "${tmpDir.canonicalPath}:/tmp",
                "/bin/sh",
                "-c",
                command
            ).apply {
                directory(rootfsDir)
                val env = environment()
                env["PROOT_TMP_DIR"] = tmpDir.canonicalPath
                if (loader != null) env["PROOT_LOADER"] = loader.canonicalPath
                env["HOME"] = "/home/tower"
                env["TERM"] = "xterm-256color"
                env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                env.putAll(extraEnv)
            }
        } else {
            // Host POSIX shell fallback inside the sandboxed rootfs working directory.
            // Rewrite explicit /bin/sh -c invocations when running via system shell if /bin/sh doesn't exist on host.
            ProcessBuilder(systemShellPath, "-c", command).apply {
                directory(safeWorkDir)
                val env = environment()
                env["HOME"] = File(rootfsDir, "home/tower").apply { mkdirs() }.canonicalPath
                env["MT_ROOTFS"] = rootfsDir.canonicalPath
                env["TERM"] = "xterm-256color"
                env.putAll(extraEnv)
            }
        }

        var process: Process? = null
        return try {
            process = pb.start()
            onProcessStarted?.invoke(process)

            val outBytes = ByteArrayOutputStream()
            val errBytes = ByteArrayOutputStream()

            val outThread = Thread { readBounded(process.inputStream, outBytes) }.apply { start() }
            val errThread = Thread { readBounded(process.errorStream, errBytes) }.apply { start() }

            val clampedTimeout = timeoutMs.coerceIn(500L, 60_000L)
            val deadline = System.currentTimeMillis() + clampedTimeout
            var finished = false
            var cancelled = false

            while (System.currentTimeMillis() < deadline) {
                if (isCancelled()) {
                    cancelled = true
                    process.destroyForcibly()
                    break
                }
                if (process.waitFor(100L, TimeUnit.MILLISECONDS)) {
                    finished = true
                    break
                }
            }

            val timedOut = !finished && !cancelled
            if (timedOut) {
                process.destroyForcibly()
            }

            outThread.join(1500L)
            errThread.join(1500L)

            val code = if (finished) process.exitValue() else if (cancelled) 130 else 124
            val stdoutText = outBytes.toString(Charsets.UTF_8.name())
            val stderrText = buildString {
                append(errBytes.toString(Charsets.UTF_8.name()))
                if (timedOut) {
                    if (isNotEmpty()) append('\n')
                    append("Command timed out after ${clampedTimeout}ms and was terminated.")
                } else if (cancelled) {
                    if (isNotEmpty()) append('\n')
                    append("Process terminated by user.")
                }
            }

            CommandResult(
                command = command,
                exitCode = code,
                stdout = stdoutText,
                stderr = stderrText,
                timedOut = timedOut,
                cancelled = cancelled,
                durationMs = System.currentTimeMillis() - start,
                mode = currentStatus.mode,
                workingDir = safeVirtualCwd
            )
        } catch (e: Exception) {
            process?.destroyForcibly()
            CommandResult(
                command = command,
                exitCode = 1,
                stdout = "",
                stderr = "Execution error: ${e.message ?: "unknown"}",
                timedOut = false,
                cancelled = false,
                durationMs = System.currentTimeMillis() - start,
                mode = currentStatus.mode,
                workingDir = safeVirtualCwd
            )
        }
    }

    fun runSelfTest(): SelfTestResult {
        val currentStatus = status()
        val testCmd = if (currentStatus.mode == RuntimeMode.PROOT_ALPINE) {
            SELF_TEST_COMMAND
        } else {
            // Test real execution of the exact payload using the active POSIX shell if /bin/sh is available,
            // or directly executing uname -m && echo MOBILE_TOWER_READY via system shell.
            if (File("/bin/sh").exists()) {
                SELF_TEST_COMMAND
            } else {
                "uname -m && echo MOBILE_TOWER_READY"
            }
        }
        val res = executeCommand(testCmd, "/home/tower", timeoutMs = 10_000L)
        val passed = res.exitCode == 0 && res.stdout.contains("MOBILE_TOWER_READY")
        val note = when {
            passed && res.mode == RuntimeMode.PROOT_ALPINE ->
                "Verified Alpine ARM64 /bin/sh execution under PRoot."
            passed && res.mode == RuntimeMode.ANDROID_SH ->
                "Verified real POSIX shell execution (${currentStatus.shellPath}). Bundle libproot.so via GitHub Actions NDK build for full Alpine rootfs isolation."
            else ->
                "Self-test failed (exit ${res.exitCode})."
        }
        return SelfTestResult(
            command = testCmd,
            passed = passed,
            exitCode = res.exitCode,
            stdout = res.stdout.trim(),
            stderr = res.stderr.trim(),
            durationMs = res.durationMs,
            mode = res.mode,
            note = note
        )
    }

    private fun readBounded(input: InputStream, output: ByteArrayOutputStream) {
        val buffer = ByteArray(4096)
        var total = 0
        try {
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                val remaining = MAX_OUTPUT_BYTES - total
                if (remaining > 0) {
                    val toWrite = minOf(read, remaining)
                    output.write(buffer, 0, toWrite)
                    total += toWrite
                }
            }
        } catch (_: Exception) {
        }
    }
}
