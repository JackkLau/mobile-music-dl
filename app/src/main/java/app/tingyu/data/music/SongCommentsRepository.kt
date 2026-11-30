package app.tingyu.data.music

import app.tingyu.model.MusicSource
import app.tingyu.model.Track
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

@Serializable
data class CommentSong(val source: MusicSource, val id: String, val title: String, val artist: String,
                       val album: String = "", val durationMs: Long = 0)

data class SongComment(val id: String, val author: String, val text: String, val likes: Long)

data class CommentPage(val items: List<SongComment>, val hasMore: Boolean)

private const val PAGE_SIZE = 20

internal class SongCommentsRepository(
    private val api: MusicShareRepository,
    private val session: suspend (MusicSource, HttpUrl) -> String,
) {
    suspend fun songs(track: Track, source: MusicSource): List<CommentSong> {
        val direct = if (source == track.source) {
            track.sourceUrl.toHttpUrlOrNull()?.takeIf { MusicShareLink.permitted(it, source) }
                ?.let { MusicShareLink.direct(it, source) }
        } else null
        // Check the profile locally before any lookup. A cross-catalog search has no comment ID yet.
        cookie(source, direct?.id?.takeIf(digits::matches)?.let { commentUrl(source, it) } ?: sessionCheckUrl(source))
        if (direct != null) {
            val id = if (source == MusicSource.QQ && !direct.numericQqId) {
                val info = api.qqDetailWithLoginFallback(direct)
                if (info.field("mid") != direct.id || !digits.matches(info.field("id"))) {
                    throw IOException("QQ音乐未返回这首歌的编号，请重新查询")
                }
                info.field("id")
            } else direct.id
            return listOf(CommentSong(source, id, track.title, track.artist, durationMs = track.durationMs))
        }
        if (track.title.isBlank()) throw IOException("请先填写歌名，再查询评论")
        if (track.title.length > 200 || track.artist.length > 200) throw IOException("歌名或歌手过长，请先修改歌曲信息")
        val term = listOf(track.title.trim(), track.artist.trim()).filter(String::isNotBlank).joinToString(" ")
        val candidates = if (source == MusicSource.NETEASE) neteaseSearch(term) else qqSearch(term)
        return candidates.filter { identity(it.title) == identity(track.title) &&
                (track.artist.isBlank() || identity(it.artist) == identity(track.artist)) }
            .distinctBy { it.id }
            .sortedBy { if (track.durationMs > 0 && it.durationMs > 0) abs(it.durationMs - track.durationMs) else Long.MAX_VALUE }
    }

    suspend fun comments(song: CommentSong, page: Int): CommentPage {
        val url = commentUrl(song.source, song.id, page)
        val root = api.json(url, song.source, cookie(song.source, url))
        checkCode(root, song.source)
        val netease = song.source == MusicSource.NETEASE
        if (!netease && root.field("topid") != song.id) throw IOException("QQ音乐未返回这首歌的评论，请重试")
        val body = if (netease) root else root.objectAt("comment")
        val countKey = if (netease) "total" else "commenttotal"
        val rows = body.array(if (netease) "comments" else "commentlist", countKey, song.source)
        val items = rows.mapNotNull { if (netease) neteaseComment(it) else qqComment(it) }.distinctBy { it.id }
        if (rows.isNotEmpty() && items.isEmpty()) throw IOException("${song.source.label}返回的评论格式无法识别，请稍后重试")
        val more = if (netease) (root["more"] as? JsonPrimitive)?.booleanOrNull else root.numberAt("morecomment")?.let { it > 0 }
        val beyondPage = body.numberAt(countKey)?.let { it > (page.toLong() + 1) * PAGE_SIZE }
        return CommentPage(items, items.isNotEmpty() && more != false && beyondPage != false &&
            (more == true || beyondPage == true))
    }

    private suspend fun cookie(source: MusicSource, url: HttpUrl): String {
        val raw = session(source, url)
        val account = if (raw.any { it.code < 32 || it.code > 126 }) "" else MusicLogin.sessionCookie(source, raw)
        if (account.isBlank()) throw MusicLoginRequired(source, "未登录")
        return account
    }

    private suspend fun neteaseSearch(term: String): List<CommentSong> {
        val source = MusicSource.NETEASE
        val url = "https://music.163.com/api/search/get/web".toHttpUrl().newBuilder()
            .addQueryParameter("s", term).addQueryParameter("type", "1")
            .addQueryParameter("limit", PAGE_SIZE.toString()).addQueryParameter("offset", "0").build()
        val root = api.json(url, source)
        checkCode(root, source)
        return root.objectAt("result").array("songs", "songCount", source).mapNotNull { song ->
            candidate(source, song.field("id"), song.field("name"), song.artists("artists"),
                song.objectAt("album").field("name"), song.numberAt("duration") ?: 0)
        }
    }

    private suspend fun qqSearch(term: String): List<CommentSong> {
        val source = MusicSource.QQ
        val url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp".toHttpUrl().newBuilder()
            .addQueryParameter("w", term).addQueryParameter("format", "json")
            .addQueryParameter("p", "1").addQueryParameter("n", PAGE_SIZE.toString()).build()
        val root = api.json(url, source)
        checkCode(root, source)
        return root.objectAt("data").objectAt("song").array("list", "totalnum", source).mapNotNull { song ->
            val seconds = song.numberAt("interval")?.takeIf { it in 1..86400 } ?: 0
            candidate(source, song.field("songid"), song.field("songname"), song.artists("singer"),
                song.field("albumname"), seconds * 1000)
        }
    }

    private fun candidate(source: MusicSource, id: String, title: String, artist: String, album: String, duration: Long) =
        if (digits.matches(id) && title.isNotBlank() && title.length <= 200 && artist.length <= 200)
            CommentSong(source, id, title, artist, album.take(200), duration.coerceIn(0, 86_400_000))
        else null

    private fun neteaseComment(row: JsonObject) = comment(row.field("commentId"), row.objectAt("user").field("nickname"),
        row.field("content"), row.numberAt("likedCount"))

    private fun qqComment(row: JsonObject): SongComment? {
        val id = row.field("commentid")
        if (row.field("rootcommentid") == id) {
            return comment(id, row.field("rootcommentnick"), row.field("rootcommentcontent"), row.numberAt("praisenum"))
        }
        // A reply and its parent arrive in the same row. Match the text and author of the requested reply.
        val reply = (row["middlecommentcontent"] as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.firstOrNull { it.field("subcommentid") == id } ?: return null
        return comment(id, reply.field("replynick"), reply.field("subcommentcontent"), row.numberAt("praisenum"))
    }

    private fun comment(id: String, author: String, text: String, likes: Long?): SongComment? {
        if (id.isBlank() || id.length > 256 || text.isBlank()) return null
        return SongComment(id, author.trim().take(100).ifBlank { "音乐用户" },
            text.trim().take(4000), likes?.coerceAtLeast(0) ?: 0)
    }

    private fun checkCode(root: JsonObject, source: MusicSource) {
        val success = if (source == MusicSource.NETEASE) 200L else 0L
        val code = root.numberAt("code")
        val subcode = if (source == MusicSource.QQ) root.numberAt("subcode") else null
        MusicLogin.checkCode(source, code)
        MusicLogin.checkCode(source, subcode)
        if (code != success || subcode != null && subcode != 0L) {
            val reason = (if (code != success) code else subcode)?.let { "（业务码 $it）" }.orEmpty()
            throw IOException("${source.label}查询失败$reason，请稍后重试")
        }
    }

    companion object {
        private const val QQ_COMMENT_PATH = "/base/fcgi-bin/fcg_global_comment_h5.fcg"
        private val digits = Regex("[1-9][0-9]{0,17}")
        private val neteasePath = Regex("/api/v1/resource/comments/R_SO_4_[1-9][0-9]{0,17}")
        private val whitespace = Regex("[\\s\\p{Z}]+")
        private fun identity(value: String) =
            Normalizer.normalize(value, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT).replace(whitespace, " ")

        fun sessionCheckUrl(source: MusicSource): HttpUrl = commentUrl(source, "1")

        private fun commentUrl(source: MusicSource, id: String, page: Int = 0): HttpUrl {
            if (!digits.matches(id)) throw IOException("歌曲编号无效，请重新查询")
            if (page !in 0 until Int.MAX_VALUE / PAGE_SIZE) throw IOException("评论页码无效，请重新查询")
            return when (source) {
                MusicSource.NETEASE -> "https://music.163.com/api/v1/resource/comments/R_SO_4_$id".toHttpUrl().newBuilder()
                    .addQueryParameter("limit", PAGE_SIZE.toString()).addQueryParameter("offset", (page * PAGE_SIZE).toString()).build()
                MusicSource.QQ -> "https://c.y.qq.com$QQ_COMMENT_PATH".toHttpUrl().newBuilder()
                    .addQueryParameter("biztype", "1").addQueryParameter("cmd", "8").addQueryParameter("topid", id)
                    .addQueryParameter("pagenum", page.toString()).addQueryParameter("pagesize", PAGE_SIZE.toString())
                    .addQueryParameter("format", "json").build()
                else -> throw IOException("请选择网易云音乐或QQ音乐")
            }
        }

        fun permitsSession(source: MusicSource, url: HttpUrl): Boolean =
            url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() && when (source) {
                MusicSource.NETEASE -> url.host == "music.163.com" && neteasePath.matches(url.encodedPath)
                MusicSource.QQ -> url.host == "c.y.qq.com" && url.encodedPath == QQ_COMMENT_PATH
                else -> false
            }
    }
}

private fun JsonObject.field(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.numberAt(name: String) = (this[name] as? JsonPrimitive)?.longOrNull
private fun JsonObject.objectAt(name: String) = this[name] as? JsonObject ?: JsonObject(emptyMap())
private fun JsonObject.artists(name: String) = (this[name] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    .map { it.field("name") }.filter(String::isNotBlank).joinToString(" / ")

private fun JsonObject.array(name: String, count: String, source: MusicSource): List<JsonObject> {
    val items = this[name]
    if (items is JsonArray) {
        val rows = items.take(PAGE_SIZE).filterIsInstance<JsonObject>()
        if (rows.isNotEmpty() || items.isEmpty()) return rows
    }
    if ((items == null || items is JsonNull) && numberAt(count) == 0L) return emptyList()
    throw IOException("${source.label}返回的数据不完整，请稍后重试")
}
