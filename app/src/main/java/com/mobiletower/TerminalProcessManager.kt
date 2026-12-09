package com.mobiletower

import java.io.BufferedWriter
import java.io.File
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class TerminalSession(
    val id: String,
    var title: String,
    var cwd: String,
    var shellName: String,
    val createdAt: Long = System.currentTimeMillis(),
    val history: MutableList<String> = mutableListOf(),
    @Volatile var activeProcess: Process? = null,
    val cancelFlag: AtomicBoolean = AtomicBoolean(false),
    // Persistent interactive shell fields
    @Volatile var shellProcess: Process? = null,
    @Volatile var shellWriter: BufferedWriter? = null,
    val outputBuffer: StringBuilder = StringBuilder(),
    var baseOffset: Int = 0
)

data class TerminalExecResponse(
    val sessionId: String,
    val cwd: String,
    val shellName: String,
    val command: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val cancelled: Boolean,
    val durationMs: Long,
    val mode: RuntimeMode
)

data class TerminalStreamChunk(
    val sessionId: String,
    val shellName: String,
    val alive: Boolean,
    val offset: Int,
    val nextOffset: Int,
    val data: String
)

class TerminalProcessManager(
    private val runtime: LinuxRuntimeManager,
    private val rootfsDir: File
) {
    companion object {
        private const val MAX_SCROLLBACK_CHARS = 256 * 1024
    }

    private val sessions = ConcurrentHashMap<String, TerminalSession>()

    private val commonCommands = listOf(
        "pwd", "ls", "ls -la", "cd", "mkdir", "touch", "cp", "mv", "rm",
        "cat", "grep", "find", "ps", "df -h", "free", "uname -a", "whoami",
        "id", "echo", "head", "tail", "wc", "sort", "uniq", "chmod", "apk", "clear", "help"
    )

    fun listSessions(): List<TerminalSession> {
        if (sessions.isEmpty()) createSession("Terminal 1")
        return sessions.values.sortedBy { it.createdAt }
    }

    fun createSession(
        title: String? = null,
        initialCwd: String = "/home/tower",
        shellPreference: String = "auto",
        startInteractive: Boolean = false
    ): TerminalSession {
        val safeCwd = normalizeVirtualPath(initialCwd)
        val id = "term-" + UUID.randomUUID().toString().take(8)
        val count = sessions.size + 1
        val st = runtime.status()
        val chosenLabel = when {
            shellPreference == "pwsh" && st.powerShellInstalled -> "pwsh"
            shellPreference == "pwsh" && !st.powerShellInstalled ->
                throw IllegalStateException("PowerShell (pwsh) is not installed.")
            else -> st.defaultShellName
        }

        val session = TerminalSession(
            id = id,
            title = title?.takeIf { it.isNotBlank() } ?: "Terminal $count",
            cwd = safeCwd,
            shellName = chosenLabel
        )
        sessions[id] = session
        if (startInteractive) {
            ensureInteractiveShell(session, shellPreference)
        }
        return session
    }

    fun getOrCreateSession(sessionId: String?): TerminalSession {
        if (!sessionId.isNullOrBlank()) {
            sessions[sessionId]?.let { return it }
        }
        return listSessions().first()
    }

    fun closeSession(sessionId: String): Boolean {
        val removed = sessions.remove(sessionId) ?: return false
        removed.cancelFlag.set(true)
        try { removed.activeProcess?.destroyForcibly() } catch (_: Exception) {}
        try { removed.shellWriter?.close() } catch (_: Exception) {}
        try { removed.shellProcess?.destroyForcibly() } catch (_: Exception) {}
        return true
    }

    fun terminateRunningCommand(sessionId: String): Boolean {
        val session = sessions[sessionId] ?: return false
        session.cancelFlag.set(true)
        session.activeProcess?.destroyForcibly()
        session.shellProcess?.let { proc ->
            if (proc.isAlive) {
                try {
                    session.shellWriter?.write("\u0003")
                    session.shellWriter?.flush()
                } catch (_: Exception) {}
            }
        }
        return true
    }

    fun ensureInteractiveShell(session: TerminalSession, shellPreference: String = "auto") {
        val existing = session.shellProcess
        if (existing != null && existing.isAlive) return

        val (proc, shellLabel) = runtime.spawnInteractiveShell(session.cwd, shellPreference)
        session.shellProcess = proc
        session.shellName = shellLabel
        session.shellWriter = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))

        Thread({
            val buf = CharArray(4096)
            try {
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        val read = reader.read(buf)
                        if (read < 0) break
                        appendScrollback(session, String(buf, 0, read))
                    }
                }
            } catch (_: Exception) {
            } finally {
                val exit = try { proc.waitFor() } catch (_: Exception) { -1 }
                appendScrollback(session, "\n[shell exited with status $exit]\n")
            }
        }, "mt-shell-reader-${session.id}").apply {
            isDaemon = true
            start()
        }
    }

    fun writeInteractiveInput(sessionId: String?, text: String): TerminalSession {
        val session = getOrCreateSession(sessionId)
        ensureInteractiveShell(session)
        val writer = session.shellWriter ?: throw IllegalStateException("Shell stdin unavailable")
        synchronized(writer) {
            writer.write(text)
            writer.flush()
        }
        return session
    }

    fun readInteractiveOutput(sessionId: String?, sinceOffset: Int): TerminalStreamChunk {
        val session = getOrCreateSession(sessionId)
        synchronized(session.outputBuffer) {
            val totalEnd = session.baseOffset + session.outputBuffer.length
            val safeSince = sinceOffset.coerceIn(session.baseOffset, totalEnd)
            val startIdx = safeSince - session.baseOffset
            val chunk = session.outputBuffer.substring(startIdx)
            return TerminalStreamChunk(
                sessionId = session.id,
                shellName = session.shellName,
                alive = session.shellProcess?.isAlive == true,
                offset = safeSince,
                nextOffset = totalEnd,
                data = chunk
            )
        }
    }

    fun signalSession(sessionId: String?, signal: String): Boolean {
        val session = getOrCreateSession(sessionId)
        return when (signal.uppercase()) {
            "SIGINT" -> {
                terminateRunningCommand(session.id)
                true
            }
            "SIGKILL", "RESTART" -> {
                try { session.shellWriter?.close() } catch (_: Exception) {}
                try { session.shellProcess?.destroyForcibly() } catch (_: Exception) {}
                session.shellProcess = null
                session.shellWriter = null
                if (signal.uppercase() == "RESTART") ensureInteractiveShell(session)
                true
            }
            else -> false
        }
    }

    fun execute(sessionId: String?, rawCommand: String, timeoutMs: Long = 20_000L): TerminalExecResponse {
        val session = getOrCreateSession(sessionId)
        val trimmed = rawCommand.trim()
        val st = runtime.status()
        val mode = st.mode
        session.shellName = st.defaultShellName

        if (trimmed.isEmpty()) {
            return TerminalExecResponse(
                sessionId = session.id,
                cwd = session.cwd,
                shellName = session.shellName,
                command = rawCommand,
                exitCode = 0,
                stdout = "",
                stderr = "",
                timedOut = false,
                cancelled = false,
                durationMs = 0,
                mode = mode
            )
        }

        synchronized(session.history) {
            if (session.history.lastOrNull() != trimmed) {
                session.history.add(trimmed)
                if (session.history.size > 200) session.history.removeAt(0)
            }
        }

        if (trimmed == "help") {
            val pwshLine = if (st.powerShellInstalled) {
                "PowerShell (pwsh): installed (select pwsh tab to launch)"
            } else {
                "PowerShell (pwsh): not installed (defaulting to ${st.defaultShellName})"
            }
            return TerminalExecResponse(
                sessionId = session.id,
                cwd = session.cwd,
                shellName = session.shellName,
                command = trimmed,
                exitCode = 0,
                stdout = buildString {
                    appendLine("MOBILE TOWER Terminal · ${st.mode.label} (${st.defaultShellName})")
                    appendLine(pwshLine)
                    appendLine("Commands run directly on the Linux host inside ${session.cwd}.")
                    appendLine("Shortcuts: Tab (autocomplete), Up/Down (history), Ctrl+L (clear), Ctrl+C (stop)")
                },
                stderr = "",
                timedOut = false,
                cancelled = false,
                durationMs = 1,
                mode = mode
            )
        }

        if (trimmed == "cd" || trimmed.startsWith("cd ")) {
            val targetArg = if (trimmed == "cd") "/home/tower" else trimmed.removePrefix("cd").trim()
            val resolved = resolveTargetDir(session.cwd, targetArg)
            return if (resolved != null) {
                session.cwd = resolved
                TerminalExecResponse(
                    sessionId = session.id,
                    cwd = session.cwd,
                    shellName = session.shellName,
                    command = trimmed,
                    exitCode = 0,
                    stdout = "",
                    stderr = "",
                    timedOut = false,
                    cancelled = false,
                    durationMs = 1,
                    mode = mode
                )
            } else {
                TerminalExecResponse(
                    sessionId = session.id,
                    cwd = session.cwd,
                    shellName = session.shellName,
                    command = trimmed,
                    exitCode = 1,
                    stdout = "",
                    stderr = "cd: no such directory inside workspace: $targetArg",
                    timedOut = false,
                    cancelled = false,
                    durationMs = 1,
                    mode = mode
                )
            }
        }

        val effectiveCmd = if (mode == RuntimeMode.ANDROID_SH && trimmed == "pwd") {
            "printf '%s\\n' '${session.cwd}'"
        } else {
            trimmed
        }

        session.cancelFlag.set(false)
        val result = runtime.executeCommand(
            command = effectiveCmd,
            virtualWorkingDir = session.cwd,
            timeoutMs = timeoutMs,
            isCancelled = { session.cancelFlag.get() },
            onProcessStarted = { proc -> session.activeProcess = proc }
        )
        session.activeProcess = null

        return TerminalExecResponse(
            sessionId = session.id,
            cwd = session.cwd,
            shellName = session.shellName,
            command = trimmed,
            exitCode = result.exitCode,
            stdout = rewriteHostPathsInOutput(result.stdout, mode),
            stderr = rewriteHostPathsInOutput(result.stderr, mode),
            timedOut = result.timedOut,
            cancelled = result.cancelled,
            durationMs = result.durationMs,
            mode = result.mode
        )
    }

    fun suggestCompletions(sessionId: String?, prefix: String): List<String> {
        val session = getOrCreateSession(sessionId)
        val trimmed = prefix.trimStart()
        val parts = trimmed.split(Regex("\\s+"))

        if (parts.size <= 1 && !trimmed.contains('/')) {
            val token = parts.firstOrNull().orEmpty()
            val binDirs = listOf(
                File(rootfsDir, "bin"),
                File(rootfsDir, "usr/bin"),
                File("/system/bin")
            )
            val bins = binDirs
                .filter { it.isDirectory }
                .flatMap { dir -> dir.listFiles()?.map { it.name } ?: emptyList() }
            val all = (commonCommands + bins).distinct()
            return all.filter { it.startsWith(token, ignoreCase = true) }.sorted().take(20)
        }

        val lastToken = if (prefix.endsWith(" ")) "" else parts.lastOrNull().orEmpty()
        val dirPrefix = if (lastToken.contains('/')) lastToken.substringBeforeLast('/') + "/" else ""
        val namePrefix = if (lastToken.contains('/')) lastToken.substringAfterLast('/') else lastToken
        val searchVirtualDir = resolveTargetDir(session.cwd, dirPrefix.ifEmpty { "." }) ?: session.cwd
        val hostDir = runtime.resolveHostWorkingDir(searchVirtualDir)
        val entries = hostDir.listFiles()?.map { entry ->
            val suffix = if (entry.isDirectory) "/" else ""
            dirPrefix + entry.name + suffix
        } ?: emptyList()

        return entries
            .filter { it.substringAfterLast('/').startsWith(namePrefix, ignoreCase = true) || namePrefix.isEmpty() }
            .sorted()
            .take(25)
    }

    private fun appendScrollback(session: TerminalSession, text: String) {
        synchronized(session.outputBuffer) {
            session.outputBuffer.append(text)
            if (session.outputBuffer.length > MAX_SCROLLBACK_CHARS) {
                val trimCount = session.outputBuffer.length - MAX_SCROLLBACK_CHARS
                session.outputBuffer.delete(0, trimCount)
                session.baseOffset += trimCount
            }
        }
    }

    private fun rewriteHostPathsInOutput(text: String, mode: RuntimeMode): String {
        if (mode != RuntimeMode.ANDROID_SH || text.isEmpty()) return text
        val rootPath = rootfsDir.canonicalPath
        return text.replace(rootPath, "")
    }

    fun normalizeVirtualPath(virtualPath: String): String {
        val expanded = when {
            virtualPath == "~" -> "/home/tower"
            virtualPath.startsWith("~/") -> "/home/tower/${virtualPath.removePrefix("~/")}"
            else -> virtualPath
        }
        val cleanParts = mutableListOf<String>()
        for (segment in expanded.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (cleanParts.isNotEmpty()) cleanParts.removeAt(cleanParts.lastIndex)
                else -> cleanParts.add(segment)
            }
        }
        return "/" + cleanParts.joinToString("/")
    }

    private fun resolveTargetDir(currentCwd: String, targetArg: String): String? {
        val unquoted = targetArg.trim().removeSurrounding("\"").removeSurrounding("'")
        val raw = when {
            unquoted.isEmpty() || unquoted == "~" -> "/home/tower"
            unquoted.startsWith("~/") -> "/home/tower/${unquoted.removePrefix("~/")}"
            unquoted.startsWith("/") -> unquoted
            else -> "${currentCwd.trimEnd('/')}/$unquoted"
        }
        val normalized = normalizeVirtualPath(raw)
        val hostCandidate = File(rootfsDir, normalized.removePrefix("/")).canonicalFile
        val rootCanonical = rootfsDir.canonicalFile
        if (!hostCandidate.toPath().startsWith(rootCanonical.toPath())) return null
        return if (hostCandidate.isDirectory) normalized else null
    }
}
