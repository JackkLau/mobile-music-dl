package app.tingyu.ui

import androidx.compose.ui.test.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tingyu.model.*
import app.tingyu.debug.AudioUaMode
import app.tingyu.debug.DebugSettings
import app.tingyu.data.bili.UserAgentProfile
import app.tingyu.lyrics.LyricsDocument
import app.tingyu.catalog.ArtworkCandidate
import app.tingyu.catalog.LyricCandidate
import app.tingyu.data.music.CommentSong
import app.tingyu.data.music.SongComment
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.Bitmap
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** UI contract tests. Fixtures never enter the product and no network is used here. */
@RunWith(AndroidJUnit4::class)
class TingYuUiTest {
    @get:Rule val compose = createComposeRule()
    private val track = Track("BV1test000001", 101, "测试钢琴曲", "测试作者", durationMs = 180_000)

    @Test fun lyricsLookupIsExplicitAndCanBeCancelled() {
        val actions = RecordingActions()
        val state = mutableStateOf(AppUiState(playerVisible = true, playback = PlaybackState(track = track)))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithTag("lyrics_tab").performClick()
        compose.onNodeWithText("还没有歌词").assertExists()
        assertEquals(0, actions.lyricsLookups)
        compose.onNodeWithText("联网查找").performClick()
        assertEquals(1, actions.lyricsLookups)
        compose.runOnIdle { state.value = state.value.copy(lyricsLoading = true) }
        compose.onNodeWithText("导入歌词").assertIsNotEnabled()
        compose.onNodeWithText("取消查找").performClick()
        assertEquals(1, actions.lyricsCancellations)
        compose.runOnIdle { state.value = state.value.copy(lyricsLoading = false, lyricsError = "没有匹配歌词，可导入文件") }
        compose.onNodeWithText("没有匹配歌词，可导入文件").assertExists()
        compose.onNodeWithText("导入歌词").performClick()
        assertEquals(track, actions.lyricsImport)
    }

    @Test fun syncedLyricsFollowPositionAndRemovalNeedsConfirmation() {
        val actions = RecordingActions()
        val state = mutableStateOf(AppUiState(playerVisible = true, playback = PlaybackState(track = track, positionMs = 1500),
            lyrics = LyricsDocument(syncedText = "[00:01]第一行合成歌词\n[00:03]第二行合成歌词", source = "本地导入")))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithTag("lyrics_tab").performClick()
        compose.onNodeWithText("第一行合成歌词").assertIsSelected()
        compose.runOnIdle { state.value = state.value.copy(playback = state.value.playback.copy(positionMs = 3500)) }
        compose.onNodeWithText("第二行合成歌词").assertIsSelected()
        compose.onNodeWithText("暂停跟随").performClick()
        compose.onNodeWithText("回到当前").performClick()
        captureScreenshot("lyrics")
        compose.onNodeWithContentDescription("移除当前歌词").performClick()
        assertEquals(0, actions.lyricsRemovals)
        compose.onNodeWithText("保留").performClick()
        compose.onNodeWithContentDescription("移除当前歌词").performClick()
        compose.onNodeWithText("移除歌词").performClick()
        assertEquals(1, actions.lyricsRemovals)
    }

    @Test fun plainLyricsAndInstrumentalHaveHonestStates() {
        val actions = RecordingActions()
        val state = mutableStateOf(AppUiState(playerVisible = true, playback = PlaybackState(track = track),
            lyrics = LyricsDocument(plainText = "没有时间标记的合成文字", source = "本地导入")))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithTag("lyrics_tab").performClick()
        compose.onNodeWithText("本地导入 · 纯文本歌词").assertExists()
        compose.onNodeWithText("没有时间标记的合成文字").assertExists()
        compose.runOnIdle { state.value = state.value.copy(lyrics = LyricsDocument(instrumental = true, source = "LRCLIB")) }
        compose.onNodeWithText("纯音乐，请欣赏").assertExists()
    }

    @Test fun calibratedLyricsSeekAndTimeControlsUseTheCurrentSong() {
        val actions = RecordingActions()
        val state = mutableStateOf(AppUiState(playerVisible = true,
            playback = PlaybackState(track = track, durationMs = track.durationMs, positionMs = 4500),
            lyrics = LyricsDocument(syncedText = "[00:01]第一句合成歌词\n[00:03]第二句合成歌词", offsetMs = 1000, source = "本地导入")))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithTag("lyrics_tab").performClick()
        compose.onNodeWithText("第二句合成歌词").assertIsSelected().performClick()
        assertEquals(4000L, actions.seekPosition)
        compose.onNodeWithContentDescription("歌词选项").performClick()
        compose.onNodeWithText("当前延后 1.0 秒").assertExists()
        compose.onNodeWithText("歌词提前 0.5 秒").performScrollTo().performClick()
        assertEquals(track to -500L, actions.lyricAdjustment)
        compose.onNodeWithText("重置时间").performScrollTo().performClick()
        assertEquals(track, actions.lyricReset)
        compose.onNodeWithText("完成").performClick()
        compose.onNodeWithContentDescription("移除当前歌词").performClick()
        compose.runOnIdle { state.value = state.value.copy(playback = state.value.playback.copy(track = track.copy(bvid = "BV1test000002", cid = 999, title = "另一个曲目"))) }
        compose.onNodeWithText("移除歌词").assertDoesNotExist()
        assertEquals(0, actions.lyricsRemovals)
    }

