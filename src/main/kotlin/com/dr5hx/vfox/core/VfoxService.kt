package com.dr5hx.vfox.core

import com.dr5hx.vfox.model.VfoxScan
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.util.messages.Topic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Notified when a scan finishes.
 *
 * The tool window is built around the project opening, while the start-up scan runs in the
 * background — so the scan can complete before or after the window exists, and looking once cannot
 * tell which. Publishing every completed scan lets each view refresh itself, instead of sitting on
 * "not scanned yet" until the user rescans by hand.
 */
fun interface VfoxScanListener {
    /** Called after a scan finished, with its result. */
    fun scanCompleted(scan: VfoxScan)
}

/**
 * Application-level holder for the latest vfox scan.
 *
 * A scan is expensive (one vfox process per installed version), so it runs once in the background
 * at start-up and on explicit refresh; everything else reads the cached result.
 */
interface VfoxService {
    /** The most recent scan result, or null when no scan has completed yet. */
    fun lastScan(): VfoxScan?

    /** Share the inventory across project opens; failed discoveries are retried. */
    suspend fun startupScan(): VfoxScan

    /** Explicit refreshes and mutations always re-read the installation. */
    suspend fun rescan(): VfoxScan

    /** Every version discovered in the last scan. */
    fun versions(): List<VfoxSdkVersion>

    /** The vfox executable in use, for diagnostics; null when running from disk scan only. */
    fun executablePath(): String?

    companion object {
        /**
         * Published after every completed scan, whichever path ran it — the start-up activity, the
         * tool window's *Rescan*, or a settings change.
         *
         * Delivered on the thread that ran the scan, so a listener that touches the UI must hop to
         * the EDT itself.
         */
        val SCAN_COMPLETED: Topic<VfoxScanListener> =
            Topic.create("vfox scan completed", VfoxScanListener::class.java)

        fun getInstance(): VfoxService = service()
    }
}

@Service
class VfoxServiceImpl : VfoxService {

    internal data class Discovery(val scan: VfoxScan, val executable: String? = null)

    private val cached = AtomicReference<Discovery?>(null)

    override fun lastScan(): VfoxScan? = cached.get()?.scan

    override fun versions(): List<VfoxSdkVersion> = lastScan()?.allVersions() ?: emptyList()

    override fun executablePath(): String? = cached.get()?.executable

    private val scanLock = Mutex()
    private var scannedWith: String? = null // guarded by scanLock

    private var completedAt = 0L // monotonic; reused snapshots do not extend their lifetime

    internal data class Inventory(val scan: VfoxScan, val reused: Boolean) {
        fun outcome() = when {
            reused -> VfoxActionExecutor.Outcome.skipped("using cached inventory: versions=${scan.allVersions().size}")
            scan.issue != null -> VfoxActionExecutor.Outcome.skipped(scan.issue.name)
            scan.error != null -> VfoxActionExecutor.Outcome.failed(scan.error)
            else -> VfoxActionExecutor.Outcome.succeeded("SDKs=${scan.sdks.size} versions=${scan.allVersions().size}")
        }
    }

    override suspend fun startupScan(): VfoxScan = withContext(Dispatchers.IO) {
        loadScan(force = false).scan
    }

    override suspend fun rescan(): VfoxScan = withContext(Dispatchers.IO) { loadScan(force = true).scan }

    internal suspend fun loadScan(
        force: Boolean,
        configured: String? = VfoxSettings.getInstance().state.vfoxExecutable,
        nanoTime: () -> Long = System::nanoTime,
        discover: suspend (String?) -> Discovery = {
            val cli = VfoxCliRunner(VfoxCliRunner.locateExecutable(it))
            Discovery(VfoxScanner(runner = cli).scan(), cli.executablePath)
        },
    ): Inventory = VfoxActionExecutor.plugin.runSuspending(
        if (force) "refresh inventory" else "startup inventory", summarize = Inventory::outcome,
    ) {
        scanLock.withLock { scanOrReuse(force, configured, nanoTime, discover) }
    }

    private suspend fun scanOrReuse(
        force: Boolean, configured: String?, nanoTime: () -> Long, discover: suspend (String?) -> Discovery,
    ): Inventory {
        val previous = lastScan()
        if (!force && configured == scannedWith && previous != null && !previous.isEmpty && previous.error == null &&
            nanoTime() - completedAt < TimeUnit.MINUTES.toNanos(1)) {
            return Inventory(previous, reused = true)
        }
        val result = try {
            discover(configured)
        } catch (e: CancellationException) {
            throw e
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            thisLogger().warn("vfox scan failed", e)
            Discovery(VfoxScan(error = e.message ?: e.javaClass.simpleName))
        }
        currentCoroutineContext().ensureActive()
        completedAt = nanoTime()
        scannedWith = configured
        record(result)
        return Inventory(result.scan, reused = false)
    }

    /**
     * Caches [scan] and tells every listener about it.
     *
     * Separated from [rescan] so the state change a completed scan makes can be exercised without a
     * vfox installation — the scan itself being the only part that needs one.
     */
    internal fun record(scan: VfoxScan) = record(Discovery(scan))

    private fun record(result: Discovery) {
        val (scan, executable) = result
        // The cache is written *before* listeners run, so a listener that reads [lastScan] in its
        // handler sees the scan it was just handed rather than the previous one.
        cached.set(result)
        thisLogger().info(
            "vfox scan: ${scan.sdks.size} SDK(s), ${scan.allVersions().size} version(s), " +
                "home=${scan.home}, cli=$executable" +
                (scan.error?.let { ", error=$it" } ?: "")
        )
        // Every scan is recorded here, from whichever path triggered it (start-up, tool-window
        // rescan, settings change), so the log always reflects what the plugin last saw.
        VfoxLog.scan(scan)
        ApplicationManager.getApplication().messageBus
            .syncPublisher(VfoxService.SCAN_COMPLETED)
            .scanCompleted(scan)
    }
}
