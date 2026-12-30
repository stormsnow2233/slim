package com.storm.shijuan.data.source

import android.content.Context
import androidx.compose.runtime.Composable
import coil.request.ImageRequest
import com.storm.shijuan.data.model.Book
import com.storm.shijuan.data.model.Chapter
import com.storm.shijuan.data.model.CommentPage
import com.storm.shijuan.data.model.Content
import com.storm.shijuan.data.model.Toc
import com.storm.shijuan.data.source.comic.Comic
import com.storm.shijuan.data.source.comic.ComicSource
import com.storm.shijuan.data.source.novel.Source
import com.storm.shijuan.data.source.novel.SourceResult
import com.storm.shijuan.data.storage.Store
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 书源受限章节异常基类（需订阅 / 字体加密等），便于阅读器与缓存器统一识别并触发自动换源。
 */
open class SourcePaywallException(
    val kind: Kind,
    message: String,
) : IllegalStateException(message) {
    enum class Kind {
        SUBSCRIPTION,
        FONT_ENCRYPTED,
    }
}

/**
 * 整本直下通道的实时下载进度。
 */
data class DirectDownloadProgress(
    val bookKey: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
)

/**
 * 私有书源详情补全结果；[terminal] 为 true 时直接返回，不再走通用 HTML 解析。
 */
data class CustomDetailResult(
    val book: Book,
    val terminal: Boolean,
)

/**
 * 可选扩展源包接口。
 * 公开仓库仅保留抽象与通用「阅读 3.0」JSON 书源引擎；若本地构建时挂载了私有源包模块，
 * [SourcePackBridge] 会自动发现并加载其实现。
 */
interface SourcePackProvider {
    val isInstalled: Boolean get() = false

    fun init(ctx: Context, store: Store) {}

    fun builtinNovelSources(): List<Source> = emptyList()
    fun defaultEnabledNovelSourceIds(): Set<String> = emptySet()
    fun defaultDisabledNovelSourceIds(): Set<String> = emptySet()
    fun shouldAutoSwitchOnError(sourceId: String): Boolean = false

    val directDownloadProgress: StateFlow<DirectDownloadProgress?>
        get() = MutableStateFlow(null)

    fun directDownloadBookKey(sourceId: String, bookUrl: String): String? = null
    fun directTxtDownloadUrl(book: Book): String? = null

    fun searchTimeoutMs(src: Source): Long? = null
    fun needsExtendedSearchWait(active: List<Source>): Boolean = false
    fun tryDirectSearch(src: Source, key: String, store: Store?, deadlineMs: Long, tag: Any?): SourceResult? = null
    fun isEmptySearchResponse(src: Source, code: Int, body: String): Boolean = false
    fun tryLocalFallbackSearch(src: Source, key: String): List<Book> = emptyList()
    fun fallbackCover(src: Source, bookUrl: String): String = ""

    fun tryCustomDetail(src: Source, book: Book, store: Store?): CustomDetailResult? = null
    fun tryCustomToc(src: Source, book: Book, store: Store?): Result<Toc>? = null
    fun tryFallbackToc(src: Source, book: Book): Result<Toc>? = null
    fun tryCustomChapter(src: Source, chapter: Chapter, store: Store?, tag: Any?, timeoutMs: Long): Result<Content>? = null
    fun tryFallbackChapter(src: Source, chapter: Chapter): Result<Content>? = null
    fun tryCustomChapterFromHtml(src: Source, chapter: Chapter, html: String): Result<Content>? = null

    fun builtinComicSources(): List<ComicSource> = emptyList()
    fun extraComicSource(id: String): ComicSource? = null
    fun configureImageRequest(builder: ImageRequest.Builder, url: String) {}
    fun downloadAndPostProcessComicPage(
        url: String,
        file: java.io.File,
        headers: Map<String, String>,
        referer: String,
        isImageFile: (java.io.File) -> Boolean,
    ): Long? = null
    val hasExtraComicSection: Boolean get() = false

    @Composable
    fun ExtraComicSection(
        store: Store,
        onOpenComic: (Comic) -> Unit,
        onOpenDrawer: () -> Unit,
        offline: Boolean,
    ) {}

    fun supportsBookComments(sourceId: String): Boolean = false
    fun supportsChapterComments(sourceId: String): Boolean = false
    fun supportsReplies(sourceId: String): Boolean = false

    fun fetchBookComments(
        book: Book,
        cursor: String,
        count: Int,
        forceRefresh: Boolean,
        store: Store?,
        tag: Any?,
    ): CommentPage = error("该书源暂不支持书评：${book.sourceId}")

    fun fetchChapterComments(
        book: Book,
        chapter: Chapter,
        cursor: String,
        count: Int,
        forceRefresh: Boolean,
        store: Store?,
        tag: Any?,
    ): CommentPage = error("该书源暂不支持章节评论：${book.sourceId}")

    fun fetchReplies(
        book: Book,
        commentId: String,
        cursor: String,
        count: Int,
        forceRefresh: Boolean,
        tag: Any?,
    ): CommentPage = error("该书源暂不支持楼中楼回复：${book.sourceId}")
}

private object EmptySourcePackProvider : SourcePackProvider

/**
 * 扩展源包加载桥接器：
 * 运行时反射探测私有实现 `com.storm.shijuan.privatepack.PrivateSourcePackImpl`，
 * 未挂载私有源包时静默退回 [EmptySourcePackProvider]，确保公开库可零依赖独立编译运行。
 */
