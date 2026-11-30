package app.tingyu.sharing

import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tingyu.model.LocalTrack
import app.tingyu.model.Track
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@Suppress("DEPRECATION")
@RunWith(AndroidJUnit4::class)
class MusicSharingDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val track = Track("BV1sVtw6JEeq", 349, "示例歌曲", artist = "示例歌手", page = 2,
        sourceUrl = "https://cdn.invalid/track?token=private")

    @Test fun shareLinksUseTheOfficialSitesAndSplitInstallsOfferTheSameLinks() {
        val split = object : ContextWrapper(app) {
            override fun getApplicationInfo() = ApplicationInfo(app.applicationInfo).apply {
                splitSourceDirs = arrayOf("/split_config.apk")
            }
        }
        assertFalse(canShareInstalledApk(split))
        listOf(appShareIntent(app, shareApk = false), appShareIntent(split, shareApk = true)).forEach { chooser ->
            val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            assertTrue(chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.contains(
                app.packageManager.getLaunchIntentForPackage(app.packageName)!!.component))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("text/plain", send.type)
            assertEquals(listOf("https://gitee.com/iamjacky/mobile-music-dl/releases",
                "https://github.com/JackkLau/mobile-music-dl/releases/latest"),
                Regex("https://\\S+").findAll(send.getStringExtra(Intent.EXTRA_TEXT).orEmpty()).map { it.value }.toList())
            assertFalse(send.hasExtra(Intent.EXTRA_STREAM))
            assertNull(send.clipData)
            assertEquals(0, send.flags)
        }
    }

    @Test fun sharesTheIdenticalInstalledSignedApkWithOnlyTemporaryReadAccess() {
        val pm = app.packageManager
        val info = pm.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        assertTrue(canShareInstalledApk(app))
        val chooser = appShareIntent(app, shareApk = true)
        val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertEquals(Intent.ACTION_SEND, send.action)
        assertFalse(send.hasExtra(Intent.EXTRA_TEXT))
        assertEquals("application/vnd.android.package-archive", send.type)
        val uri = requireNotNull(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals("content://${app.packageName}.sharing/weile-${info.versionName}.apk", uri.toString())
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        assertEquals(read, send.flags)
        assertEquals(read, chooser.flags and (read or write or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
        assertEquals(1, send.clipData!!.itemCount)
        assertEquals(uri, send.clipData!!.getItemAt(0).uri)
        assertEquals(uri, chooser.clipData!!.getItemAt(0).uri)
        val resolver = app.contentResolver
        assertEquals(send.type, resolver.getType(uri))
        val installed = File(app.applicationInfo.sourceDir)
        resolver.query(uri, null, null, null, null)!!.use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("weile-${info.versionName}.apk", cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            assertEquals(installed.length(), cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)))
            assertEquals(-1, cursor.getColumnIndex("_data"))
        }
        assertArrayEquals(installed.inputStream().use(::sha256), resolver.openInputStream(uri)!!.use(::sha256))
        val archive = requireNotNull(pm.getPackageArchiveInfo(installed.path, PackageManager.GET_SIGNING_CERTIFICATES))
        assertEquals(info.packageName, archive.packageName)
        assertEquals(info.longVersionCode, archive.longVersionCode)
        assertTrue(requireNotNull(info.signingInfo).apkContentsSigners.isNotEmpty())
        assertEquals(requireNotNull(info.signingInfo).apkContentsSigners.toSet(),
            requireNotNull(archive.signingInfo).apkContentsSigners.toSet())

        val testApp = InstrumentationRegistry.getInstrumentation().context
        val otherUid = testApp.applicationInfo.uid
        assertNotEquals(app.applicationInfo.uid, otherUid)
        assertFalse(pm.resolveContentProvider(uri.authority!!, 0)!!.exported)
        assertEquals(PackageManager.PERMISSION_DENIED, app.checkUriPermission(uri, -1, otherUid, read))
        try {
            app.grantUriPermission(testApp.packageName, uri, read)
            assertEquals(PackageManager.PERMISSION_GRANTED, app.checkUriPermission(uri, -1, otherUid, read))
            assertEquals(PackageManager.PERMISSION_DENIED, app.checkUriPermission(uri, -1, otherUid, write))
            assertEquals(PackageManager.PERMISSION_DENIED,
                app.checkUriPermission(Uri.withAppendedPath(uri, "neighbor"), -1, otherUid, read))
        } finally {
            app.revokeUriPermission(testApp.packageName, uri, read)
        }
        assertEquals(PackageManager.PERMISSION_DENIED, app.checkUriPermission(uri, -1, otherUid, read))
    }

    @Test fun installedApkProviderRejectsOtherPathsAndModifications() {
        val resolver = app.contentResolver
        val uri = installedApkUri(app)
        val authority = "content://${uri.authority}"
        listOf("/", "/weile-previous.apk", "${uri.encodedPath}/other", "/../base.apk", "/%2e%2e/base.apk", "${uri.encodedPath}?file=other")
            .map { Uri.parse(authority + it) }.forEach { invalid ->
                assertThrows(FileNotFoundException::class.java) { resolver.openFileDescriptor(invalid, "r")?.close() }
            }
        listOf("w", "rw", "wt", "wa", "rwt").forEach { mode ->
            assertThrows(FileNotFoundException::class.java) { resolver.openFileDescriptor(uri, mode)?.close() }
        }
        assertThrows(UnsupportedOperationException::class.java) { resolver.delete(uri, null, null) }
        assertThrows(UnsupportedOperationException::class.java) { resolver.update(uri, ContentValues(), null, null) }
        assertThrows(UnsupportedOperationException::class.java) { resolver.insert(uri, ContentValues()) }
    }

    private fun sha256(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return digest.digest()
            digest.update(buffer, 0, count)
        }
    }

    @Test fun remoteMusicOpensAChooserWithOnlyThePublicPageAndSongName() = runBlocking {
        val chooser = musicShareIntent(app, track)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertNotNull(chooser.resolveActivity(app.packageManager))
        val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertNull(send.component)
        assertNull(send.`package`)
        assertEquals("text/plain", send.type)
        assertEquals("示例歌曲 · 示例歌手\nhttps://www.bilibili.com/video/BV1sVtw6JEeq?p=2", send.getStringExtra(Intent.EXTRA_TEXT))
        assertFalse(send.hasExtra(Intent.EXTRA_STREAM))
        assertEquals(0, send.flags)
    }

    @Test fun localAudioGivesTheChooserReadAccessToOnlyTheSelectedFile(): Unit = runBlocking {
        val resolver = app.contentResolver
        val media = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = requireNotNull(resolver.insert(media, ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "share-${UUID.randomUUID()}.mp3")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/WeileTest/")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }))
        try {
            resolver.openOutputStream(uri)!!.use { it.write(byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0)) }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null) == 1)
            val local = LocalTrack(track, uri.toString())
            val chooser = musicShareIntent(app, track, local)
            val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            assertEquals("audio/mpeg", send.type)
            assertEquals(uri, send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertFalse(send.hasExtra(Intent.EXTRA_TEXT))
            assertEquals(1, send.clipData!!.itemCount)
            assertEquals(uri, send.clipData!!.getItemAt(0).uri)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, chooser.flags and
                (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
            assertThrows(IOException::class.java) {
                runBlocking { musicShareIntent(app, track.copy(page = 3), local) }
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun invalidLocalSourcesOfferNoAttachment() {
        val local = track.copy(localOnly = true)
        listOf("file:///data/user/0/app.tingyu/private", "https://cdn.invalid/song.mp3",
            "content://com.android.externalstorage.documents/tree/primary%3AMusic").forEach { uri ->
            assertThrows(IOException::class.java) { runBlocking { musicShareIntent(app, local, LocalTrack(local, uri)) } }
        }
        assertThrows(IOException::class.java) { runBlocking { musicShareIntent(app, local) } }
    }
}
