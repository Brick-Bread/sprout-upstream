package me.zephrynis.sprout

import android.content.res.Resources
import android.net.Uri
import java.time.DateTimeException
import java.time.Instant
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** An entry of the inbox, in the words of the web app: `apps/web/src/components/inbox/notifications.ts`. */
class News(
    val id: String,
    /** In milliseconds, by the server's clock. */
    val createdAt: Long,
    val isUnread: Boolean,
    /** Who did what. */
    val title: String,
    /** What it is about. */
    val text: String,
    /** The page of it. */
    val path: String,
) {
    companion object {
        /** Reads what `GET /api/notifications` answers. Entries that make no sense are left out. */
        @Throws(JSONException::class)
        fun readAll(resources: Resources, answer: String): List<News> {
            val entries = JSONArray(answer)
            return (0 until entries.length()).mapNotNull { index -> entries.optJSONObject(index)?.let { read(resources, it) } }
        }

        private fun read(resources: Resources, entry: JSONObject): News? {
            val id = entry.text("id") ?: return null
            val createdAt = try {
                Instant.parse(entry.text("createdAt") ?: return null).toEpochMilli()
            } catch (_: DateTimeException) {
                return null
            }
            val subject = subject(resources, entry)
            return News(
                id,
                createdAt,
                isUnread = !entry.optBoolean("read", true),
                // A newer server may know of things that this app does not.
                title = title(resources, entry) ?: resources.getString(R.string.news_other),
                text = subject?.first.orEmpty(),
                path = subject?.second ?: "/inbox",
            )
        }

        private fun title(resources: Resources, entry: JSONObject): String? {
            val name = entry.optJSONObject("actor")?.text("name")
            val someone = name ?: resources.getString(R.string.news_someone)
            // An agent acts for the person who started it, and is never shown as them.
            val actor = if (entry.text("agentRunId") == null) someone else resources.getString(R.string.news_agent_for, someone)
            return when (entry.text("type")) {
                "assignment" -> resources.getString(R.string.news_assigned, actor)
                "mention" -> resources.getString(R.string.news_mentioned, actor)
                "comment" -> resources.getString(if (entry.optBoolean("isReply")) R.string.news_replied else R.string.news_commented, actor)
                "status" -> resources.getString(R.string.news_moved, actor, entry.text("target") ?: resources.getString(R.string.news_new_status))
                "pull_request" -> {
                    val (by, alone) = PULL_REQUEST[entry.text("event")] ?: return null
                    if (name == null && alone != null) resources.getString(alone) else resources.getString(by, someone)
                }
                "agent" -> when (entry.text("event")) {
                    "finished" -> resources.getString(if (isReview(entry)) R.string.news_agent_reviewed else R.string.news_agent_finished)
                    "failed" -> resources.getString(R.string.news_agent_failed)
                    "needs_you" -> resources.getString(R.string.news_agent_needs_you)
                    else -> null
                }
                else -> null
            }
        }

        /** What it is about, and its page. */
        private fun subject(resources: Resources, entry: JSONObject): Pair<String, String>? {
            val issue = entry.optJSONObject("issue")
            val pullRequest = entry.optJSONObject("pullRequest")
            val run = entry.optJSONObject("run")
            return when {
                run != null -> {
                    val key = run.text("issueKey").orEmpty()
                    val title = issue?.text("title")
                    val text = when {
                        title == null && isReview(entry) -> resources.getString(R.string.news_review_of, key)
                        else -> resources.getString(R.string.news_subject, key, title ?: resources.getString(R.string.news_deleted_issue))
                    }
                    run.text("id")?.let { text to "/runs/${Uri.encode(it)}" }
                }
                pullRequest != null -> {
                    val text = resources.getString(R.string.news_subject, "#${pullRequest.optInt("number")}", pullRequest.text("title").orEmpty())
                    pullRequest.text("id")?.let { text to "/pull-requests/${Uri.encode(it)}" }
                }
                else -> issue?.text("key")?.let { key ->
                    resources.getString(R.string.news_subject, key, issue.text("title").orEmpty()) to "/issues/${Uri.encode(key)}"
                }
            }
        }

        private fun isReview(entry: JSONObject) = entry.optJSONObject("run")?.text("kind") == "review"

        /** Null as well if it is null in the JSON, which `optString` would give as "null". */
        private fun JSONObject.text(name: String) = if (isNull(name)) null else optString(name)

        /** What someone did, and what happened if nobody in particular did it. Without the latter it was "Someone". */
        private val PULL_REQUEST = mapOf(
            "review_requested" to Pair(R.string.news_review_requested, R.string.news_review_requested_alone),
            "approved" to Pair(R.string.news_approved, null),
            "changes_requested" to Pair(R.string.news_changes_requested, null),
            "reviewed" to Pair(R.string.news_reviewed, null),
            "commented" to Pair(R.string.news_commented, null),
            "checks_failed" to Pair(R.string.news_checks_failed, R.string.news_checks_failed_alone),
            "merged" to Pair(R.string.news_merged, R.string.news_merged_alone),
            "closed" to Pair(R.string.news_closed, R.string.news_closed_alone),
            "opened" to Pair(R.string.news_opened, R.string.news_opened_alone),
            "auto_merge_stopped" to Pair(R.string.news_auto_merge_stopped, R.string.news_auto_merge_stopped_alone),
        )
    }
}
