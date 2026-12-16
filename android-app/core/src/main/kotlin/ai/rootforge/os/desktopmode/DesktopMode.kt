package ai.rootforge.os.desktopmode

/**
 * How far RootForge can go toward launching a Linux desktop through VictorSuite.
 * Pure data; the Android app supplies [CompanionPackage] from PackageManager.
 */
enum class DesktopModeStatus {
    /** VictorSuite is not installed. The card is a hint, never a crash. */
    NOT_INSTALLED,

    /** A candidate package is present but exports neither RUN_COMMAND nor the dedicated action. */
    INSTALLED_NO_ENTRYPOINT,

    /** Installed, but the owner has not pinned this package+certificate yet. */
    NEEDS_PIN,

    /** Same package as the pin, different signing certificate. */
    CERT_CHANGED,

    /** Dedicated Desktop-mode action is present and the pin matches. */
    READY_DEDICATED,

    /** Only Termux RUN_COMMAND is present; pin matches. Dedicated action not implemented yet. */
    READY_RUN_COMMAND,
}

data class CompanionPackage(
    val packageName: String,
    val certSha256: String,
    val exportsRunCommand: Boolean,
    val exportsDesktopAction: Boolean,
)

data class DesktopModeView(
    val status: DesktopModeStatus,
    val packageName: String = "",
    val certSha256: String = "",
    val headline: String,
    val body: String,
    val canLaunch: Boolean = false,
    val needsPin: Boolean = false,
    val transportLabel: String = "",
    /** What the card calls the companion: "VictorSuite" when it is provably VictorSuite, else "Termux". */
    val companionLabel: String = "Termux",
    /** Whether Termux:X11 is installed. Only shown as a hint; Start falls back to VNC without it. */
    val x11Installed: Boolean = false,
)

/**
 * An intent RootForge is allowed to send. The Android layer copies this into
 * `android.content.Intent`; nothing here starts a component.
 */
data class IntentSpec(
    val packageName: String,
    val action: String,
    val className: String?,
    val isService: Boolean,
    val permission: String,
    val stringExtras: Map<String, String> = emptyMap(),
    val stringArrayExtras: Map<String, List<String>> = emptyMap(),
    val booleanExtras: Map<String, Boolean> = emptyMap(),
)

data class PinnedCompanion(val packageName: String, val certSha256: String) {
    fun wire(): String = "$packageName:$certSha256"

    companion object {
        fun parse(raw: String): PinnedCompanion? {
            val idx = raw.indexOf(':')
            if (idx <= 0 || idx == raw.lastIndex) return null
            val pkg = raw.substring(0, idx)
            val cert = raw.substring(idx + 1).lowercase()
            if (pkg.isBlank() || cert.isBlank()) return null
            return PinnedCompanion(pkg, cert)
        }
    }
}

