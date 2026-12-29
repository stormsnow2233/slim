package com.storm.shijuan.data

import com.storm.shijuan.data.network.Net
import com.storm.shijuan.data.source.novel.CommentRepo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class CommentRepoTest {

    private fun shanghaiMs(pattern: String, value: String): Long {
        val sdf = SimpleDateFormat(pattern, Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
            isLenient = false
        }
        return requireNotNull(sdf.parse(value)).time
    }

    @Test
    fun sourceCapabilityFlagsAndDirectHost() {
        for (id in listOf("fanqie", "qqreading", "esjzone", "lnovel", "sfacg", "wenku8")) {
            assertTrue("Expected book comments support for $id", CommentRepo.supportsBookComments(id))
        }
        assertFalse(CommentRepo.supportsBookComments("local"))

        assertTrue(CommentRepo.supportsChapterComments("fanqie"))
        assertTrue(CommentRepo.supportsChapterComments("esjzone"))
        assertFalse(CommentRepo.supportsChapterComments("qqreading"))
        assertFalse(CommentRepo.supportsChapterComments("lnovel"))
        assertFalse(CommentRepo.supportsChapterComments("sfacg"))
        assertFalse(CommentRepo.supportsChapterComments("wenku8"))

        assertTrue(CommentRepo.supportsReplies("fanqie"))
        assertTrue(CommentRepo.supportsReplies("qqreading"))
        assertTrue(CommentRepo.supportsReplies("sfacg"))
        assertTrue(CommentRepo.supportsReplies("wenku8"))
        assertFalse(CommentRepo.supportsReplies("esjzone"))
        assertFalse(CommentRepo.supportsReplies("lnovel"))

        assertTrue(Net.isDomesticDirectHost("api5-normal-sinfonlineb.fqnovel.com"))
    }

    @Test
    fun parseFanqieCommentPageUsesNextOffsetAndParsesPreviewReplies() {
        val json = JSONObject(
            """
            {
              "comment_cnt": 446144,
              "has_more": true,
              "next_offset": 50,
              "comment": [
                {
                  "comment_id": "7669423995826684734",
                  "text": "作者写得真好看！",
                  "create_timestamp": 1785678735,
                  "digg_count": 5592,
                  "reply_count": 153,
                  "user_info": {
                    "user_name": "就你一只猫",
                    "user_avatar": "https://p3-reading-sign.fqnovelpic.com/avatar.heic",
                    "is_author": true
                  },
                  "detail_reply_list": [
                    {
                      "reply_id": "7669423995826689999",
                      "text": "同感，一口气追完",
                      "create_timestamp": 1785684087,
                      "digg_count": 12,
                      "reply_cnt": 0,
                      "user_info": {
                        "user_name": "路过书友",
                        "user_avatar": "https://p3-reading-sign.fqnovelpic.com/r1.heic",
                        "is_author": false
                      }
                    }
                  ]
                },
                {
                  "comment_id": "7669423995826684735",
                  "text": "第二条书评",
                  "create_timestamp": 1785678800,
                  "digg_count": 3,
                  "reply_count": 0,
                  "user_info": {
                    "user_name": "书荒救星",
                    "user_avatar": "",
                    "is_author": false
                  }
                }
              ]
            }
            """.trimIndent(),
        )

        val page = CommentRepo.parseFanqieCommentPage(json)
        assertEquals(2, page.comments.size)
        assertEquals(446144, page.totalCount)
        assertTrue(page.hasMore)
        // Must use next_offset (50), NEVER comments.size (2)
        assertEquals("50", page.nextCursor)

        val first = page.comments[0]
        assertEquals("7669423995826684734", first.id)
        assertEquals("就你一只猫", first.user)
        assertEquals("https://p3-reading-sign.fqnovelpic.com/avatar.heic", first.avatar)
        assertEquals("作者写得真好看！", first.content)
        assertEquals(1785678735_000L, first.timeMs)
        assertEquals(5592, first.likes)
        assertEquals(153, first.replyCount)
        assertTrue(first.isAuthor)
        assertEquals(1, first.replies.size)
        assertEquals("7669423995826689999", first.replies[0].id)
        assertEquals("路过书友", first.replies[0].user)
        assertEquals("同感，一口气追完", first.replies[0].content)
        assertEquals(1785684087_000L, first.replies[0].timeMs)
        assertEquals(12, first.replies[0].likes)
    }

    @Test
    fun parseFanqieReplyPageReadsUppercaseCommon() {
        val json = JSONObject(
            """
            {
              "comment_list_info": {
                "cursor": "10",
                "has_more": true,
                "total": 153
              },
              "reply_list": [
                {
                  "reply_id": "9001",
                  "Common": {
                    "content": { "text": "我哪个都这么牛。" },
                    "create_timestamp": 1785684087,
                    "user_info": {
                      "base_info": {
                        "user_name": "小心冀冀的松前绪花",
                        "user_avatar": "https://example.com/a.jpg",
                        "is_author": false
                      }
                    }
                  },
                  "stat": {
                    "digg_count": 5,
                    "reply_count": 2
                  }
                }
              ]
            }
            """.trimIndent(),
        )

        val page = CommentRepo.parseFanqieReplyPage(json)
        assertEquals(1, page.comments.size)
        assertEquals(153, page.totalCount)
        assertTrue(page.hasMore)
        assertEquals("10", page.nextCursor)

        val reply = page.comments[0]
        assertEquals("9001", reply.id)
        assertEquals("小心冀冀的松前绪花", reply.user)
        assertEquals("https://example.com/a.jpg", reply.avatar)
        assertEquals("我哪个都这么牛。", reply.content)
        assertEquals(1785684087_000L, reply.timeMs)
        assertEquals(5, reply.likes)
        assertEquals(2, reply.replyCount)
    }

    @Test
    fun parseQqCommentAndReplyPagesCleanHtmlAndReplyUserPrefix() {
        val listRaw = """
            {
              "code": 0,
              "data": {
                "bid": 695233,
                "commentCount": 5500,
                "cursor": "1774464366000",
                "comments": [
                  {
                    "commentId": "a00000002urR1xhiLC000259",
                    "user": {
                      "uid": 855130049836,
                      "icon": "http://shp.qpic.cn/qqreader_f/7/123/84",
                      "nickname": "涵汐空梦",
                      "isAuthor": 1
                    },
                    "createTime": 1798355210000,
                    "title": "写个书评&amp;推荐",
                    "content": "第一行<br/>第二行<br>第三行 &lt;三体&gt;",
                    "agreeCount": 12,
                    "replyCount": 4
                  }
                ]
              }
            }
        """.trimIndent()

        val page = CommentRepo.parseQqCommentPage(listRaw)
        assertEquals(5500, page.totalCount)
        assertTrue(page.hasMore)
        assertEquals("1774464366000", page.nextCursor)
        assertEquals(1, page.comments.size)
        val c = page.comments[0]
        assertEquals("a00000002urR1xhiLC000259", c.id)
        assertEquals("涵汐空梦", c.user)
        assertTrue(c.isAuthor)
        assertEquals("写个书评&推荐", c.title)
        assertEquals("第一行\n第二行\n第三行 <三体>", c.content)
        assertEquals(1798355210000L, c.timeMs)
        assertEquals(12, c.likes)
        assertEquals(4, c.replyCount)

        val detailRaw = """
            {
              "code": 0,
              "data": {
                "comment": { "replyCount": 56 },
                "cursor": "5",
                "replies": [
                  {
                    "replyId": "r1",
                    "user": { "uid": 100, "icon": "", "nickname": "甲", "isAuthor": 0 },
                    "content": "对，三体很有名的",
                    "createTime": 1498003313254,
                    "agreeCount": 2,
                    "replyCount": 0,
                    "replyUser": { "uid": -1, "nickname": "" },
                    "reply": null
                  },
                  {
                    "replyId": "r2",
                    "user": { "uid": 200, "icon": "", "nickname": "乙", "isAuthor": 0 },
                    "content": "同意楼上<br/>补充一点",
                    "createTime": 1498003315000,
                    "agreeCount": 1,
                    "replyCount": 0,
                    "replyUser": { "uid": 100, "nickname": "甲" },
                    "reply": { "content": "原回复内容" }
                  }
                ]
              }
            }
        """.trimIndent()

        val replyPage = CommentRepo.parseQqReplyPage(detailRaw)
        assertEquals(56, replyPage.totalCount)
        assertTrue(replyPage.hasMore)
        assertEquals("5", replyPage.nextCursor)
        assertEquals(2, replyPage.comments.size)
        assertEquals("对，三体很有名的", replyPage.comments[0].content)
        assertEquals("回复 @甲：同意楼上\n补充一点", replyPage.comments[1].content)
        assertEquals("原回复内容", replyPage.comments[1].quote)
    }

    @Test
    fun parseEsjCommentsAndNormalizeUrl() {
        assertEquals(
            "https://www.esjzone.cc/detail/1660702902.html",
            CommentRepo.normalizeEsjUrl("https://esjzone.cc/detail/1660702902.html"),
        )
        assertEquals(
            "https://esj-proxy.us.ci/forum/123/456.html?a=1",
            CommentRepo.normalizeEsjUrl(
                "https://esjzone.cc/forum/123/456.html?a=1",
                proxyBase = "https://esj-proxy.us.ci/",
            ),
        )

        val html = """
            <html><body>
              <section class="padding-top-1x comments-section comments-page-1" id="comments">
                <div class="comment" id="comment-128604">
                  <div class="comment-author-ava">
                    <div class="lazyload-author-ava" data-src="https://img.esjzone.cc/ava1.jpg"></div>
                  </div>
                  <div class="comment-body">
                    <div class="comment-header">
                      <div class="column"><span class="comment-title"><a href="/my/profile?uid=1">譯者A</a></span></div>
                      <div class="column text-right">
                        <span class="comment-meta m-r-10 comment-floor">#1</span>
                        <span class="comment-meta">2020-06-15 03:56</span>
                      </div>
                    </div>
                    <p class="comment-text">感謝翻譯！<br/>期待下一章</p>
                  </div>
                </div>
              </section>
              <section class="padding-top-1x comments-section comments-page-2" style="display:none;">
                <div class="comment" id="comment-128675">
                  <div class="comment-author-ava">
                    <div class="lazyload-author-ava" data-src="https://img.esjzone.cc/ava2.jpg"></div>
                  </div>
                  <div class="comment-body">
                    <div class="comment-header">
                      <div class="column"><span class="comment-title">讀者B</span></div>
                      <div class="column text-right">
                        <span class="comment-meta m-r-10 comment-floor">#2</span>
                        <span class="comment-meta">2020-06-16 12:30</span>
                      </div>
                    </div>
                    <blockquote><p>感謝翻譯！</p></blockquote>
                    <p class="comment-text">同期待！</p>
                  </div>
                </div>
              </section>
            </body></html>
        """.trimIndent()

        val page = CommentRepo.parseEsjComments(html)
        assertEquals(2, page.comments.size)
        assertEquals(2, page.totalCount)
        assertFalse(page.hasMore)

        val first = page.comments[0]
        assertEquals("comment-128604", first.id)
        assertEquals("譯者A", first.user)
        assertEquals("https://img.esjzone.cc/ava1.jpg", first.avatar)
        assertEquals("#1", first.floor)
        assertEquals(shanghaiMs("yyyy-MM-dd HH:mm", "2020-06-15 03:56"), first.timeMs)
        assertEquals("感謝翻譯！\n期待下一章", first.content)
        assertEquals("", first.quote)

        val second = page.comments[1]
        assertEquals("comment-128675", second.id)
        assertEquals("#2", second.floor)
        assertEquals("感謝翻譯！", second.quote)
        assertEquals("同期待！", second.content)
    }

    @Test
    fun parseLnovelCommentsWithAvatarResolutionAndNestedReplies() {
        val html = """
            <html><body>
              <div class="row g-3 mb-2">
                <div class="col-auto"><p>无关布局块</p></div>
              </div>
              <div class="row g-3 mb-2">
                <div class="col-auto">
                  <div class="overflow-hidden bg-body-tertiary rounded-circle">
                    <img alt="輕小說迷" class="w-100 h-100" src="/uploads/auth/user/avatar/42.png" loading="lazy" />
                  </div>
                </div>
                <div class="col">
                  <div class="row mb-1 small">
                    <div class="col">輕小說迷</div>
                    <div class="col text-body-secondary text-end">2026年03月10日</div>
                  </div>
                  <div class="border-bottom">
                    <p class="mb-2">這本第一卷就超神！</p>
                  </div>
                  <div class="bg-body-tertiary rounded-3 mb-1">
                    <div class="row g-2 px-2 my-1 small">
                      <div class="col-auto">路人甲</div>
                      <div class="col"><p class="mb-2">第二卷更精彩</p></div>
                    </div>
                  </div>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val page = CommentRepo.parseLnovelComments(html, baseUrl = "https://lnovel.tw")
        assertEquals(1, page.comments.size)
        assertFalse(page.hasMore)

        val c = page.comments[0]
        assertEquals("輕小說迷", c.user)
        assertEquals("https://lnovel.tw/uploads/auth/user/avatar/42.png", c.avatar)
        assertEquals("這本第一卷就超神！", c.content)
        assertEquals(shanghaiMs("yyyy年MM月dd日", "2026年03月10日"), c.timeMs)
        assertEquals(1, c.replyCount)
        assertEquals(1, c.replies.size)
        assertEquals("路人甲", c.replies[0].user)
        assertEquals("第二卷更精彩", c.replies[0].content)
    }

    @Test
    fun parseSfacgFiltersMaintenanceNoticeAndParsesRealCommentsAndReplies() {
        val maintenanceRaw = """
            {
              "status": 200,
              "ShortCommentNum": 36058,
              "Cmts": [
                {
                  "CommentID": 0,
                  "Avatar": "https://rss.sfacg.com/web/account/images/avatars/admin.jpg",
                  "Title": "公告",
                  "DisplayName": "SF轻小说",
                  "Content": "评论系统维护中,请耐心等待哦",
                  "CreateTime": "2026/12/28 23:58:48",
                  "ReplyNum": 0,
                  "UsefulNum": 0
                }
              ]
            }
        """.trimIndent()

        val noticePage = CommentRepo.parseSfacgCommentPage(maintenanceRaw, page = 0, pageSize = 20)
        assertTrue(noticePage.comments.isEmpty())
        assertFalse(noticePage.hasMore)
        assertEquals(CommentRepo.SFACG_MAINTENANCE_NOTICE, noticePage.notice)
        assertEquals(36058, noticePage.totalCount)

        val realRaw = """
            {
              "status": 200,
              "NovelName": "捡个魔王当女仆",
              "Cmts": [
                {
                  "CommentID": 99999,
                  "Avatar": "",
                  "Title": "公告",
                  "DisplayName": "SF轻小说",
                  "Content": "占位公告",
                  "CreateTime": "2026-12-28 00:00:00",
                  "ReplyNum": 0,
                  "UsefulNum": 0
                },
                {
                  "CommentID": 12345,
                  "Avatar": "https://rss.sfacg.com/ava.jpg",
                  "Title": "书评标题",
                  "DisplayName": "菠萝包读者",
                  "Content": "正文内容<br/>很好看",
                  "CreateTime": "2020-06-15 03:56:00",
                  "ReplyNum": 3,
                  "UsefulNum": 12
                }
              ]
            }
        """.trimIndent()

        val realPage = CommentRepo.parseSfacgCommentPage(realRaw, page = 0, pageSize = 20)
        assertEquals(1, realPage.comments.size)
        assertEquals("", realPage.notice)
        val c = realPage.comments[0]
        assertEquals("12345", c.id)
        assertEquals("菠萝包读者", c.user)
        assertEquals("书评标题", c.title)
        assertEquals("正文内容\n很好看", c.content)
        assertEquals(shanghaiMs("yyyy-MM-dd HH:mm:ss", "2020-06-15 03:56:00"), c.timeMs)
        assertEquals(12, c.likes)
        assertEquals(3, c.replyCount)

        val replyRaw = """
            {
              "status": 200,
              "Replys": [
                {
                  "CommentID": 555,
                  "DisplayName": "回复者",
                  "Content": "确实不错",
                  "CreateTime": "2020/06/16 09:10:11",
                  "UsefulNum": 4
                }
              ]
            }
        """.trimIndent()

        val replyPage = CommentRepo.parseSfacgReplyPage(replyRaw, page = 0, pageSize = 1)
        assertEquals(1, replyPage.comments.size)
        assertTrue(replyPage.hasMore)
        assertEquals("1", replyPage.nextCursor)
        assertEquals("555", replyPage.comments[0].id)
        assertEquals("回复者", replyPage.comments[0].user)
        assertEquals("确实不错", replyPage.comments[0].content)
        assertEquals(shanghaiMs("yyyy/MM/dd HH:mm:ss", "2020/06/16 09:10:11"), replyPage.comments[0].timeMs)
    }

    @Test
    fun cleanCommentHtmlAndParseCommentTimeMsFormats() {
        assertEquals(
            "第一段\n第二段\n第三段 & 符号",
            CommentRepo.cleanCommentHtml("<p>第一段</p><p>第二段<BR />第三段 &amp; 符号</p>"),
        )
        assertEquals(
            shanghaiMs("yyyy-MM-dd HH:mm:ss", "2020-06-15 03:56:00"),
            CommentRepo.parseCommentTimeMs("2020-06-15 03:56:00"),
        )
        assertEquals(
            shanghaiMs("yyyy-MM-dd HH:mm", "2020-06-15 03:56"),
            CommentRepo.parseCommentTimeMs("2020-06-15 03:56"),
        )
        assertEquals(
            shanghaiMs("yyyy年MM月dd日", "2026年03月10日"),
            CommentRepo.parseCommentTimeMs("2026年03月10日"),
        )
        assertEquals(0L, CommentRepo.parseCommentTimeMs("invalid-date"))
    }

    @Test
    fun parseWenku8BookCommentPageFiltersPinnedAndHandlesPaginationAndEmpty() {
        val html = """
            <html><body>
            <table class="grid">
              <tr><th>主题</th><th>回复/查看</th><th>发表人</th><th>发表时间</th></tr>
              <tr>
                <td class="odd"><a href="https://www.wenku8.net/modules/article/reviewshow.php?rid=100001">[顶]小说资源交流专贴</a></td>
                <td align="center" class="even">99/9999</td>
                <td align="center" class="odd"><a href="https://www.wenku8.net/userpage.php?uid=10001">管理员</a></td>
                <td align="center" class="even">2022-07-19 10:00:00</td>
              </tr>
              <tr>
                <td class="odd"><a href="https://www.wenku8.net/modules/article/reviewshow.php?rid=231840">沙发</a></td>
                <td align="center" class="even">6/701</td>
                <td align="center" class="odd"><a href="https://www.wenku8.net/userpage.php?uid=843242">天野阳菜</a></td>
                <td align="center" class="even">2021-08-31 14:09:04</td>
              </tr>
            </table>
            <div class="pagelink"><em id="pagestats">1/66</em></div>
            </body></html>
        """.trimIndent()

        val page = CommentRepo.parseWenku8BookCommentPage(html, currentPage = 1)
        assertEquals(1, page.comments.size)
        assertTrue(page.hasMore)
        assertEquals("2", page.nextCursor)
        assertEquals(0, page.totalCount)

        val first = page.comments[0]
        assertEquals("231840", first.id)
        assertEquals("沙发", first.title)
        assertEquals("", first.content)
        assertEquals(6, first.replyCount)
        assertEquals("天野阳菜", first.user)
        assertEquals("http://avatar.wenku8.com/843/843242.jpg", first.avatar)
        assertEquals(shanghaiMs("yyyy-MM-dd HH:mm:ss", "2021-08-31 14:09:04"), first.timeMs)

        val emptyHtml = """
            <html><body>
            <table class="grid">
              <tr><td colspan="4">暂无书评</td></tr>
            </table>
            <div class="pagelink"><em id="pagestats">1/1</em></div>
            </body></html>
        """.trimIndent()
        val emptyPage = CommentRepo.parseWenku8BookCommentPage(emptyHtml, currentPage = 1)
        assertTrue(emptyPage.comments.isEmpty())
        assertFalse(emptyPage.hasMore)
        assertEquals("", emptyPage.nextCursor)
        assertEquals(0, emptyPage.totalCount)
    }

    @Test
    fun parseWenku8ReplyPageParsesMainPostAndFloors() {
        val html = """
            <html><body>
            <table class="grid">
              <tr>
                <td class="odd"><strong><a href="/userpage.php?uid=843242">liu6102</a></strong></td>
                <td class="even">
                  <div style="float:right">2021-08-07 15:50:00 | <a name="yid836691">1#</a></div>
                  <div style="width:100%;text-align:left;"><strong>主题：沙发</strong><br/>第一行正文<br>&nbsp;第二行正文</div>
                </td>
              </tr>
            </table>
            <table class="grid">
              <tr>
                <td class="odd"><strong><a href="/userpage.php?uid=123456">书友乙</a></strong></td>
                <td class="even">
                  <div style="float:right">2021-08-07 15:52:47 | <a name="yid836692">2#</a></div>
                  <div style="width:100%;text-align:left;">确实好看<br/>支持一下</div>
                </td>
              </tr>
            </table>
            <div class="pagelink"><em id="pagestats">1/2</em></div>
            </body></html>
        """.trimIndent()

        val page = CommentRepo.parseWenku8ReplyPage(html, rid = "231840", currentPage = 1)
        assertEquals(2, page.comments.size)
        assertTrue(page.hasMore)
        assertEquals("2", page.nextCursor)

        val mainPost = page.comments[0]
        assertEquals("yid836691", mainPost.id)
        assertEquals("1#", mainPost.floor)
        assertEquals("沙发", mainPost.title)
        assertEquals("liu6102", mainPost.user)
        assertEquals("http://avatar.wenku8.com/843/843242.jpg", mainPost.avatar)
        assertEquals("第一行正文\n 第二行正文", mainPost.content)
        assertEquals(shanghaiMs("yyyy-MM-dd HH:mm:ss", "2021-08-07 15:50:00"), mainPost.timeMs)

        val reply = page.comments[1]
        assertEquals("yid836692", reply.id)
        assertEquals("2#", reply.floor)
        assertEquals("", reply.title)
        assertEquals("书友乙", reply.user)
        assertEquals("http://avatar.wenku8.com/123/123456.jpg", reply.avatar)
        assertEquals("确实好看\n支持一下", reply.content)
        assertEquals(shanghaiMs("yyyy-MM-dd HH:mm:ss", "2021-08-07 15:52:47"), reply.timeMs)

        assertEquals(1, CommentRepo.extractWenku8Aid("https://www.wenku8.cc/book/1.htm"))
        assertEquals(3000, CommentRepo.extractWenku8Aid("https://www.wenku8.net/novel/3/3000/122348.htm"))
        assertEquals(3000, CommentRepo.extractWenku8Aid("wenku8://3000"))
    }

    @Test
    fun parseFanqieAndQqCommentImagesIncludingImageOnlyComments() {
        val itemJson = JSONObject(
            """
            {
              "comment_cnt": 2,
              "has_more": false,
              "next_offset": 2,
              "comment": [
                {
                  "comment_id": "c_img_1",
                  "text": "",
                  "create_timestamp": 1785678735,
                  "digg_count": 10,
                  "reply_count": 1,
                  "user_info": { "user_name": "斗图选手", "user_avatar": "", "is_author": false },
                  "image_data": [
                    {
                      "expand_web_url": "https://p3-reading-sign.fqnovelpic.com/img1.awebp?x-signature=abc",
                      "dynamic_url": "https://p3-reading-sign.fqnovelpic.com/img1_dyn.awebp"
                    }
                  ],
                  "detail_reply_list": [
                    {
                      "reply_id": "r_img_1",
                      "text": "",
                      "create_timestamp": 1785678800,
                      "digg_count": 2,
                      "image_url": ["https://p3-reading-sign.fqnovelpic.com/preview_r1.awebp"],
                      "user_info": { "user_name": "接图人", "user_avatar": "", "is_author": false }
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )
        val itemPage = CommentRepo.parseFanqieCommentPage(itemJson)
        assertEquals(1, itemPage.comments.size)
        val c1 = itemPage.comments[0]
        assertEquals("", c1.content)
        assertEquals(
            listOf("https://p3-reading-sign.fqnovelpic.com/img1.awebp?x-signature=abc"),
            c1.images,
        )
        assertEquals(1, c1.replies.size)
        assertEquals(
            listOf("https://p3-reading-sign.fqnovelpic.com/preview_r1.awebp"),
            c1.replies[0].images,
        )

        val replyJson = JSONObject(
            """
            {
              "comment_list_info": { "cursor": "", "has_more": false, "total": 1 },
              "reply_list": [
                {
                  "reply_id": "r_floor_1",
                  "Common": {
                    "content": {
                      "text": "",
                      "image_data_list": {
                        "image_data": [
                          {
                            "dynamic_url": "https://p3-reading-sign.fqnovelpic.com/reply_img.awebp?x-signature=xyz"
                          }
                        ]
                      }
                    },
                    "create_timestamp": 1785684087,
                    "user_info": {
                      "base_info": { "user_name": "纯图回复", "user_avatar": "", "is_author": false }
                    }
                  },
                  "stat": { "digg_count": 3, "reply_count": 0 }
                }
              ]
            }
            """.trimIndent(),
        )
        val replyPage = CommentRepo.parseFanqieReplyPage(replyJson)
        assertEquals(1, replyPage.comments.size)
        assertEquals(
            listOf("https://p3-reading-sign.fqnovelpic.com/reply_img.awebp?x-signature=xyz"),
            replyPage.comments[0].images,
        )

        val qqRaw = """
            {
              "code": 0,
              "data": {
                "commentCount": 1,
                "cursor": "",
                "comments": [
                  {
                    "commentId": "qq_img_1",
                    "user": { "nickname": "书友", "icon": "", "isAuthor": 0 },
                    "createTime": 1798355210000,
                    "title": "",
                    "content": "晒书",
                    "images": ["https://example.com/qq1.jpg"],
                    "agreeCount": 1,
                    "replyCount": 0
                  }
                ]
              }
            }
        """.trimIndent()
        val qqPage = CommentRepo.parseQqCommentPage(qqRaw)
        assertEquals(listOf("https://example.com/qq1.jpg"), qqPage.comments[0].images)
    }
}
