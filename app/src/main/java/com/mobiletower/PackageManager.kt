package com.mobiletower

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

data class PackageSpec(
    val id: String,
    val name: String,
    val category: String, // "essential" | "browsers" | "utilities"
    val description: String,
    val approxSizeLabel: String,
    val approxSizeBytes: Long,
    val dependencies: List<String>,
    val kind: String, // "rootfs" | "core" | "apk" | "module"
    val apkPackage: String? = null,
    val verifyBinaryPaths: List<String> = emptyList(),
    val removable: Boolean = true,
    val defaultSelected: Boolean = false
)

data class PackageTaskState(
    val packageId: String,
    val action: String,
    var status: String, // "running" | "succeeded" | "failed"
    var message: String,
    val startedAt: Long = System.currentTimeMillis()
)

class PackageManager(
    private val rootfsDir: File,
    private val stateFile: File,
    private val runtimeManager: LinuxRuntimeManager,
    private val alpineInstallerAction: ((progress: (String) -> Unit) -> Unit)? = null,
    private val desktopRootfsDir: File? = runtimeManager.getDesktopRootfsDir(),
    private val ubuntuInstallerAction: ((progress: (String) -> Unit) -> Unit)? = null
) {
    companion object {
        fun fromContext(context: Context): PackageManager {
            val appCtx = context.applicationContext
            val root = AlpineInstaller.rootfsDir(appCtx)
            val state = File(appCtx.filesDir, "package-state.json")
            val rt = LinuxRuntimeManager.fromContext(appCtx)
            return PackageManager(
                rootfsDir = root,
                stateFile = state,
                runtimeManager = rt,
                alpineInstallerAction = { progress -> AlpineInstaller.install(appCtx, progress) },
                desktopRootfsDir = UbuntuDesktopInstaller.rootfsDir(appCtx),
                ubuntuInstallerAction = { progress -> UbuntuDesktopInstaller.install(appCtx, progress) }
            )
        }
    }

    val catalog: List<PackageSpec> = listOf(
        // Essential
        PackageSpec(
            id = "linux-base",
            name = "Linux Base Environment",
            category = "essential",
            description = "Official Alpine Linux ARM64 minirootfs (/bin/sh, apk, core utilities).",
            approxSizeLabel = "8 MB",
            approxSizeBytes = 8L * 1024L * 1024L,
            dependencies = emptyList(),
            kind = "rootfs",
            removable = false,
            defaultSelected = true
        ),
        PackageSpec(
            id = "desktop-shell",
            name = "Desktop Shell",
            category = "essential",
            description = "Glass menu bar, Dock, window manager, Spotlight launcher, and notifications.",
            approxSizeLabel = "1 MB",
            approxSizeBytes = 1024L * 1024L,
            dependencies = listOf("linux-base"),
            kind = "core",
            removable = false,
            defaultSelected = true
        ),
        PackageSpec(
            id = "file-manager",
            name = "File Manager",
            category = "essential",
            description = "Real Linux filesystem explorer with multi-select, search, upload, and previews.",
            approxSizeLabel = "1 MB",
            approxSizeBytes = 1024L * 1024L,
            dependencies = listOf("desktop-shell"),
            kind = "core",
            removable = false,
            defaultSelected = true
        ),
        PackageSpec(
            id = "terminal-bash",
            name = "Terminal & GNU Bash",
            category = "essential",
            description = "Interactive shell sessions with GNU Bash installed inside Alpine Linux.",
            approxSizeLabel = "3 MB",
            approxSizeBytes = 3L * 1024L * 1024L,
            dependencies = listOf("linux-base"),
            kind = "apk",
            apkPackage = "bash",
            verifyBinaryPaths = listOf("bin/bash", "usr/bin/bash"),
            removable = true,
            defaultSelected = true
        ),
        PackageSpec(
            id = "package-manager",
            name = "Package Manager",
            category = "essential",
            description = "Build Your Desktop setup wizard and Alpine apk software catalog.",
            approxSizeLabel = "1 MB",
            approxSizeBytes = 1024L * 1024L,
            dependencies = listOf("linux-base"),
            kind = "core",
            removable = false,
            defaultSelected = true
        ),

        // Browsers
        PackageSpec(
            id = "chromium",
            name = "Chromium (Linux ARM64)",
            category = "browsers",
            description = "Alpine ARM64 Chromium package alongside the host Android System WebView engine.",
            approxSizeLabel = "165 MB",
            approxSizeBytes = 165L * 1024L * 1024L,
            dependencies = listOf("linux-base"),
            kind = "apk",
            apkPackage = "chromium",
            verifyBinaryPaths = listOf("usr/bin/chromium", "usr/bin/chromium-browser"),
            removable = true,
            defaultSelected = false
        ),
        PackageSpec(
            id = "firefox",
            name = "Firefox (Linux ARM64)",
            category = "browsers",
            description = "Official Alpine ARM64 Mozilla Firefox package for Linux desktop usage.",
            approxSizeLabel = "120 MB",
            approxSizeBytes = 120L * 1024L * 1024L,
            dependencies = listOf("linux-base"),
            kind = "apk",
            apkPackage = "firefox",
            verifyBinaryPaths = listOf("usr/bin/firefox", "usr/bin/firefox-esr"),
            removable = true,
            defaultSelected = false
        ),

        // Utilities
        PackageSpec(
            id = "download-manager",
            name = "Download Manager",
            category = "utilities",
            description = "Resumable HTTP/HTTPS file downloader with speed, ETA, and SHA-256 verification.",
            approxSizeLabel = "1 MB",
            approxSizeBytes = 1024L * 1024L,
            dependencies = listOf("file-manager"),
            kind = "module",
            removable = true,
            defaultSelected = true
        ),
        PackageSpec(
            id = "archive-manager",
            name = "Archive Manager",
            category = "utilities",
            description = "Inspect and extract ZIP, TAR, TAR.GZ, and 7Z archives safely inside Linux dirs.",
            approxSizeLabel = "2 MB",
            approxSizeBytes = 2L * 1024L * 1024L,
            dependencies = listOf("file-manager"),
            kind = "module",
            removable = true,
            defaultSelected = true
        ),
        PackageSpec(
            id = "image-preview",
            name = "Image Preview",
            category = "utilities",
            description = "Viewer for PNG, JPEG, WebP, GIF, SVG, BMP, and TIFF images with zoom.",
            approxSizeLabel = "1 MB",
            approxSizeBytes = 1024L * 1024L,
            dependencies = listOf("file-manager"),
            kind = "module",
            removable = true,
            defaultSelected = true
        ),
        PackageSpec(
            id = "video-preview",
            name = "Video Preview",
            category = "utilities",
            description = "Stream and seek MP4, WebM, and MOV videos with HTTP byte-range support.",
            approxSizeLabel = "1 MB",
            approxSizeBytes = 1024L * 1024L,
            dependencies = listOf("file-manager"),
            kind = "module",
            removable = true,
            defaultSelected = true
        ),
        PackageSpec(
            id = "audio-player",
            name = "Audio Player",
            category = "utilities",
            description = "Listen to MP3, WAV, OGG, and FLAC audio files directly from Linux storage.",
            approxSizeLabel = "1 MB",
            approxSizeBytes = 1024L * 1024L,
            dependencies = listOf("file-manager"),
            kind = "module",
            removable = true,
            defaultSelected = true
        ),
        PackageSpec(
            id = "pdf-viewer",
            name = "PDF & Document Viewer",
            category = "utilities",
            description = "View PDF documents, Markdown, CSV tables, JSON, XML, and sandboxed HTML.",
            approxSizeLabel = "1 MB",
            approxSizeBytes = 1024L * 1024L,
            dependencies = listOf("file-manager"),
            kind = "module",
            removable = true,
            defaultSelected = true
        ),
        PackageSpec(
            id = "code-editor",
            name = "Text & Code Editor",
            category = "utilities",
            description = "Syntax-highlighted viewer and editor for JS, TS, Python, Kotlin, Java, Dart, Shell.",
            approxSizeLabel = "2 MB",
            approxSizeBytes = 2L * 1024L * 1024L,
            dependencies = listOf("file-manager"),
            kind = "module",
            removable = true,
            defaultSelected = true
        ),
        PackageSpec(
            id = "system-monitor",
            name = "System Monitor",
            category = "utilities",
            description = "Live host CPU load, memory, storage usage, and active process management.",
            approxSizeLabel = "1 MB",
            approxSizeBytes = 1024L * 1024L,
            dependencies = listOf("desktop-shell"),
            kind = "module",
            removable = true,
            defaultSelected = true
        ),

        // Windows (.exe) Compatibility (Alpine fallback)
        PackageSpec(
            id = "qemu-x86_64",
            name = "QEMU x86_64 User Emulator",
            category = "compatibility",
            description = "Userspace x86_64 CPU translator for Alpine ARM64 Linux.",
            approxSizeLabel = "18 MB",
            approxSizeBytes = 18L * 1024L * 1024L,
            dependencies = listOf("linux-base"),
            kind = "apk",
            apkPackage = "qemu-x86_64",
            verifyBinaryPaths = listOf("usr/bin/qemu-x86_64"),
            removable = true,
            defaultSelected = false
        ),
        PackageSpec(
            id = "wine",
            name = "Wine (Alpine Legacy)",
            category = "compatibility",
            description = "Alpine apk Wine package (prefer Box64 + Wine WoW64 under Desktop Environment for x86/x64 .exe apps).",
            approxSizeLabel = "180 MB",
            approxSizeBytes = 180L * 1024L * 1024L,
            dependencies = listOf("linux-base", "qemu-x86_64"),
            kind = "apk",
            apkPackage = "wine",
            verifyBinaryPaths = listOf("usr/bin/wine", "usr/bin/wine64"),
            removable = true,
            defaultSelected = false
        ),

        // Full Computer Desktop (Ubuntu 24.04 ARM64 + X11/VNC + Box64/Wine)
        PackageSpec(
            id = "ubuntu-desktop-base",
            name = "Ubuntu 24.04 ARM64 Desktop Base",
            category = "desktop",
            description = "Official Canonical Ubuntu 24.04 LTS ARM64 glibc rootfs for full GUI Linux apps and Box64+Wine.",
            approxSizeLabel = "38 MB",
            approxSizeBytes = 38L * 1024L * 1024L,
            dependencies = emptyList(),
            kind = "ubuntu-rootfs",
            removable = false,
            defaultSelected = false
        ),
        PackageSpec(
            id = "x11-xfce-desktop",
            name = "X11 + TigerVNC + XFCE4 Desktop",
            category = "desktop",
            description = "Real X11 display server, TigerVNC, XFCE4 desktop shell, Thunar, Terminal, and Mesa OpenGL.",
            approxSizeLabel = "280 MB",
            approxSizeBytes = 280L * 1024L * 1024L,
            dependencies = listOf("ubuntu-desktop-base"),
            kind = "apt",
            apkPackage = "ca-certificates curl wget gnupg xz-utils dbus-x11 xauth x11-xserver-utils tigervnc-standalone-server xfce4 xfce4-terminal thunar mesa-utils libgl1-mesa-dri fonts-dejavu-core",
            verifyBinaryPaths = listOf("usr/bin/Xvnc", "usr/bin/startxfce4"),
            removable = true,
            defaultSelected = false
        ),
        PackageSpec(
            id = "ubuntu-firefox",
            name = "Firefox Desktop (X11)",
            category = "desktop",
            description = "Official Mozilla Firefox ARM64 .deb rendered natively inside the XFCE X11 Display.",
            approxSizeLabel = "110 MB",
            approxSizeBytes = 110L * 1024L * 1024L,
            dependencies = listOf("x11-xfce-desktop"),
            kind = "apt",
            apkPackage = "firefox",
            verifyBinaryPaths = listOf("usr/bin/firefox", "usr/bin/firefox-esr"),
            removable = true,
            defaultSelected = false
        ),
        PackageSpec(
            id = "box64-wine",
            name = "Box64 + Wine WoW64 (.exe Apps & Games)",
            category = "compatibility",
            description = "Installs Box64 x86_64 translator + Wine WoW64 x64 build for launching 32/64-bit Windows .exe apps & games in X11.",
            approxSizeLabel = "240 MB",
            approxSizeBytes = 240L * 1024L * 1024L,
            dependencies = listOf("x11-xfce-desktop"),
            kind = "box64-wine",
            verifyBinaryPaths = listOf("usr/local/bin/wine", "usr/local/bin/box64"),
            removable = true,
            defaultSelected = false
        ),
        PackageSpec(
            id = "ubuntu-gaming-tools",
            name = "Winetricks + Vulkan/Mesa Tools",
            category = "compatibility",
            description = "Winetricks, cabextract, 7zip, and Mesa/Vulkan userspace libraries for Windows app/game compatibility.",
            approxSizeLabel = "90 MB",
            approxSizeBytes = 90L * 1024L * 1024L,
            dependencies = listOf("box64-wine"),
            kind = "apt",
            apkPackage = "winetricks cabextract p7zip-full unzip mesa-vulkan-drivers libvulkan1",
            verifyBinaryPaths = listOf("usr/bin/winetricks"),
            removable = true,
            defaultSelected = false
        )
    )

    private val lock = Any()
    private val ubuntuAptLock = Any()
    private val enabledModules = mutableSetOf(
        "download-manager",
        "archive-manager",
        "image-preview",
        "video-preview",
        "audio-player",
        "pdf-viewer",
        "code-editor",
        "system-monitor"
    )
    private var wizardCompleted = false
    private var wizardDismissedAt = 0L
    private var lastUpdateCheckAt = 0L
    private var upgradablePackages = mutableListOf<String>()
    private val activeTasks = ConcurrentHashMap<String, PackageTaskState>()

    init {
        loadState()
    }

    fun isWizardCompleted(): Boolean = synchronized(lock) { wizardCompleted }

    fun markWizardCompleted(completed: Boolean = true) {
        synchronized(lock) {
            wizardCompleted = completed
            if (!completed) wizardDismissedAt = System.currentTimeMillis()
            saveStateLocked()
        }
    }

    fun isPackageInstalled(spec: PackageSpec): Boolean {
        return when (spec.kind) {
            "core" -> true
            "rootfs" -> runtimeManager.isAlpineInstalled()
            "ubuntu-rootfs" -> desktopRootfsDir?.let { UbuntuDesktopInstaller.isInstalled(it) } ?: false
            "apk" -> spec.verifyBinaryPaths.any { rel -> File(rootfsDir, rel).exists() }
            "apt" -> {
                val dRoot = desktopRootfsDir ?: return false
                if (spec.id == "ubuntu-firefox") {
                    DesktopDisplayManager(runtimeManager, dRoot).isFirefoxInstalled()
                } else {
                    spec.verifyBinaryPaths.isNotEmpty() && spec.verifyBinaryPaths.any { rel -> File(dRoot, rel).exists() }
                }
            }
            "box64-wine" -> {
                val dRoot = desktopRootfsDir ?: return false
                (File(dRoot, "usr/local/bin/wine").exists() || File(dRoot, "opt/wine-wow64/bin/wine").exists()) &&
                    (File(dRoot, "usr/local/bin/box64").exists() || File(dRoot, "usr/bin/box64").exists())
            }
            "module" -> synchronized(lock) { enabledModules.contains(spec.id) }
            else -> false
        }
    }

    fun isModuleEnabled(id: String): Boolean {
        val spec = catalog.firstOrNull { it.id == id } ?: return false
        return isPackageInstalled(spec)
    }

    fun getCatalogJson(): JSONObject {
        val rt = runtimeManager.status()
        val ubuntuInstalled = desktopRootfsDir?.let { UbuntuDesktopInstaller.isInstalled(it) } ?: false
        val arr = JSONArray()
        for (spec in catalog) {
            val installed = isPackageInstalled(spec)
            val task = activeTasks[spec.id]
            val depsArr = JSONArray(spec.dependencies)
            val availabilityNote = when {
                spec.kind == "apk" && rt.mode != RuntimeMode.PROOT_ALPINE ->
                    if (!rt.alpineInstalled) "Requires Alpine Linux Base installation first."
                    else "Requires PRoot native binary (libproot.so) to execute apk inside Alpine."
                (spec.kind == "apt" || spec.kind == "box64-wine") && (!rt.prootBundled || !ubuntuInstalled) ->
                    if (!ubuntuInstalled) "Requires 'Ubuntu 24.04 ARM64 Desktop Base' installation first."
                    else "Requires PRoot native binary (libproot.so) built via GitHub Actions ARM64 NDK workflow."
                spec.id == "chromium" ->
                    "Host Android Chromium WebView is active; this installs native Alpine ARM64 chromium."
                else -> ""
            }
            arr.put(
                JSONObject()
                    .put("id", spec.id)
                    .put("name", spec.name)
                    .put("category", spec.category)
                    .put("description", spec.description)
                    .put("approxSizeLabel", spec.approxSizeLabel)
                    .put("approxSizeBytes", spec.approxSizeBytes)
                    .put("dependencies", depsArr)
                    .put("kind", spec.kind)
                    .put("apkPackage", spec.apkPackage ?: JSONObject.NULL)
                    .put("installed", installed)
                    .put("removable", spec.removable)
                    .put("defaultSelected", spec.defaultSelected)
                    .put("availabilityNote", availabilityNote)
                    .put("taskStatus", task?.status ?: JSONObject.NULL)
                    .put("taskMessage", task?.message ?: JSONObject.NULL)
            )
        }

        val rootSizeBytes = computeRootfsSizeBytes()
        val upgradableArr = synchronized(lock) { JSONArray(upgradablePackages) }

        return JSONObject()
            .put("wizardCompleted", isWizardCompleted())
            .put("runtimeMode", rt.mode.id)
            .put("prootActive", rt.mode == RuntimeMode.PROOT_ALPINE)
            .put("alpineInstalled", rt.alpineInstalled)
            .put("rootfsUsedBytes", rootSizeBytes)
            .put("storageFreeBytes", rootfsDir.usableSpace)
            .put("storageTotalBytes", rootfsDir.totalSpace)
            .put("lastUpdateCheckAt", lastUpdateCheckAt)
            .put("upgradablePackages", upgradableArr)
            .put("packages", arr)
    }

    fun installPackage(packageId: String): JSONObject {
        val spec = catalog.firstOrNull { it.id == packageId }
            ?: throw IllegalArgumentException("Unknown package: $packageId")

        return when (spec.kind) {
            "core" -> {
                JSONObject().put("packageId", packageId).put("installed", true).put("message", "${spec.name} is built into Mobile Tower.")
            }
            "module" -> {
                synchronized(lock) {
                    enabledModules.add(spec.id)
                    saveStateLocked()
                }
                NotificationBus.post("Package Enabled", "${spec.name} is active.")
                JSONObject().put("packageId", packageId).put("installed", true).put("message", "${spec.name} enabled and verified.")
            }
            "rootfs" -> {
                if (runtimeManager.isAlpineInstalled()) {
                    return JSONObject().put("packageId", packageId).put("installed", true).put("message", "Alpine Linux ARM64 base is already installed.")
                }
                val action = alpineInstallerAction
                    ?: throw IllegalStateException("Alpine installer is unavailable in this environment.")
                val task = synchronized(lock) {
                    val existing = activeTasks[packageId]
                    if (existing != null && existing.status == "running") {
                        return JSONObject().put("packageId", packageId).put("installed", false).put("running", true).put("message", existing.message)
                    }
                    PackageTaskState(packageId, "install", "running", "Downloading and verifying Alpine ARM64 rootfs…").also {
                        activeTasks[packageId] = it
                    }
                }
                HostState.installingLinux.value = true
                thread(name = "pkg-install-$packageId") {
                    try {
                        action { msg ->
                            task.message = msg
                            HostState.message.value = msg
                        }
                        val verified = runtimeManager.isAlpineInstalled()
                        task.status = if (verified) "succeeded" else "failed"
                        task.message = if (verified) "Alpine Linux ARM64 base installed and verified." else "Installation completed but rootfs marker missing."
                        HostState.linuxInstalled.value = verified
                        HostState.installingLinux.value = false
                        NotificationBus.post("Package Manager", task.message)
                    } catch (e: Exception) {
                        task.status = "failed"
                        task.message = "Install failed (${e.javaClass.simpleName}): ${e.message ?: "unknown error"}"
                        HostState.installingLinux.value = false
                        NotificationBus.post("Package Install Failed", task.message)
                    }
                }
                JSONObject().put("packageId", packageId).put("installed", false).put("running", true).put("message", task.message)
            }
            "ubuntu-rootfs" -> {
                val dRoot = desktopRootfsDir ?: throw IllegalStateException("Desktop container path unavailable.")
                if (UbuntuDesktopInstaller.isInstalled(dRoot)) {
                    return JSONObject().put("packageId", packageId).put("installed", true)
                        .put("message", "Ubuntu 24.04 ARM64 Desktop Base is already installed.")
                }
                val action = ubuntuInstallerAction
                    ?: throw IllegalStateException("Ubuntu Desktop installer is unavailable in this context.")
                val task = synchronized(lock) {
                    val existing = activeTasks[packageId]
                    if (existing != null && existing.status == "running") {
                        return JSONObject().put("packageId", packageId).put("installed", false).put("running", true).put("message", existing.message)
                    }
                    PackageTaskState(packageId, "install", "running", "Downloading Ubuntu 24.04 LTS ARM64 base…").also {
                        activeTasks[packageId] = it
                    }
                }
                thread(name = "pkg-install-$packageId") {
                    try {
                        action { msg -> task.message = msg }
                        val verifyErr = UbuntuDesktopInstaller.verifyDetails(dRoot)
                        val verified = verifyErr == null
                        task.status = if (verified) "succeeded" else "failed"
                        task.message = if (verified) {
                            "Ubuntu 24.04 ARM64 Desktop Base installed and verified."
                        } else {
                            "Ubuntu verification failed: $verifyErr"
                        }
                        NotificationBus.post("Desktop Base", task.message)
                    } catch (e: Exception) {
                        task.status = "failed"
                        task.message = "Ubuntu install failed (${e.javaClass.simpleName}): ${e.message ?: "unknown error"}"
                        NotificationBus.post("Desktop Install Failed", task.message)
                    }
                }
                JSONObject().put("packageId", packageId).put("installed", false).put("running", true).put("message", task.message)
            }
            "apt" -> {
                if (!runtimeManager.isProotBundled()) {
                    throw IllegalStateException("Cannot run apt without PRoot native binary (libproot.so). Build APK via GitHub Actions ARM64 NDK workflow.")
                }
                if (!runtimeManager.isDesktopRootfsInstalled()) {
                    throw IllegalStateException("Install 'Ubuntu 24.04 ARM64 Desktop Base' first before installing ${spec.name}.")
                }
                val aptPkgs = spec.apkPackage ?: throw IllegalStateException("No apt packages mapped for ${spec.id}")
                val task = synchronized(lock) {
                    val existing = activeTasks[packageId]
                    if (existing != null && existing.status == "running") {
                        return JSONObject().put("packageId", packageId).put("installed", false).put("running", true).put("message", existing.message)
                    }
                    PackageTaskState(packageId, "install", "running", "Queued apt-get install for ${spec.name}…").also {
                        activeTasks[packageId] = it
                    }
                }
                thread(name = "pkg-apt-$packageId") {
                    try {
                        task.message = "Waiting for Ubuntu apt lock (${spec.name})…"
                        synchronized(ubuntuAptLock) {
                            if (isPackageInstalled(spec)) {
                                task.status = "succeeded"
                                task.message = "${spec.name} installed and verified."
                                return@synchronized
                            }
                            task.message = "Preparing apt-get install for ${spec.name}…"
                            val firefoxSetup = if (spec.id == "ubuntu-firefox") {
                                """
                                apt-get -o DPkg::Lock::Timeout=180 update
                                apt-get -o DPkg::Lock::Timeout=180 install -y --no-install-recommends ca-certificates curl gnupg
                                install -d -m 0755 /etc/apt/keyrings /etc/apt/sources.list.d /etc/apt/preferences.d
                                curl -fsSL https://packages.mozilla.org/apt/repo-signing-key.gpg | gpg --dearmor --yes -o /etc/apt/keyrings/packages.mozilla.org.gpg
                                echo "deb [signed-by=/etc/apt/keyrings/packages.mozilla.org.gpg] https://packages.mozilla.org/apt mozilla main" > /etc/apt/sources.list.d/mozilla.list
                                printf 'Package: *\nPin: origin packages.mozilla.org\nPin-Priority: 1000\n' > /etc/apt/preferences.d/mozilla
                                """.trimIndent()
                            } else ""

                            val cmd = buildString {
                                appendLine("set -e")
                                appendLine("export DEBIAN_FRONTEND=noninteractive")
                                appendLine("dpkg --configure -a || true")
                                if (firefoxSetup.isNotEmpty()) appendLine(firefoxSetup)
                                appendLine("apt-get -o DPkg::Lock::Timeout=180 update")
                                appendLine("apt-get -o DPkg::Lock::Timeout=180 install -y --allow-downgrades --no-install-recommends $aptPkgs")
                            }
                            val res = runtimeManager.executeDesktopCommand(
                                command = cmd,
                                guestWorkDir = "/",
                                timeoutMs = 1_200_000L
                            ) { line ->
                                if (line.isNotBlank()) task.message = line.take(140)
                            }
                            val verified = isPackageInstalled(spec)
                            if (res.exitCode == 0 && verified) {
                                task.status = "succeeded"
                                task.message = "${spec.name} installed and verified."
                                NotificationBus.post("Desktop Package Ready", task.message)
                            } else {
                                task.status = "failed"
                                task.message = "apt exited ${res.exitCode}: ${(res.stderr.ifBlank { res.stdout }).takeLast(240)}"
                                NotificationBus.post("Package Install Failed", task.message)
                            }
                        }
                    } catch (e: Exception) {
                        task.status = "failed"
                        task.message = "apt failed (${e.javaClass.simpleName}): ${e.message ?: "unknown"}"
                    }
                }
                JSONObject().put("packageId", packageId).put("installed", false).put("running", true).put("message", task.message)
            }
            "box64-wine" -> {
                if (!runtimeManager.isProotBundled()) {
                    throw IllegalStateException("Box64 + Wine WoW64 requires PRoot native binary (libproot.so). Build APK via GitHub Actions ARM64 NDK workflow.")
                }
                if (!runtimeManager.isDesktopRootfsInstalled()) {
                    throw IllegalStateException("Install 'Ubuntu 24.04 ARM64 Desktop Base' first before installing Box64 + Wine.")
                }
                val task = synchronized(lock) {
                    val existing = activeTasks[packageId]
                    if (existing != null && existing.status == "running") {
                        return JSONObject().put("packageId", packageId).put("installed", false).put("running", true).put("message", existing.message)
                    }
                    PackageTaskState(packageId, "install", "running", "Queued Box64 & Wine WoW64 install…").also {
                        activeTasks[packageId] = it
                    }
                }
                thread(name = "pkg-box64-wine") {
                    try {
                        task.message = "Waiting for Ubuntu apt lock (Box64 + Wine)…"
                        synchronized(ubuntuAptLock) {
                            desktopRootfsDir?.let { dRoot ->
                                File(dRoot, "opt").listFiles()?.filter { it.name.startsWith("wine-wow64-staging") }?.forEach {
                                    deleteTreeSafely(it)
                                }
                                File(dRoot, "tmp/wine.tar.xz").delete()
                            }
                            task.message = "Installing Box64 & Wine WoW64 for ARM64…"
                            val script = """
                                set -e
                                export DEBIAN_FRONTEND=noninteractive
                                dpkg --configure -a || true
                                apt-get -o DPkg::Lock::Timeout=180 update
                                apt-get -o DPkg::Lock::Timeout=180 install -y --no-install-recommends ca-certificates curl wget gnupg xz-utils libfreetype6 libfontconfig1 libgl1 libx11-6 libxext6 libxrender1 libxi6 libxrandr2 libxcursor1 libxinerama1 libxxf86vm1 libasound2t64 || apt-get -o DPkg::Lock::Timeout=180 install -y --no-install-recommends ca-certificates curl wget gnupg xz-utils libfreetype6 libfontconfig1 libgl1 libx11-6 libxext6 libxrender1 libxi6 libxrandr2 libxcursor1 libxinerama1 libxxf86vm1
                                if ! command -v box64 >/dev/null 2>&1; then
                                  mkdir -p /etc/apt/sources.list.d /usr/share/keyrings
                                  curl -fsSL https://ryanfortner.github.io/box64-debs/KEY.gpg | gpg --dearmor --yes -o /usr/share/keyrings/box64-archive-keyring.gpg
                                  echo "deb [signed-by=/usr/share/keyrings/box64-archive-keyring.gpg] https://ryanfortner.github.io/box64-debs/debian ./" > /etc/apt/sources.list.d/box64.list
                                  apt-get -o DPkg::Lock::Timeout=180 update
                                  apt-get -o DPkg::Lock::Timeout=180 install -y box64-android || apt-get -o DPkg::Lock::Timeout=180 install -y box64
                                fi
                                if [ ! -x /opt/wine-wow64/bin/wine ]; then
                                  RELEASE_JSON=${'$'}(curl -fsSL https://api.github.com/repos/Kron4ek/Wine-Builds/releases/latest)
                                  WINE_URL=${'$'}(printf '%s\n' "${'$'}RELEASE_JSON" | grep -oE 'https://[^"]+/wine-[0-9.]+-amd64-wow64\.tar\.xz' | head -n 1)
                                  if [ -z "${'$'}WINE_URL" ]; then
                                    WINE_URL=${'$'}(printf '%s\n' "${'$'}RELEASE_JSON" | grep -oE 'https://[^"]+amd64-wow64\.tar\.xz' | head -n 1)
                                  fi
                                  if [ -z "${'$'}WINE_URL" ]; then
                                    WINE_URL=${'$'}(printf '%s\n' "${'$'}RELEASE_JSON" | grep -oE 'https://[^"]+amd64\.tar\.xz' | head -n 1)
                                  fi
                                  test -n "${'$'}WINE_URL"
                                  STAGE_DIR="/opt/wine-wow64-staging-${'$'}${'$'}"
                                  rm -f /tmp/wine.tar.xz
                                  mkdir -p "${'$'}STAGE_DIR"
                                  curl -fL --retry 3 "${'$'}WINE_URL" -o /tmp/wine.tar.xz
                                  tar --no-same-owner --no-same-permissions -xJf /tmp/wine.tar.xz -C "${'$'}STAGE_DIR" --strip-components=1
                                  chmod -R u+rwX "${'$'}STAGE_DIR" || true
                                  chmod +x "${'$'}STAGE_DIR"/bin/* 2>/dev/null || true
                                  rm -f /tmp/wine.tar.xz
                                  if [ -e /opt/wine-wow64 ]; then
                                    chmod -R u+rwX /opt/wine-wow64 2>/dev/null || true
                                    rm -rf /opt/wine-wow64 || mv /opt/wine-wow64 "/opt/wine-wow64-old-${'$'}${'$'}" || true
                                  fi
                                  mv "${'$'}STAGE_DIR" /opt/wine-wow64
                                fi
                                mkdir -p /usr/local/bin
                                WINE64_BIN="/opt/wine-wow64/bin/wine"
                                if [ -x /opt/wine-wow64/bin/wine64 ]; then WINE64_BIN="/opt/wine-wow64/bin/wine64"; fi
                                printf '#!/bin/sh\nexec box64 /opt/wine-wow64/bin/wine "${'$'}@"\n' > /usr/local/bin/wine
                                printf '#!/bin/sh\nexec box64 %s "${'$'}@"\n' "${'$'}WINE64_BIN" > /usr/local/bin/wine64
                                printf '#!/bin/sh\nexec box64 /opt/wine-wow64/bin/wineserver "${'$'}@"\n' > /usr/local/bin/wineserver
                                chmod 755 /usr/local/bin/wine /usr/local/bin/wine64 /usr/local/bin/wineserver
                            """.trimIndent()
                            val res = runtimeManager.executeDesktopCommand(
                                command = script,
                                guestWorkDir = "/tmp",
                                timeoutMs = 1_200_000L
                            ) { line ->
                                if (line.isNotBlank()) task.message = line.take(140)
                            }
                            val verified = isPackageInstalled(spec)
                            if (res.exitCode == 0 && verified) {
                                task.status = "succeeded"
                                task.message = "Box64 + Wine WoW64 installed and verified!"
                                NotificationBus.post("Box64 + Wine Ready", task.message)
                            } else {
                                task.status = "failed"
                                task.message = "Setup exited ${res.exitCode}: ${(res.stderr.ifBlank { res.stdout }).takeLast(240)}"
                                NotificationBus.post("Box64 + Wine Failed", task.message)
                            }
                        }
                    } catch (e: Exception) {
                        task.status = "failed"
                        task.message = "Box64 + Wine error (${e.javaClass.simpleName}): ${e.message ?: "unknown"}"
                    }
                }
                JSONObject().put("packageId", packageId).put("installed", false).put("running", true).put("message", task.message)
            }
            "apk" -> {
                val rt = runtimeManager.status()
                if (rt.mode != RuntimeMode.PROOT_ALPINE) {
                    val reason = if (!rt.alpineInstalled) {
                        "Install 'Linux Base Environment' first before installing ${spec.name}."
                    } else {
                        "Cannot run apk without PRoot native binary (libproot.so). Build with GitHub Actions ARM64 NDK workflow to enable Alpine apk installs."
                    }
                    throw IllegalStateException(reason)
                }
                val apkPkg = spec.apkPackage ?: throw IllegalStateException("No apk package mapped for ${spec.id}")
                val task = PackageTaskState(packageId, "install", "running", "Running apk add --no-cache $apkPkg…")
                activeTasks[packageId] = task
                val res = runtimeManager.executeCommand(
                    command = "apk update && apk add --no-cache $apkPkg",
                    virtualWorkingDir = "/",
                    timeoutMs = 120_000L
                )
                val verified = isPackageInstalled(spec)
                if (res.exitCode == 0 && verified) {
                    task.status = "succeeded"
                    task.message = "${spec.name} installed and verified on disk."
                    NotificationBus.post("Package Installed", task.message)
                } else {
                    task.status = "failed"
                    task.message = buildString {
                        append("apk exited with ${res.exitCode}. ")
                        if (!verified) append("Expected binary not found after install. ")
                        append(res.stderr.ifBlank { res.stdout }.take(280))
                    }
                }
                JSONObject()
                    .put("packageId", packageId)
                    .put("installed", verified)
                    .put("exitCode", res.exitCode)
                    .put("message", task.message)
            }
            else -> throw IllegalArgumentException("Unsupported package type: ${spec.kind}")
        }
    }

    fun removePackage(packageId: String): JSONObject {
        val spec = catalog.firstOrNull { it.id == packageId }
            ?: throw IllegalArgumentException("Unknown package: $packageId")
        if (!spec.removable) {
            throw IllegalStateException("${spec.name} is an essential core package and cannot be removed.")
        }
        return when (spec.kind) {
            "module" -> {
                synchronized(lock) {
                    enabledModules.remove(spec.id)
                    saveStateLocked()
                }
                JSONObject().put("packageId", packageId).put("installed", false).put("message", "${spec.name} disabled.")
            }
            "apk" -> {
                val rt = runtimeManager.status()
                if (rt.mode != RuntimeMode.PROOT_ALPINE) {
                    throw IllegalStateException("Requires active PRoot + Alpine runtime to run apk del.")
                }
                val apkPkg = spec.apkPackage ?: throw IllegalStateException("No apk package mapped.")
                val res = runtimeManager.executeCommand("apk del $apkPkg", "/", timeoutMs = 60_000L)
                val stillPresent = isPackageInstalled(spec)
                JSONObject()
                    .put("packageId", packageId)
                    .put("installed", stillPresent)
                    .put("exitCode", res.exitCode)
                    .put("message", if (!stillPresent) "${spec.name} removed." else "Removal failed: ${res.stderr.take(240)}")
            }
            "apt" -> {
                if (!runtimeManager.isProotBundled() || !runtimeManager.isDesktopRootfsInstalled()) {
                    throw IllegalStateException("Requires active PRoot + Ubuntu Desktop Base to remove apt packages.")
                }
                val aptPkgs = spec.apkPackage ?: throw IllegalStateException("No apt packages mapped.")
                val res = synchronized(ubuntuAptLock) {
                    runtimeManager.executeDesktopCommand("apt-get -o DPkg::Lock::Timeout=180 remove -y $aptPkgs", "/", timeoutMs = 180_000L)
                }
                val stillPresent = isPackageInstalled(spec)
                JSONObject()
                    .put("packageId", packageId)
                    .put("installed", stillPresent)
                    .put("exitCode", res.exitCode)
                    .put("message", if (!stillPresent) "${spec.name} removed." else "Removal failed: ${res.stderr.take(240)}")
            }
            "box64-wine" -> {
                val dRoot = desktopRootfsDir ?: throw IllegalStateException("Desktop container missing.")
                deleteTreeSafely(File(dRoot, "opt/wine-wow64"))
                File(dRoot, "opt").listFiles()?.filter { it.name.startsWith("wine-wow64-") }?.forEach {
                    deleteTreeSafely(it)
                }
                listOf("usr/local/bin/wine", "usr/local/bin/wine64", "usr/local/bin/wineserver").forEach {
                    File(dRoot, it).delete()
                }
                JSONObject().put("packageId", packageId).put("installed", false).put("message", "Wine WoW64 runtime removed.")
            }
            else -> throw IllegalStateException("Cannot remove package ${spec.id}")
        }
    }

    private fun deleteTreeSafely(target: File) {
        val p = target.toPath()
        if (java.nio.file.Files.isSymbolicLink(p)) {
            java.nio.file.Files.deleteIfExists(p)
            return
        }
        if (target.isDirectory) {
            target.setWritable(true, false)
            target.setExecutable(true, false)
            target.listFiles()?.forEach { child -> deleteTreeSafely(child) }
        } else if (target.exists()) {
            target.setWritable(true, false)
        }
        java.nio.file.Files.deleteIfExists(p)
    }

    fun installBatch(packageIds: List<String>, completeWizard: Boolean = false): JSONObject {
        if (completeWizard) markWizardCompleted(true)
        val results = JSONArray()
        for (id in packageIds) {
            try {
                results.put(installPackage(id))
            } catch (e: Exception) {
                results.put(
                    JSONObject()
                        .put("packageId", id)
                        .put("installed", false)
                        .put("message", e.message ?: "Failed")
                )
            }
        }
        return JSONObject()
            .put("results", results)
            .put("catalog", getCatalogJson())
    }

    fun checkForUpdates(): JSONObject {
        val rt = runtimeManager.status()
        if (rt.mode != RuntimeMode.PROOT_ALPINE) {
            return JSONObject()
                .put("supported", false)
                .put("upgradable", JSONArray())
                .put("message", "apk update check requires an active PRoot + Alpine ARM64 runtime.")
        }
        val res = runtimeManager.executeCommand("apk update && apk list --upgradable", "/", timeoutMs = 45_000L)
        val parsed = if (res.exitCode == 0) {
            res.stdout.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("fetch ") && !it.startsWith("OK:") }
                .toList()
        } else emptyList()

        synchronized(lock) {
            lastUpdateCheckAt = System.currentTimeMillis()
            upgradablePackages.clear()
            upgradablePackages.addAll(parsed)
            saveStateLocked()
        }
        return JSONObject()
            .put("supported", true)
            .put("exitCode", res.exitCode)
            .put("upgradable", JSONArray(parsed))
            .put("message", if (res.exitCode == 0) "${parsed.size} upgradable package(s) found." else res.stderr.take(240))
    }

    fun updateAll(): JSONObject {
        val rt = runtimeManager.status()
        if (rt.mode != RuntimeMode.PROOT_ALPINE) {
            return JSONObject()
                .put("supported", false)
                .put("message", "System package upgrade requires an active PRoot + Alpine ARM64 runtime.")
        }
        val res = runtimeManager.executeCommand("apk update && apk upgrade --no-cache", "/", timeoutMs = 120_000L)
        if (res.exitCode == 0) {
            synchronized(lock) {
                lastUpdateCheckAt = System.currentTimeMillis()
                upgradablePackages.clear()
                saveStateLocked()
            }
        }
        return JSONObject()
            .put("supported", true)
            .put("exitCode", res.exitCode)
            .put("stdout", res.stdout.take(1200))
            .put("stderr", res.stderr.take(600))
            .put("message", if (res.exitCode == 0) "All Alpine packages upgraded." else "Upgrade failed (exit ${res.exitCode}).")
    }

    private fun computeRootfsSizeBytes(): Long {
        if (!rootfsDir.exists()) return 0L
        var total = 0L
        var visited = 0
        val queue = ArrayDeque<File>()
        queue.add(rootfsDir)
        while (queue.isNotEmpty() && visited < 6000) {
            val f = queue.removeFirst()
            visited++
            if (f.isFile) total += f.length()
            else if (f.isDirectory && !java.nio.file.Files.isSymbolicLink(f.toPath())) {
                f.listFiles()?.forEach { queue.add(it) }
            }
        }
        return total
    }

    private fun loadState() {
        if (!stateFile.isFile) return
        try {
            val json = JSONObject(stateFile.readText())
            wizardCompleted = json.optBoolean("wizardCompleted", false)
            wizardDismissedAt = json.optLong("wizardDismissedAt", 0L)
            lastUpdateCheckAt = json.optLong("lastUpdateCheckAt", 0L)
            json.optJSONArray("enabledModules")?.let { arr ->
                enabledModules.clear()
                for (i in 0 until arr.length()) enabledModules.add(arr.getString(i))
            }
            json.optJSONArray("upgradablePackages")?.let { arr ->
                upgradablePackages.clear()
                for (i in 0 until arr.length()) upgradablePackages.add(arr.getString(i))
            }
        } catch (_: Exception) {
        }
    }

    private fun saveStateLocked() {
        try {
            stateFile.parentFile?.mkdirs()
            val json = JSONObject()
                .put("wizardCompleted", wizardCompleted)
                .put("wizardDismissedAt", wizardDismissedAt)
                .put("lastUpdateCheckAt", lastUpdateCheckAt)
                .put("enabledModules", JSONArray(enabledModules.toList()))
                .put("upgradablePackages", JSONArray(upgradablePackages))
            stateFile.writeText(json.toString())
        } catch (_: Exception) {
        }
    }
}
