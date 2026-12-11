package com.assistant.lalamoveauto.pembaca

import android.graphics.BitmapFactory
import android.os.Parcel
import android.os.Process
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Berjalan di proses UserService terpisah yang dijalankan Shizuku lewat app_process (uid 2000 / root).
 *
 * PENTING untuk stabilitas di Android 15:
 * - Konstruktor publik TANPA argumen dan tanpa pekerjaan berat (tidak ada blok init, tidak ada field
 *   yang diinisialisasi saat kelas dimuat selain konstanta compile-time). Shizuku membuat objek ini
 *   lewat refleksi, sehingga konstruktor harus ringan agar binder segera dikirim balik.
 * - Tidak memakai Context / SharedPreferences / kelas UI aplikasi.
 */
class ShizukuReaderService constructor() : IShizukuReaderService.Stub() {

    companion object {
        // Kode transaksi destroy yang dikirim server Shizuku (FIRST_CALL_TRANSACTION + 16777114).
        private const val SHIZUKU_DESTROY_TRANSACTION = 16777115

        // Cadangan untuk server/varian lama.
        private const val SHIZUKU_DESTROY_TRANSACTION_LEGACY = 16777114

        private const val DUMP_PATH = "/data/local/tmp/asisten_lalamove_ui.xml"
        private const val CAPTURE_PATH = "/data/local/tmp/asisten_lalamove_cap.png"
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == SHIZUKU_DESTROY_TRANSACTION || code == SHIZUKU_DESTROY_TRANSACTION_LEGACY) {
            destroy()
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }

    override fun destroy() {
        exitProcess(0)
    }

    /** Selalu true: bila panggilan ini sampai, berarti proses shell hidup dan merespons. */
    override fun ping(): Boolean = true

    override fun serviceUid(): Int = Process.myUid()

    override fun dumpWindowXml(): String {
        return try {
            val dumpFile = File(DUMP_PATH)
            if (dumpFile.exists()) dumpFile.delete()
            // Exit code uiautomator berbeda-beda antar ROM, jadi cukup pastikan perintah selesai & file ada.
            runShell("uiautomator dump $DUMP_PATH >/dev/null 2>&1", 8L) ?: return ""
            if (!dumpFile.exists()) return ""
            dumpFile.readText()
        } catch (_: Throwable) {
            ""
        }
    }

    override fun performTap(x: Int, y: Int): Boolean {
        return try {
            runShell("input tap $x $y", 5L) == 0
        } catch (_: Throwable) {
            false
        }
    }

    override fun performSwipe(
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Int
    ): Boolean {
        return try {
            val safeDuration = durationMs.coerceIn(120, 1200)
            runShell("input swipe $startX $startY $endX $endY $safeDuration", 6L) == 0
        } catch (_: Throwable) {
            false
        }
    }

    override fun detectPaymentColorHint(left: Int, top: Int, right: Int, bottom: Int): Int {
        return try {
            if (runShell("screencap -p $CAPTURE_PATH", 6L) != 0) return 0
            if (!File(CAPTURE_PATH).exists()) return 0

            val bitmap = BitmapFactory.decodeFile(CAPTURE_PATH) ?: return 0
            try {
                PaymentColorScorer.score(bitmap, left, top, right, bottom)
            } finally {
                bitmap.recycle()
            }
        } catch (_: Throwable) {
            0
        }
    }

    /**
     * Menjalankan perintah shell dengan batas waktu agar binder thread tidak pernah macet.
     * Mengembalikan exit code, atau null bila melewati batas waktu (proses dihentikan paksa).
     */
    private fun runShell(command: String, timeoutSeconds: Long): Int? {
        val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
        return try {
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                null
            } else {
                process.exitValue()
            }
        } finally {
            try {
                process.inputStream.close()
                process.errorStream.close()
                process.outputStream.close()
            } catch (_: Throwable) {
            }
        }
    }
}
