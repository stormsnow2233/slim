package com.storm.shijuan.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.data.BookNoteEntry
import com.storm.shijuan.data.NoteHighlightColor
import com.storm.shijuan.data.NoteTags

/**
 * 句子批注与标签编辑底部弹窗（兼容 Material 3 / MiuiX / Prism / E-ink 4 套主题）：
 * - 原文摘录预览（带语义色竖条）
 * - 5 种预设语义色快速切换
 * - 多行批注输入框
 * - 本书人物分类（人物/xxx，按书隔离，支持快捷点选与新增）
 * - 全局普通标签（金句/伏笔/世界观/名场面/吐槽 + 自定义新增）
 * - 底部支持删除、生成书摘卡片（自动附带当前批注）、保存
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoteEditorSheet(
    quote: String,
    chapterTitle: String,
    existingNote: BookNoteEntry?,
    initialColor: NoteHighlightColor = existingNote?.color ?: NoteHighlightColor.AMBER,
    bookCharacters: List<String>,
    availableGeneralTags: List<String>,
    onAddCustomGeneralTag: (String) -> Unit,
    onSave: (annotation: String, color: NoteHighlightColor, tags: List<String>) -> Unit,
    onDelete: (() -> Unit)? = null,
    onOpenQuoteCard: ((quote: String, annotation: String) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    val isEink = LocalEinkMode.current

    var annotation by remember(existingNote?.id, quote) { mutableStateOf(existingNote?.annotation.orEmpty()) }
    var selectedColor by remember(existingNote?.id, initialColor) { mutableStateOf(existingNote?.color ?: initialColor) }
    var selectedCharacters by remember(existingNote?.id, quote) {
        mutableStateOf(existingNote?.characterNames?.toSet().orEmpty())
    }
    var selectedGeneralTags by remember(existingNote?.id, quote) {
        mutableStateOf(existingNote?.generalTags?.toSet().orEmpty())
    }
    var newCharacterInput by remember { mutableStateOf("") }
    var newTagInput by remember { mutableStateOf("") }

    val allBookCharacters = remember(bookCharacters, selectedCharacters) {
        (bookCharacters + selectedCharacters).distinct()
    }
    val allGeneralTags = remember(availableGeneralTags, selectedGeneralTags) {
        (availableGeneralTags + selectedGeneralTags).distinct()
    }

    fun submitCharacterInput() {
        val clean = NoteTags.characterNameOf(NoteTags.makeCharacterTag(newCharacterInput))
        if (!clean.isNullOrBlank()) {
            selectedCharacters = selectedCharacters + clean
            newCharacterInput = ""
        }
    }

    fun submitGeneralTagInput() {
        val norm = NoteTags.normalize(newTagInput)
        if (norm.isNotBlank() && !NoteTags.isCharacterTag(norm)) {
            onAddCustomGeneralTag(norm)
            selectedGeneralTags = selectedGeneralTags + norm
            newTagInput = ""
        }
    }

    val cardShape = if (isPrism) prismShape(16.dp) else RoundedCornerShape(14.dp)
    val accentColor = if (isEink) MaterialTheme.colorScheme.onSurface else Color(selectedColor.accentArgb)

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        contentScroll = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(if (isPrism) 0.96f else 0.88f),
        ) {
            // 顶部栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.EditNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (existingNote != null) "编辑划线与批注" else "添加句子批注",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    if (chapterTitle.isNotBlank()) {
                        Text(
                            text = chapterTitle,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, "关闭")
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(
                        rememberScrollState(),
                        enabled = LocalFlClashSheetScrollEnabled.current,
                    )
                    .padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 1. 原文摘录预览
                Surface(
                    shape = cardShape,
                    color = if (isEink) {
                        MaterialTheme.colorScheme.surface
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)
                    },
                    border = if (isEink) BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface) else null,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .padding(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp))
                                .background(accentColor),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = quote.trim(),
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 22.sp,
                            maxLines = 5,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                // 2. 5 种划线颜色
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "划线颜色",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NoteHighlightColor.entries.forEach { c ->
                            val isSelected = selectedColor == c
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable { selectedColor = c },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(Color(c.accentArgb))
                                        .border(
                                            width = if (isSelected) 2.5.dp else 1.dp,
                                            color = if (isSelected) MaterialTheme.colorScheme.onSurface
                                            else Color.Transparent,
                                            shape = CircleShape,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = c.label,
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = c.label,
                                    fontSize = 11.sp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }

                // 3. 批注输入
                OutlinedTextField(
                    value = annotation,
                    onValueChange = { annotation = it },
                    label = { Text("写下你的想法与批注（留空则保存为纯划线）", fontSize = 12.sp) },
                    minLines = 3,
                    maxLines = 6,
                    shape = cardShape,
                    modifier = Modifier.fillMaxWidth(),
                )

                // 4. 关联人物（本书作用域：人物/xxx）
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Person,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "人物分类（按本书归属，同步 Obsidian 自动建 [[双链]]）",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = newCharacterInput,
                            onValueChange = { newCharacterInput = it },
                            placeholder = { Text("输入人物名，如 萧炎", fontSize = 13.sp) },
                            singleLine = true,
                            shape = cardShape,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submitCharacterInput() }),
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalIconButton(
                            onClick = { submitCharacterInput() },
                            enabled = newCharacterInput.isNotBlank(),
                            shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Rounded.Add, "添加人物")
                        }
                    }
                    if (allBookCharacters.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            allBookCharacters.forEach { chName ->
                                val selected = chName in selectedCharacters
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        selectedCharacters = if (selected) {
                                            selectedCharacters - chName
                                        } else {
                                            selectedCharacters + chName
                                        }
                                    },
                                    label = { Text("人物/$chName", fontSize = 12.sp) },
                                    shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(10.dp),
                                )
                            }
                        }
                    }
                }

                // 5. 普通标签（全局复用）
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Label,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "分类标签（跨书通用）",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        allGeneralTags.forEach { tag ->
                            val selected = tag in selectedGeneralTags
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    selectedGeneralTags = if (selected) {
                                        selectedGeneralTags - tag
                                    } else {
                                        selectedGeneralTags + tag
                                    }
                                },
                                label = { Text("#$tag", fontSize = 12.sp) },
                                shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(10.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = newTagInput,
                            onValueChange = { newTagInput = it },
                            placeholder = { Text("自定义新标签", fontSize = 13.sp) },
                            singleLine = true,
                            shape = cardShape,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submitGeneralTagInput() }),
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalIconButton(
                            onClick = { submitGeneralTagInput() },
                            enabled = newTagInput.isNotBlank(),
                            shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Rounded.Add, "添加标签")
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
            }

            // 底部按钮栏
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (existingNote != null && onDelete != null) {
                    IconButton(onClick = onDelete) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = "删除划线",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (onOpenQuoteCard != null) {
                    OutlinedButton(
                        onClick = { onOpenQuoteCard(quote, annotation.trim()) },
                        shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("卡片", fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = {
                        // 若输入框里还有未点加号的文本，保存时一并纳入
                        val extraChar = NoteTags.characterNameOf(NoteTags.makeCharacterTag(newCharacterInput))
                        val extraTag = NoteTags.normalize(newTagInput)
                            .takeIf { it.isNotBlank() && !NoteTags.isCharacterTag(it) }
                        if (extraTag != null) onAddCustomGeneralTag(extraTag)
                        val finalChars = if (!extraChar.isNullOrBlank()) selectedCharacters + extraChar else selectedCharacters
                        val finalGeneral = if (extraTag != null) selectedGeneralTags + extraTag else selectedGeneralTags
                        val combinedTags = NoteTags.normalizeList(
                            finalGeneral.toList() + finalChars.map { NoteTags.makeCharacterTag(it) }
                        )
                        onSave(annotation.trim(), selectedColor, combinedTags)
                    },
                    shape = if (isPrism) prismShape(12.dp) else RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Rounded.Check, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("保存笔记")
                }
            }
        }
    }
}

/**
 * 阅读器内点击已有划线弹出的轻量操作浮条：
 * - 展示已有批注与标签预览
 * - 一键切换 5 种颜色
 * - 编辑批注 / 生成书摘卡片 / 复制 / 删除
 */
