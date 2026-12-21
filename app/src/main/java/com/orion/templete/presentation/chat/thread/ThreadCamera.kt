package com.orion.templete.presentation.chat.thread

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

// Where the phone's camera app saves a photo taken from the chat composer: a file in the app's cache, handed to the
// camera through the app's FileProvider (its paths already cover the cache directory).
object ThreadCamera {
    private const val TAG = "ThreadCamera"
    private const val FOLDER = "chat_camera"

    // A sent photo is uploaded right away; a day covers retries of a failed upload
    private const val KEEP_MS = 24 * 60 * 60 * 1000L

    // A new, empty photo file for the camera to write into. Photos of earlier days are cleared on the way.
    fun newPhotoUri(context: Context): Uri {
        val folder = File(context.cacheDir, FOLDER).apply { mkdirs() }
        val now = System.currentTimeMillis()
        try {
            folder.listFiles()?.forEach { old -> if (now - old.lastModified() > KEEP_MS) old.delete() }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't clear old camera photos", e)
        }
        val photo = File(folder, "photo-$now.jpg")
        return FileProvider.getUriForFile(context, context.packageName + ".provider", photo)
    }
}
