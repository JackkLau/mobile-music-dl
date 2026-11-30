package app.tingyu.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tingyu.model.*

@Composable
internal fun SongCommentsButton(track: Track, actions: AppActions) {
    ActionIcon(Icons.AutoMirrored.Rounded.Chat, "查看《${track.title}》的评论") {
        actions.openComments(track, followPlayback = false)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SongCommentsSheet(state: SongCommentsState, actions: AppActions) {
    val sources = listOf(MusicSource.NETEASE, MusicSource.QQ)
    ModalBottomSheet(onDismissRequest = actions::closeComments,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.82f).semantics { paneTitle = "歌曲评论" }) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("歌曲评论", style = MaterialTheme.typography.titleLarge)
                    Text(listOf(state.track.title, state.track.artist).filter(String::isNotBlank).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                ActionIcon(Icons.Rounded.Close, "关闭歌曲评论", onClick = actions::closeComments)
            }
            PrimaryTabRow(selectedTabIndex = sources.indexOf(state.source)) {
                sources.forEach { source ->
                    Tab(selected = source == state.source, onClick = { actions.selectCommentSource(source) },
                        text = { Text(source.label) })
                }
            }
            key(state.track.id, state.source, state.phase, state.song?.id) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp)) {
                    if (state.song != null && state.candidates.size > 1 && state.phase != CommentPhase.LOADING) item {
                        TextButton(onClick = actions::chooseCommentVersion) { Text("更换歌曲版本") }
                    }
                    when (state.phase) {
                        CommentPhase.LOADING -> item {
                            Row(Modifier.padding(vertical = 24.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                Text("正在查询${state.source.label}…")
                            }
                        }
                        CommentPhase.LOGIN_REQUIRED -> item {
                            StatePanel(Icons.Rounded.AccountCircle, "登录后查看评论",
                                actionLabel = "登录${state.source.label}", onAction = actions::loginForComments)
                        }
                        CommentPhase.NO_MATCH -> item {
                            StatePanel(Icons.Rounded.SearchOff, "未找到对应歌曲",
                                "可以切换平台，或在歌曲信息中核对歌名和歌手。")
                        }
                        CommentPhase.ERROR -> item {
                            StatePanel(Icons.Rounded.ErrorOutline, "评论查询失败", state.error,
                                "重试", actions::retryComments, error = true)
                        }
                        CommentPhase.CHOOSE_SONG -> {
                            item { Text("选择歌曲版本", Modifier.padding(vertical = 8.dp),
                                style = MaterialTheme.typography.titleMedium) }
                            items(state.candidates, key = { it.id }) { song ->
                                ListItem(
                                    headlineContent = { Text(song.title) },
                                    supportingContent = { Text(listOf(song.artist, song.album,
                                        if (song.durationMs > 0) formatTime(song.durationMs) else "")
                                        .filter(String::isNotBlank).joinToString(" · ")) },
                                    trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
                                    modifier = Modifier.clickable(role = Role.Button) { actions.selectCommentSong(song) },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent))
                                HorizontalDivider()
                            }
                        }
                        CommentPhase.READY -> {
                            state.song?.let { song ->
                                val version = listOf(song.artist, song.album).filter(String::isNotBlank).joinToString(" · ")
                                if (version.isNotEmpty()) item {
                                    Text(version, Modifier.padding(vertical = 8.dp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            if (state.comments.isEmpty()) item { StatePanel(Icons.AutoMirrored.Rounded.Chat, "这首歌暂无评论") }
                            items(state.comments, key = { it.id }) { comment ->
                                Column(Modifier.fillMaxWidth().padding(vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(comment.author, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        if (comment.likes > 0) Text("${comment.likes} 个赞",
                                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text(comment.text, style = MaterialTheme.typography.bodyLarge)
                                }
                                HorizontalDivider()
                            }
                            if (state.hasMore) item {
                                Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    state.moreError?.let { Text(it, style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error) }
                                    when {
                                        state.loadingMore -> CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), strokeWidth = 2.dp)
                                        state.moreLoginRequired -> TextButton(onClick = actions::loginForComments) { Text("登录后继续") }
                                        else -> TextButton(onClick = actions::loadMoreComments) {
                                            Text(if (state.moreError != null) "重试加载" else "加载更多")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