@Composable
fun HighlightQuickPopover(
    note: BookNoteEntry?,
    modifier: Modifier = Modifier,
    onChangeColor: (BookNoteEntry, NoteHighlightColor) -> Unit,
    onEdit: (BookNoteEntry) -> Unit,
    onShareCard: (BookNoteEntry) -> Unit,
    onCopy: (BookNoteEntry) -> Unit,
    onDelete: (BookNoteEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current
    val isEink = LocalEinkMode.current
    val shape = if (isPrism) prismShape(20.dp) else RoundedCornerShape(18.dp)

    Box(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 22.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = note != null,
            enter = if (isEink) fadeIn() else fadeIn() + scaleIn(initialScale = 0.94f),
            exit = if (isEink) fadeOut() else fadeOut() + scaleOut(targetScale = 0.94f),
        ) {
            val current = note ?: return@AnimatedVisibility
            Surface(
                shape = shape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = if (isEink) 0.dp else 6.dp,
                shadowElevation = if (isEink) 0.dp else 10.dp,
                border = BorderStroke(
                    width = if (isEink) 1.2.dp else 0.8.dp,
                    color = if (isEink) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // 批注预览 / 原文摘录摘要
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 3.dp)
                                .width(4.dp)
                                .height(36.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(
                                    if (isEink) MaterialTheme.colorScheme.onSurface
                                    else Color(current.color.accentArgb)
                                ),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            if (current.hasAnnotation) {
                                Text(
                                    text = current.annotation,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "原文：${current.quote}",
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                Text(
                                    text = current.quote,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (current.tags.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    current.characterNames.forEach { ch ->
                                        TinyTag("人物/$ch", MaterialTheme.colorScheme.primary)
                                    }
                                    current.generalTags.forEach { t ->
                                        TinyTag("#$t", MaterialTheme.colorScheme.secondary)
                                    }
                                }
                            }
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Icons.Rounded.Close, "关闭", Modifier.size(18.dp))
                        }
                    }

                    // 5 色快速切换行
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            NoteHighlightColor.entries.forEach { c ->
                                val selected = current.color == c
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(Color(c.accentArgb))
                                        .border(
                                            width = if (selected) 2.dp else 0.dp,
                                            color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                            shape = CircleShape,
                                        )
                                        .clickable { onChangeColor(current, c) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (selected) {
                                        Icon(Icons.Rounded.Check, c.label, tint = Color.White, modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                        }
                        TextButton(
                            onClick = { onEdit(current) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Rounded.EditNote, null, Modifier.size(17.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (current.hasAnnotation) "编辑批注" else "写批注", fontSize = 13.sp)
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                    // 快捷操作栏
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        TextButton(onClick = { onShareCard(current) }) {
                            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("书摘卡片", fontSize = 12.5.sp)
                        }
                        TextButton(onClick = { onCopy(current) }) {
                            Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("复制", fontSize = 12.5.sp)
                        }
                        TextButton(
                            onClick = { onDelete(current) },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("删除", fontSize = 12.5.sp)
                        }
                    }
                }
            }
        }
    }
}