object SourcePackBridge {
    private const val PRIVATE_IMPL_CLASS = "com.storm.shijuan.privatepack.PrivateSourcePackImpl"

    val provider: SourcePackProvider by lazy {
        runCatching {
            val cls = Class.forName(PRIVATE_IMPL_CLASS)
            val instanceField = runCatching { cls.getField("INSTANCE") }.getOrNull()
            val instance = instanceField?.get(null) ?: cls.getDeclaredConstructor().newInstance()
            instance as SourcePackProvider
        }.getOrDefault(EmptySourcePackProvider)
    }

    val isInstalled: Boolean get() = provider.isInstalled
    val hasExtraComicSection: Boolean get() = provider.hasExtraComicSection
    val directDownloadProgress: StateFlow<DirectDownloadProgress?> get() = provider.directDownloadProgress

    fun init(ctx: Context, store: Store) = provider.init(ctx, store)
    fun builtinNovelSources(): List<Source> = provider.builtinNovelSources()
    fun defaultEnabledNovelSourceIds(): Set<String> = provider.defaultEnabledNovelSourceIds()
    fun defaultDisabledNovelSourceIds(): Set<String> = provider.defaultDisabledNovelSourceIds()
    fun shouldAutoSwitchOnError(sourceId: String): Boolean = provider.shouldAutoSwitchOnError(sourceId)
    fun directDownloadBookKey(sourceId: String, bookUrl: String): String? =
        provider.directDownloadBookKey(sourceId, bookUrl)
    fun directTxtDownloadUrl(book: Book): String? = provider.directTxtDownloadUrl(book)

    fun searchTimeoutMs(src: Source): Long? = provider.searchTimeoutMs(src)
    fun needsExtendedSearchWait(active: List<Source>): Boolean = provider.needsExtendedSearchWait(active)
    fun tryDirectSearch(src: Source, key: String, store: Store?, deadlineMs: Long, tag: Any?): SourceResult? =
        provider.tryDirectSearch(src, key, store, deadlineMs, tag)
    fun isEmptySearchResponse(src: Source, code: Int, body: String): Boolean =
        provider.isEmptySearchResponse(src, code, body)
    fun tryLocalFallbackSearch(src: Source, key: String): List<Book> =
        provider.tryLocalFallbackSearch(src, key)
    fun fallbackCover(src: Source, bookUrl: String): String = provider.fallbackCover(src, bookUrl)

    fun tryCustomDetail(src: Source, book: Book, store: Store?): CustomDetailResult? =
        provider.tryCustomDetail(src, book, store)
    fun tryCustomToc(src: Source, book: Book, store: Store?): Result<Toc>? =
        provider.tryCustomToc(src, book, store)
    fun tryFallbackToc(src: Source, book: Book): Result<Toc>? =
        provider.tryFallbackToc(src, book)
    fun tryCustomChapter(src: Source, chapter: Chapter, store: Store?, tag: Any?, timeoutMs: Long): Result<Content>? =
        provider.tryCustomChapter(src, chapter, store, tag, timeoutMs)
    fun tryFallbackChapter(src: Source, chapter: Chapter): Result<Content>? =
        provider.tryFallbackChapter(src, chapter)
    fun tryCustomChapterFromHtml(src: Source, chapter: Chapter, html: String): Result<Content>? =
        provider.tryCustomChapterFromHtml(src, chapter, html)

    fun builtinComicSources(): List<ComicSource> = provider.builtinComicSources()
    fun extraComicSource(id: String): ComicSource? = provider.extraComicSource(id)
    fun configureImageRequest(builder: ImageRequest.Builder, url: String) =
        provider.configureImageRequest(builder, url)
    fun downloadAndPostProcessComicPage(
        url: String,
        file: java.io.File,
        headers: Map<String, String>,
        referer: String,
        isImageFile: (java.io.File) -> Boolean,
    ): Long? = provider.downloadAndPostProcessComicPage(url, file, headers, referer, isImageFile)

    @Composable
    fun ExtraComicSection(
        store: Store,
        onOpenComic: (Comic) -> Unit,
        onOpenDrawer: () -> Unit,
        offline: Boolean,
    ) = provider.ExtraComicSection(store, onOpenComic, onOpenDrawer, offline)

    fun supportsBookComments(sourceId: String): Boolean = provider.supportsBookComments(sourceId)
    fun supportsChapterComments(sourceId: String): Boolean = provider.supportsChapterComments(sourceId)
    fun supportsReplies(sourceId: String): Boolean = provider.supportsReplies(sourceId)

    fun fetchBookComments(
        book: Book,
        cursor: String,
        count: Int,
        forceRefresh: Boolean,
        store: Store?,
        tag: Any?,
    ): CommentPage = provider.fetchBookComments(book, cursor, count, forceRefresh, store, tag)

    fun fetchChapterComments(
        book: Book,
        chapter: Chapter,
        cursor: String,
        count: Int,
        forceRefresh: Boolean,
        store: Store?,
        tag: Any?,
    ): CommentPage = provider.fetchChapterComments(book, chapter, cursor, count, forceRefresh, store, tag)

    fun fetchReplies(
        book: Book,
        commentId: String,
        cursor: String,
        count: Int,
        forceRefresh: Boolean,
        tag: Any?,
    ): CommentPage = provider.fetchReplies(book, commentId, cursor, count, forceRefresh, tag)
}
