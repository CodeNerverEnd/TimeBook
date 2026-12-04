package com.liubishchev.timebook.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.liubishchev.timebook.data.RecordPhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * 手账图片的落地与读取。
 *
 * 两条原则：
 *  1. 图片复制到 App 私有目录，不持有相册 URI —— 相册以后删了、换机了都不影响手账。
 *  2. 先按 EXIF 转正、再压到最长边 1600px / JPEG 82，避免一张照片就把备份撑到几十 MB。
 */
object PhotoStore {

    private const val DIR_NAME = "journal_photos"
    private const val MAX_EDGE = 1600
    private const val THUMB_EDGE = 360
    private const val JPEG_QUALITY = 82

    /** 一条手账最多九张，跟原型九宫格一致。 */
    const val MAX_PER_RECORD = 9

    private fun dir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    /** 只允许本目录内的简单文件名，避免备份里塞路径穿越。 */
    fun fileOf(context: Context, name: String): File? {
        if (name.isBlank() || name.contains('/') || name.contains('\\') || name.contains("..")) return null
        val file = File(dir(context), name)
        return if (file.exists() && file.isFile) file else null
    }

    private fun newName(recordId: Long): String =
        "${recordId}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.jpg"

    /** 从系统选图器返回的 URI 复制并压缩进私有目录。 */
    suspend fun addFromUris(
        context: Context,
        recordId: Long,
        uris: List<Uri>,
        startOrder: Int = 0
    ): List<RecordPhoto> = withContext(Dispatchers.IO) {
        val result = ArrayList<RecordPhoto>()
        uris.forEachIndexed { index, uri ->
            runCatching {
                val bytes = readAndCompress(context, uri) ?: return@runCatching
                val name = newName(recordId)
                File(dir(context), name).writeBytes(bytes)
                result.add(RecordPhoto(recordId = recordId, file = name, sortOrder = startOrder + index))
            }
        }
        result
    }

    /** 导入备份时，把 data URI 还原成一个本地文件。 */
    suspend fun addFromDataUri(
        context: Context,
        recordId: Long,
        dataUri: String,
        order: Int
    ): RecordPhoto? = withContext(Dispatchers.IO) {
        runCatching {
            val comma = dataUri.indexOf(',')
            if (!dataUri.startsWith("data:image/") || comma < 0) return@runCatching null
            val bytes = Base64.decode(dataUri.substring(comma + 1), Base64.DEFAULT)
            if (bytes.isEmpty()) return@runCatching null
            val name = newName(recordId)
            File(dir(context), name).writeBytes(bytes)
            RecordPhoto(recordId = recordId, file = name, sortOrder = order)
        }.getOrNull()
    }

    fun deleteFiles(context: Context, names: List<String>) {
        names.forEach { name -> fileOf(context, name)?.delete() }
    }

    /** 覆盖导入前清空旧图片，避免残留孤儿文件。 */
    fun deleteAllFiles(context: Context) {
        dir(context).listFiles()?.forEach { if (it.isFile) it.delete() }
    }

    fun toDataUri(context: Context, name: String): String? {
        val file = fileOf(context, name) ?: return null
        return "data:image/jpeg;base64," + Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
    }

    // ------------------------------------------------------------------ 解码

    fun decodeFile(context: Context, name: String, maxEdge: Int = THUMB_EDGE): ImageBitmap? {
        val file = fileOf(context, name) ?: return null
        return decodeFileSampled(file, maxEdge)?.asImageBitmap()
    }

    suspend fun decodeUri(context: Context, uri: Uri, maxEdge: Int = THUMB_EDGE): ImageBitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                val sample = sampleSize(maxOf(bounds.outWidth, bounds.outHeight), maxEdge)
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                    ?.let { scaleDown(it, maxEdge) }
                    ?.asImageBitmap()
            }.getOrNull()
        }

    private fun sampleSize(edge: Int, maxEdge: Int): Int {
        var sample = 1
        while (edge / sample > maxEdge * 2) sample *= 2
        return sample.coerceAtLeast(1)
    }

    private fun decodeFileSampled(file: File, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val sample = sampleSize(maxOf(bounds.outWidth, bounds.outHeight), maxEdge)
        val bitmap = BitmapFactory.decodeFile(
            file.path,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null
        return scaleDown(bitmap, maxEdge)
    }

    private fun scaleDown(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        val longest = maxOf(width, height)
        if (longest <= maxEdge) return bitmap
        val ratio = maxEdge.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (width * ratio).toInt().coerceAtLeast(1),
            (height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    private fun readAndCompress(context: Context, uri: Uri): ByteArray? {
        val resolver = context.contentResolver
        val temp = File.createTempFile("timebook_", ".img", context.cacheDir)
        try {
            resolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            } ?: return null

            // 手机相册常见横竖屏信息在 EXIF 里，不转正的话手账里会躺倒
            val orientation = runCatching {
                @Suppress("DEPRECATION")
                ExifInterface(temp.path).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.path, bounds)
            val sample = sampleSize(maxOf(bounds.outWidth, bounds.outHeight), MAX_EDGE)
            val decoded = BitmapFactory.decodeFile(
                temp.path,
                BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: return null

            val upright = rotate(decoded, orientation)
            val scaled = scaleDown(upright, MAX_EDGE)
            val output = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
            return output.toByteArray()
        } finally {
            runCatching { temp.delete() }
        }
    }

    private fun rotate(bitmap: Bitmap, orientation: Int): Bitmap {
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
