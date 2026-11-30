package app.tingyu.music

import app.tingyu.data.bili.BiliResponse
import app.tingyu.data.bili.BiliTransport
import app.tingyu.data.music.*
import app.tingyu.model.MusicSource
import app.tingyu.model.Track
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SongCommentsTest {
    private val net = MusicSource.NETEASE
    private val qq = MusicSource.QQ
    private val track = Track("BVfixture", 1, "三国杀", "汪苏泷", durationMs = 228000)
    private val netTrack = track.copy(source = net, sourceUrl = "https://music.163.com/song?id=186016")
    private val qqTrack = track.copy(source = qq, sourceUrl = "https://y.qq.com/n/ryqq/songDetail/003CV1Xy2mieXJ")

    private fun repository(transport: BiliTransport, detailSession: suspend (MusicSource) -> String = { "" },
                           commentSession: suspend (MusicSource, HttpUrl) -> String) =
        SongCommentsRepository(MusicShareRepository(transport, detailSession), commentSession)

    @Test fun qqRetriesDetailOnceWithItsOwnSessionAndKeepsCommentSessionSeparate() = runBlocking {
        val hosts = mutableListOf<Pair<String, String?>>()
        val repo = repository(BiliTransport { url, headers ->
            hosts += url.host to headers["Cookie"]
            when (hosts.size) {
                1 -> BiliResponse(200, """{"code":0,"song":{"code":1000}}""")
                2 -> BiliResponse(200, """{"code":0,"song":{"code":0,"data":{"track_info":{"mid":"003CV1Xy2mieXJ","id":837839}}}}""")
                else -> BiliResponse(200, """{"code":0,"topid":"837839","comment":{"commentlist":null,"commenttotal":0}}""")
            }
        }, detailSession = { assertEquals(qq, it); "uin=123; qm_keyst=detail" }) { _, endpoint ->
            assertEquals("c.y.qq.com", endpoint.host)
            "uin=123; qm_keyst=comment"
        }
        repo.comments(repo.songs(qqTrack, qq).single(), 0)
        assertEquals(listOf("u.y.qq.com" to null, "u.y.qq.com" to "uin=123; qm_keyst=detail",
            "c.y.qq.com" to "uin=123; qm_keyst=comment"), hosts)
    }

    @Test fun missingOrExpiredQqDetailCredentialDoesNotRestartCommentLogin() {
        for (detail in listOf("", "uin=123; qm_keyst=expired")) {
            val sent = mutableListOf<String?>()
            val repo = repository(BiliTransport { url, headers ->
                assertEquals("u.y.qq.com", url.host)
                sent += headers["Cookie"]
                BiliResponse(401, "")
            }, detailSession = { detail }) { _, _ -> "uin=123; qm_keyst=comment" }
            val error = assertThrows(IOException::class.java) { runBlocking { repo.songs(qqTrack, qq) } }
            assertFalse(error is MusicLoginRequired)
            assertTrue(error.message.orEmpty().contains("重新解析"))
            assertEquals(if (detail.isEmpty()) listOf(null) else listOf(null, detail), sent)
        }
    }

    @Test fun directNeteaseReadsItsOwnResourceAndLimitsCookieFields() = runBlocking {
        val repo = repository(BiliTransport { url, headers ->
            assertEquals("music.163.com", url.host)
            assertEquals("/api/v1/resource/comments/R_SO_4_186016", url.encodedPath)
            assertEquals("MUSIC_U=example", headers["Cookie"])
            BiliResponse(200, """{"code":200,"comments":[{"commentId":7,"content":"好听","user":{"nickname":"网友"},"likedCount":3}]}""")
        }) { source, endpoint ->
            assertEquals(net, source)
            assertTrue(SongCommentsRepository.permitsSession(source, endpoint))
            "MUSIC_U=example; uin=999; other=test"
        }
        val song = repo.songs(netTrack.copy(title = "编辑后的名字"), net).single()
        assertEquals("186016", song.id)
        assertEquals(listOf(SongComment("7", "网友", "好听", 3)), repo.comments(song, 0).items)
    }

    @Test fun qqResolvesMidAnonymouslyAndMatchesReplyToItsActualAuthor() = runBlocking {
        val repo = repository(BiliTransport { url, headers ->
            if (url.host == "u.y.qq.com") {
                assertNull(headers["Cookie"])
                assertTrue(url.queryParameter("data")!!.contains("003CV1Xy2mieXJ"))
                BiliResponse(200, """{"code":0,"song":{"code":0,"data":{"track_info":{"id":837839,"mid":"003CV1Xy2mieXJ","name":"三国杀"}}}}""")
            } else {
                assertEquals("c.y.qq.com", url.host)
                assertEquals("837839", url.queryParameter("topid"))
                assertEquals("uin=123; qm_keyst=qq", headers["Cookie"])
                BiliResponse(200, """{"code":0,"subcode":0,"topid":837839,"comment":{"commentlist":[
                    {"commentid":"reply","rootcommentid":"root","rootcommentnick":"楼主","rootcommentcontent":"原文","middlecommentcontent":[{"subcommentid":"reply","subcommentcontent":"回复","replynick":"读者"}],"praisenum":2},
                    {"commentid":"root","rootcommentid":"root","rootcommentcontent":"原文","rootcommentnick":"楼主","praisenum":4}]}}""")
            }
        }) { source, url ->
            assertEquals(qq, source)
            assertTrue(SongCommentsRepository.permitsSession(source, url))
            "uin=123; qm_keyst=qq; MUSIC_U=unrelated"
        }
        val result = repo.comments(repo.songs(qqTrack, qq).single(), 0).items
        assertEquals(listOf(SongComment("reply", "读者", "回复", 2), SongComment("root", "楼主", "原文", 4)), result)
    }

    @Test fun crossPlatformSearchKeepsDistinctRecordingsAndDropsWrongArtist() = runBlocking {
        for (source in listOf(net, qq)) {
            val repo = repository(BiliTransport { _, headers ->
                assertNull(headers["Cookie"])
                val json = if (source == net) """{"code":200,"result":{"songs":[
                    {"id":1,"name":"三国杀","artists":[{"name":"汪苏泷"}],"album":{"name":"甲"},"duration":227000},
                    {"id":2,"name":"三国杀","artists":[{"name":"别人"}]},
                    {"id":3,"name":"三国杀","artists":[{"name":"汪苏泷"}],"album":{"name":"乙"},"duration":228000}]}}"""
                else """{"code":0,"data":{"song":{"list":[
                    {"songid":1,"songname":"三国杀","singer":[{"name":"汪苏泷"}],"albumname":"甲","interval":227},
                    {"songid":2,"songname":"三国杀","singer":[{"name":"别人"}]},
                    {"songid":3,"songname":"三国杀","singer":[{"name":"汪苏泷"}],"albumname":"乙","interval":228}]}}}"""
                BiliResponse(200, json)
            }) { provider, _ -> if (provider == qq) "uin=123; qm_keyst=qq" else "MUSIC_U=test" }
            val songs = repo.songs(track.copy(localOnly = true), source)
            assertEquals(listOf("3","1"), songs.map { it.id })
            assertEquals(listOf("乙","甲"), songs.map { it.album })
        }
    }

    @Test fun gatesSearchAndRechecksSessionBeforeEachCommentRead() {
        var online = false
        var calls = 0
        val repo = repository(BiliTransport { _,_ -> calls++; BiliResponse(401, "") }) { _,_ ->
            if (online) "MUSIC_U=test" else ""
        }
        assertThrows(MusicLoginRequired::class.java) { runBlocking { repo.songs(track, net) } }
        online = true
        val song = runBlocking { repo.songs(netTrack, net).single() }
        online = false
        assertThrows(MusicLoginRequired::class.java) { runBlocking { repo.comments(song, 0) } }
        assertEquals(0, calls)
        online = true
        assertThrows(MusicLoginRequired::class.java) { runBlocking { repo.comments(song, 0) } }
        assertEquals(1, calls)
    }

    @Test fun refusesRedirectWrongIdentityBadResponsesAndNonOfficialCookieTargets() {
        for (response in listOf(BiliResponse(302,"","https://other.example"), BiliResponse(403,""), BiliResponse(200,"{}"),
                BiliResponse(200,"""{"code":0,"topid":777,"comment":{"commentlist":[]}}"""))) {
            var calls = 0
            val repo = repository(BiliTransport { _,_ -> calls++; response }) { _,_ -> "uin=123; qm_keyst=key" }
            assertThrows(IOException::class.java) { runBlocking { repo.comments(CommentSong(qq,"1","歌","人"), 0) } }
            assertEquals(1, calls)
        }
        for (url in listOf("http://c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg",
                "https://user@c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg",
                "https://c.y.qq.com:444/base/fcgi-bin/fcg_global_comment_h5.fcg",
                "https://c.y.qq.com/base/fcgi-bin/other", "https://u.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg",
                "https://music.163.com/api/v1/resource/comments/R_SO_4_1")) {
            assertFalse(SongCommentsRepository.permitsSession(qq, url.toHttpUrl()))
        }
    }

    @Test fun followsProviderPagingAndStopsOnEmptyPageOrProviderEnd() = runBlocking {
        for (source in listOf(net, qq)) {
            val pages = mutableListOf<String>()
            val repo = repository(BiliTransport { url, _ ->
                val netease = source == net
                pages += url.queryParameter(if (netease) "offset" else "pagenum")!!
                val body = if (netease) {
                    when (pages.size) {
                        1 -> """{"code":200,"more":true,"total":22,"comments":[{"commentId":1,"content":"第一条"}]}"""
                        2 -> """{"code":200,"more":false,"comments":[{"commentId":21,"content":"第二页"}]}"""
                        else -> """{"code":200,"more":true,"total":80,"comments":[]}"""
                    }
                } else {
                    val row = """{"commentid":"1","rootcommentid":"1","rootcommentcontent":"评论","rootcommentnick":"听者"}"""
                    val data = if (pages.size < 3) """{"commentlist":[$row],"commenttotal":22}"""
                        else """{"commentlist":null,"commenttotal":0}"""
                    """{"code":0,"topid":"123","morecomment":1,"comment":$data}"""
                }
                BiliResponse(200, body)
            }) { provider, _ -> if (provider == net) "MUSIC_U=test" else "uin=123; qm_keyst=test" }
            val song = CommentSong(source,"123","歌","人")
            assertTrue(repo.comments(song, 0).hasMore)
            assertFalse(repo.comments(song, 1).hasMore)
            assertEquals(CommentPage(emptyList(), false), repo.comments(song, 2))
            assertEquals(if (source == net) listOf("0","20","40") else listOf("0","1","2"), pages)
            assertThrows(IOException::class.java) { runBlocking { repo.comments(song,-1) } }
            assertEquals(3,pages.size)
        }
    }

    @Test fun unrecognizedCommentPayloadIsRecoverableAndNeverReportedAsEmpty() {
        for (rows in listOf("""["bad"]""", """[{"commentId":1,"body":"wrong field"}]""")) {
            val repo = repository(BiliTransport { _,_ -> BiliResponse(200, """{"code":200,"comments":$rows}""") }) { _,_ -> "MUSIC_U=test" }
            assertThrows(IOException::class.java) { runBlocking { repo.comments(CommentSong(net,"123","歌","人"),0) } }
        }
    }
}