    @Test fun coverLookupRequiresAnExplicitSelectionAndShowsProvenance() {
        val actions = RecordingActions()
        val candidate = ArtworkCandidate("test-album", track.title, track.artist, "合成测试专辑",
            "file:///missing-test-cover.jpg", "测试来源", "https://example.invalid/album", "专辑封面")
        val state = mutableStateOf(AppUiState(playerVisible = true, musicEditorVisible = true,
            playback = PlaybackState(track = track), coverSearchTrack = track, coverCandidates = listOf(candidate)))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithText("使用所选封面").assertIsNotEnabled()
        compose.onNodeWithText("测试来源 · 专辑封面").assertExists()
        compose.onNodeWithText("合成测试专辑").performClick()
        compose.onNodeWithText("使用所选封面").assertIsEnabled().performClick()
        assertEquals(candidate, actions.chosenCover)
        compose.runOnIdle { state.value = state.value.copy(musicSaving = true, coverError = "封面未能保存，请重试") }
        compose.onNodeWithText("返回").assertIsNotEnabled()
        compose.onNodeWithText("封面未能保存，请重试").assertExists()
        compose.runOnIdle { state.value = state.value.copy(musicSaving = false) }
        compose.onNodeWithText("返回").performClick()
        assertEquals(1, actions.coverCancellations)
    }

    @Test fun lyricVersionSelectionWarnsAboutDurationAndRequiresConfirmation() {
        val actions = RecordingActions()
        val candidate = LyricCandidate("test-version", track.title, track.artist, "合成测试专辑版本", 200000,
            "网易云音乐", "https://music.163.com/song?id=123")
        val state = mutableStateOf(AppUiState(playerVisible = true, playback = PlaybackState(track = track),
            lyricsChoiceTrack = track, lyricsCandidates = listOf(candidate)))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithTag("lyrics_tab").performClick()
        compose.onNodeWithText("使用此版本歌词").assertIsNotEnabled()
        compose.onNodeWithText("时长不同，请试听校准").performScrollTo().assertExists()
        compose.onNodeWithText("合成测试专辑版本").performScrollTo().performClick()
        compose.onNodeWithText("使用此版本歌词").performClick()
        assertEquals(candidate, actions.chosenLyricVersion)
        compose.runOnIdle { state.value = state.value.copy(lyricsLoading = true) }
        compose.onNodeWithText("使用此版本歌词").assertIsNotEnabled()
        compose.onNode(hasText("取消查找") and hasAnyAncestor(hasTestTag("lyric_version_dialog"))).performClick()
        assertEquals(1, actions.lyricsCancellations)
    }

    @Test fun lyricSearchCorrectionsRequireNewSearchAndKeepOriginalSong() {
        val actions = RecordingActions()
        val candidate = LyricCandidate("netease:song:123", "遥远的她", "张学友", "测试专辑", 257546,
            "网易云音乐", "https://music.163.com/song?id=123")
        val state = AppUiState(playerVisible = true, playback = PlaybackState(track = track),
            lyricsChoiceTrack = track, lyricsCandidates = listOf(candidate),
            lyricsWarnings = listOf("LRCLIB 暂时繁忙（HTTP 503），可使用其他来源。"))
        compose.setContent { TingYuApp(state, actions) }
        compose.onNodeWithTag("lyrics_tab").performClick()
        compose.onNodeWithText("遥远的她 · 张学友").performScrollTo().performClick()
        compose.onNodeWithText("使用此版本歌词").assertIsEnabled()
        compose.onNodeWithTag("lyrics_search_title").performScrollTo().performTextReplacement("遥远的她")
        compose.onNodeWithText("使用此版本歌词").assertIsNotEnabled()
        compose.onNodeWithContentDescription("清空搜索歌手").performScrollTo().performClick()
        compose.onNodeWithText("搜索版本").performScrollTo().performClick()
        assertEquals("遥远的她" to "", actions.lyricsSearch)
        assertNull(actions.edited)
        assertNull(actions.chosenLyricVersion)
        compose.onNodeWithText("LRCLIB 暂时繁忙（HTTP 503），可使用其他来源。").performScrollTo().assertExists()
        captureScreenshot("lyrics-search")
    }

