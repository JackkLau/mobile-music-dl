package app.tingyu

import android.app.Application
import android.content.Context
import app.tingyu.data.auth.SessionStore
import app.tingyu.data.bili.BilibiliRepository
import app.tingyu.data.local.LibraryStore
import app.tingyu.data.local.LocalMusicManager
import app.tingyu.data.local.SongDetailsStore
import app.tingyu.data.local.SongFileImporter
import app.tingyu.lyrics.LyricsRepository
import app.tingyu.lyrics.LyricsLookup
import app.tingyu.catalog.MusicCatalogRepository
import java.io.File
import app.tingyu.download.DownloadCoordinator
import app.tingyu.debug.DebugSettingsStore

class MusicApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}

class AppContainer(context: Context) {
    val sessions = SessionStore(context)
    val debugSettings = DebugSettingsStore(context, available = BuildConfig.DEBUG)
    val bilibili = BilibiliRepository(sessions::cookieHeader, debugSettings::snapshot) {
        android.util.Log.i("TingYuDownload", it)
    }
    val library = LibraryStore(context)
    val songDetails = SongDetailsStore(File(context.filesDir, "song-details"))
    val songFiles = SongFileImporter(context)
    val catalog = MusicCatalogRepository(BuildConfig.VERSION_NAME)
    private val lrclib = LyricsRepository(BuildConfig.VERSION_NAME)
    val lyrics = LyricsLookup(catalog::lyrics, lrclib::find,
        catalog::lyricCandidates, lrclib::candidates, catalog::lyrics, lrclib::lyrics)
    val localMusic = LocalMusicManager(context, library)
    internal val musicShares = app.tingyu.data.music.MusicShareRepository(session = app.tingyu.auth.MusicWebSession::cookie)
    internal val songComments = app.tingyu.data.music.SongCommentsRepository(musicShares, app.tingyu.auth.MusicWebSession::cookie)
    val downloadFolders = app.tingyu.download.DownloadFolders(context)
    val downloads = DownloadCoordinator(context, bilibili, library, musicShares::resolve, refreshMusic = { songDetails.apply(musicShares.refresh(it)) },
        downloadFolder = { downloadFolders.current.value })
}
