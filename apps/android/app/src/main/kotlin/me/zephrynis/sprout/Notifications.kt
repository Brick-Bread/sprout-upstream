package me.zephrynis.sprout

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** What the app shows in the status bar. Without the permission for it, Android drops all of this silently. */
object Notifications {
    private const val INBOX = "inbox"
    private const val UPDATES = "updates"

    /** Those about news also have the id of the entry in the inbox as their tag. */
    private const val NEWS = 1
    private const val NEWS_SUMMARY = 2
    private const val SIGNED_OUT = 3
    private const val UPDATE = 4

    /** Android keeps no more than 50 of an app. The rest is in the inbox. */
    private const val MOST_AT_ONCE = 20

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    fun createInboxChannel(context: Context) = createChannel(context, INBOX, R.string.channel_inbox, NotificationManager.IMPORTANCE_DEFAULT)

    private fun createChannel(context: Context, id: String, name: Int, importance: Int) =
        manager(context).createNotificationChannel(NotificationChannel(id, context.getString(name), importance))

    fun showNews(context: Context, news: List<News>) {
        createInboxChannel(context)
        val others = shownNews(context).count { shown -> news.none { it.id == shown.tag } }
        // Several at once make one sound, not one each.
        val alerts = if (news.size == 1) Notification.GROUP_ALERT_CHILDREN else Notification.GROUP_ALERT_SUMMARY
        for (entry in news.sortedBy { it.createdAt }.takeLast(MOST_AT_ONCE)) {
            val notification = inbox(context, entry.title, entry.text, entry.path)
                .setGroup(INBOX)
                .setGroupAlertBehavior(alerts)
                .setWhen(entry.createdAt)
                .setShowWhen(true)
            manager(context).notify(entry.id, NEWS, notification.build())
        }
        if (others + news.size > 1) {
            val summary = inbox(context, context.getString(R.string.news_other), "", "/inbox")
                .setGroup(INBOX)
                .setGroupAlertBehavior(alerts)
                .setGroupSummary(true)
            manager(context).notify(NEWS_SUMMARY, summary.build())
        }
    }

    /** Takes away what was read or deleted elsewhere. */
    fun keepNews(context: Context, unread: Set<String>) {
        val (kept, gone) = shownNews(context).partition { it.tag in unread }
        gone.forEach { manager(context).cancel(it.tag, NEWS) }
        if (kept.isEmpty()) manager(context).cancel(NEWS_SUMMARY)
    }

    fun showSignedOut(context: Context) {
        createInboxChannel(context)
        val notification = inbox(context, context.getString(R.string.signed_out), context.getString(R.string.signed_out_text), "/inbox")
        manager(context).notify(SIGNED_OUT, notification.build())
    }

    fun removeInbox(context: Context) {
        keepNews(context, emptySet())
        manager(context).cancel(SIGNED_OUT)
    }

    /** [confirmation] is Android's own question whether to install it. */
    fun showUpdate(context: Context, confirmation: Intent, text: String) {
        createChannel(context, UPDATES, R.string.channel_updates, NotificationManager.IMPORTANCE_LOW)
        val tap = PendingIntent.getActivity(context, 0, confirmation, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager(context).notify(UPDATE, builder(context, UPDATES, context.getString(R.string.update_ready), text, tap).build())
    }

    fun removeUpdate(context: Context) = manager(context).cancel(UPDATE)

    private fun shownNews(context: Context) = manager(context).activeNotifications.filter { it.id == NEWS }

    private fun inbox(context: Context, title: String, text: String, path: String): Notification.Builder {
        // Android takes two of these for the same one if only their extras differ, so each gets a number of its own.
        val numbers = context.getSharedPreferences("notifications", Context.MODE_PRIVATE)
        val number = numbers.getInt("last", 0) + 1
        numbers.edit().putInt("last", number).apply()
        return builder(context, INBOX, title, text, PendingIntent.getActivity(context, number, MainActivity.open(context, path), PendingIntent.FLAG_IMMUTABLE))
    }

    private fun builder(context: Context, channel: String, title: String, text: String, tap: PendingIntent) =
        Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_sprout)
            .setColor(context.getColor(R.color.logo))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            // The lock screen shows as much as people have set for private ones.
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(tap)
            .setAutoCancel(true)
}

/** Whether the app can be seen right now. That one of its jobs runs does not count as much as this. */
fun isOnScreen(): Boolean {
    val process = ActivityManager.RunningAppProcessInfo()
    ActivityManager.getMyMemoryState(process)
    return process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
}