object DesktopMode {
    fun probe(
        installed: List<CompanionPackage>,
        pinned: PinnedCompanion?,
        x11Installed: Boolean = false,
    ): DesktopModeView {
        val found = pick(installed)
        if (found == null) {
            return DesktopModeView(
                status = DesktopModeStatus.NOT_INSTALLED,
                headline = "Termux is not installed",
                body = "Desktop mode needs a Termux app (package ${VictorSuite.PACKAGE}) on this phone: " +
                    "VictorSuite, or any Termux build such as the F-Droid or GitHub release. " +
                    "Without one this card does nothing; RootForge will not crash.",
                x11Installed = x11Installed,
            )
        }
        val label = companionLabel(found)
        val entry = found.exportsDesktopAction || found.exportsRunCommand
        if (!entry) {
            return DesktopModeView(
                status = DesktopModeStatus.INSTALLED_NO_ENTRYPOINT,
                packageName = found.packageName,
                certSha256 = found.certSha256,
                headline = "$label cannot start Desktop mode yet",
                body = "${found.packageName} is installed, but it does not export the Desktop mode action " +
                    "(${VictorSuite.ACTION_DESKTOP_MODE}) or Termux RUN_COMMAND. " +
                    "Old Termux releases lack RUN_COMMAND: update Termux to a current release. See docs/DESKTOP_MODE.md.",
                companionLabel = label,
                x11Installed = x11Installed,
            )
        }
        val pin = pinned
        if (pin == null) {
            return DesktopModeView(
                status = DesktopModeStatus.NEEDS_PIN,
                packageName = found.packageName,
                certSha256 = found.certSha256,
                headline = "Confirm this is your $label",
                body = "RootForge talks to $label by package name and signing certificate, not a shared key, " +
                    "so any Termux build you installed yourself works. " +
                    "Pin ${found.packageName} (sha256 ${shortCert(found.certSha256)}) before any command is sent.",
                needsPin = true,
                companionLabel = label,
                x11Installed = x11Installed,
            )
        }
        if (pin.packageName != found.packageName || !pin.certSha256.equals(found.certSha256, ignoreCase = true)) {
            return DesktopModeView(
                status = DesktopModeStatus.CERT_CHANGED,
                packageName = found.packageName,
                certSha256 = found.certSha256,
                headline = "$label’s signing certificate changed",
                body = "The installed ${found.packageName} is not the one you pinned. " +
                    "Moving between Termux builds (for example F-Droid, GitHub or VictorSuite) changes the certificate. " +
                    "A different app reusing the package name is not trusted. Pin again only if you installed this build.",
                needsPin = true,
                companionLabel = label,
                x11Installed = x11Installed,
            )
        }
        return if (found.exportsDesktopAction) {
            DesktopModeView(
                status = DesktopModeStatus.READY_DEDICATED,
                packageName = found.packageName,
                certSha256 = found.certSha256,
                headline = "Desktop mode is ready",
                body = "$label exposes the dedicated Desktop mode action. " +
                    "Start opens XFCE on the X11 display (VNC if X11 is down) and launches the RootForge desktop UI and VS Code inside that session.",
                canLaunch = true,
                transportLabel = "dedicated action",
                companionLabel = label,
                x11Installed = x11Installed,
            )
        } else {
            DesktopModeView(
                status = DesktopModeStatus.READY_RUN_COMMAND,
                packageName = found.packageName,
                certSha256 = found.certSha256,
                headline = "Desktop mode (via RUN_COMMAND)",
                body = "RootForge sends only `rootforge-desktop-mode <start|stop|setup|status>` through Termux RUN_COMMAND — never a free-form shell. " +
                    "This works with VictorSuite or any Termux build. " +
                    "Grant “Run commands in Termux environment”, and set allow-external-apps=true in ~/.termux/termux.properties. " +
                    x11Hint(x11Installed) +
                    "See docs/DESKTOP_MODE.md.",
                canLaunch = true,
                transportLabel = "RUN_COMMAND",
                companionLabel = label,
                x11Installed = x11Installed,
            )
        }
    }

    /**
     * "VictorSuite" only when the app proves it (the dedicated action or a VictorSuite package id).
     * VictorSuite and upstream Termux share `com.termux`, so anything else is "Termux".
     */
    fun companionLabel(found: CompanionPackage): String =
        if (found.exportsDesktopAction || found.packageName.startsWith("ai.victorsuite.")) "VictorSuite" else "Termux"

    private fun x11Hint(x11Installed: Boolean): String =
        if (x11Installed) {
            "Termux:X11 is installed for the display. "
        } else {
            "Plain Termux needs the Termux:X11 app (${VictorSuite.TERMUX_X11_PACKAGE}) for an X11 display; " +
                "without it Start falls back to VNC. VictorSuite has its own X server. "
        }

    /** [edition] only applies to [DesktopModeOp.SETUP]; it is ignored for every other operation. */
    fun intentFor(
        view: DesktopModeView,
        op: DesktopModeOp,
        display: String = VictorSuite.DEFAULT_DISPLAY,
        edition: DesktopEdition? = null,
    ): IntentSpec? {
        if (!view.canLaunch || view.packageName.isBlank()) return null
        val ed = edition.takeIf { op == DesktopModeOp.SETUP }
        return when (view.status) {
            DesktopModeStatus.READY_DEDICATED -> dedicatedIntent(view.packageName, op, display, ed)
            DesktopModeStatus.READY_RUN_COMMAND -> runCommandIntent(view.packageName, op, ed)
            else -> null
        }
    }

    fun dedicatedIntent(
        packageName: String,
        op: DesktopModeOp,
        display: String = VictorSuite.DEFAULT_DISPLAY,
        edition: DesktopEdition? = null,
    ): IntentSpec =
        IntentSpec(
            packageName = packageName,
            action = VictorSuite.ACTION_DESKTOP_MODE,
            className = VictorSuite.SERVICE_DESKTOP_MODE,
            isService = true,
            permission = VictorSuite.PERMISSION_DESKTOP_MODE,
            stringExtras = buildMap {
                put(VictorSuite.EXTRA_OPERATION, op.wire)
                put(VictorSuite.EXTRA_DISPLAY, display)
                if (edition != null && op == DesktopModeOp.SETUP) put(VictorSuite.EXTRA_EDITION, edition.wire)
            },
        )

