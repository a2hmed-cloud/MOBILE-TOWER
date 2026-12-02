package com.mobiletower

import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class TerminalSession(
    val id: String,
    var title: String,
    var cwd: String,
    val createdAt: Long = System.currentTimeMillis(),
    val history: MutableList<String> = mutableListOf(),
    @Volatile var activeProcess: Process? = null,
    val cancelFlag: AtomicBoolean = AtomicBoolean(false)
)

data class TerminalExecResponse(
    val sessionId: String,
    val cwd: String,
    val command: String,
    val translatedCommand: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val cancelled: Boolean,
    val durationMs: Long,
    val mode: RuntimeMode
)

class TerminalProcessManager(
    private val runtime: LinuxRuntimeManager,
    private val rootfsDir: File
) {
    private val sessions = ConcurrentHashMap<String, TerminalSession>()

    private val commonCommands = listOf(
        "pwd", "ls", "ls -la", "cd", "mkdir", "touch", "cp", "mv", "rm",
        "cat", "grep", "find", "ps", "df -h", "free", "uname -a", "whoami",
        "id", "echo", "head", "tail", "wc", "sort", "uniq", "chmod", "clear", "help",
        "Get-Location", "Get-ChildItem", "Set-Location", "New-Item",
        "Copy-Item", "Move-Item", "Remove-Item", "Get-Content", "Select-String", "Get-Process"
    )

    fun listSessions(): List<TerminalSession> {
        if (sessions.isEmpty()) createSession("Session 1")
        return sessions.values.sortedBy { it.createdAt }
    }

    fun createSession(title: String? = null, initialCwd: String = "/home/tower"): TerminalSession {
        val safeCwd = normalizeVirtualPath(initialCwd)
        val id = "term-" + UUID.randomUUID().toString().take(8)
        val count = sessions.size + 1
        val session = TerminalSession(
            id = id,
            title = title?.takeIf { it.isNotBlank() } ?: "Shell $count",
            cwd = safeCwd
        )
        sessions[id] = session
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
        removed.activeProcess?.destroyForcibly()
        return true
    }

    fun terminateRunningCommand(sessionId: String): Boolean {
        val session = sessions[sessionId] ?: return false
        session.cancelFlag.set(true)
        session.activeProcess?.destroyForcibly()
        return true
    }

    fun execute(sessionId: String?, rawCommand: String, timeoutMs: Long = 20_000L): TerminalExecResponse {
        val session = getOrCreateSession(sessionId)
        val trimmed = rawCommand.trim()
        val mode = runtime.status().mode

        if (trimmed.isEmpty()) {
            return TerminalExecResponse(
                sessionId = session.id,
                cwd = session.cwd,
                command = rawCommand,
                translatedCommand = "",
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

        // Handle built-in shell help honestly
        if (trimmed == "help" || trimmed == "Get-Help") {
            val psStatus = if (runtime.isPowerShellInstalled()) "pwsh installed" else "pwsh not installed (PowerShell-inspired Linux shell wrapper)"
            return TerminalExecResponse(
                sessionId = session.id,
                cwd = session.cwd,
                command = trimmed,
                translatedCommand = trimmed,
                exitCode = 0,
                stdout = buildString {
                    appendLine("MOBILE TOWER Terminal · ${runtime.status().mode.label}")
                    appendLine("PowerShell status: $psStatus")
                    appendLine()
                    appendLine("Supported Linux commands: pwd, ls, cd, mkdir, touch, cp, mv, rm, cat, grep, find, ps, df, free, uname, echo, env")
                    appendLine("PowerShell-style aliases: Get-Location (pwd), Get-ChildItem (ls -la), Set-Location (cd), New-Item (touch), Copy-Item (cp), Move-Item (mv), Remove-Item (rm), Get-Content (cat), Select-String (grep), Get-Process (ps)")
                },
                stderr = "",
                timedOut = false,
                cancelled = false,
                durationMs = 1,
                mode = mode
            )
        }

        val translated = translatePowerShellAlias(trimmed)

        // Handle standalone `cd` or `cd <target>`
        if (translated == "cd" || translated.startsWith("cd ")) {
            val targetArg = if (translated == "cd") "/home/tower" else translated.removePrefix("cd").trim()
            val resolved = resolveTargetDir(session.cwd, targetArg)
            return if (resolved != null) {
                session.cwd = resolved
                TerminalExecResponse(
                    sessionId = session.id,
                    cwd = session.cwd,
                    command = trimmed,
                    translatedCommand = translated,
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
                    command = trimmed,
                    translatedCommand = translated,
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

        // Rewrite `free` cleanly if on Android host shell where `free` might not exist or needs /proc/meminfo
        val effectiveCmd = prepareSafeCommand(translated, session.cwd, mode)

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
            command = trimmed,
            translatedCommand = translated,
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

        // If completing the first token (command name)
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

        // Complete files/directories in session.cwd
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

    private fun translatePowerShellAlias(cmd: String): String {
        val parts = cmd.split(Regex("\\s+"), limit = 2)
        val head = parts[0]
        val rest = parts.getOrElse(1) { "" }
        val mapped = when (head.lowercase()) {
            "get-location", "gl" -> "pwd"
            "get-childitem", "gci", "dir" -> if (rest.isEmpty()) "ls -la" else "ls -la $rest"
            "set-location", "sl" -> if (rest.isEmpty()) "cd" else "cd $rest"
            "new-item", "ni" -> if (rest.isEmpty()) "touch" else "touch $rest"
            "copy-item", "cpi" -> if (rest.isEmpty()) "cp" else "cp $rest"
            "move-item", "mi" -> if (rest.isEmpty()) "mv" else "mv $rest"
            "remove-item", "ri" -> if (rest.isEmpty()) "rm" else "rm -r $rest"
            "get-content", "gc" -> if (rest.isEmpty()) "cat" else "cat $rest"
            "select-string", "sls" -> if (rest.isEmpty()) "grep" else "grep $rest"
            "get-process", "gps" -> if (rest.isEmpty()) "ps" else "ps $rest"
            else -> return cmd
        }
        return mapped
    }

    private fun prepareSafeCommand(cmd: String, cwd: String, mode: RuntimeMode): String {
        if (mode == RuntimeMode.ANDROID_SH) {
            // In Android host shell mode, map `pwd` to virtual cwd and `free` safely if toybox lacks it
            if (cmd == "pwd") {
                return "printf '%s\\n' '$cwd'"
            }
        }
        return cmd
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
