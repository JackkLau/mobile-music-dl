package app.tingyu

import app.tingyu.data.music.CommentSong
import app.tingyu.data.music.CommentPage
import app.tingyu.data.music.MusicLoginRequired
import app.tingyu.model.CommentPhase
import app.tingyu.model.MusicLoginChallenge
import app.tingyu.model.MusicSource
import app.tingyu.model.SongCommentsState
import app.tingyu.model.Track
import app.tingyu.util.userMessage
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Only the pending login target survives process recreation. Comments and credentials stay out of saved state. */
@Serializable
internal data class PendingCommentLogin(
    val track: Track, val followPlayback: Boolean, val login: MusicLoginChallenge, val song: CommentSong?,
) {
    fun restore() = SongCommentsState(track, login.source, followPlayback, CommentPhase.LOGIN_REQUIRED, song = song, login = login)
}

/** All transitions are confined to the ViewModel's main-thread scope. */
internal class SongCommentsController(
    private val scope: CoroutineScope,
    private val signedIn: (MusicSource) -> Boolean,
    private val songs: suspend (Track, MusicSource) -> List<CommentSong>,
    private val comments: suspend (CommentSong, Int) -> CommentPage,
    restored: PendingCommentLogin?,
    private val publish: (SongCommentsState?) -> Unit,
) {
    private var state = restored?.restore()
    private var job: Job? = null
    private var generation = 0L
    private var nextPage = 0

    fun open(track: Track, followPlayback: Boolean) {
        val source = when {
            track.source != MusicSource.BILIBILI && !track.localOnly -> track.source
            !signedIn(MusicSource.NETEASE) && signedIn(MusicSource.QQ) -> MusicSource.QQ
            else -> MusicSource.NETEASE
        }
        query(SongCommentsState(track, source, followPlayback))
    }

    fun selectSource(source: MusicSource) {
        val current = state ?: return
        if (source == MusicSource.BILIBILI || source == current.source) return
        query(SongCommentsState(current.track, source, current.followPlayback))
    }

    fun selectSong(song: CommentSong) {
        val current = state ?: return
        if (current.phase != CommentPhase.CHOOSE_SONG || song !in current.candidates) return
        query(current.copy(song = song))
    }

    fun chooseVersion() {
        val current = state ?: return
        if (current.candidates.size < 2 || current.phase == CommentPhase.LOADING || current.login != null) return
        generation++
        job?.cancel()
        set(current.copy(phase = CommentPhase.CHOOSE_SONG, song = null, comments = emptyList(), error = null,
            loadingMore = false, moreError = null, moreLoginRequired = false, hasMore = false))
    }

    fun retry() {
        val current = state ?: return
        if (current.phase != CommentPhase.ERROR || current.login != null) return
        query(current)
    }

    private fun query(target: SongCommentsState) {
        val request = ++generation
        job?.cancel()
        nextPage = 0
        var current = target.copy(phase = CommentPhase.LOADING, comments = emptyList(), error = null, login = null,
            hasMore = false, loadingMore = false, moreError = null, moreLoginRequired = false)
        set(current)
        job = scope.launch {
            try {
                val song = current.song ?: run {
                    val matches = songs(current.track, current.source)
                    if (request != generation) return@launch
                    val single = matches.singleOrNull()
                    val crossCatalog = current.track.localOnly || current.track.source != current.source
                    val differentDuration = single != null && current.track.durationMs > 0 && single.durationMs > 0 &&
                        abs(current.track.durationMs - single.durationMs) > 2_000L
                    if (single == null || crossCatalog && (current.track.artist.isBlank() || differentDuration)) {
                        val phase = if (matches.isEmpty()) CommentPhase.NO_MATCH else CommentPhase.CHOOSE_SONG
                        set(current.copy(phase = phase, candidates = matches))
                        return@launch
                    }
                    single
                }
                current = current.copy(song = song)
                readPage(current, song, 0, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: MusicLoginRequired) {
                if (request == generation) set(current.copy(phase = CommentPhase.LOGIN_REQUIRED))
            } catch (e: Exception) {
                if (request == generation) set(current.copy(phase = CommentPhase.ERROR,
                    error = userMessage(e, "评论加载失败，请稍后重试")))
            }
        }
    }

    fun loadMore() {
        val current = state ?: return
        val song = current.song ?: return
        if (current.phase != CommentPhase.READY || !current.hasMore || current.loadingMore || current.moreLoginRequired) return
        val request = ++generation
        set(current.copy(loadingMore = true, moreError = null))
        job = scope.launch {
            try {
                readPage(current, song, nextPage, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: MusicLoginRequired) {
                if (request == generation) set(current.copy(loadingMore = false, moreError = null, moreLoginRequired = true))
            } catch (e: Exception) {
                if (request == generation) set(current.copy(loadingMore = false,
                    moreError = userMessage(e, "更多评论加载失败，请重试")))
            }
        }
    }

    private suspend fun readPage(current: SongCommentsState, song: CommentSong, page: Int, request: Long) {
        val result = comments(song, page)
        if (request != generation) return
        nextPage = page + 1
        set(current.copy(phase = CommentPhase.READY, comments = (current.comments + result.items).distinctBy { it.id },
            hasMore = result.hasMore, loadingMore = false, moreError = null, moreLoginRequired = false))
    }

    fun requestLogin() {
        val current = state ?: return
        if ((current.phase != CommentPhase.LOGIN_REQUIRED && !current.moreLoginRequired) || current.login != null) return
        set(current.copy(login = MusicLoginChallenge(current.source, "comments-" + UUID.randomUUID(), current.track.title)))
    }

    fun finishLogin(id: String, signedIn: Boolean): Boolean {
        val current = state ?: return false
        if (current.login?.id != id) return false
        when {
            !signedIn -> set(current.copy(login = null))
            current.moreLoginRequired -> {
                set(current.copy(login = null, moreLoginRequired = false))
                loadMore()
            }
            else -> query(current)
        }
        return true
    }

    fun playbackChanged(track: Track?) {
        val current = state ?: return
        if (current.followPlayback && (track == null || track.id != current.track.id ||
            track.cid != current.track.cid || track.title != current.track.title || track.artist != current.track.artist)) close()
    }

    fun close() {
        if (state == null) return
        generation++
        job?.cancel()
        job = null
        set(null)
    }

    private fun set(next: SongCommentsState?) {
        state = next
        publish(next)
    }
}
