package com.homelab.syncnest.desktop

import java.awt.Desktop
import java.io.File
import java.net.URI

/**
 * Shows the Web Desktop in a window of its own: Edge, Chrome, Chromium or Brave in "app" mode
 * (no tabs or address bar), with a separate browser profile so it opens even when that browser is
 * already running. Falls back to the default browser.
 */
object WebWindow {
    private val windows = System.getProperty("os.name").lowercase().contains("win")

    private fun candidates(): List<String> {
        if (windows) {
            val roots = listOfNotNull(System.getenv("ProgramFiles(x86)"), System.getenv("ProgramFiles"), System.getenv("LOCALAPPDATA"))
            val rel = listOf(
                "Microsoft\\Edge\\Application\\msedge.exe",
                "Google\\Chrome\\Application\\chrome.exe",
                "BraveSoftware\\Brave-Browser\\Application\\brave.exe",
                "Chromium\\Application\\chrome.exe"
            )
            return rel.flatMap { r -> roots.map { File(it, r).path } }.filter { File(it).isFile }
        }
        val names = listOf(
            "google-chrome", "google-chrome-stable", "chromium", "chromium-browser", "microsoft-edge",
            "microsoft-edge-stable", "brave-browser"
        )
        val path = System.getenv("PATH").orEmpty().split(File.pathSeparator)
        return names.mapNotNull { n -> path.map { File(it, n) }.firstOrNull { it.canExecute() }?.path }
    }

    /** Opens [url]; returns a short description of what was used, for the status line. */
    fun open(url: String): String {
        val profile = File(Paths.dir, "web-desktop-browser").apply { mkdirs() }
        for (exe in candidates()) {
            val ok = runCatching {
                ProcessBuilder(
                    exe, "--app=$url", "--user-data-dir=${profile.path}", "--no-first-run",
                    "--no-default-browser-check", "--window-size=1440,900"
                ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            }.isSuccess
            if (ok) return "Opened in its own ${File(exe).nameWithoutExtension} window."
        }
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI(url))
            return "Opened in your default browser."
        }
        val opener = if (windows) listOf("rundll32", "url.dll,FileProtocolHandler", url) else listOf("xdg-open", url)
        ProcessBuilder(opener).start()
        return "Opened in your default browser."
    }
}
