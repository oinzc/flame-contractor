package io.github.oinzc.flamecontractor.core.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.ui.shell.MainActivity
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

enum class UrgentCategory {
    AUTH_EXPIRED,
    VERIFICATION_REQUIRED,
    DOM_BROKEN,
    COOLDOWN,
    UNKNOWN_REQUIRES_REVIEW,
    SPARK_DETERIORATING,
    CHAT_NOT_READY,
}

class LocalNotifier(context: Context) {

    private val appContext: Context = context.applicationContext ?: context

    init {
        ensureChannels()
    }

    fun ensureChannels() {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_DAILY_SUMMARY) == null) {
            val dailyChannel = NotificationChannel(
                CHANNEL_DAILY_SUMMARY,
                "每日续火汇总",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "每日自动续火完成后的脱敏状态汇总"
            }
            manager.createNotificationChannel(dailyChannel)
        }
        if (manager.getNotificationChannel(CHANNEL_ALERTS_URGENT) == null) {
            val urgentChannel = NotificationChannel(
                CHANNEL_ALERTS_URGENT,
                "高优异常与待核对告警",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "登录失效、风控验证、页面结构异常、连续失败熔断与未知发送结果待人工核对提醒"
                enableVibration(true)
            }
            manager.createNotificationChannel(urgentChannel)
        }
        if (manager.getNotificationChannel(CHANNEL_FEEDBACK_REPLIES) == null) {
            val feedbackChannel = NotificationChannel(
                CHANNEL_FEEDBACK_REPLIES,
                "反馈回复提醒",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "开发者回复应用内提交的反馈工单时推送本机提醒"
            }
            manager.createNotificationChannel(feedbackChannel)
        }
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_APP_UPDATES, "应用版本更新", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "静默提醒可用的应用版本"
                    setSound(null, null)
                    enableVibration(false)
                },
                NotificationChannel(CHANNEL_APP_UPDATES_URGENT, "重要安全与适配更新", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "当前版本低于最低兼容要求时提醒更新"
                    enableVibration(true)
                },
            ),
        )
    }

    @SuppressLint("MissingPermission")
    fun notifyAppUpdate(versionName: String, versionCode: Long, summary: String, isMandatory: Boolean): Boolean {
        if (!canPostNotifications()) return false
        val channel = if (isMandatory) CHANNEL_APP_UPDATES_URGENT else CHANNEL_APP_UPDATES
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return false
        if (manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return false

        val id = if (isMandatory) NOTIFICATION_ID_APP_UPDATE_URGENT else NOTIFICATION_ID_APP_UPDATE
        val launch = Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_URGENT_CATEGORY, CATEGORY_APP_UPDATE)
            putExtra(EXTRA_APP_UPDATE_VERSION_CODE, versionCode)
        }
        val pending = PendingIntent.getActivity(
            appContext, id, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val version = "v" + versionName.trimStart('v', 'V')
        val title = if (isMandatory) "请更新至 $version" else "发现新版本 $version"
        val text = summary.trim().take(350).ifBlank { "点击查看更新详情" }
        val notification = NotificationCompat.Builder(appContext, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        return try {
            manager.notify(id, notification)
            manager.cancel(if (isMandatory) NOTIFICATION_ID_APP_UPDATE else NOTIFICATION_ID_APP_UPDATE_URGENT)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun notifyAppUpdateReadyToInstall(versionName: String, versionCode: Long, isMandatory: Boolean): Boolean {
        ensureChannels()
        if (!canPostNotifications()) return false
        val channel = if (isMandatory) CHANNEL_APP_UPDATES_URGENT else CHANNEL_APP_UPDATES
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return false
        if (manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return false

        val id = if (isMandatory) NOTIFICATION_ID_APP_UPDATE_URGENT else NOTIFICATION_ID_APP_UPDATE
        val launch = Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_URGENT_CATEGORY, CATEGORY_APP_UPDATE)
            putExtra(EXTRA_APP_UPDATE_VERSION_CODE, versionCode)
        }
        val pending = PendingIntent.getActivity(
            appContext, id, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val version = "v" + versionName.trimStart('v', 'V')
        val title = "新版本 $version 已下载就绪"
        val text = "已在 Wi-Fi 下完成完整性校验，点击即可一键覆盖安装"
        val notification = NotificationCompat.Builder(appContext, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        return try {
            manager.notify(id, notification)
            manager.cancel(if (isMandatory) NOTIFICATION_ID_APP_UPDATE else NOTIFICATION_ID_APP_UPDATE_URGENT)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun cancelAppUpdateNotifications() {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIFICATION_ID_APP_UPDATE)
        manager.cancel(NOTIFICATION_ID_APP_UPDATE_URGENT)
        manager.cancel(NOTIFICATION_ID_APP_UPDATE_CONFIRM)
    }

    @SuppressLint("MissingPermission")
    fun notifyAppUpdateInstallConfirmationPending(versionName: String? = null): Boolean {
        ensureChannels()
        if (!canPostNotifications()) return false
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return false
        if (manager.getNotificationChannel(CHANNEL_APP_UPDATES_URGENT)?.importance == NotificationManager.IMPORTANCE_NONE) {
            return false
        }
        val launch = Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_URGENT_CATEGORY, CATEGORY_APP_UPDATE)
        }
        val pending = PendingIntent.getActivity(
            appContext,
            NOTIFICATION_ID_APP_UPDATE_CONFIRM,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val label = versionName?.trim()?.takeIf { it.isNotEmpty() }?.let { " v${it.trimStart('v', 'V')}" }.orEmpty()
        val notification = NotificationCompat.Builder(appContext, CHANNEL_APP_UPDATES_URGENT)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("应用更新$label 等待确认安装")
            .setContentText("点击返回 Flame Contractor 继续系统安装确认")
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        return try {
            manager.notify(NOTIFICATION_ID_APP_UPDATE_CONFIRM, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun notifyDailySummary(
        title: String,
        body: String,
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): Boolean {
        ensureChannels()
        if (!canPostNotifications()) return false
        val normalizedAccountId = normalizeAccountId(accountId)
        val builder = NotificationCompat.Builder(appContext, CHANNEL_DAILY_SUMMARY)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
        createLaunchPendingIntent(category = null, accountId = normalizedAccountId)?.let {
            builder.setContentIntent(it)
        }
        return try {
            NotificationManagerCompat.from(appContext).notify(
                dailySummaryNotificationIdFor(normalizedAccountId),
                builder.build(),
            )
            true
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun notifyUrgentAlert(
        category: UrgentCategory,
        title: String,
        body: String,
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): Boolean {
        ensureChannels()
        if (!canPostNotifications()) return false
        val normalizedAccountId = normalizeAccountId(accountId)
        val builder = NotificationCompat.Builder(appContext, CHANNEL_ALERTS_URGENT)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
        createLaunchPendingIntent(category = category, accountId = normalizedAccountId)?.let {
            builder.setContentIntent(it)
        }
        return try {
            NotificationManagerCompat.from(appContext).notify(
                notificationIdFor(category = category, accountId = normalizedAccountId),
                builder.build(),
            )
            true
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun notifyFeedbackReply(
        issueNumber: Int,
        title: String,
        preview: String,
    ): Boolean {
        if (issueNumber <= 0) return false
        ensureChannels()
        if (!canPostNotifications()) return false
        val manager = appContext.getSystemService(NotificationManager::class.java)
        if (manager?.getNotificationChannel(CHANNEL_FEEDBACK_REPLIES)?.importance == NotificationManager.IMPORTANCE_NONE) {
            return false
        }
        val safeTitle = title.trim().ifEmpty { "反馈 #$issueNumber" }
        val safePreview = preview.trim().ifEmpty { "收到新的回复，点击查看详情" }
        val notifBody = "$safeTitle：$safePreview"
        val builder = NotificationCompat.Builder(appContext, CHANNEL_FEEDBACK_REPLIES)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("反馈 #$issueNumber 有新回复")
            .setContentText(notifBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notifBody))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
        createFeedbackReplyPendingIntent(issueNumber)?.let {
            builder.setContentIntent(it)
        }
        return try {
            NotificationManagerCompat.from(appContext).notify(
                feedbackNotificationIdFor(issueNumber),
                builder.build(),
            )
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun createFeedbackReplyPendingIntent(issueNumber: Int): PendingIntent? {
        val launchIntent = appContext.packageManager
            ?.getLaunchIntentForPackage(appContext.packageName)
            ?: Intent(appContext, MainActivity::class.java)
        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        launchIntent.putExtra(EXTRA_URGENT_CATEGORY, CATEGORY_FEEDBACK_REPLY)
        launchIntent.putExtra(EXTRA_FEEDBACK_ISSUE_NUMBER, issueNumber)
        return PendingIntent.getActivity(
            appContext,
            feedbackNotificationIdFor(issueNumber),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    @SuppressLint("MissingPermission")
    fun notifyWakeSelfTestResult(coldStart: Boolean, delaySeconds: Long): Boolean {
        return runCatching {
            ensureChannels()
            if (!canPostNotifications()) return false
            val manager = appContext.getSystemService(NotificationManager::class.java) ?: return false
            if (manager.getNotificationChannel(CHANNEL_DAILY_SUMMARY)?.importance == NotificationManager.IMPORTANCE_NONE) return false
            val body = "${if (coldStart) "冷启动唤醒" else "温进程唤醒"}已完成，触发延迟 ${delaySeconds.coerceAtLeast(0)} 秒。"
            val builder = NotificationCompat.Builder(appContext, CHANNEL_DAILY_SUMMARY)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("唤醒自测完成")
                .setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setCategory(NotificationCompat.CATEGORY_STATUS).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
            createWakeSelfTestPendingIntent()?.let { builder.setContentIntent(it) }
            NotificationManagerCompat.from(appContext).notify(NOTIFICATION_ID_WAKE_SELF_TEST, builder.build())
            true
        }.getOrDefault(false)
    }

    private fun createWakeSelfTestPendingIntent(): PendingIntent? {
        val launchIntent = appContext.packageManager
            ?.getLaunchIntentForPackage(appContext.packageName)
            ?: return null
        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP,
        )
        launchIntent.putExtra(EXTRA_URGENT_CATEGORY, CATEGORY_WAKE_SELF_TEST)
        return PendingIntent.getActivity(
            appContext,
            NOTIFICATION_ID_WAKE_SELF_TEST,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    }

    private fun createLaunchPendingIntent(
        category: UrgentCategory?,
        accountId: String = DEFAULT_ACCOUNT_ID,
    ): PendingIntent? {
        val launchIntent = appContext.packageManager
            ?.getLaunchIntentForPackage(appContext.packageName)
            ?: return null
        val normalizedAccountId = normalizeAccountId(accountId)
        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        launchIntent.putExtra(EXTRA_ACCOUNT_ID, normalizedAccountId)
        if (category != null) {
            launchIntent.putExtra(EXTRA_URGENT_CATEGORY, category.name)
        }
        val requestCode = launchRequestCodeFor(category = category, accountId = normalizedAccountId)
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val CHANNEL_DAILY_SUMMARY = "daily_summary"
        const val CHANNEL_ALERTS_URGENT = "alerts_urgent"
        const val CHANNEL_FEEDBACK_REPLIES = "feedback_replies"
        const val CHANNEL_APP_UPDATES = "app_updates"
        const val CHANNEL_APP_UPDATES_URGENT = "app_updates_urgent"
        const val CATEGORY_APP_UPDATE = "app_update"
        private const val EXTRA_APP_UPDATE_VERSION_CODE = "app_update_version_code"
        private const val NOTIFICATION_ID_APP_UPDATE = 3100
        private const val NOTIFICATION_ID_APP_UPDATE_URGENT = 3101
        private const val NOTIFICATION_ID_APP_UPDATE_CONFIRM = 3102
        const val EXTRA_URGENT_CATEGORY = "extra_urgent_category"
        const val EXTRA_ACCOUNT_ID = "extra_account_id"
        const val EXTRA_FEEDBACK_ISSUE_NUMBER = "extra_feedback_issue_number"
        const val CATEGORY_FEEDBACK_REPLY = "feedback_reply"
        const val CATEGORY_WAKE_SELF_TEST = "wake_self_test"
        const val NOTIFICATION_ID_DAILY_SUMMARY = 3001
        const val NOTIFICATION_ID_WAKE_SELF_TEST = 3099
        private const val NOTIFICATION_ID_FEEDBACK_BASE = 3200

        fun feedbackNotificationIdFor(issueNumber: Int): Int =
            NOTIFICATION_ID_FEEDBACK_BASE + (issueNumber.coerceAtLeast(1) % 500)

        private const val ACCOUNT_ID_BUCKET_BASE = 100_000
        private const val ACCOUNT_ID_BUCKET_STRIDE = 16
        private const val ACCOUNT_ID_BUCKET_COUNT = 100_000_000

        internal fun normalizeAccountId(accountId: String?): String =
            accountId?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_ACCOUNT_ID

        internal fun dailySummaryNotificationIdFor(
            accountId: String = DEFAULT_ACCOUNT_ID,
        ): Int {
            val normalized = normalizeAccountId(accountId)
            if (normalized == DEFAULT_ACCOUNT_ID) return NOTIFICATION_ID_DAILY_SUMMARY
            return accountBucketBase(normalized)
        }

        internal fun notificationIdFor(
            category: UrgentCategory,
            accountId: String = DEFAULT_ACCOUNT_ID,
        ): Int {
            val normalized = normalizeAccountId(accountId)
            val offset = urgentSlotOffset(category)
            if (normalized == DEFAULT_ACCOUNT_ID) {
                return 3100 + offset
            }
            return accountBucketBase(normalized) + offset
        }

        internal fun launchRequestCodeFor(
            category: UrgentCategory?,
            accountId: String = DEFAULT_ACCOUNT_ID,
        ): Int = if (category == null) {
            dailySummaryNotificationIdFor(accountId)
        } else {
            notificationIdFor(category = category, accountId = accountId)
        }

        internal fun formatWithAccountPrefix(
            text: String,
            accountDisplayName: String?,
            isMultiAccount: Boolean,
        ): String {
            if (!isMultiAccount) return text
            val label = accountDisplayName?.trim()?.takeIf { it.isNotEmpty() } ?: return text
            val prefix = "[$label]"
            return if (text.startsWith(prefix)) text else "$prefix $text"
        }

        private fun urgentSlotOffset(category: UrgentCategory): Int = when (category) {
            UrgentCategory.AUTH_EXPIRED -> 1
            UrgentCategory.VERIFICATION_REQUIRED -> 2
            UrgentCategory.DOM_BROKEN -> 3
            UrgentCategory.COOLDOWN -> 4
            UrgentCategory.UNKNOWN_REQUIRES_REVIEW -> 5
            UrgentCategory.SPARK_DETERIORATING -> 6
            UrgentCategory.CHAT_NOT_READY -> 7
        }

        private fun accountBucketBase(normalizedAccountId: String): Int {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(normalizedAccountId.toByteArray(StandardCharsets.UTF_8))
            var raw = 0L
            for (i in 0 until 8) {
                raw = (raw shl 8) or (digest[i].toLong() and 0xFFL)
            }
            val positive = raw and Long.MAX_VALUE
            val bucket = (positive % ACCOUNT_ID_BUCKET_COUNT).toInt()
            return ACCOUNT_ID_BUCKET_BASE + bucket * ACCOUNT_ID_BUCKET_STRIDE
        }
    }
}
