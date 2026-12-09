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
    val bashInstalled: Boolean,
    val powerShellInstalled: Boolean,
    val defaultShellName: String,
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
    private val deviceAbis: List<String> = safeDeviceAbis(),
    private val desktopRootfsDir: File? = null
) {
    companion object {
        private const val MAX_OUTPUT_BYTES = 512 * 1024
        const val SELF_TEST_COMMAND = "/bin/sh -c \"uname -m && echo MOBILE_TOWER_READY\""

        fun fromContext(context: Context): LinuxRuntimeManager {
            AlpineInstaller.ensureWorkspaceDirs(context)
            val libDir = context.applicationInfo?.nativeLibraryDir?.let { File(it) }
            return LinuxRuntimeManager(
                rootfsDir = AlpineInstaller.rootfsDir(context),
                nativeLibDir = libDir,
                desktopRootfsDir = UbuntuDesktopInstaller.rootfsDir(context)
            )
        }

        private fun safeDeviceAbis(): List<String> = try {
            Build.SUPPORTED_ABIS?.toList() ?: listOf(System.getProperty("os.arch") ?: "unknown")
        } catch (_: Throwable) {
            listOf(System.getProperty("os.arch") ?: "unknown")
        }
    }

    fun isProotBundled(): Boolean = prootBinary() != null

    fun getDesktopRootfsDir(): File? = desktopRootfsDir

    fun isDesktopRootfsInstalled(): Boolean =
        desktopRootfsDir?.let { UbuntuDesktopInstaller.isInstalled(it) } ?: false

    fun desktopRootfsVersion(): String? =
        desktopRootfsDir?.let { UbuntuDesktopInstaller.installedVersion(it) }

    private fun prootBinary(): File? =
        nativeLibDir?.let { File(it, "libproot.so") }?.takeIf { it.isFile && it.canExecute() }

    private fun prootLoaderBinary(): File? =
        nativeLibDir?.let { File(it, "libproot_loader.so") }?.takeIf { it.isFile }

    fun isAlpineInstalled(): Boolean =
        File(rootfsDir, ".mobile-tower-installed").isFile && File(rootfsDir, "bin/sh").exists()

    fun findBashGuestPath(): String? = when {
        File(rootfsDir, "bin/bash").exists() -> "/bin/bash"
        File(rootfsDir, "usr/bin/bash").exists() -> "/usr/bin/bash"
        else -> null
    }

    fun isBashInstalled(): Boolean = findBashGuestPath() != null

    fun findPowerShellGuestPath(): String? = when {
        File(rootfsDir, "usr/bin/pwsh").exists() -> "/usr/bin/pwsh"
        File(rootfsDir, "usr/local/bin/pwsh").exists() -> "/usr/local/bin/pwsh"
        File(rootfsDir, "opt/microsoft/powershell/7/pwsh").exists() -> "/opt/microsoft/powershell/7/pwsh"
        else -> null
    }

    fun isPowerShellInstalled(): Boolean = findPowerShellGuestPath() != null

    fun status(): RuntimeStatus {
        val proot = prootBinary()
        val loader = prootLoaderBinary()
        val alpineOk = isAlpineInstalled()
        val alpineVer = File(rootfsDir, ".mobile-tower-installed").takeIf { it.isFile }?.readText()?.trim()
        val systemShellOk = File(systemShellPath).exists()
        val bashOk = isBashInstalled()
        val pwshOk = isPowerShellInstalled()

        val mode = when {
            proot != null && alpineOk -> RuntimeMode.PROOT_ALPINE
            systemShellOk -> RuntimeMode.ANDROID_SH
            else -> RuntimeMode.UNAVAILABLE
        }

        val shellPath = when {
            mode == RuntimeMode.PROOT_ALPINE && bashOk -> findBashGuestPath()!!
            mode == RuntimeMode.PROOT_ALPINE -> "/bin/sh"
            else -> systemShellPath
        }
        val defaultShellName = when {
            mode == RuntimeMode.PROOT_ALPINE && bashOk -> "bash"
            mode == RuntimeMode.PROOT_ALPINE -> "ash"
            mode == RuntimeMode.ANDROID_SH -> "sh (Android)"
            else -> "none"
        }

        val details = when (mode) {
            RuntimeMode.PROOT_ALPINE ->
                "PRoot binary and Alpine ARM64 rootfs are active. Full isolated Linux execution enabled ($defaultShellName)."
            RuntimeMode.ANDROID_SH -> buildString {
                append("Running POSIX shell via $systemShellPath inside private workspace. ")
                if (!alpineOk) append("Alpine ARM64 rootfs is not installed yet. ")
                if (proot == null) append("PRoot native binary (libproot.so) is not bundled in this local build; use CI NDK build for full PRoot isolation.")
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
            bashInstalled = bashOk,
            powerShellInstalled = pwshOk,
            defaultShellName = defaultShellName,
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
        return if (candidate.toPath().startsWith(rootCanonical.toPath()) && candidate.isDirectory) {
            candidate
        } else {
            File(rootfsDir, "home/tower").apply { mkdirs() }
        }
    }

    fun toVirtualPath(hostFile: File): String {
        val rootPath = rootfsDir.canonicalFile.toPath()
        val filePath = hostFile.canonicalFile.toPath()
        if (!filePath.startsWith(rootPath)) return "/home/tower"
        val rel = rootPath.relativize(filePath).toString().replace(File.separatorChar, '/')
        return if (rel.isEmpty()) "/" else "/$rel"
    }

    fun spawnInteractiveShell(
        virtualWorkingDir: String = "/home/tower",
        shellPreference: String = "auto"
    ): Pair<Process, String> {
        val st = status()
        val safeWorkDir = resolveHostWorkingDir(virtualWorkingDir)
        val safeVirtualCwd = toVirtualPath(safeWorkDir)
        val tmpDir = File(rootfsDir, "tmp").apply { mkdirs() }

        if (shellPreference == "pwsh") {
            val pwsh = findPowerShellGuestPath()
                ?: throw IllegalStateException("PowerShell (pwsh) is not installed on this system.")
            if (st.mode != RuntimeMode.PROOT_ALPINE) {
                throw IllegalStateException("PowerShell requires PRoot + Alpine ARM64 runtime.")
            }
            val pb = buildProotProcessBuilder(
                guestWorkDir = safeVirtualCwd,
                tmpDir = tmpDir,
                args = listOf(pwsh, "-NoLogo"),
                extraEnv = emptyMap()
            ).apply { redirectErrorStream(true) }
            return pb.start() to "pwsh"
        }

        if (st.mode == RuntimeMode.PROOT_ALPINE) {
            val bashPath = findBashGuestPath()
            val chosenShell = when {
                shellPreference == "sh" -> "/bin/sh"
                bashPath != null -> bashPath
                else -> "/bin/sh"
            }
            val label = if (chosenShell.endsWith("bash")) "bash" else "ash"
            val args = if (chosenShell.endsWith("bash")) listOf(chosenShell, "--norc", "-i") else listOf(chosenShell, "-i")
            val pb = buildProotProcessBuilder(
                guestWorkDir = safeVirtualCwd,
                tmpDir = tmpDir,
                args = args,
                extraEnv = mapOf("PS1" to "")
            ).apply { redirectErrorStream(true) }
            return pb.start() to label
        }

        if (st.mode == RuntimeMode.ANDROID_SH) {
            val pb = ProcessBuilder(systemShellPath).apply {
                directory(safeWorkDir)
                redirectErrorStream(true)
                val env = environment()
                env["HOME"] = File(rootfsDir, "home/tower").apply { mkdirs() }.canonicalPath
                env["MT_ROOTFS"] = rootfsDir.canonicalPath
                env["TERM"] = "xterm-256color"
                env["PS1"] = ""
            }
            return pb.start() to "sh (Android)"
        }

        throw IllegalStateException("No compatible shell runtime available.")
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
            val shell = findBashGuestPath() ?: "/bin/sh"
            buildProotProcessBuilder(
                guestWorkDir = safeVirtualCwd,
                tmpDir = tmpDir,
                args = listOf(shell, "-c", command),
                extraEnv = extraEnv
            )
        } else {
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

            val clampedTimeout = timeoutMs.coerceIn(500L, 120_000L)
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
            if (timedOut) process.destroyForcibly()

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
        val testCmd = if (currentStatus.mode == RuntimeMode.PROOT_ALPINE || File("/bin/sh").exists()) {
            SELF_TEST_COMMAND
        } else {
            "uname -m && echo MOBILE_TOWER_READY"
        }
        val res = executeCommand(testCmd, "/home/tower", timeoutMs = 10_000L)
        val passed = res.exitCode == 0 && res.stdout.contains("MOBILE_TOWER_READY")
        val note = when {
            passed && res.mode == RuntimeMode.PROOT_ALPINE ->
                "Verified Alpine ARM64 /bin/sh execution under PRoot."
            passed && res.mode == RuntimeMode.ANDROID_SH ->
                "Verified real POSIX shell execution (${currentStatus.shellPath}). Bundle libproot.so via CI NDK build for PRoot Alpine isolation."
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

    fun buildDesktopProotProcessBuilder(
        guestWorkDir: String = "/home/tower",
        args: List<String>,
        extraEnv: Map<String, String> = emptyMap()
    ): ProcessBuilder {
        val targetRoot = desktopRootfsDir
            ?: throw IllegalStateException("Ubuntu Desktop container path is not configured.")
        if (!UbuntuDesktopInstaller.isInstalled(targetRoot)) {
            throw IllegalStateException("Ubuntu Desktop Base is not installed yet.")
        }
        if (prootBinary() == null) {
            throw IllegalStateException("PRoot native binary (libproot.so) is required to run Linux Desktop containers.")
        }
        val tmpDir = File(targetRoot, "tmp").apply { mkdirs() }
        val shmDir = File(tmpDir, "shm").apply { mkdirs() }
        val sharedHome = File(rootfsDir, "home/tower").apply { mkdirs() }
        File(targetRoot, "home/tower").mkdirs()

        return buildProotProcessBuilderForRoot(
            targetRoot = targetRoot,
            guestWorkDir = guestWorkDir,
            tmpDir = tmpDir,
            shmDir = shmDir,
            sharedHomeDir = sharedHome,
            args = args,
            extraEnv = extraEnv
        )
    }

    fun executeDesktopCommand(
        command: String,
        guestWorkDir: String = "/home/tower",
        timeoutMs: Long = 300_000L,
        extraEnv: Map<String, String> = emptyMap(),
        onLine: ((String) -> Unit)? = null
    ): CommandResult {
        val start = System.currentTimeMillis()
        val pb = buildDesktopProotProcessBuilder(
            guestWorkDir = guestWorkDir,
            args = listOf("/bin/sh", "-c", command),
            extraEnv = mapOf("DEBIAN_FRONTEND" to "noninteractive") + extraEnv
        ).apply { redirectErrorStream(true) }

        var process: Process? = null
        return try {
            process = pb.start()
            val outBytes = ByteArrayOutputStream()
            val readerThread = Thread {
                try {
                    process.inputStream.bufferedReader().use { br ->
                        while (true) {
                            val line = br.readLine() ?: break
                            onLine?.invoke(line)
                            if (outBytes.size() < MAX_OUTPUT_BYTES) {
                                outBytes.write((line + "\n").toByteArray(Charsets.UTF_8))
                            }
                        }
                    }
                } catch (_: Exception) {}
            }.apply { start() }

            val finished = process.waitFor(timeoutMs.coerceIn(5_000L, 1_500_000L), TimeUnit.MILLISECONDS)
            if (!finished) process.destroyForcibly()
            readerThread.join(2000L)
            val exit = if (finished) process.exitValue() else 124
            CommandResult(
                command = command,
                exitCode = exit,
                stdout = outBytes.toString(Charsets.UTF_8.name()),
                stderr = if (finished) "" else "Command timed out after ${timeoutMs}ms.",
                timedOut = !finished,
                cancelled = false,
                durationMs = System.currentTimeMillis() - start,
                mode = RuntimeMode.PROOT_ALPINE,
                workingDir = guestWorkDir
            )
        } catch (e: Exception) {
            process?.destroyForcibly()
            CommandResult(
                command = command,
                exitCode = 1,
                stdout = "",
                stderr = e.message ?: "Desktop execution failed",
                timedOut = false,
                cancelled = false,
                durationMs = System.currentTimeMillis() - start,
                mode = RuntimeMode.PROOT_ALPINE,
                workingDir = guestWorkDir
            )
        }
    }

    private fun buildProotProcessBuilder(
        guestWorkDir: String,
        tmpDir: File,
        args: List<String>,
        extraEnv: Map<String, String>
    ): ProcessBuilder {
        val shmDir = File(tmpDir, "shm").apply { mkdirs() }
        return buildProotProcessBuilderForRoot(
            targetRoot = rootfsDir,
            guestWorkDir = guestWorkDir,
            tmpDir = tmpDir,
            shmDir = shmDir,
            sharedHomeDir = null,
            args = args,
            extraEnv = extraEnv
        )
    }

    private fun buildProotProcessBuilderForRoot(
        targetRoot: File,
        guestWorkDir: String,
        tmpDir: File,
        shmDir: File,
        sharedHomeDir: File?,
        args: List<String>,
        extraEnv: Map<String, String>
    ): ProcessBuilder {
        val proot = prootBinary()!!
        val loader = prootLoaderBinary()
        val cmd = mutableListOf(
            proot.absolutePath,
            "--link2symlink",
            "-0",
            "-r", targetRoot.canonicalPath,
            "-w", guestWorkDir,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${tmpDir.canonicalPath}:/tmp",
            "-b", "${shmDir.canonicalPath}:/dev/shm"
        )
        if (sharedHomeDir != null) {
            cmd.add("-b")
            cmd.add("${sharedHomeDir.canonicalPath}:/home/tower")
        }
        cmd.addAll(args)
        return ProcessBuilder(cmd).apply {
            directory(targetRoot)
            val env = environment()
            env["PROOT_TMP_DIR"] = tmpDir.canonicalPath
            env["PROOT_NO_SECCOMP"] = "1"
            if (loader != null) env["PROOT_LOADER"] = loader.canonicalPath
            env["HOME"] = "/home/tower"
            env["USER"] = "tower"
            env["TERM"] = "xterm-256color"
            env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
            env.putAll(extraEnv)
        }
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
