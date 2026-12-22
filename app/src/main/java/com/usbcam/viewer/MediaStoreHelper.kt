package com.usbcam.viewer

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SavedMedia(
    val uri: Uri,
    val mimeType: String,
    val isVideo: Boolean
)

object MediaStoreHelper {

    private const val ALBUM_NAME = "USBCamera"

    fun createTimestampName(prefix: String, extension: String): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "${prefix}_${stamp}.${extension}"
    }

    fun savePhotoToGallery(context: Context, sourceFile: File): SavedMedia? {
        val displayName = createTimestampName("IMG", "jpg")
        val mimeType = "image/jpeg"
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(
                context = context,
                sourceFile = sourceFile,
                collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                displayName = displayName,
                mimeType = mimeType,
                relativePath = "${Environment.DIRECTORY_PICTURES}/$ALBUM_NAME"
            )
        } else {
            saveLegacyFile(
                context = context,
                sourceFile = sourceFile,
                publicDirType = Environment.DIRECTORY_PICTURES,
                displayName = displayName,
                mimeType = mimeType
            )
        }
        sourceFile.delete()
        return uri?.let { SavedMedia(it, mimeType, isVideo = false) }
    }

    fun saveVideoToGallery(context: Context, sourceFile: File): SavedMedia? {
        val displayName = createTimestampName("VID", "mp4")
        val mimeType = "video/mp4"
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(
                context = context,
                sourceFile = sourceFile,
                collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                displayName = displayName,
                mimeType = mimeType,
                relativePath = "${Environment.DIRECTORY_MOVIES}/$ALBUM_NAME"
            )
        } else {
            saveLegacyFile(
                context = context,
                sourceFile = sourceFile,
                publicDirType = Environment.DIRECTORY_MOVIES,
                displayName = displayName,
                mimeType = mimeType
            )
        }
        sourceFile.delete()
        return uri?.let { SavedMedia(it, mimeType, isVideo = true) }
    }

    private fun saveViaMediaStore(
        context: Context,
        sourceFile: File,
        collection: Uri,
        displayName: String,
        mimeType: String,
        relativePath: String
    ): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val itemUri = resolver.insert(collection, values) ?: return null
        return try {
            resolver.openOutputStream(itemUri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out)
                }
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(itemUri, values, null, null)
            itemUri
        } catch (e: Exception) {
            resolver.delete(itemUri, null, null)
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacyFile(
        context: Context,
        sourceFile: File,
        publicDirType: String,
        displayName: String,
        mimeType: String
    ): Uri? {
        val targetDir = try {
            val dir = File(Environment.getExternalStoragePublicDirectory(publicDirType), ALBUM_NAME)
            if (!dir.exists()) dir.mkdirs()
            if (dir.canWrite()) dir else null
        } catch (_: Exception) {
            null
        } ?: File(context.getExternalFilesDir(publicDirType), ALBUM_NAME).apply { mkdirs() }

        val destFile = File(targetDir, displayName)
        return try {
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            }
            MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf(mimeType), null)
            Uri.fromFile(destFile)
        } catch (_: Exception) {
            null
        }
    }

    fun loadThumbnail(context: Context, media: SavedMedia): Bitmap? {
        return try {
            if (media.isVideo) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, media.uri)
                    retriever.getFrameAtTime(0)
                } finally {
                    retriever.release()
                }
            } else {
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                context.contentResolver.openInputStream(media.uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