    @Test fun lyricSearchCanClearAndCancelWithoutSelectingOldResult() {
        val actions = RecordingActions()
        val state = mutableStateOf(AppUiState(playerVisible = true, playback = PlaybackState(track = track), lyricsChoiceTrack = track))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithTag("lyrics_tab").performClick()
        compose.onNodeWithContentDescription("清空搜索歌名").performScrollTo().performClick()
        compose.onNodeWithText("搜索版本").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(lyricsLoading = true) }
        compose.onNodeWithTag("lyrics_search_title").performScrollTo().assertIsNotEnabled()
        compose.onNode(hasText("取消查找") and hasAnyAncestor(hasTestTag("lyric_version_dialog"))).performClick()
        assertEquals(1, actions.lyricsCancellations)
        assertNull(actions.chosenLyricVersion)
    }

    @Test fun songEditorPreservesSourceAndValidatesTitle() {
        val actions = RecordingActions()
        val song = track.copy(sourceTitle = "原始视频推广标题", sourceArtist = "视频上传者", metadataVersion = 1)
        compose.setContent { TingYuApp(AppUiState(playerVisible = true, musicEditorVisible = true,
            playback = PlaybackState(track = song)), actions) }
        compose.onNodeWithText("原视频：原始视频推广标题").assertExists()
        captureScreenshot("song-editor")
        compose.onNodeWithContentDescription("清空歌名").performClick()
        compose.onNodeWithText("保存信息").assertIsNotEnabled()
        compose.onNodeWithText("歌名").performTextInput("正确歌名")
        compose.onNodeWithText("歌手").performTextReplacement("正确歌手")
        compose.onNodeWithText("保存信息").performClick()
        assertEquals("正确歌名" to "正确歌手", actions.edited)
        compose.onNodeWithText("更换封面").performClick()
        assertEquals(song, actions.coverImport)
    }

    @Test fun songEditorKeepsDraftForOriginalSongWhenPlaybackChanges() {
        val actions = RecordingActions()
        val state = mutableStateOf(AppUiState(playerVisible = true, musicEditorVisible = true, musicEditorTrack = track,
            playback = PlaybackState(track = track)))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithText("歌名").performTextReplacement("尚未保存的新歌名")
        compose.runOnIdle { state.value = state.value.copy(playback = PlaybackState(track = track.copy(page = 2, title = "下一首歌曲"))) }
        compose.onNodeWithText("尚未保存的新歌名").assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("放弃未保存的修改？").assertExists()
        compose.onNodeWithText("继续编辑").performClick()
        compose.onNodeWithText("保存信息").performClick()
        assertEquals(track, actions.editedTrack)
    }

    @Test fun anonymousEntryDoesNotRequireLogin() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(), actions) }
        compose.onNodeWithText("播放").assertIsSelected()
        assertPlaybackChrome("微乐")
        captureScreenshot("playback-home")
        val play = compose.onNodeWithText("播放").fetchSemanticsNode().boundsInRoot
        val parse = compose.onNodeWithText("解析").fetchSemanticsNode().boundsInRoot
        assertTrue(play.left < parse.left)
        compose.onNodeWithText("使用说明").performClick()
        compose.onNodeWithText("去解析链接").performClick()
        assertEquals(AppTab.PARSE, actions.destination)
        compose.onNodeWithText("从链接添加歌曲").performClick()
        assertEquals(AppTab.PARSE, actions.destination)
        compose.onNodeWithText("导入本地音频").performClick()
        assertEquals(AppTab.LIBRARY, actions.destination)
        assertEquals(1, actions.imports)
        assertEquals(0, actions.loginCount)
    }

    @Test fun playbackTabSharesCurrentSongAndKeepsControlsAboveNavigation() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(playback = PlaybackState(track = track, queue = listOf(track))), actions) }
        compose.onNodeWithContentDescription("分享音乐").assertIsDisplayed().performClick()
        assertEquals(track, actions.shared)
        compose.onNodeWithTag("player_toggle").assertIsDisplayed().performClick()
        assertEquals(1, actions.toggleCount)
        assertPlaybackChrome("正在播放")
        captureScreenshot("playback-tab")
        val controls = compose.onNodeWithTag("player_controls").fetchSemanticsNode().boundsInRoot
        val tab = compose.onNodeWithText("播放").fetchSemanticsNode().boundsInRoot
        assertTrue(controls.bottom <= tab.top)
    }

    @Test fun localLibrarySharesSelectedSongWithoutStartingPlayback() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.LIBRARY,
            library = listOf(LocalTrack(track, "content://test/audio/101"))), actions) }
        compose.onNodeWithTag("library_list").performScrollToNode(hasContentDescription("分享 ${track.title}"))
        compose.onNodeWithContentDescription("分享 ${track.title}").performClick()
        assertEquals(track, actions.shared)
    }

    @Test fun nonemptyLinkCanBeClearedWithoutReadingClipboard() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.PARSE, input = "https://www.bilibili.com/video/BV1test000001"), actions) }
        compose.onNodeWithContentDescription("清空链接").performClick()
        assertEquals("", actions.inputValue)
        assertEquals(0, actions.parseCount)
    }

    @Test fun collectionResultOffersTheCleanLinkAndOpensAllParts() {
        val actions = RecordingActions()
        val full = "https://www.bilibili.com/video/BV1sp4y1B7bH"
        val result = ParseResult("葉惠美", listOf(track), collectionUrl = full, hasMoreInCollection = true)
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.PARSE, result = result), actions) }
        compose.onNodeWithTag("parse_list").performScrollToNode(hasText("复制合集链接"))
        compose.onNodeWithText("复制合集链接").performClick()
        compose.onNodeWithText("已复制合集链接").assertExists()
        compose.runOnIdle {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
            assertEquals(full, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        }
        compose.onNodeWithText("查看完整合集").performClick()
        assertEquals(full, actions.inputValue)
        assertEquals(1, actions.parseCount)
    }

    @Test fun selectedDownloadsRequireExplicitConfirmation() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.PARSE, result = ParseResult("测试收藏夹", listOf(track))), actions) }
        compose.onNodeWithTag("parse_list").performScrollToNode(hasContentDescription("选择 测试钢琴曲"))
        compose.onNodeWithContentDescription("选择 测试钢琴曲").performClick()
        compose.onNodeWithTag("parse_list").performScrollToNode(hasText("下载所选 1 个条目"))
        compose.onNodeWithText("下载所选 1 个条目").performClick()
        assertTrue(actions.downloaded.isEmpty())
        compose.onNodeWithText("开始下载").performClick()
        assertEquals(listOf(track), actions.downloaded)
    }

    @Test fun librarySearchClearRestoresLocalResults() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.LIBRARY, library = listOf(LocalTrack(track, "content://test/101"))), actions) }
        compose.onNodeWithText("搜索歌名或歌手").performTextInput("不存在的曲目")
        compose.onNodeWithText("没有找到匹配的音频").assertExists()
        compose.onNodeWithContentDescription("清空搜索").performClick()
        compose.onNodeWithText("测试钢琴曲").assertExists()
    }

    @Test fun deletingLocalMusicWaitsForConfirmation() {
        val actions = RecordingActions()
        val local = LocalTrack(track, "content://test/101")
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.LIBRARY, library = listOf(local)), actions) }
        compose.onNodeWithTag("library_list").performScrollToNode(hasContentDescription("删除 测试钢琴曲"))
        compose.onNodeWithContentDescription("删除 测试钢琴曲").performClick()
        assertNull(actions.deleted)
        compose.onNodeWithText("保留").performClick()
        assertNull(actions.deleted)
        compose.onNodeWithContentDescription("删除 测试钢琴曲").performClick()
        compose.onNodeWithText("删除音频").performClick()
        assertEquals(local, actions.deleted)
    }

    @Test fun localLibraryOffersScanAndFileImportWithoutLogin() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.LIBRARY), actions) }
        compose.onNodeWithText("扫描已下载音乐").performClick()
        compose.onNodeWithText("导入本地音频").performClick()
        assertEquals(1, actions.scans)
        assertEquals(1, actions.imports)
        assertEquals(0, actions.loginCount)
    }

    @Test fun localDiscoveryProgressBlocksDuplicateActionsAndFailureKeepsFiles() {
        val actions = RecordingActions()
        val local = LocalTrack(track, "content://test/101")
        val state = mutableStateOf(AppUiState(tab = AppTab.LIBRARY, library = listOf(local), libraryWorking = true))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithTag("library_progress").assertExists()
        compose.onNodeWithText("扫描已下载音乐").assertIsNotEnabled()
        compose.onNodeWithText("导入本地音频").assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(libraryWorking = false, libraryError = "扫描未完成，已有记录已保留。") }
        compose.onNodeWithText("扫描未完成，已有记录已保留。").assertExists()
        compose.onNodeWithTag("library_list").performScrollToNode(hasText(track.title))
        compose.onNodeWithText(track.title).assertExists()
    }

    @Test fun localDeleteKeepsDialogUntilConfirmedResultAndAllowsRetry() {
        val actions = RecordingActions()
        val local = LocalTrack(track, "content://test/101")
        val state = mutableStateOf(AppUiState(tab = AppTab.LIBRARY, library = listOf(local)))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithTag("library_list").performScrollToNode(hasContentDescription("删除 ${track.title}"))
        compose.onNodeWithContentDescription("删除 ${track.title}").performClick()
        compose.onNodeWithText("删除音频").performClick()
        compose.runOnIdle { state.value = state.value.copy(deletingLocalId = track.id) }
        compose.onNodeWithText("删除音频").assertIsNotEnabled()
        compose.onNodeWithText("保留").assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(deletingLocalId = null, localDeleteError = "文件未能删除，音乐记录已保留") }
        compose.onNodeWithText("文件未能删除，音乐记录已保留").assertExists()
        compose.onNodeWithText("删除音频").assertIsEnabled().performClick()
        assertEquals(local, actions.deleted)
        compose.runOnIdle { state.value = state.value.copy(library = emptyList(), localDeleteError = null) }
        compose.onNodeWithText("删除本地音频？").assertDoesNotExist()
    }

    @Test fun missingImportedTrackCannotBeDownloadedFromNetwork() {
        val actions = RecordingActions()
        val local = track.copy(localOnly = true)
        compose.setContent { TingYuApp(AppUiState(playerVisible = true,
            playback = PlaybackState(track = local, queue = listOf(local))), actions) }
        compose.onNodeWithTag("player_list").performScrollToNode(hasContentDescription("本地音频"))
        compose.onNodeWithContentDescription("本地音频").assertIsNotEnabled()
        compose.onNodeWithContentDescription("下载音频").assertDoesNotExist()
        assertTrue(actions.downloaded.isEmpty())
    }

    @Test fun sharedSongHasPlatformOptionsAndDownloadAction() {
        val actions = RecordingActions()
        val song = track.copy(bvid = "netease-3463213367", title = "污点证人 (Live)", artist = "薛之谦", source = MusicSource.NETEASE)
        compose.setContent {
            TingYuApp(AppUiState(tab = AppTab.PARSE, linkSource = MusicSource.NETEASE, result = ParseResult(song.title,listOf(song))), actions)
        }
        compose.onNodeWithText("QQ音乐").performClick()
        assertEquals(MusicSource.QQ,actions.chosenSource)
        compose.onNodeWithText("下载到手机").performScrollTo().performClick()
        assertEquals(listOf(song),actions.downloaded)
        compose.onNodeWithText("清除解析结果").performScrollTo().performClick()
        assertTrue(actions.cleared)
    }

    @Test fun failedDownloadKeepsErrorAndOffersTargetedRetry() {
        val actions = RecordingActions()
        val failure = DownloadTask(track, status = DownloadStatus.FAILED, error = "网络连接已断开")
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.DOWNLOADS, downloads = listOf(failure)), actions) }
        compose.onNodeWithText("网络连接已断开").assertExists()
        compose.onNodeWithContentDescription("重试下载 测试钢琴曲").performClick()
        assertEquals(track.id, actions.retried)
        compose.onNodeWithContentDescription("移除记录 测试钢琴曲").performClick()
        assertEquals(track.id, actions.removed)
    }

    @Test fun fullPlayerExposesPlaybackAndModeControls() {
        val actions = RecordingActions()
        val second = track.copy(cid = 102, title = "第二首测试曲目")
        compose.setContent {
            TingYuApp(AppUiState(playerVisible = true,
                playback = PlaybackState(track = track, queue = listOf(track, second), durationMs = track.durationMs)), actions)
        }
        captureScreenshot("mobile-cover")
        compose.onNodeWithContentDescription("下一首").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("切换播放模式，当前顺序播放").performClick()
        assertEquals(1, actions.nextCount)
        assertEquals(1, actions.modeCount)
    }

    @Test fun bufferingCanBePausedFromMiniPlayer() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.LIBRARY, playback = PlaybackState(track = track, queue = listOf(track), isLoading = true)), actions) }
        compose.onNodeWithContentDescription("暂停缓冲").assertIsEnabled().performClick()
        assertEquals(1, actions.toggleCount)
    }

    @Test fun sequentialLastTrackDisablesNext() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(playerVisible = true, playback = PlaybackState(track = track, queue = listOf(track))), actions) }
        compose.onNodeWithContentDescription("下一首").assertIsDisplayed().assertIsNotEnabled()
    }

    @Test fun accountProvidesUpdatesWithoutLoginOrDeveloperMode() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.MINE), actions) }
        compose.onNodeWithText("登录哔哩哔哩").performClick()
        assertEquals(1, actions.loginCount)
        compose.onNodeWithTag("account_list").performScrollToNode(hasText("检查更新"))
        compose.onNodeWithText("检查更新").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun developerToolsAreHiddenUntilDebugModeEnabled() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.MINE, debugAvailable = true), actions) }
        compose.onNodeWithText("开发者工具").assertDoesNotExist()
        compose.onNodeWithText("解析 UA").assertDoesNotExist()
        compose.onNodeWithTag("account_list").performScrollToNode(hasTestTag("app_version"))
        repeat(7) { compose.onNodeWithTag("app_version").performClick() }
        assertEquals(7, actions.versionTaps)
    }

    @Test fun enabledModeExposesOneDeveloperDestination() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.MINE, debugAvailable = true,
            debugSettings = DebugSettings(enabled = true)), actions) }
        compose.onNodeWithTag("account_list").performScrollToNode(hasText("开发者工具"))
        compose.onNodeWithText("开发者工具").performClick()
        assertTrue(actions.developerOpened)
        compose.onNodeWithText("解析 UA").assertDoesNotExist()
    }

    @Test fun debugBuildProvidesDirectNetworkDebugEntry() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.MINE, debugAvailable = true), actions) }
        compose.onNodeWithTag("account_list").performScrollToNode(hasText("网络调试"))
        compose.onNodeWithText("网络调试").performClick()
        assertTrue(actions.developerOpened)
    }

    @Test fun probeNeedsAParsedTrackAndOffersNavigation() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.MINE, debugAvailable = true,
            debugSettings = DebugSettings(enabled = true), developerVisible = true), actions) }
        compose.onNodeWithTag("developer_list").performScrollToNode(hasText("开始同地址 UA 对照"))
        compose.onNodeWithText("开始同地址 UA 对照").assertIsNotEnabled()
        compose.onNodeWithText("去解析链接").assertExists()
    }

    @Test fun runningComparisonCanBeCancelled() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.MINE, debugAvailable = true,
            debugSettings = DebugSettings(enabled = true), developerVisible = true,
            result = ParseResult("测试", listOf(track)), probeRunning = true), actions) }
        compose.onNodeWithTag("developer_list").performScrollToNode(hasText("取消对照"))
        compose.onNodeWithText("取消对照").performClick()
        assertEquals(1, actions.probeCancellations)
    }

    @Test fun releaseStateCannotDisplayDeveloperScreen() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.MINE, debugAvailable = false,
            debugSettings = DebugSettings(enabled = true), developerVisible = true), actions) }
        compose.onNodeWithTag("developer_list").assertDoesNotExist()
        compose.onNodeWithTag("app_version").assertDoesNotExist()
        compose.onNodeWithText("开发者工具").assertDoesNotExist()
        compose.onNodeWithText("网络调试").assertDoesNotExist()
    }

    private fun assertPlaybackChrome(heading: String) {
        val header = compose.onNodeWithText(heading).fetchSemanticsNode().boundsInRoot
        val menu = compose.onNodeWithText("解析").fetchSemanticsNode().boundsInRoot
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        // Sample the unoccupied left edge at each control's height, clear of labels and icons.
        assertEquals(TingYuColors.PlayerSurface.toArgb(), pixels[1, header.center.y.toInt()].toArgb())
        assertEquals(TingYuColors.PlayerSurface.toArgb(), pixels[1, menu.center.y.toInt()].toArgb())
    }

    private fun captureScreenshot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("screenshots") != "true") return
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(200) // Let the emulator present the already-idle Compose frame.
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val directory = File(instrumentation.targetContext.cacheDir, "song-ui").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun musicLoginDialogOffersBothMethodsForTheExactRequest() {
        val actions = RecordingActions()
        val parse = MusicLoginChallenge(MusicSource.NETEASE, "parse-1", parseUrl = "https://music.163.com/song?id=123")
        val download = DownloadTask(track.copy(source = MusicSource.QQ), DownloadStatus.FAILED, loginRequestId = "download-1")
        val state = mutableStateOf(AppUiState(parseLogin = parse, downloads = listOf(download)))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithText("二维码登录").performClick()
        assertEquals(parse to MusicLoginMethod.QR, actions.musicLogin)
        compose.onNodeWithText("暂不登录").performClick()
        assertEquals(parse.id, actions.dismissedLogin)
        compose.runOnIdle { state.value = state.value.copy(parseLogin = null) }
        compose.onNodeWithText("手机号快捷登录").performClick()
        assertEquals("download-1", actions.musicLogin?.first?.id)
        assertEquals(MusicLoginMethod.PHONE, actions.musicLogin?.second)
        compose.runOnIdle { state.value = state.value.copy(downloads = emptyList()) }
        compose.onNodeWithText("手机号快捷登录").assertDoesNotExist()
    }

    @Test fun commentsOpenForLibrarySongAndKeepTheSelectedPlatformAndVersion() {
        val actions = RecordingActions()
        val state = mutableStateOf(AppUiState(tab = AppTab.LIBRARY, library = listOf(LocalTrack(track, "content://audio/1"))))
        compose.setContent { TingYuApp(state.value, actions) }
        val open = "查看《${track.title}》的评论"
        compose.onNodeWithTag("library_list").performScrollToNode(hasContentDescription(open))
        compose.onNodeWithContentDescription(open).performClick()
        assertEquals(track to false, actions.commentTarget)
        val first = CommentSong(MusicSource.QQ, "11", track.title, track.artist, "录音室版")
        val live = first.copy(id = "22", album = "现场版")
        val sheet = SongCommentsState(track, MusicSource.QQ, false, CommentPhase.CHOOSE_SONG, listOf(first, live))
        compose.runOnIdle { state.value = state.value.copy(songComments = sheet) }
        compose.onNodeWithText("QQ音乐").assertIsSelected()
        compose.onNodeWithText("网易云音乐").performClick()
        assertEquals(MusicSource.NETEASE, actions.commentSource)
        compose.onNodeWithText("现场版", substring = true).performClick()
        assertEquals(live, actions.commentVersion)
        compose.runOnIdle { state.value = state.value.copy(songComments = sheet.copy(phase = CommentPhase.READY, song = live,
            comments = listOf(SongComment("1", "听众甲", "这一版的前奏很好听。", 3)), hasMore = true)) }
        compose.onNodeWithText("听众甲").assertIsDisplayed()
        compose.onNodeWithText("这一版的前奏很好听。").assertIsDisplayed()
        captureScreenshot("song-comments")
        compose.onNodeWithText("加载更多").performClick()
        assertEquals(1, actions.commentPages)
        compose.onNodeWithContentDescription("关闭歌曲评论").performClick()
        assertTrue(actions.commentsClosed)
    }

    @Test fun playerCommentsUseCommentLoginPromptAndRecoverableStates() {
        val actions = RecordingActions()
        val sheet = SongCommentsState(track, MusicSource.NETEASE, true, CommentPhase.LOGIN_REQUIRED)
        val state = mutableStateOf(AppUiState(playerVisible = true, playback = PlaybackState(track = track), songComments = sheet))
        compose.setContent { TingYuApp(state.value, actions) }
        compose.onNodeWithText("登录网易云音乐").performClick()
        assertEquals(1, actions.commentLogins)
        val challenge = MusicLoginChallenge(MusicSource.NETEASE, "comments-test", track.title)
        compose.runOnIdle { state.value = state.value.copy(songComments = sheet.copy(login = challenge)) }
        compose.onNodeWithText("登录后查看《${track.title}》的评论。").assertIsDisplayed()
        compose.onNodeWithText("手机号快捷登录").performClick()
        assertEquals(challenge to MusicLoginMethod.PHONE, actions.musicLogin)
        compose.runOnIdle { state.value = state.value.copy(songComments = sheet.copy(phase = CommentPhase.ERROR, error = "网络不可用")) }
        compose.onNodeWithText("网络不可用").assertIsDisplayed()
        compose.onNodeWithText("重试").performClick()
        assertEquals(1, actions.commentRetries)
        compose.runOnIdle { state.value = state.value.copy(songComments = sheet.copy(phase = CommentPhase.READY)) }
        compose.onNodeWithText("这首歌暂无评论").assertIsDisplayed()
    }

    @Test fun downloadedTrackHeaderAndLyricsStayCenteredAcrossBothPlayerEntrances() {
        val song = track.copy(title = "オーブの祈り", artist = "2016 欧布奥特曼", durationMs = 322_000)
        val state = mutableStateOf(AppUiState(tab = AppTab.PLAYER, library = listOf(LocalTrack(song, "content://audio/42")),
            playback = PlaybackState(track = song, queue = listOf(song), durationMs = song.durationMs, positionMs = 124_000),
            lyrics = LyricsDocument(syncedText = "[02:04]用于手势验证的歌词", source = "本地导入")))
        val actions = RecordingActions()
        compose.setContent { TingYuApp(state.value, actions) }
        fun centered(text: String) {
            val viewport = compose.onNodeWithTag("player_pages").fetchSemanticsNode().boundsInRoot
            val label = compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag("playback_title_bar")))
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals(text, viewport.center.x, label.center.x, 1f)
        }
        for (fullScreen in listOf(false, true)) {
            compose.runOnIdle { state.value = state.value.copy(playerVisible = fullScreen) }
            centered("正在播放")
            centered("已下载 · 可离线播放")
            if (!fullScreen) captureScreenshot("offline-player-centered")
            val controls = compose.onNodeWithTag("player_controls").fetchSemanticsNode().boundsInRoot
            compose.onNodeWithTag("player_list").performTouchInput { swipeLeft() }
            centered(song.title)
            centered(song.artist)
            compose.onNodeWithText("用于手势验证的歌词").assertIsDisplayed()
            compose.onNodeWithTag("lyrics_lines").performTouchInput { swipeRight() }
            centered("正在播放")
            assertEquals(controls, compose.onNodeWithTag("player_controls").fetchSemanticsNode().boundsInRoot)
        }
    }

    @Test fun anonymousUserCanShareTheAppPackageOrOfficialLinksFromMine() {
        val actions = RecordingActions()
        compose.setContent { TingYuApp(AppUiState(tab = AppTab.MINE), actions) }
        compose.onNodeWithTag("account_list").performScrollToNode(hasText("分享应用"))
        compose.onNodeWithText("分享应用").performClick()
        compose.onNodeWithText("取消").performClick()
        assertNull(actions.appShare)
        compose.onNodeWithText("分享应用").performClick()
        compose.onNodeWithText("发送当前安装包", substring = true).assertIsDisplayed().performClick()
        assertEquals(true, actions.appShare)
        compose.onNodeWithText("分享应用").performClick()
        compose.onNodeWithText("分享官方下载链接").performClick()
        assertEquals(false, actions.appShare)
    }

    private class RecordingActions : AppActions {
        var appShare: Boolean? = null
        override fun shareApp(shareApk: Boolean) { appShare = shareApk }
        var commentTarget: Pair<Track, Boolean>? = null
        var commentSource: MusicSource? = null
        var commentVersion: CommentSong? = null
        var commentPages = 0
        var commentLogins = 0
        var commentRetries = 0
        var commentsClosed = false
        override fun openComments(track: Track, followPlayback: Boolean) { commentTarget = track to followPlayback }
        override fun selectCommentSource(source: MusicSource) { commentSource = source }
        override fun selectCommentSong(song: CommentSong) { commentVersion = song }
        override fun loadMoreComments() { commentPages++ }
        override fun loginForComments() { commentLogins++ }
        override fun retryComments() { commentRetries++ }
        override fun closeComments() { commentsClosed = true }
        var inputValue: String? = null
        var parseCount = 0
        var musicLogin: Pair<MusicLoginChallenge, MusicLoginMethod>? = null
        var dismissedLogin: String? = null
        override fun startMusicLogin(challenge: MusicLoginChallenge, method: MusicLoginMethod) { musicLogin = challenge to method }
        override fun dismissMusicLogin(id: String) { dismissedLogin = id }
        var loginCount = 0
        var nextCount = 0
        var modeCount = 0
        var toggleCount = 0
        var downloaded = emptyList<Track>()
        var deleted: LocalTrack? = null
        var retried: String? = null
        var versionTaps = 0
        var developerOpened = false
        var probeCancellations = 0
        var scans = 0
        var imports = 0
        var lyricsLookups = 0
        var lyricsCancellations = 0
        var lyricsRemovals = 0
        var lyricsImport: Track? = null
        var coverImport: Track? = null
        var edited: Pair<String, String>? = null
        var editedTrack: Track? = null
        var seekPosition: Long? = null
        var lyricAdjustment: Pair<Track, Long>? = null
        var lyricReset: Track? = null
        var chosenCover: ArtworkCandidate? = null
        var coverCancellations = 0
        var chosenLyricVersion: LyricCandidate? = null
        var lyricsSearch: Pair<String, String>? = null
        override fun input(value: String) { inputValue = value }
        override fun parse() { parseCount++ }
        override fun loadMore() {}
        var destination: AppTab? = null
        var shared: Track? = null
        override fun shareMusic(track: Track) { shared = track }
        override fun tab(destination: AppTab) { this.destination = destination }
        override fun play(track: Track, queue: List<Track>) {}
        override fun download(tracks: List<Track>) { downloaded = tracks }
        override fun togglePlayback() { toggleCount++ }
        override fun seek(positionMs: Long) { seekPosition = positionMs }
        override fun adjustLyricsOffset(track: Track, deltaMs: Long) { lyricAdjustment = track to deltaMs }
        override fun resetLyricsOffset(track: Track) { lyricReset = track }
        override fun useSongCover(candidate: ArtworkCandidate) { chosenCover = candidate }
        override fun cancelCoverSearch() { coverCancellations++ }
        override fun searchLyricVersions(title: String, artist: String) { lyricsSearch = title to artist }
        override fun useLyricVersion(candidate: LyricCandidate) { chosenLyricVersion = candidate }
        override fun next() { nextCount++ }
        override fun previous() {}
        override fun cycleMode() { modeCount++ }
        override fun showPlayer(show: Boolean) {}
        override fun showQueue(show: Boolean) {}
        override fun showMusicEditor(show: Boolean) {}
        override fun saveMusicInfo(track: Track, title: String, artist: String) { edited = title to artist; editedTrack = track }
        override fun findLyrics() { lyricsLookups++ }
        override fun cancelLyrics() { lyricsCancellations++ }
        override fun importLyrics(track: Track) { lyricsImport = track }
        override fun clearLyrics() { lyricsRemovals++ }
        override fun selectSongCover(track: Track) { coverImport = track }
        override fun resetSongCover(track: Track) {}
        var chosenSource: MusicSource? = null
        var cleared = false
        override fun chooseLinkSource(source: MusicSource) { chosenSource = source }
        override fun clearParse() { cleared = true }
        override fun removeDownload(id: String) { removed = id }
        var removed: String? = null
        override fun cancelDownload(id: String) {}
        override fun retryDownload(id: String) { retried = id }
        override fun login() { loginCount++ }
        override fun logout() {}
        override fun sessionMode(mode: SessionMode) {}
        override fun dismissMessage() {}
        override fun deleteLocal(track: LocalTrack) { deleted = track }
        override fun scanLocalMusic() { scans++ }
        override fun selectLocalFiles() { imports++ }
        override fun dismissLocalDeleteError() {}
        override fun versionTap() { versionTaps++ }
        override fun showDeveloperTools(show: Boolean) { developerOpened = show }
        override fun disableDebugMode() {}
        override fun parseUa(value: UserAgentProfile) {}
        override fun audioUa(value: AudioUaMode) {}
        override fun debugLogging(enabled: Boolean) {}
        override fun selectProbeTrack(id: String) {}
        override fun startUaComparison() {}
        override fun cancelUaComparison() { probeCancellations++ }
    }
}
