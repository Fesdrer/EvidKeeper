package com.example.evidkeeper.data.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import com.example.evidkeeper.util.FileType
import com.example.evidkeeper.util.classifyFile
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * 把一个有序的文件列表合并为单个 PDF。
 *
 * - PDF 文件：逐页 importPage，保留原始矢量内容（文字可搜索、文件体积小）。
 * - 图片文件：按 EXIF 方向校正后，作为整页图片写入。
 * - 其它类型不处理（调用方应只传入图片/PDF）。
 *
 * 单个文件损坏/加密时跳过并记录失败，不中断整体导出。
 */
class PdfMergeExporter(private val context: Context) {

    data class Input(val uri: Uri, val name: String)

    data class Outcome(
        val pageCount: Int,
        val failures: List<String>,
    )

    private val initialized = AtomicBoolean(false)

    suspend fun merge(
        inputs: List<Input>,
        output: File,
        onProgress: (done: Int, total: Int, currentName: String) -> Unit,
    ): Outcome = withContext(Dispatchers.IO) {
        ensureInitialized()

        val dest = PDDocument()
        var pageCount = 0
        val failures = mutableListOf<String>()

        try {
            inputs.forEachIndexed { index, input ->
                try {
                    val added = when (classifyFile(input.name, context.contentResolver.getType(input.uri))) {
                        FileType.PDF -> appendPdf(dest, input.uri)
                        FileType.IMAGE -> appendImage(dest, input.uri, input.name)
                        else -> 0
                    }
                    if (added <= 0) {
                        failures += input.name
                    } else {
                        pageCount += added
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "合并失败，跳过: ${input.name}", e)
                    failures += input.name
                }
                onProgress(index + 1, inputs.size, input.name)
            }

            if (pageCount == 0) {
                throw IOException("没有可导出的页面")
            }
            dest.save(output)
            Outcome(pageCount = pageCount, failures = failures)
        } catch (e: Exception) {
            output.delete()
            throw e
        } finally {
            dest.close()
        }
    }

    // ── PDF：无损导入每一页 ──
    private fun appendPdf(dest: PDDocument, uri: Uri): Int {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("无法打开 PDF")
        return stream.use {
            PDDocument.load(it).use { source ->
                source.pages.forEach { page -> dest.importPage(page) }
                source.numberOfPages
            }
        }
    }

    // ── 图片：校正方向后作为整页图片 ──
    private fun appendImage(dest: PDDocument, uri: Uri, fileName: String): Int {
        val decoded = decodeBitmap(uri)
            ?: throw IOException("无法解码图片")
        val bitmap = applyExifRotation(uri, decoded)
        try {
            val width = bitmap.width.toFloat()
            val height = bitmap.height.toFloat()

            // 页宽固定 595pt（约 A4 宽），页高按图片比例；过高时整体缩小
            var pageWidth = PAGE_WIDTH
            var pageHeight = pageWidth * height / width
            if (pageHeight > MAX_PAGE_HEIGHT) {
                val scale = MAX_PAGE_HEIGHT / pageHeight
                pageWidth *= scale
                pageHeight *= scale
            }

            val page = PDPage(PDRectangle(pageWidth, pageHeight))
            dest.addPage(page)

            val image = if (isJpeg(fileName)) {
                JPEGFactory.createFromImage(dest, bitmap, 0.9f)
            } else {
                LosslessFactory.createFromImage(dest, bitmap)
            }
            PDPageContentStream(dest, page).use { content ->
                content.drawImage(image, 0f, 0f, pageWidth, pageHeight)
            }
            return 1
        } finally {
            bitmap.recycle()
        }
    }

    /** 两遍解码：先读尺寸，再按最长边 3000px 采样 */
    private fun decodeBitmap(uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (max(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_IMAGE_DIMENSION) {
            sampleSize *= 2
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    /** 按 EXIF 方向旋转/翻转图片；返回的对象由调用方负责 recycle */
    private fun applyExifRotation(uri: Uri, bitmap: Bitmap): Bitmap {
        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            Log.w(TAG, "读取 EXIF 方向失败", e)
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }

        return try {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        } catch (e: Exception) {
            Log.w(TAG, "旋转图片失败", e)
            bitmap
        }
    }

    private fun isJpeg(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext == "jpg" || ext == "jpeg"
    }

    private fun ensureInitialized() {
        if (initialized.compareAndSet(false, true)) {
            PDFBoxResourceLoader.init(context.applicationContext)
        }
    }

    companion object {
        private const val TAG = "PdfMergeExporter"
        private const val PAGE_WIDTH = 595f
        private const val MAX_PAGE_HEIGHT = 1684f
        private const val MAX_IMAGE_DIMENSION = 3000
    }
}
