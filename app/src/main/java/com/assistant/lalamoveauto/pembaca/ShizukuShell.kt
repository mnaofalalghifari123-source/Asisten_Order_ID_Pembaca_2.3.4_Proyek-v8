package com.assistant.lalamoveauto.pembaca

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * Satu pintu untuk semua perintah shell Shizuku (dump layar, tap, swipe, screencap).
 * Ada dua implementasi:
 *  - [UserServiceShell]: proses UserService (app_process) lewat AIDL [IShizukuReaderService].
 *  - [DirectShell]: perintah dijalankan langsung oleh server Shizuku lewat
 *    `IShizukuService.newProcess` — tidak butuh app_process, sehingga tetap jalan di ROM Android 15
 *    yang memblokir/menggantung UserService.
 *
 * Semua metode bersifat blocking: panggil dari thread latar, jangan dari main thread.
 */
interface ShizukuShell {
    /** Label mode untuk UI, mis. "UserService IPC" atau "Direct Shell". */
    val modeName: String

    fun ping(): Boolean
    fun dumpWindowXml(): String
    fun performTap(x: Int, y: Int): Boolean
    fun performSwipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Int): Boolean

    /** 1 = Tunai, 2 = Non-Tunai, 0 = tidak jelas. */
    fun detectPaymentColorHint(left: Int, top: Int, right: Int, bottom: Int): Int
}

/** Mode IPC: memanggil proses UserService Shizuku (uid shell/root) lewat AIDL. */
class UserServiceShell(private val reader: IShizukuReaderService) : ShizukuShell {

    override val modeName: String = "UserService IPC"

    override fun ping(): Boolean {
        return try {
            reader.asBinder().isBinderAlive && reader.ping()
        } catch (_: Throwable) {
            false
        }
    }

    override fun dumpWindowXml(): String {
        return try {
            reader.dumpWindowXml() ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    override fun performTap(x: Int, y: Int): Boolean {
        return try {
            reader.performTap(x, y)
        } catch (_: Throwable) {
            false
        }
    }

    override fun performSwipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Int): Boolean {
        return try {
            reader.performSwipe(startX, startY, endX, endY, durationMs)
        } catch (_: Throwable) {
            false
        }
    }

    override fun detectPaymentColorHint(left: Int, top: Int, right: Int, bottom: Int): Int {
        return try {
            reader.detectPaymentColorHint(left, top, right, bottom)
        } catch (_: Throwable) {
            0
        }
    }
}

/**
 * Mode Direct Shell (Android 15): setiap perintah dijalankan sebagai proses anak server Shizuku
 * (uid 2000 shell / uid 0 root) melalui [ShizukuBridge.runDirectShellCommand].
 */
object DirectShell : ShizukuShell {

    private const val DUMP_PATH = "/data/local/tmp/asisten_lalamove_ui.xml"
    private const val DUMP_TIMEOUT_MS = 10_000L
    private const val TAP_TIMEOUT_MS = 5_000L
    private const val SWIPE_TIMEOUT_MS = 6_000L
    private const val SCREENCAP_TIMEOUT_MS = 8_000L

    override val modeName: String = "Direct Shell"

    override fun ping(): Boolean = ShizukuBridge.isShizukuAvailable() && ShizukuBridge.hasPermission()

    override fun dumpWindowXml(): String {
        // Exit code uiautomator berbeda-beda antar ROM, jadi cukup pastikan isinya XML hierarki.
        val xml = ShizukuBridge.runDirectShellStdout(
            "rm -f $DUMP_PATH; uiautomator dump $DUMP_PATH >/dev/null 2>&1; cat $DUMP_PATH 2>/dev/null; rm -f $DUMP_PATH",
            DUMP_TIMEOUT_MS
        ) ?: return ""
        return if (xml.contains("<hierarchy")) xml else ""
    }

    override fun performTap(x: Int, y: Int): Boolean {
        return ShizukuBridge.runDirectShellCommand("input tap $x $y", TAP_TIMEOUT_MS).first == 0
    }

    override fun performSwipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Int): Boolean {
        val safeDuration = durationMs.coerceIn(120, 1200)
        return ShizukuBridge.runDirectShellCommand(
            "input swipe $startX $startY $endX $endY $safeDuration",
            SWIPE_TIMEOUT_MS
        ).first == 0
    }

    override fun detectPaymentColorHint(left: Int, top: Int, right: Int, bottom: Int): Int {
        // screencap tanpa nama file menulis PNG ke stdout → dibaca langsung lewat pipa newProcess.
        val png = ShizukuBridge.runDirectShellBytes("screencap -p", SCREENCAP_TIMEOUT_MS) ?: return 0
        if (png.isEmpty()) return 0
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        val bitmap = try {
            BitmapFactory.decodeByteArray(png, 0, png.size, options)
        } catch (_: Throwable) {
            null
        } ?: return 0
        return try {
            PaymentColorScorer.score(bitmap, left, top, right, bottom)
        } catch (_: Throwable) {
            0
        } finally {
            bitmap.recycle()
        }
    }
}
