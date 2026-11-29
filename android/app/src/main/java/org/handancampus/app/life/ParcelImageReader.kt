package org.handancampus.app.life

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

internal object ParcelImageReader {
    fun read(context: Context, uri: Uri): Pair<String, String> {
        require(uri.scheme == "content" && uri.userInfo == null)
        val authority = requireNotNull(uri.authority)
        require(authority !in context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_PROVIDERS)
            .providers.orEmpty().flatMap { it.authority.split(';') })
        val bytes = context.contentResolver.openInputStream(uri)!!.use { input ->
            val output = ByteArrayOutputStream()
            val chunk = ByteArray(16384)
            while (true) {
                val count = input.read(chunk)
                if (count < 0) break
                require(output.size() + count <= 16 * 1024 * 1024)
                output.write(chunk, 0, count)
            }
            output.toByteArray()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 1..32000 && bounds.outHeight in 1..32000)
        val options = BitmapFactory.Options()
        while (bounds.outWidth.toLong() * bounds.outHeight / options.inSampleSize.coerceAtLeast(1) /
            options.inSampleSize.coerceAtLeast(1) > 6_000_000) options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        val exif = runCatching { ExifInterface(bytes.inputStream()) }.getOrNull()
        val matrix = Matrix().apply {
            if (exif?.isFlipped == true) postScale(-1f, 1f)
            postRotate(exif?.rotationDegrees?.toFloat() ?: 0f)
        }
        val bitmap = if (matrix.isIdentity) decoded else
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also { decoded.recycle() }
        val engine = TessBaseAPI()
        try {
            val root = File(context.noBackupFilesDir, "parcel-ocr-v1")
            prepareModel(context, root)
            check(engine.init(root.absolutePath, "chi_sim"))
            engine.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
            engine.setImage(bitmap)
            val raw = engine.getUTF8Text().orEmpty()
            val normalized = raw.replace(Regex("""(?<=[\p{IsHan}])[ \t]+(?=[\p{IsHan}])"""), "")
                .replace(Regex("""(?<=[A-Za-z0-9])\s*-\s*(?=[A-Za-z0-9])"""), "-")
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            return normalized to fingerprint
        } finally {
            engine.recycle()
            bitmap.recycle()
        }
    }

    @Synchronized private fun prepareModel(context: Context, root: File) {
        val directory = File(root, "tessdata").apply { mkdirs() }
        val model = File(directory, "chi_sim.traineddata")
        if (model.isFile) return
        val tmp = File.createTempFile("chi", ".tmp", directory)
        try {
            context.assets.open("tessdata/chi_sim.traineddata").use { input -> tmp.outputStream().use { input.copyTo(it) } }
            check(tmp.renameTo(model))
        } finally { tmp.delete() }
    }
}
