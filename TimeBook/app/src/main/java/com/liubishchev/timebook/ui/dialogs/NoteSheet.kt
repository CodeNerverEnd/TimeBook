package com.liubishchev.timebook.ui.dialogs

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.Offset
import com.liubishchev.timebook.data.RecordPhoto
import com.liubishchev.timebook.util.PhotoStore
import com.liubishchev.timebook.util.TimeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 手账心情贴纸：点一下选中，再点一下取消。 */
data class MoodOption(val id: String, val icon: String, val label: String)

val JOURNAL_MOODS = listOf(
    MoodOption("happy", "☺", "顺利"),
    MoodOption("focus", "✦", "专注"),
    MoodOption("tired", "☁", "有点累"),
    MoodOption("block", "⚡", "被打断")
)

private val NOTE_WORDS = listOf("顺利", "被打断", "走神了", "状态不错", "有点累")

private val Paper = Color(0xFFFCF7E8)
private val PaperLine = Color(0xFFE6DCC4)
private val PaperBorder = Color(0xFFE4D6B8)
private val Ink = Color(0xFF4A3C2A)
private val InkLight = Color(0xFF9A7B5A)
private val Accent = Color(0xFFB4803A)

/** 中文手写感：优先系统楷体，没有就退到 serif。 */
private val JournalFont = FontFamily.Serif

private data class DraftPhoto(val file: String? = null, val uri: Uri? = null)