    fun runCommandIntent(packageName: String, op: DesktopModeOp, edition: DesktopEdition? = null): IntentSpec =
        IntentSpec(
            packageName = packageName,
            action = VictorSuite.RUN_COMMAND_ACTION,
            className = VictorSuite.RUN_COMMAND_SERVICE,
            isService = true,
            permission = VictorSuite.RUN_COMMAND_PERMISSION,
            stringExtras = mapOf(
                VictorSuite.EXTRA_COMMAND_PATH to VictorSuite.BASH_PATH,
                VictorSuite.EXTRA_WORKDIR to VictorSuite.HOME_PATH,
                VictorSuite.EXTRA_COMMAND_LABEL to "RootForge Desktop mode",
                VictorSuite.EXTRA_SESSION_ACTION to "0",
            ),
            stringArrayExtras = mapOf(
                VictorSuite.EXTRA_ARGUMENTS to listOf("-lc", runCommandLine(op, edition)),
            ),
            booleanExtras = mapOf(VictorSuite.EXTRA_BACKGROUND to false),
        )

    /** Here-document delimiter for [ENTRY_SCRIPT]; the script must never contain it on a line of its own. */
    const val ENTRY_HEREDOC_END = "ROOTFORGE_ENTRY_EOF"

    /**
     * The Termux-side `rootforge-desktop-mode`, bundled from `termux/desktop-mode-entry.sh`
     * (a test keeps the two identical). Written into Termux the first time a command runs
     * and it is missing, so a fresh install needs no manual copy.
     */
    val ENTRY_SCRIPT: String by lazy {
        val stream = DesktopMode::class.java.getResourceAsStream("desktop-mode-entry.sh")
            ?: error("desktop-mode-entry.sh is missing from the :core resources")
        stream.use { it.readBytes().toString(Charsets.UTF_8) }.also {
            require(it.lines().none { line -> line == ENTRY_HEREDOC_END }) { "entry script contains the heredoc delimiter" }
        }
    }

    /**
     * Fixed command line. The UI never interpolates user text into this: the operation and
     * edition are enum tokens, and the installed script is the bundled [ENTRY_SCRIPT].
     * If `rootforge-desktop-mode` is not on PATH and proot-distro is installed, it is written
     * to `$PREFIX/bin` first (mode 0700, via a temp file and `mv`).
     */
    fun runCommandLine(op: DesktopModeOp, edition: DesktopEdition? = null): String {
        val cmd = VictorSuite.ENTRY_COMMAND
        return buildString {
            append("if ! command -v $cmd >/dev/null 2>&1; then\n")
            append("  if command -v proot-distro >/dev/null 2>&1; then\n")
            append("    bin=\"${'$'}{PREFIX:-${VictorSuite.TERMUX_FILES}/usr}/bin\"\n")
            append("    t=\"${'$'}(mktemp \"${'$'}bin/.$cmd.XXXXXX\")\" || { echo 'Could not write to the Termux bin folder.'; exit 1; }\n")
            append("    cat > \"${'$'}t\" <<'$ENTRY_HEREDOC_END'\n")
            append(ENTRY_SCRIPT.trimEnd('\n'))
            append("\n$ENTRY_HEREDOC_END\n")
            append("    chmod 700 \"${'$'}t\" && mv -f \"${'$'}t\" \"${'$'}bin/$cmd\" || { rm -f \"${'$'}t\"; echo 'Could not install $cmd.'; exit 1; }\n")
            append("    echo \"Installed $cmd in ${'$'}bin\"\n")
            append("  else\n")
            append("    echo '$cmd is not on PATH and proot-distro is not installed. Install the RootForge rootfs with its install.sh first.'\n")
            append("    exit 1\n")
            append("  fi\n")
            append("fi\n")
            append("exec $cmd ${opWords(op, edition)}")
        }
    }

    /** The words after the command: the operation, and for setup only, an edition token from the enum. */
    fun opWords(op: DesktopModeOp, edition: DesktopEdition?): String =
        if (op == DesktopModeOp.SETUP && edition != null) "${op.wire} ${edition.wire}" else op.wire

    fun pick(installed: List<CompanionPackage>): CompanionPackage? {
        val byName = installed.associateBy { it.packageName }
        return VictorSuite.CANDIDATE_PACKAGES.firstNotNullOfOrNull { byName[it] }
    }

    fun shortCert(hex: String): String = if (hex.length <= 16) hex else hex.take(16) + "…"
}
