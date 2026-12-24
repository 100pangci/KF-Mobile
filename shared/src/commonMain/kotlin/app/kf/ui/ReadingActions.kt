package app.kf.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.presentation.*

@Composable
internal fun ReadingNotice(reader: Reader, topic: Topic, session: ReadingSession, load: Load<ForumPage.Reading>) {
    val message by session.message.collectAsStateWithLifecycle()
    val searching by reader.journey.searching.collectAsStateWithLifecycle()
    val cache by reader.cached.collectAsStateWithLifecycle()
    val issue = load.problem
    if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (issue != null && load.pages.isEmpty()) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text(if (issue == Problem.Offline) "第 ${load.focus} 页尚未缓存，联网后可重试。" else issue.message)
            FlowRow {
                TextButton(reader.reading::retry) { Text("重试") }
                if (issue != Problem.Denied && cache.numbers(topic.ref.id).any { it != load.focus }) {
                    TextButton(reader.journey::cachedAlternative) { Text("打开已缓存页") }
                }
                if (issue == Problem.Changed) TextButton({ reader.refreshEntry(topic) }) { Text("更新入口") }
            }
            if (issue != Problem.Denied && load.focus != 1) TextButton({ reader.open(topic) }) { Text("从头阅读") }
        }
    }
    message?.let { text ->
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            if (session.recording == Recording.AfterScroll) TextButton({ reader.open(topic) }) { Text("从头阅读") }
            IconButton({ session.message.value = null }) { Glyph(Symbol.Close, "关闭提示", 18) }
        }
    }
}

private enum class Action { Page, Floor, Author, Images, Typography }

@Composable
internal fun ReadingDock(reader: Reader, topic: Topic, save: (Appearance) -> Unit) {
    val session = reader.journey.session ?: return
    val load by reader.reading.state.collectAsStateWithLifecycle()
    val page = load.value ?: return
    val board = page.controls.replyBoard?.takeIf { reader.viewer != null }
    val floor by session.visibleFloor.collectAsStateWithLifecycle()
    val compact by session.compactBar.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    var action by remember { mutableStateOf<Action?>(null) }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = .5.dp)
        Row(Modifier.widthIn(max = 690.dp).fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Surface(onClick = {
                if (board != null) reader.composer.open(Target(Operation.Reply, board, topic.ref)) else action = Action.Typography
            }, color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.medium, modifier = Modifier.weight(1f)) {
                Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(if (board != null) Symbol.Edit else Symbol.Size, if (board != null) "快捷回复" else "调整排版", 19, colors.onSurfaceVariant)
                    if (LocalDensity.current.fontScale < 1.7f) Text(if (board == null) "阅读排版" else "回复主题…",
                        Modifier.padding(start = 9.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.clickable(onClickLabel = "跳楼") { action = Action.Floor }.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(Symbol.List, "定位楼层", 19)
                Text(when (floor) { 0 -> "首楼"; null -> "定位"; else -> "#${floor}" }, Modifier.padding(start = 5.dp),
                    style = MaterialTheme.typography.labelLarge)
            }
            if (load.focus > 1 || page.next != null || load.pages.size > 1) {
                IconButton({ action = Action.Page }) { Glyph(Symbol.Read, "选择页码", 21) }
            }
            if (compact || load.focus > 1 || (floor ?: 0) > 0) {
                IconButton({ reader.journey.page(1) }) { Glyph(Symbol.Up, "回到顶部", 21) }
            }
        }
    }
    action?.let { ReadingDialog(reader, topic, save, it) { action = null } }
}

