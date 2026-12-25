package com.storm.shijuan.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 导出书籍元信息快照 */
data class BookExportMeta(
    val bookUrl: String,
    val title: String,
    val author: String = "",
    val sourceName: String = "",
    val cover: String = "",
)

/**
 * 阅读笔记导出与 Obsidian Markdown 合并引擎：
 * - 单书 / 批量 Markdown（YAML Frontmatter + Callout + [[人物]] 双链 + #标签 + 托管区块边界）
 * - 托管区块安全合并（仅更新 SLIM 托管区与统计 Frontmatter，完整保留用户在 Obsidian 手写的内容）
 * - 交互式单文件离线 HTML（含章节导航、关键词/人物/标签/颜色筛选、亮暗切换、@media print 打印优化）
 * - 批量 Obsidian Vault ZIP 打包
 */
object NotesExporter {

    const val MANAGED_START = "<!-- SLIM:NOTES:START -->"
    const val MANAGED_END = "<!-- SLIM:NOTES:END -->"

    private val MANAGED_FM_KEYS = setOf(
        "title",
        "author",
        "source",
        "book_id",
        "highlights_count",
        "annotations_count",
        "characters",
        "tags",
        "updated",
        "synced_by",
    )

    private fun formatTime(ms: Long): String {
        val ts = if (ms > 0L) ms else System.currentTimeMillis()
        return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ts))
    }

    /** 清洗书名与作者为安全文件名：书名 - 作者.md */
    fun sanitizeBookFileName(title: String, author: String = "", extension: String = "md"): String {
        val cleanTitle = cleanPathSegment(title).ifBlank { "未命名书籍" }
        val cleanAuthor = cleanPathSegment(author)
        val base = if (cleanAuthor.isNotBlank()) "$cleanTitle - $cleanAuthor" else cleanTitle
        val clipped = base.take(110).trim().trimEnd('.')
        val safeBase = clipped.ifBlank { "未命名书籍" }
        return "$safeBase.$extension"
    }

    fun cleanPathSegment(raw: String): String = raw
        .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim('.')

    /** 从现有 Markdown 的 YAML Frontmatter 中提取 book_id */
    fun extractBookIdFromFrontmatter(markdown: String): String? {
        val normalized = markdown.replace("\r\n", "\n")
        if (!normalized.startsWith("---\n")) return null
        val endIdx = normalized.indexOf("\n---", startIndex = 4)
        if (endIdx < 0) return null
        val fm = normalized.substring(4, endIdx)
        for (line in fm.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("book_id:")) {
                val raw = trimmed.removePrefix("book_id:").trim()
                    .removeSurrounding("\"")
                    .removeSurrounding("'")
                    .trim()
                if (raw.isNotBlank()) return raw
            }
        }
        return null
    }

    /** 生成托管区块内的章节与批注 Markdown 内容 */
    fun renderManagedBody(notes: List<BookNoteEntry>): String {
        val sorted = NoteQueryEngine.sortForBook(notes)
        val sb = StringBuilder()
        sb.appendLine(MANAGED_START)
        if (sorted.isEmpty()) {
            sb.appendLine()
            sb.appendLine("_暂无划线与批注_")
            sb.appendLine()
            sb.append(MANAGED_END)
            return sb.toString()
        }

        val byChapter = LinkedHashMap<Int, MutableList<BookNoteEntry>>()
        for (n in sorted) {
            byChapter.getOrPut(n.chapterIndex) { ArrayList() }.add(n)
        }

        for ((chIdx, list) in byChapter) {
            val chTitle = list.firstNotNullOfOrNull { it.chapterTitle.takeIf(String::isNotBlank) }
                ?: "第 ${chIdx + 1} 章"
            sb.appendLine()
            sb.appendLine("## $chTitle")
            for (n in list) {
                sb.appendLine()
                sb.appendLine("> [!quote]")
                val quoteLines = n.quote.replace("\r\n", "\n").split("\n")
                for (ql in quoteLines) {
                    sb.appendLine("> $ql")
                }
                if (n.annotation.isNotBlank()) {
                    sb.appendLine()
                    sb.appendLine(n.annotation.trim())
                }
                val tokenParts = ArrayList<String>()
                for (tag in n.generalTags) {
                    tokenParts.add("#${toObsidianTag(tag)}")
                }
                for (chName in n.characterNames) {
                    tokenParts.add("[[${chName}]]")
                    tokenParts.add("#${toObsidianTag(NoteTags.CHARACTER_PREFIX + chName)}")
                }
                if (tokenParts.isNotEmpty()) {
                    sb.appendLine()
                    sb.appendLine(tokenParts.joinToString(" "))
                }
                sb.appendLine()
                sb.appendLine("<sub>${n.color.label} · ${formatTime(n.updatedAt)}</sub>")
            }
        }
        sb.appendLine()
        sb.append(MANAGED_END)
        return sb.toString()
    }

    private fun toObsidianTag(tag: String): String =
        tag.trim().removePrefix("#").replace(Regex("\\s+"), "_")

    private fun yamlQuote(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", " ")
            .replace("\n", " ")
        return "\"$escaped\""
    }

    private fun buildManagedFrontmatterLines(
        meta: BookExportMeta,
        notes: List<BookNoteEntry>,
        nowMs: Long,
    ): List<String> {
        val bookId = NoteQueryEngine.computeBookId(meta.bookUrl)
        val characters = notes.flatMap { it.characterNames }.distinct()
        val allTags = LinkedHashSet<String>().apply {
            add("SLIM")
            notes.forEach { n ->
                n.tags.forEach { t -> add(toObsidianTag(t)) }
            }
        }
        val lines = ArrayList<String>()
        lines.add("title: ${yamlQuote(meta.title.ifBlank { "未命名书籍" })}")
        if (meta.author.isNotBlank()) {
            lines.add("author: ${yamlQuote(meta.author)}")
        }
        if (meta.sourceName.isNotBlank()) {
            lines.add("source: ${yamlQuote(meta.sourceName)}")
        }
        lines.add("book_id: ${yamlQuote(bookId)}")
        lines.add("highlights_count: ${notes.size}")
        lines.add("annotations_count: ${notes.count { it.hasAnnotation }}")
        if (characters.isNotEmpty()) {
            lines.add("characters:")
            for (c in characters) {
                lines.add("  - ${yamlQuote("[[$c]]")}")
            }
        }
        lines.add("tags:")
        for (t in allTags) {
            lines.add("  - $t")
        }
        lines.add("updated: ${yamlQuote(formatTime(nowMs))}")
        lines.add("synced_by: SLIM")
        return lines
    }

    /**
     * 渲染单本书完整 Markdown，或安全合并进已有 Obsidian Markdown 文件：
     * - 保留用户在 Frontmatter 中自定义的非托管属性
     * - 仅替换 <!-- SLIM:NOTES:START --> ... <!-- SLIM:NOTES:END --> 区块
     * - 完整保留用户在托管区之外手写的任何内容
     * - 若笔记被删空，仅清空托管区内容，不破坏外部手写区
     */
    fun mergeIntoExistingObsidianMarkdown(
        existingContent: String?,
        meta: BookExportMeta,
        notes: List<BookNoteEntry>,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val managedFm = buildManagedFrontmatterLines(meta, notes, nowMs)
        val managedBody = renderManagedBody(notes)

        if (existingContent.isNullOrBlank()) {
            val sb = StringBuilder()
            sb.appendLine("---")
            managedFm.forEach { sb.appendLine(it) }
            sb.appendLine("---")
            sb.appendLine()
            sb.appendLine("# ${meta.title.ifBlank { "未命名书籍" }}")
            sb.appendLine()
            sb.appendLine(managedBody)
            return sb.toString()
        }

        val normalized = existingContent.replace("\r\n", "\n")
        val customFmLines = ArrayList<String>()
        val bodyPart: String

        if (normalized.startsWith("---\n")) {
            val closeIdx = normalized.indexOf("\n---", startIndex = 4)
            if (closeIdx >= 0) {
                val fmRaw = normalized.substring(4, closeIdx)
                var afterClose = closeIdx + 4
                if (afterClose < normalized.length && normalized[afterClose] == '\n') {
                    afterClose++
                }
                bodyPart = normalized.substring(afterClose)

                // 提取用户自定义 Frontmatter 字段（忽略 SLIM 托管字段）
                var skippingManagedBlock = false
                for (line in fmRaw.split("\n")) {
                    val isTopKey = line.isNotEmpty() && !line[0].isWhitespace() && line.contains(':')
                    if (isTopKey) {
                        val key = line.substringBefore(':').trim()
                        skippingManagedBlock = key in MANAGED_FM_KEYS
                        if (!skippingManagedBlock) {
                            customFmLines.add(line)
                        }
                    } else if (!skippingManagedBlock) {
                        customFmLines.add(line)
                    }
                }
            } else {
                bodyPart = normalized
            }
        } else {
            bodyPart = normalized
        }

        // 在正文部分定位托管区起止边界
        val startIdx = bodyPart.indexOf(MANAGED_START)
        val endIdx = if (startIdx >= 0) bodyPart.indexOf(MANAGED_END, startIndex = startIdx + MANAGED_START.length) else -1
        val mergedBody = if (startIdx >= 0 && endIdx > startIdx) {
            val prefix = bodyPart.substring(0, startIdx)
            val suffix = bodyPart.substring(endIdx + MANAGED_END.length)
            prefix + managedBody + suffix
        } else {
            val trimmedEnd = bodyPart.trimEnd()
            if (trimmedEnd.isEmpty()) {
                "\n$managedBody\n"
            } else {
                "$trimmedEnd\n\n$managedBody\n"
            }
        }

        val sb = StringBuilder()
        sb.appendLine("---")
        managedFm.forEach { sb.appendLine(it) }
        customFmLines.forEach { sb.appendLine(it) }
        sb.appendLine("---")
        sb.append(mergedBody)
        if (!sb.endsWith("\n")) sb.append('\n')
        return sb.toString()
    }

    fun renderBookMarkdown(
        meta: BookExportMeta,
        notes: List<BookNoteEntry>,
        nowMs: Long = System.currentTimeMillis(),
    ): String = mergeIntoExistingObsidianMarkdown(
        existingContent = null,
        meta = meta,
        notes = notes,
        nowMs = nowMs,
    )

    /** 打包多本书籍为 Obsidian 规范 ZIP（解压至 Vault 即可直接使用） */
    fun buildObsidianZipBytes(
        books: List<Pair<BookExportMeta, List<BookNoteEntry>>>,
        subDir: String = "SLIM",
        nowMs: Long = System.currentTimeMillis(),
    ): ByteArray {
        val cleanSub = subDir.split('/', '\\')
            .map { cleanPathSegment(it) }
            .filter { it.isNotBlank() }
            .joinToString("/")
        val prefix = if (cleanSub.isNotBlank()) "$cleanSub/" else ""
        val usedNames = HashSet<String>()
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((meta, notes) in books) {
                var fileName = sanitizeBookFileName(meta.title, meta.author, "md")
                if (!usedNames.add(fileName.lowercase(Locale.ROOT))) {
                    val shortId = NoteQueryEngine.computeBookId(meta.bookUrl).removePrefix("slim-").take(6)
                    fileName = fileName.removeSuffix(".md") + " ($shortId).md"
                    usedNames.add(fileName.lowercase(Locale.ROOT))
                }
                val md = renderBookMarkdown(meta, notes, nowMs)
                zos.putNextEntry(ZipEntry("$prefix$fileName"))
                zos.write(md.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    /** 导出单本书交互式自包含 HTML（离线可搜/可筛/亮暗切换 + @media print 打印优化） */
    fun renderBookHtml(
        meta: BookExportMeta,
        notes: List<BookNoteEntry>,
        nowMs: Long = System.currentTimeMillis(),
    ): String = renderInteractiveHtml(
        pageTitle = "${meta.title.ifBlank { "阅读笔记" }} · 拾卷书摘",
        subtitle = listOfNotNull(
            meta.author.takeIf { it.isNotBlank() },
            meta.sourceName.takeIf { it.isNotBlank() },
            "导出于 ${formatTime(nowMs)}",
        ).joinToString(" · "),
        books = listOf(meta to NoteQueryEngine.sortForBook(notes)),
    )

    /** 导出全库多本书交互式自包含 HTML */
    fun renderLibraryHtml(
        books: List<Pair<BookExportMeta, List<BookNoteEntry>>>,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val totalNotes = books.sumOf { it.second.size }
        return renderInteractiveHtml(
            pageTitle = "拾卷阅读笔记合集",
            subtitle = "共 ${books.size} 本书 · $totalNotes 条划线与批注 · 导出于 ${formatTime(nowMs)}",
            books = books.map { (m, list) -> m to NoteQueryEngine.sortForBook(list) },
        )
    }

    private fun renderInteractiveHtml(
        pageTitle: String,
        subtitle: String,
        books: List<Pair<BookExportMeta, List<BookNoteEntry>>>,
    ): String {
        val allNotes = books.flatMap { it.second }
        val allCharacters = allNotes.flatMap { it.characterNames }.distinct()
        val allGeneralTags = allNotes.flatMap { it.generalTags }.distinct()
        val totalNotes = allNotes.size
        val totalAnnotations = allNotes.count { it.hasAnnotation }
        val multiBook = books.size > 1

        val tocHtml = StringBuilder()
        val contentHtml = StringBuilder()

        books.forEachIndexed { bIdx, (meta, list) ->
            val bookAnchor = "book-$bIdx"
            if (multiBook) {
                tocHtml.append(
                    """<a class="toc-book" href="#$bookAnchor">${escapeHtml(meta.title.ifBlank { "未命名书籍" })} <span class="toc-count">${list.size}</span></a>"""
                )
                contentHtml.append(
                    """<section class="book-section" id="$bookAnchor"><h2 class="book-heading">${escapeHtml(meta.title.ifBlank { "未命名书籍" })}${
                        if (meta.author.isNotBlank()) """<span class="book-author">${escapeHtml(meta.author)}</span>""" else ""
                    }</h2>"""
                )
            }

            val byChapter = LinkedHashMap<Int, MutableList<BookNoteEntry>>()
            for (n in list) byChapter.getOrPut(n.chapterIndex) { ArrayList() }.add(n)

            for ((chIdx, chNotes) in byChapter) {
                val chTitle = chNotes.firstNotNullOfOrNull { it.chapterTitle.takeIf(String::isNotBlank) }
                    ?: "第 ${chIdx + 1} 章"
                val chAnchor = "b${bIdx}-ch-$chIdx"
                tocHtml.append(
                    """<a class="toc-item${if (multiBook) " toc-sub" else ""}" href="#$chAnchor">${escapeHtml(chTitle)} <span class="toc-count">${chNotes.size}</span></a>"""
                )
                contentHtml.append("""<div class="chapter-group" id="$chAnchor" data-chapter="${escapeAttr(chTitle)}">""")
                contentHtml.append("""<h3 class="chapter-title">${escapeHtml(chTitle)}</h3>""")
                for (n in chNotes) {
                    val charsAttr = n.characterNames.joinToString("|")
                    val tagsAttr = n.generalTags.joinToString("|")
                    val searchBlob = listOf(
                        meta.title,
                        meta.author,
                        chTitle,
                        n.quote,
                        n.annotation,
                        n.tags.joinToString(" "),
                    ).joinToString(" ").lowercase(Locale.ROOT)
                    contentHtml.append(
                        """<article class="note-card color-${n.color.id}" data-color="${n.color.id}" data-annotated="${if (n.hasAnnotation) "1" else "0"}" data-chars="${escapeAttr(charsAttr)}" data-tags="${escapeAttr(tagsAttr)}" data-search="${escapeAttr(searchBlob)}">"""
                    )
                    contentHtml.append("""<blockquote class="note-quote">${escapeHtml(n.quote).replace("\n", "<br>")}</blockquote>""")
                    if (n.hasAnnotation) {
                        contentHtml.append("""<div class="note-annotation"><span class="anno-badge">批注</span><p>${escapeHtml(n.annotation).replace("\n", "<br>")}</p></div>""")
                    }
                    contentHtml.append("""<div class="note-footer"><div class="note-chips">""")
                    for (c in n.characterNames) {
                        contentHtml.append("""<span class="chip chip-char">人物 / ${escapeHtml(c)}</span>""")
                    }
                    for (t in n.generalTags) {
                        contentHtml.append("""<span class="chip chip-tag">#${escapeHtml(t)}</span>""")
                    }
                    contentHtml.append("""</div><span class="note-meta">${escapeHtml(n.color.label)} · ${escapeHtml(formatTime(n.updatedAt))}</span></div>""")
                    contentHtml.append("</article>")
                }
                contentHtml.append("</div>")
            }

            if (multiBook) {
                contentHtml.append("</section>")
            }
        }

        val charPills = allCharacters.joinToString("") { c ->
            """<button class="pill" data-filter-char="${escapeAttr(c)}">人物/${escapeHtml(c)}</button>"""
        }
        val tagPills = allGeneralTags.joinToString("") { t ->
            """<button class="pill" data-filter-tag="${escapeAttr(t)}">#${escapeHtml(t)}</button>"""
        }
        val colorPills = NoteHighlightColor.entries.joinToString("") { c ->
            """<button class="color-dot dot-${c.id}" data-filter-color="${c.id}" title="${escapeAttr(c.label)}" aria-label="${escapeAttr(c.label)}"></button>"""
        }

        return """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>${escapeHtml(pageTitle)}</title>
<style>
:root {
  --bg: #f6f4ef;
  --surface: #ffffff;
  --surface-2: #f1eee7;
  --text: #1f1c18;
  --muted: #6c6459;
  --border: #e4ddd2;
  --primary: #4f6ef7;
  --amber: #d98a1a; --amber-bg: rgba(232,168,56,.14);
  --blue: #3b82f6; --blue-bg: rgba(79,142,247,.13);
  --green: #16a34a; --green-bg: rgba(52,168,83,.13);
  --pink: #e11d48; --pink-bg: rgba(232,93,117,.13);
  --purple: #9333ea; --purple-bg: rgba(155,110,243,.13);
}
[data-theme="dark"] {
  --bg: #111318;
  --surface: #1a1d26;
  --surface-2: #222633;
  --text: #ece7de;
  --muted: #9aa2b6;
  --border: #2c3142;
  --primary: #7c9bff;
}
* { box-sizing: border-box; }
html { scroll-behavior: smooth; }
body {
  margin: 0;
  font-family: -apple-system, BlinkMacSystemFont, "PingFang SC", "Noto Sans CJK SC", "Microsoft YaHei", sans-serif;
  background: var(--bg);
  color: var(--text);
  line-height: 1.7;
}
.layout { display: flex; min-height: 100vh; }
.sidebar {
  width: 272px; flex-shrink: 0;
  background: var(--surface);
  border-right: 1px solid var(--border);
  padding: 20px 16px;
  position: sticky; top: 0; height: 100vh; overflow-y: auto;
}
.brand { font-size: 13px; font-weight: 700; letter-spacing: .08em; color: var(--primary); margin-bottom: 6px; }
.sidebar h1 { font-size: 18px; margin: 0 0 6px; line-height: 1.35; }
.sidebar-sub { font-size: 12px; color: var(--muted); margin: 0 0 14px; }
.stats-row { display: flex; gap: 8px; margin-bottom: 16px; }
.stat-box { flex: 1; background: var(--surface-2); border-radius: 10px; padding: 8px 10px; }
.stat-num { font-size: 18px; font-weight: 700; }
.stat-label { font-size: 11px; color: var(--muted); }
.toc-title { font-size: 12px; font-weight: 600; color: var(--muted); margin: 12px 0 8px; text-transform: uppercase; }
.toc-list { display: flex; flex-direction: column; gap: 3px; }
.toc-book, .toc-item {
  display: flex; justify-content: space-between; align-items: center; gap: 8px;
  text-decoration: none; color: var(--text);
  font-size: 13px; padding: 6px 10px; border-radius: 8px;
}
.toc-book { font-weight: 600; margin-top: 6px; background: var(--surface-2); }
.toc-sub { padding-left: 18px; font-size: 12.5px; color: var(--muted); }
.toc-item:hover, .toc-book:hover { background: var(--surface-2); color: var(--primary); }
.toc-count { font-size: 11px; color: var(--muted); flex-shrink: 0; }
.main { flex: 1; max-width: 880px; margin: 0 auto; padding: 24px 28px 64px; width: 100%; }
.toolbar {
  position: sticky; top: 0; z-index: 20;
  background: var(--bg);
  padding: 10px 0 14px;
  border-bottom: 1px solid var(--border);
  margin-bottom: 20px;
}
.search-row { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
.search-input {
  flex: 1; min-width: 200px;
  padding: 10px 14px; border-radius: 12px;
  border: 1px solid var(--border); background: var(--surface); color: var(--text);
  font-size: 14px; outline: none;
}
.search-input:focus { border-color: var(--primary); }
.btn {
  border: 1px solid var(--border); background: var(--surface); color: var(--text);
  padding: 8px 12px; border-radius: 10px; font-size: 13px; cursor: pointer;
}
.btn:hover { border-color: var(--primary); color: var(--primary); }
.btn.active { background: var(--primary); color: #fff; border-color: var(--primary); }
.filter-bar { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 10px; align-items: center; }
.pill {
  border: 1px solid var(--border); background: var(--surface); color: var(--muted);
  padding: 4px 10px; border-radius: 999px; font-size: 12px; cursor: pointer;
}
.pill.active { background: var(--primary); color: #fff; border-color: var(--primary); }
.color-dot {
  width: 22px; height: 22px; border-radius: 50%; border: 2px solid transparent; cursor: pointer;
}
.color-dot.active { border-color: var(--text); transform: scale(1.12); }
.dot-amber { background: var(--amber); }
.dot-blue { background: var(--blue); }
.dot-green { background: var(--green); }
.dot-pink { background: var(--pink); }
.dot-purple { background: var(--purple); }
.result-hint { font-size: 12px; color: var(--muted); margin-left: auto; }
.book-heading { font-size: 22px; margin: 28px 0 8px; display: flex; align-items: baseline; gap: 10px; }
.book-author { font-size: 14px; font-weight: 400; color: var(--muted); }
.chapter-group { margin-bottom: 24px; }
.chapter-title { font-size: 16px; color: var(--muted); margin: 18px 0 12px; padding-bottom: 6px; border-bottom: 1px dashed var(--border); }
.note-card {
  background: var(--surface); border: 1px solid var(--border);
  border-left: 4px solid var(--amber);
  border-radius: 14px; padding: 16px 18px; margin-bottom: 14px;
  break-inside: avoid;
}
.color-amber { border-left-color: var(--amber); }
.color-blue { border-left-color: var(--blue); }
.color-green { border-left-color: var(--green); }
.color-pink { border-left-color: var(--pink); }
.color-purple { border-left-color: var(--purple); }
.note-quote {
  margin: 0; padding: 10px 14px; border-radius: 10px;
  background: var(--amber-bg); font-size: 15.5px; font-family: Georgia, "Noto Serif CJK SC", "Songti SC", serif;
}
.color-blue .note-quote { background: var(--blue-bg); }
.color-green .note-quote { background: var(--green-bg); }
.color-pink .note-quote { background: var(--pink-bg); }
.color-purple .note-quote { background: var(--purple-bg); }
.note-annotation {
  margin-top: 12px; padding: 10px 12px; border-radius: 10px;
  background: var(--surface-2); font-size: 14.5px;
}
.note-annotation p { margin: 4px 0 0; }
.anno-badge {
  display: inline-block; font-size: 11px; font-weight: 600;
  color: var(--primary); letter-spacing: .04em;
}
.note-footer {
  margin-top: 12px; display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 8px;
}
.note-chips { display: flex; flex-wrap: wrap; gap: 6px; }
.chip { font-size: 12px; padding: 2px 9px; border-radius: 999px; background: var(--surface-2); color: var(--text); }
.chip-char { color: var(--primary); font-weight: 500; }
.note-meta { font-size: 12px; color: var(--muted); }
.hidden { display: none !important; }
.empty-msg { text-align: center; padding: 48px 16px; color: var(--muted); }
@media (max-width: 820px) {
  .layout { flex-direction: column; }
  .sidebar { width: 100%; height: auto; position: static; border-right: none; border-bottom: 1px solid var(--border); }
  .main { padding: 16px 14px 48px; }
}
@media print {
  :root, [data-theme="dark"] {
    --bg: #ffffff; --surface: #ffffff; --surface-2: #f5f5f5; --text: #111111; --muted: #555555; --border: #dddddd;
  }
  .sidebar, .toolbar { display: none !important; }
  .main { max-width: 100%; padding: 0; }
  .note-card { box-shadow: none; border-color: #dddddd; }
  .print-header { display: block !important; margin-bottom: 20px; border-bottom: 2px solid #222; padding-bottom: 10px; }
}
.print-header { display: none; }
</style>
</head>
<body>
<div class="layout">
  <aside class="sidebar">
    <div class="brand">SLIM · 拾卷笔记</div>
    <h1>${escapeHtml(pageTitle)}</h1>
    <p class="sidebar-sub">${escapeHtml(subtitle)}</p>
    <div class="stats-row">
      <div class="stat-box"><div class="stat-num">$totalNotes</div><div class="stat-label">划线</div></div>
      <div class="stat-box"><div class="stat-num">$totalAnnotations</div><div class="stat-label">批注</div></div>
      <div class="stat-box"><div class="stat-num">${allCharacters.size}</div><div class="stat-label">人物</div></div>
    </div>
    <div class="toc-title">章节目录</div>
    <nav class="toc-list">$tocHtml</nav>
  </aside>
  <main class="main">
    <header class="print-header">
      <h1>${escapeHtml(pageTitle)}</h1>
      <p>${escapeHtml(subtitle)}</p>
    </header>
    <div class="toolbar">
      <div class="search-row">
        <input id="searchInput" class="search-input" type="search" placeholder="搜索原文、批注、人物、章节或标签…">
        <button id="annotatedBtn" class="btn">仅看批注</button>
        <button id="themeBtn" class="btn">切换明暗</button>
        <button id="printBtn" class="btn">打印 / PDF</button>
      </div>
      <div class="filter-bar">
        $colorPills
        $charPills
        $tagPills
        <span id="resultHint" class="result-hint">显示 $totalNotes / $totalNotes 条</span>
      </div>
    </div>
    <div id="notesContainer">$contentHtml</div>
    <div id="emptyState" class="empty-msg hidden">没有匹配的划线或批注</div>
  </main>
</div>
<script>
(function() {
  const root = document.documentElement;
  if (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) {
    root.setAttribute('data-theme', 'dark');
  }
  let state = { q: '', annotated: false, char: '', tag: '', color: '' };
  const cards = Array.from(document.querySelectorAll('.note-card'));
  const groups = Array.from(document.querySelectorAll('.chapter-group'));
  const sections = Array.from(document.querySelectorAll('.book-section'));
  const hint = document.getElementById('resultHint');
  const emptyEl = document.getElementById('emptyState');

  function applyFilters() {
    let shown = 0;
    const kw = state.q.trim().toLowerCase();
    cards.forEach(c => {
      const okQ = !kw || (c.dataset.search || '').includes(kw);
      const okA = !state.annotated || c.dataset.annotated === '1';
      const okC = !state.color || c.dataset.color === state.color;
      const chars = (c.dataset.chars || '').split('|').filter(Boolean);
      const tags = (c.dataset.tags || '').split('|').filter(Boolean);
      const okCh = !state.char || chars.includes(state.char);
      const okT = !state.tag || tags.includes(state.tag);
      const vis = okQ && okA && okC && okCh && okT;
      c.classList.toggle('hidden', !vis);
      if (vis) shown++;
    });
    groups.forEach(g => {
      const hasVisible = g.querySelector('.note-card:not(.hidden)') !== null;
      g.classList.toggle('hidden', !hasVisible);
    });
    sections.forEach(s => {
      const hasVisible = s.querySelector('.note-card:not(.hidden)') !== null;
      s.classList.toggle('hidden', !hasVisible);
    });
    hint.textContent = '显示 ' + shown + ' / ' + cards.length + ' 条';
    emptyEl.classList.toggle('hidden', shown > 0 || cards.length === 0);
  }

  document.getElementById('searchInput').addEventListener('input', e => {
    state.q = e.target.value || '';
    applyFilters();
  });
  const annoBtn = document.getElementById('annotatedBtn');
  annoBtn.addEventListener('click', () => {
    state.annotated = !state.annotated;
    annoBtn.classList.toggle('active', state.annotated);
    applyFilters();
  });
  document.getElementById('themeBtn').addEventListener('click', () => {
    root.setAttribute('data-theme', root.getAttribute('data-theme') === 'dark' ? 'light' : 'dark');
  });
  document.getElementById('printBtn').addEventListener('click', () => window.print());

  document.querySelectorAll('[data-filter-char]').forEach(btn => {
    btn.addEventListener('click', () => {
      const v = btn.getAttribute('data-filter-char');
      state.char = state.char === v ? '' : v;
      document.querySelectorAll('[data-filter-char]').forEach(b => b.classList.toggle('active', b.getAttribute('data-filter-char') === state.char));
      applyFilters();
    });
  });
  document.querySelectorAll('[data-filter-tag]').forEach(btn => {
    btn.addEventListener('click', () => {
      const v = btn.getAttribute('data-filter-tag');
      state.tag = state.tag === v ? '' : v;
      document.querySelectorAll('[data-filter-tag]').forEach(b => b.classList.toggle('active', b.getAttribute('data-filter-tag') === state.tag));
      applyFilters();
    });
  });
  document.querySelectorAll('[data-filter-color]').forEach(btn => {
    btn.addEventListener('click', () => {
      const v = btn.getAttribute('data-filter-color');
      state.color = state.color === v ? '' : v;
      document.querySelectorAll('[data-filter-color]').forEach(b => b.classList.toggle('active', b.getAttribute('data-filter-color') === state.color));
      applyFilters();
    });
  });
})();
</script>
</body>
</html>
"""
    }

    private fun escapeHtml(raw: String): String = buildString(raw.length + 16) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private fun escapeAttr(raw: String): String = escapeHtml(raw)

    /** 写入缓存目录并通过系统分享面板发出（支持 .md / .html / .zip） */
    fun shareBytes(ctx: Context, fileName: String, mimeType: String, bytes: ByteArray): Result<Unit> = runCatching {
        val dir = File(ctx.cacheDir, "notes_export").apply { mkdirs() }
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(10)?.forEach { it.delete() }
        val file = File(dir, fileName)
        file.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "分享 $fileName").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(chooser)
    }

    /** 写入用户通过 SAF CreateDocument 选定的输出文件 */
    fun writeBytesToUri(ctx: Context, uri: Uri, bytes: ByteArray): Result<Unit> = runCatching {
        ctx.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: error("无法打开输出文件")
    }
}
