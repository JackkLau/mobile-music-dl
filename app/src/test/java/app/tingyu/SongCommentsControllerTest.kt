package app.tingyu

import app.tingyu.data.music.CommentSong
import app.tingyu.data.music.CommentPage
import app.tingyu.data.music.MusicLoginRequired
import app.tingyu.data.music.SongComment
import app.tingyu.model.CommentPhase
import app.tingyu.model.MusicLoginChallenge
import app.tingyu.model.MusicSource
import app.tingyu.model.SongCommentsState
import app.tingyu.model.Track
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SongCommentsControllerTest {
    private val track = Track("BV123", 1, "候鸟", "测试歌手")
    private val song = CommentSong(MusicSource.NETEASE, "23", "候鸟", "测试歌手")
    private val otherSong = song.copy(id = "24", album = "录音室专辑")
    private val review = SongComment("9", "听众", "喜欢这个版本", 2)
    private val finalPage = CommentPage(listOf(review), hasMore = false)
    private val emptyPage = CommentPage(emptyList(), hasMore = false)

    @Test fun crossPlatformUsesSignedInProviderButNativeTrackUsesItsOwnIdProvider() = runTest {
        var state: SongCommentsState? = null
        val searched = mutableListOf<MusicSource>()
        val controller = SongCommentsController(this, { it == MusicSource.QQ }, { _, source ->
            searched += source
            listOf(song.copy(source = source))
        }, { _, _ -> finalPage }, null) { state = it }
        assertTrue(searched.isEmpty())
        controller.open(track, followPlayback = false)
        runCurrent()
        assertEquals(listOf(MusicSource.QQ), searched)
        assertEquals(listOf(review), state?.comments)
        controller.open(track.copy(source = MusicSource.NETEASE), followPlayback = true)
        runCurrent()
        assertEquals(MusicSource.NETEASE, searched.last())
    }

    @Test fun ambiguousVersionIsSelectedByUserAndCanBeChangedWithoutRequeryingCatalog() = runTest {
        var state: SongCommentsState? = null
        val requested = mutableListOf<String>()
        var searches = 0
        val controller = SongCommentsController(this, { true }, { _, _ -> searches++; listOf(song, otherSong) }, { selected, _ ->
            requested += selected.id
            emptyPage
        }, null) { state = it }
        controller.open(track, true)
        runCurrent()
        assertEquals(CommentPhase.CHOOSE_SONG, state?.phase)
        controller.selectSong(song.copy(id = "not-offered"))
        assertTrue(requested.isEmpty())
        controller.selectSong(otherSong)
        runCurrent()
        assertEquals(CommentPhase.READY, state?.phase)
        assertTrue(state!!.comments.isEmpty())
        controller.chooseVersion()
        controller.selectSong(song)
        runCurrent()
        assertEquals(listOf(otherSong.id, song.id), requested)
        assertEquals(1, searches)
    }

    @Test fun crossPlatformTitleAloneRequiresConfirmationEvenWithOneCandidate() = runTest {
        var state: SongCommentsState? = null
        var reads = 0
        val controller = SongCommentsController(this, { true }, { _, _ -> listOf(song) }, { _, _ -> reads++; emptyPage },
            null) { state = it }
        controller.open(track.copy(artist = ""), false)
        runCurrent()
        assertEquals(CommentPhase.CHOOSE_SONG, state?.phase)
        assertEquals(0, reads)
        controller.selectSong(song)
        runCurrent()
        assertEquals(1, reads)
    }

    @Test fun oneCrossPlatformRecordingWithDifferentDurationNeedsSelection() = runTest {
        var state: SongCommentsState? = null
        val recording = song.copy(durationMs = 190_000)
        val controller = SongCommentsController(this, { true }, { _, _ -> listOf(recording) }, { _, _ -> finalPage },
            null) { state = it }
        controller.open(track.copy(durationMs = 250_000), false)
        runCurrent()
        assertEquals(CommentPhase.CHOOSE_SONG, state?.phase)
        controller.selectSong(recording)
        runCurrent()
        assertEquals(listOf(review), state?.comments)
    }

    @Test fun loginResumesChosenSongOnlyAndCancellationLeavesManualRetry() = runTest {
        var state: SongCommentsState? = null
        var loggedIn = false
        val reads = mutableListOf<String>()
        val controller = SongCommentsController(this, { false }, { _, _ -> listOf(song, otherSong) }, { selected, _ ->
            reads += selected.id
            if (!loggedIn) throw MusicLoginRequired(selected.source, "已过期")
            finalPage
        }, null) { state = it }
        controller.open(track, false)
        runCurrent()
        controller.selectSong(otherSong)
        runCurrent()
        assertEquals(CommentPhase.LOGIN_REQUIRED, state?.phase)
        controller.requestLogin()
        val cancelled = state!!.login!!.id
        assertTrue(controller.finishLogin(cancelled, false))
        assertNull(state!!.login)
        assertEquals(CommentPhase.LOGIN_REQUIRED, state?.phase)
        controller.requestLogin()
        val active = state!!.login!!.id
        assertFalse(controller.finishLogin(cancelled, true))
        loggedIn = true
        assertTrue(controller.finishLogin(active, true))
        runCurrent()
        assertEquals(listOf(otherSong.id, otherSong.id), reads)
        assertEquals(listOf(review), state?.comments)
        assertNull(state!!.login)
    }

    @Test fun restoredLoginUsesOriginalVersionAndClosedChallengeCannotResume() = runTest {
        val challenge = MusicLoginChallenge(MusicSource.NETEASE, "comments-pending", track.title)
        val target = PendingCommentLogin(track, false, challenge, otherSong)
        val restored = Json.decodeFromString<PendingCommentLogin>(Json.encodeToString(PendingCommentLogin.serializer(), target))
        val reads = mutableListOf<CommentSong>()
        var state: SongCommentsState? = null
        val controller = SongCommentsController(this, { true }, { _, _ -> error("Selected version was lost") },
            { selected, _ -> reads += selected; emptyPage }, restored) { state = it }
        assertTrue(controller.finishLogin(challenge.id, true))
        runCurrent()
        assertEquals(listOf(otherSong), reads)
        assertEquals(CommentPhase.READY, state?.phase)
        controller.close()
        assertFalse(controller.finishLogin(challenge.id, true))
    }

    @Test fun unavailableCatalogCanBeRetriedAndIsDistinctFromNoSong() = runTest {
        var state: SongCommentsState? = null
        var first = true
        val controller = SongCommentsController(this, { true }, { _, _ ->
            if (first) { first = false; throw java.io.IOException("连接失败") }
            emptyList()
        }, { _, _ -> error("No song selected") }, null) { state = it }
        controller.open(track, false)
        runCurrent()
        assertEquals(CommentPhase.ERROR, state?.phase)
        assertEquals("连接失败", state?.error)
        controller.retry()
        runCurrent()
        assertEquals(CommentPhase.NO_MATCH, state?.phase)
        assertNull(state?.error)
    }

    @Test fun nextPageRetriesInPlaceAndAppendsUniqueCommentsOnlyOnce() = runTest {
        var state: SongCommentsState? = null
        val pages = mutableListOf<Int>()
        val next = review.copy(id = "10")
        val controller = SongCommentsController(this, { true }, { _, _ -> listOf(song) }, { _, page ->
            pages += page
            when (pages.size) {
                1 -> CommentPage(listOf(review), true)
                2 -> throw java.io.IOException("请求超时")
                else -> CommentPage(listOf(review, next), false)
            }
        }, null) { state = it }
        controller.open(track, false)
        runCurrent()
        controller.loadMore()
        controller.loadMore()
        assertTrue(state!!.loadingMore)
        runCurrent()
        assertEquals("请求超时", state?.moreError)
        assertEquals(listOf(review), state?.comments)
        controller.loadMore()
        runCurrent()
        assertEquals(listOf(review, next), state?.comments)
        assertNull(state?.moreError)
        controller.loadMore()
        runCurrent()
        assertEquals(listOf(0, 1, 1), pages)
    }

    @Test fun renewedSessionResumesExpiredPageAndKeepsAlreadyReadComments() = runTest {
        var state: SongCommentsState? = null
        val pages = mutableListOf<Int>()
        val next = review.copy(id = "10")
        var loggedIn = false
        val controller = SongCommentsController(this, { true }, { _, _ -> listOf(song) }, { selected, page ->
            pages += page
            if (page == 0) CommentPage(listOf(review), true) else {
                if (!loggedIn) throw MusicLoginRequired(selected.source, "已过期")
                CommentPage(listOf(next), false)
            }
        }, null) { state = it }
        controller.open(track, false)
        runCurrent()
        controller.loadMore()
        runCurrent()
        assertTrue(state!!.moreLoginRequired)
        assertEquals(listOf(review), state?.comments)
        controller.loadMore()
        controller.requestLogin()
        controller.finishLogin(state!!.login!!.id, false)
        assertTrue(state!!.moreLoginRequired)
        controller.requestLogin()
        loggedIn = true
        controller.finishLogin(state!!.login!!.id, true)
        runCurrent()
        assertEquals(listOf(0, 1, 1), pages)
        assertEquals(listOf(review, next), state?.comments)
    }

    @Test fun switchingPlatformsDuringPaginationIgnoresOldSecondPage() = runTest {
        var state: SongCommentsState? = null
        lateinit var finishOld: Continuation<CommentPage>
        val qq = review.copy(id = "qq-review")
        val controller = SongCommentsController(this, { true }, { _, source -> listOf(song.copy(source = source)) }, { selected, page ->
            when {
                selected.source == MusicSource.QQ -> CommentPage(listOf(qq), false)
                page == 0 -> CommentPage(listOf(review), true)
                else -> suspendCoroutine { finishOld = it }
            }
        }, null) { state = it }
        controller.open(track, false)
        runCurrent()
        controller.loadMore()
        runCurrent()
        controller.selectSource(MusicSource.QQ)
        runCurrent()
        finishOld.resume(finalPage)
        runCurrent()
        assertEquals(listOf(qq), state?.comments)
        assertFalse(state!!.hasMore)
    }

    @Test fun switchingSourcesClosingOrChangingPlaybackRejectsLateResponses() = runTest {
        var state: SongCommentsState? = null
        lateinit var finishOld: Continuation<CommentPage>
        val controller = SongCommentsController(this, { true }, { _, source -> listOf(song.copy(source = source)) }, { selected, _ ->
            if (selected.source == MusicSource.QQ) finalPage else suspendCoroutine { waiter -> finishOld = waiter }
        }, null) { state = it }
        controller.open(track, true)
        runCurrent()
        controller.selectSource(MusicSource.QQ)
        runCurrent()
        finishOld.resume(emptyPage)
        runCurrent()
        assertEquals(listOf(review), state?.comments)
        controller.playbackChanged(track.copy(bvid = "BV456"))
        assertNull(state)
        controller.open(track, false)
        runCurrent()
        controller.playbackChanged(track.copy(bvid = "BV456"))
        assertNotNull(state)
        controller.close()
        finishOld.resume(finalPage)
        runCurrent()
        assertNull(state)
    }
}