/**
 * 手账式备注面板：文字 + 心情贴纸 + 图片九宫格。
 *
 * 图片先只放进草稿（URI 不落盘），按「保存这一页」才由 ViewModel 复制压缩进私有目录；
 * 中途取消不会留下孤儿文件。删除同理，保存时才真正删。
 *
 * @param fresh true = 刚结束计时的引导态（按钮文案为「先不写」）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteSheet(
    itemName: String,
    itemColorArgb: Int,
    startAt: Long,
    endAt: Long?,
    now: Long,
    initialNote: String,
    initialMood: String = "",
    initialPhotos: List<RecordPhoto> = emptyList(),
    fresh: Boolean,
    goalHint: String? = null,
    onDismiss: () -> Unit,
    onSave: (note: String, mood: String, newUris: List<Uri>, removedFiles: List<String>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember(initialNote) { mutableStateOf(initialNote) }
    var mood by remember(initialMood) { mutableStateOf(initialMood) }
    var photos by remember(initialPhotos) {
        mutableStateOf(initialPhotos.sortedBy { it.sortOrder }.map { DraftPhoto(file = it.file) })
    }
    var preview by remember { mutableStateOf<Any?>(null) }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val room = PhotoStore.MAX_PER_RECORD - photos.size
        if (room <= 0) {
            Toast.makeText(context, "一条手账最多贴 ${PhotoStore.MAX_PER_RECORD} 张", Toast.LENGTH_SHORT).show()
        } else {
            if (uris.size > room) {
                Toast.makeText(context, "最多再贴 $room 张，其余已忽略", Toast.LENGTH_SHORT).show()
            }
            photos = photos + uris.take(room).map { DraftPhoto(uri = it) }
        }
    }

    LaunchedEffect(Unit) {
        // 等展开动画结束再弹键盘，否则会被动画打断
        delay(240)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 22.dp)
        ) {
            // 日期章 + 事项
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = TimeFormat.dateLabel(TimeFormat.toLocalDate(startAt)),
                    color = Color(0xFF8A5A3B),
                    fontFamily = JournalFont,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Color(itemColorArgb))
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = itemName,
                    color = Color(0xFF6B655B),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1
                )
            }

            Spacer(Modifier.height(8.dp))

            // 手账纸：横线底纹 + 胶带
            Box {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = (-7).dp)
                        .width(68.dp)
                        .height(19.dp)
                        .rotate(-2f)
                        .background(Color(0x6BC4A86E), RoundedCornerShape(2.dp))
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(Paper, RoundedCornerShape(4.dp))
                        .border(1.dp, PaperBorder, RoundedCornerShape(4.dp))
                        .padding(start = 14.dp, end = 14.dp, top = 18.dp, bottom = 12.dp)
                ) {
                    Text(
                        text = buildString {
                            append(TimeFormat.hm(startAt))
                            append(" - ")
                            append(endAt?.let { TimeFormat.hm(it) } ?: "现在")
                            append(" · ")
                            append(if (endAt == null) "已用 " else "专注 ")
                            append(TimeFormat.human((endAt ?: now) - startAt))
                            if (!goalHint.isNullOrBlank()) append(goalHint)
                        },
                        color = InkLight,
                        fontFamily = JournalFont,
                        fontSize = 13.sp
                    )

                    Spacer(Modifier.height(4.dp))

                    TextField(
                        value = text,
                        onValueChange = { if (it.length <= 500) text = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 96.dp, max = 190.dp)
                            .drawBehind {
                                val step = 30.dp.toPx()
                                var y = step
                                while (y < size.height) {
                                    drawLine(PaperLine, Offset(0f, y), Offset(size.width, y), 1f)
                                    y += step
                                }
                            },
                        placeholder = {
                            Text(
                                "这一段时间在做什么？像写手账一样记一句…",
                                color = Color(0xFFB8A98C),
                                fontFamily = JournalFont,
                                fontSize = 16.sp
                            )
                        },
                        textStyle = TextStyle(
                            color = Ink,
                            fontFamily = JournalFont,
                            fontSize = 17.sp,
                            lineHeight = 30.sp
                        ),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            cursorColor = Accent
                        ),
                        minLines = 3,
                        maxLines = 6,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Done
                        )
                    )

                    Spacer(Modifier.height(4.dp))

                    // 心情贴纸
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        JOURNAL_MOODS.forEach { option ->
                            val selected = mood == option.id
                            Box(
                                Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .border(
                                        1.5.dp,
                                        if (selected) Accent else Color(0xFFC7B394),
                                        CircleShape
                                    )
                                    .background(if (selected) Color(0xFFF3E3C3) else Color(0xFFFFFDF5))
                                    .rotate(if (selected) -6f else 0f)
                                    .clickable {
                                        mood = if (mood == option.id) "" else option.id
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(option.icon, fontSize = 18.sp, color = Ink)
                            }
                            Spacer(Modifier.width(7.dp))
                        }
                        Text("今天的状态", color = InkLight, fontFamily = JournalFont, fontSize = 12.sp)
                    }

                    Spacer(Modifier.height(12.dp))

                    // 图片九宫格
                    val cells: List<DraftPhoto?> =
                        photos + if (photos.size < PhotoStore.MAX_PER_RECORD) listOf(null) else emptyList()
                    cells.chunked(3).forEach { row ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(bottom = 8.dp)
                        ) {
                            row.forEach { cell ->
                                if (cell == null) {
                                    Box(
                                        Modifier
                                            .size(78.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0xFFFFFDF5))
                                            .border(1.dp, Color(0xFFC7B394), RoundedCornerShape(4.dp))
                                            .clickable { picker.launch("image/*") },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text("＋", fontSize = 24.sp, color = InkLight)
                                            Text("加图片", fontSize = 11.sp, color = InkLight)
                                        }
                                    }
                                } else {
                                    PhotoThumb(
                                        model = cell.uri ?: cell.file.orEmpty(),
                                        onClick = { preview = cell.uri ?: cell.file },
                                        onDelete = { photos = photos - cell }
                                    )
                                }
                            }
                        }
                    }

                    // 快捷词
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        NOTE_WORDS.forEach { word ->
                            AssistChip(
                                onClick = {
                                    val current = text.trim()
                                    if (!current.contains(word)) {
                                        text = if (current.isEmpty()) word else "$current，$word"
                                    }
                                },
                                label = { Text(word, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Text(
                        text = "贴一张截图或照片，回看时更容易想起当时在做什么。图片会随备份一起带走。",
                        color = Color(0xFFA08B70),
                        fontFamily = JournalFont,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val existingFiles = initialPhotos.map { it.file }.toSet()
                        val keptFiles = photos.mapNotNull { it.file }.toSet()
                        scope.launch {
                            onSave(
                                text.trim(),
                                mood,
                                photos.mapNotNull { it.uri },
                                (existingFiles - keptFiles).toList()
                            )
                        }
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("保存这一页")
                }
                OutlinedButton(onClick = onDismiss) {
                    Text(if (fresh) "先不写" else "取消")
                }
            }
        }
    }

    preview?.let { model ->
        PhotoViewer(
            model = model,
            onDismiss = { preview = null }
        )
    }
}

/** 草稿里的图：可能是相册 URI（刚选的），也可能是本地文件名（已保存的）。 */
@Composable
private fun PhotoThumb(
    model: Any,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    var bitmap by remember(model) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(model) {
        bitmap = when (model) {
            is Uri -> PhotoStore.decodeUri(context, model)
            is String -> withContext(Dispatchers.IO) { PhotoStore.decodeFile(context, model) }
            else -> null
        }
    }
    Box(
        Modifier
            .size(78.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFFEFE9DA))
            .border(1.dp, PaperBorder, RoundedCornerShape(4.dp))
            .clickable { onClick() }
    ) {
        bitmap?.let {
            Image(
                bitmap = it,
                contentDescription = "手账图片",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(2.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(Color(0x99282014))
                .clickable { onDelete() },
            contentAlignment = Alignment.Center
        ) {
            Text("×", color = Color.White, fontSize = 13.sp)
        }
    }
}