@Composable
internal fun ReadingActions(reader: Reader, topic: Topic, save: (Appearance) -> Unit) {
    val journey = reader.journey
    val session = journey.session ?: return
    val load by reader.reading.state.collectAsStateWithLifecycle()
    val author by session.original.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<Action?>(null) }
    val available = load.pages.isNotEmpty()
    Box {
        IconButton({ expanded = true }, Modifier.size(48.dp)) { Glyph(Symbol.Menu, "阅读操作") }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem({ Text("从头阅读") }, { expanded = false; reader.open(topic) }, leadingIcon = { Glyph(Symbol.Read, size = 19) })
            DropdownMenuItem({ Text("回到顶部") }, { expanded = false; journey.page(1) }, enabled = available, leadingIcon = { Glyph(Symbol.Up, size = 19) })
            DropdownMenuItem({ Text("跳页") }, { expanded = false; dialog = Action.Page }, enabled = available, leadingIcon = { Glyph(Symbol.Grid, size = 19) })
            DropdownMenuItem({ Text("跳楼") }, { expanded = false; dialog = Action.Floor }, enabled = available, leadingIcon = { Glyph(Symbol.List, size = 19) })
            val last = load.pages.mapNotNull { it.data.last }.distinct().singleOrNull()
            DropdownMenuItem({ Text(if (last != null && last.page >= load.pages.last().number) "直达末页" else "跳到当前末楼") },
                { expanded = false; journey.end() }, enabled = available, leadingIcon = { Glyph(Symbol.Down, size = 19) })
            if (author != null && available) DropdownMenuItem({ Text("只看楼主 · 已加载") },
                { expanded = false; dialog = Action.Author }, leadingIcon = { Glyph(Symbol.User, size = 19) })
            HorizontalDivider()
            DropdownMenuItem({ Text("图片加载") }, { expanded = false; dialog = Action.Images }, leadingIcon = { Glyph(Symbol.Picture, size = 19) })
            DropdownMenuItem({ Text("字号与行距") }, { expanded = false; dialog = Action.Typography }, leadingIcon = { Glyph(Symbol.Size, size = 19) })
            val controls = load.value?.controls
            if (reader.viewer != null && controls != null) {
                controls.replyBoard?.let { fid -> DropdownMenuItem({ Text("回复帖子") }, {
                    expanded = false; reader.composer.open(Target(Operation.Reply, fid, topic.ref))
                }, leadingIcon = { Glyph(Symbol.Chat, size = 19) }) }
                if (controls.favorite) DropdownMenuItem({ Text("加入站内收藏") }, {
                    expanded = false; reader.composer.open(Target(Operation.Favorite, topic = topic.ref))
                }, leadingIcon = { Glyph(Symbol.Bookmark, size = 19) })
                if (controls.promote) DropdownMenuItem({ Text("推帖") }, {
                    expanded = false; reader.composer.open(Target(Operation.Promote, topic = topic.ref))
                }, leadingIcon = { Glyph(Symbol.Up, size = 19) })
                if (controls.rate) DropdownMenuItem({ Text("评分与奖励") }, {
                    expanded = false; reader.composer.open(Target(Operation.Rate, topic = topic.ref))
                }, leadingIcon = { Glyph(Symbol.Star, size = 19) })
            }
            if (load.problem == Problem.Changed) DropdownMenuItem({ Text("更新入口") },
                { expanded = false; reader.refreshEntry(topic) })
        }
    }
    dialog?.let { ReadingDialog(reader, topic, save, it) { dialog = null } }
}

@Composable
private fun ReadingDialog(reader: Reader, topic: Topic, save: (Appearance) -> Unit, action: Action, dismiss: () -> Unit) {
    val journey = reader.journey
    val load by reader.reading.state.collectAsStateWithLifecycle()
    if (action == Action.Images) {
        ImageSettings(reader, dismiss)
    } else if (action == Action.Typography) {
        AlertDialog(onDismissRequest = dismiss, title = { Text("字号与行距") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { TypeControls(save) } },
            confirmButton = { TextButton(dismiss) { Text("完成") } })
    } else if (action == Action.Author) {
        val author = journey.session?.original?.collectAsStateWithLifecycle()?.value
        if (author == null || load.pages.isEmpty()) return
        val posts = load.pages.postRows().rows.filter { it.item.authorId == author }
        AlertDialog(onDismissRequest = dismiss, title = { Text("只看楼主 · 已加载") },
            text = {
                if (posts.isEmpty()) Text("已加载的页面中暂无可确认的楼主回复。")
                else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(posts, key = { it.key }) { row ->
                        val key = load.pages.first { it.number == row.page }.key as PageKey.Read
                        val post = row.item
                        Column(Modifier.fillMaxWidth().clickable(enabled = post.id != null || post.number != null) {
                            dismiss()
                            if (post.id != null) journey.follow(PostLink(key, post.id), topic.title)
                            else post.number?.let(journey::floor)
                        }.padding(vertical = 12.dp)) {
                            Text(post.number?.let { if (it == 0) "首楼" else "第 $it 楼" } ?: "第 ${row.page} 页",
                                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            Text(post.content.plainText().ifBlank { "查看原回复" },
                                maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }, confirmButton = { TextButton(dismiss) { Text("关闭") } })
    } else {
        var value by remember(action) { mutableStateOf("") }
        val page = action == Action.Page
        val known = journey.knownPages().sorted()
        val number = value.toIntOrNull()
        val valid = number != null && (!page || number in known)
        AlertDialog(onDismissRequest = dismiss, title = { Text(if (page) "跳页" else "跳楼") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (page) "当前第 ${load.focus} 页，选择已知页码或直接输入" else "只在当前主题已加载和已缓存的页面中查找。")
                if (page) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (candidate in known.sortedBy { kotlin.math.abs(it - load.focus) }.take(8).sorted()) {
                        OutlinedButton({ dismiss(); journey.page(candidate) }, shape = MaterialTheme.shapes.small,
                            contentPadding = PaddingValues(8.dp), enabled = candidate != load.focus) { Text(candidate.toString()) }
                    }
                }
                OutlinedTextField(value, { value = it.filter { c -> c in '0'..'9' }.take(10) },
                    label = { Text(if (page) "页码" else "楼号") }, singleLine = true,
                    isError = value.isNotEmpty() && !valid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            } }, dismissButton = { TextButton(dismiss) { Text("取消") } },
            confirmButton = { Button({
                dismiss()
                if (number != null) { if (page) journey.page(number) else journey.floor(number) }
            }, enabled = valid) { Text("前往") } })
    }
}
