package app.tingyu.sharing

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** The URI names one installed artifact. No part of it is ever interpreted as a filesystem path. */
class InstalledApkProvider : ContentProvider() {
    override fun onCreate() = true

    private fun apk(uri: Uri): File {
        val app = requireNotNull(context)
        if (uri != installedApkUri(app)) throw FileNotFoundException("安装包地址无效")
        return installedStandaloneApk(app) ?: throw FileNotFoundException("请改为分享下载链接")
    }

    override fun getType(uri: Uri): String? =
        if (uri == installedApkUri(requireNotNull(context))) APK_MIME_TYPE else null

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val file = apk(uri)
        val supported = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val columns = projection?.filter { it in supported }?.toTypedArray() ?: supported
        return MatrixCursor(columns, 1).apply {
            val row = newRow()
            for (column in columns) {
                if (column == OpenableColumns.DISPLAY_NAME) row.add(sharedApkName) else row.add(file.length())
            }
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("安装包仅支持读取")
        return ParcelFileDescriptor.open(apk(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
