package com.seniorenlauncher.service

import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Log

/**
 * Keeps emporia's lid app from switching the torch back on by itself.
 *
 * That app stores "the torch is on" in its own provider and restores it whenever its lid screen
 * starts, which is every time the lid is shut. Switching the torch off anywhere else does not clear
 * the stored value, so one press left the torch coming back on at every use of the lid.
 *
 * So the stored value goes back to off whenever the torch goes off, and whenever the lid moves.
 */
object TorchMemory {

    private const val TAG = "TorchMemory"
    private const val NAME = "flash_status"
    private val TABLE: Uri =
        Uri.parse("content://com.emporia.emporialauncherrebuild.LContentProvider/global_table")

    private var worker: Handler? = null

    fun register(context: Context) {
        if (worker != null) return
        val app = context.applicationContext
        val handler = Handler(HandlerThread("torch-memory").apply { start() }.looper)
        worker = handler
        try {
            app.getSystemService(CameraManager::class.java)?.registerTorchCallback(
                object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        if (!enabled) forget(app)
                    }
                }, handler
            )
        } catch (e: Exception) {
            Log.w(TAG, "cannot follow the torch: ${e.message}")
        }
    }

    fun onLidMoved(context: Context) {
        val app = context.applicationContext
        worker?.post { forget(app) }
    }

    /** Writes only when something is stored, so our own write can never set off another one. */
    private fun forget(context: Context) {
        try {
            val resolver = context.contentResolver
            val stored = resolver.query(TABLE, arrayOf("value"), "name=?", arrayOf(NAME), null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            if (stored == null || stored == "0") return
            resolver.update(TABLE, ContentValues().apply { put("value", "0") }, "name=?", arrayOf(NAME))
            Log.i(TAG, "cleared the lid app's stored torch state")
        } catch (e: Exception) {
            // Not an emporia phone, or its app changed: there is nothing to clear.
            Log.w(TAG, "cannot clear the stored torch state: ${e.message}")
        }
    }
}
