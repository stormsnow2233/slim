package com.storm.shijuan.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import com.storm.shijuan.MainActivity
import com.storm.shijuan.R

/**
 * 系统级听书媒体控制前台服务：
 * - 接入 Android MediaSession + Notification.MediaStyle
 * - 支持锁屏界面、通知栏、蓝牙耳机/线控按键直接暂停/继续/切换上下句
 * - 保活听书后台运行，熄屏不中断
 */
class TtsMediaService : Service() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        mediaSession = MediaSession(this, "ShijuanTtsSession").apply {
            @Suppress("DEPRECATION")
            setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    TtsPlayer.resumeFromMediaSession()
                }

                override fun onPause() {
                    TtsPlayer.pauseFromMediaSession()
                }

                override fun onSkipToPrevious() {
                    TtsPlayer.prevSegment()
                }

                override fun onSkipToNext() {
                    TtsPlayer.nextSegment()
                }

                override fun onStop() {
                    TtsPlayer.stop()
                }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                if (TtsPlayer.isPlaying) TtsPlayer.pauseFromMediaSession()
                else TtsPlayer.resumeFromMediaSession()
                return START_NOT_STICKY
            }
            ACTION_PREV -> {
                TtsPlayer.prevSegment()
                return START_NOT_STICKY
            }
            ACTION_NEXT -> {
                TtsPlayer.nextSegment()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                TtsPlayer.stop()
                return START_NOT_STICKY
            }
        }

        if (!TtsPlayer.isActive) {
            stopSelf()
            return START_NOT_STICKY
        }

        updateSessionAndNotification()
        return START_NOT_STICKY
    }

    private fun updateSessionAndNotification() {
        val session = mediaSession ?: return
        val playing = TtsPlayer.isPlaying
        val title = TtsPlayer.bookTitle.ifBlank { "拾卷听书" }
        val chapter = TtsPlayer.chapterTitle.ifBlank {
            if (TtsPlayer.totalCount > 0) "第 ${TtsPlayer.currentIndex + 1}/${TtsPlayer.totalCount} 句" else "正在准备…"
        }
        val subtitle = TtsPlayer.currentText.ifBlank { chapter }

        val metadata = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, chapter)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "拾卷 漠北引擎")
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
            .build()
        session.setMetadata(metadata)

        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_STOP
        val pbState = PlaybackState.Builder()
            .setActions(actions)
            .setState(
                if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                TtsPlayer.currentIndex.toLong(),
                if (playing) TtsPlayer.speed else 0f,
            )
            .build()
        session.setPlaybackState(pbState)
        session.isActive = TtsPlayer.isActive

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val prevIntent = actionPendingIntent(ACTION_PREV, 1)
        val toggleIntent = actionPendingIntent(ACTION_TOGGLE, 2)
        val nextIntent = actionPendingIntent(ACTION_NEXT, 3)
        val stopIntent = actionPendingIntent(ACTION_STOP, 4)

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setSubText(chapter)
            .setContentIntent(contentIntent)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_previous),
                    "上一句",
                    prevIntent,
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(
                        this,
                        if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                    ),
                    if (playing) "暂停" else "播放",
                    toggleIntent,
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_next),
                    "下一句",
                    nextIntent,
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "关闭",
                    stopIntent,
                ).build()
            )
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )

        val notification = builder.build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun actionPendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, TtsMediaService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "听书播放控制",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "锁屏与通知栏听书控制卡片"
                    setSound(null, null)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    override fun onDestroy() {
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "shijuan_tts_media"
        private const val NOTIF_ID = 4102
        const val ACTION_SYNC = "com.storm.shijuan.tts.SYNC"
        const val ACTION_TOGGLE = "com.storm.shijuan.tts.TOGGLE"
        const val ACTION_PREV = "com.storm.shijuan.tts.PREV"
        const val ACTION_NEXT = "com.storm.shijuan.tts.NEXT"
        const val ACTION_STOP = "com.storm.shijuan.tts.STOP"

        fun sync(context: Context?) {
            val ctx = context?.applicationContext ?: return
            if (!TtsPlayer.isActive) return
            val intent = Intent(ctx, TtsMediaService::class.java).setAction(ACTION_SYNC)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(intent)
                } else {
                    ctx.startService(intent)
                }
            }
        }

        fun stopService(context: Context?) {
            val ctx = context?.applicationContext ?: return
            runCatching {
                ctx.stopService(Intent(ctx, TtsMediaService::class.java))
            }
        }
    }
}
