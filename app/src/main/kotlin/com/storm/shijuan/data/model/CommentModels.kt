package com.storm.shijuan.data.model

/**
 * 统一的小说评论模型（书评、章节评论与楼中楼回复共用）。
 */
data class BookComment(
    val id: String,
    val user: String,
    val avatar: String = "",
    val content: String,
    val timeMs: Long = 0L,
    val floor: String = "",
    val title: String = "",
    val quote: String = "",
    val likes: Int = 0,
    val replyCount: Int = 0,
    val isAuthor: Boolean = false,
    val images: List<String> = emptyList(),
    val replies: List<BookComment> = emptyList(),
)

/**
 * 单页评论结果。
 */
data class CommentPage(
    val comments: List<BookComment>,
    val totalCount: Int = 0,
    val nextCursor: String = "",
    val hasMore: Boolean = false,
    val notice: String = "",
)
