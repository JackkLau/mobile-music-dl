package app.tingyu.sharing

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.tingyu.BuildConfig
import app.tingyu.R
import java.io.File

internal const val APK_MIME_TYPE = "application/vnd.android.package-archive"
internal val sharedApkName get() = "weile-${BuildConfig.VERSION_NAME}.apk"

internal fun installedApkUri(context: Context): Uri =
    Uri.parse("content://${context.packageName}.sharing/$sharedApkName")

internal fun installedStandaloneApk(context: Context): File? {
    val app = context.applicationInfo
    if (!app.splitSourceDirs.isNullOrEmpty()) return null
    return app.sourceDir?.let(::File)?.takeIf { it.isFile && it.canRead() }
}

internal fun canShareInstalledApk(context: Context): Boolean = installedStandaloneApk(context) != null

internal fun appShareIntent(context: Context, shareApk: Boolean): Intent {
    val name = context.getString(R.string.app_name)
    val send = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TITLE, name)
    if (shareApk && canShareInstalledApk(context)) {
        val uri = installedApkUri(context)
        send.type = APK_MIME_TYPE
        send.putExtra(Intent.EXTRA_STREAM, uri)
        send.clipData = ClipData(sharedApkName, arrayOf(APK_MIME_TYPE), ClipData.Item(uri))
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } else {
        send.type = "text/plain"
        send.putExtra(Intent.EXTRA_TEXT, "$name · Android 下载\n" +
            "Gitee：https://gitee.com/iamjacky/mobile-music-dl/releases\n" +
            "GitHub：https://github.com/JackkLau/mobile-music-dl/releases/latest")
    }
    return shareChooser(context, send, "分享$name")
}
