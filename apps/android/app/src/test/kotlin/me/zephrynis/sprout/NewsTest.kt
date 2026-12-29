package me.zephrynis.sprout

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class NewsTest {
    private val resources = RuntimeEnvironment.getApplication().resources

    private fun read(entry: String) =
        News.readAll(resources, """[{"id": "n1", "createdAt": "2026-01-02T03:04:05.678Z", "read": false, $entry}]""").single()

    private fun assertReads(title: String, text: String, path: String, entry: String) {
        val news = read(entry)
        assertEquals(listOf(title, text, path), listOf(news.title, news.text, news.path))
    }

    @Test
    fun `says what happened to an issue`() {
        fun assertSays(title: String, entry: String) =
            assertReads(title, "ENG-1: Fix it", "/issues/ENG-1", """$entry, "issue": {"key": "ENG-1", "title": "Fix it", "status": "todo"}""")
        val ada = """"actor": {"id": "u1", "name": "Ada"}, "agentRunId": null"""
        assertSays("Ada assigned you", """"type": "assignment", $ada, "isReply": false, "target": "Ben"""")
        assertSays("Ada mentioned you", """"type": "mention", $ada, "isReply": false, "target": null""")
        assertSays("Ada commented", """"type": "comment", $ada, "isReply": false, "target": null""")
        assertSays("Ada replied", """"type": "comment", $ada, "isReply": true, "target": null""")
        assertSays("Ada moved it to Done", """"type": "status", $ada, "isReply": false, "target": "Done"""")
        assertSays("Ada moved it to a new status", """"type": "status", $ada, "isReply": false, "target": null""")
        assertSays("Someone commented", """"type": "comment", "actor": null, "agentRunId": null, "isReply": false""")
        assertSays("Agent for Ada commented", """"type": "comment", "actor": {"id": "u1", "name": "Ada"}, "agentRunId": "r1", "isReply": false""")
    }

    @Test
    fun `says what happened to a pull request`() {
        fun assertSays(by: String, alone: String, event: String) {
            val rest = """"type": "pull_request", "event": "$event", "pullRequest": {"id": "p1", "number": 12, "title": "Fix it", "state": "open", "repository": "acme/api"}"""
            assertReads(by, "#12: Fix it", "/pull-requests/p1", """$rest, "actor": {"id": null, "name": "ada"}""")
            assertReads(alone, "#12: Fix it", "/pull-requests/p1", """$rest, "actor": null""")
        }
        assertSays("ada asked for your review", "Your review was requested", "review_requested")
        assertSays("ada approved it", "Someone approved it", "approved")
        assertSays("ada asked for changes", "Someone asked for changes", "changes_requested")
        assertSays("ada reviewed it", "Someone reviewed it", "reviewed")
        assertSays("ada commented", "Someone commented", "commented")
        assertSays("ada made checks fail", "Checks failed", "checks_failed")
        assertSays("ada merged it", "Pull request was merged", "merged")
        assertSays("ada closed it", "Pull request was closed", "closed")
        assertSays("ada opened it for your issue", "Pull request was opened for your issue", "opened")
        assertSays("ada stopped it from merging by itself", "Merging by itself was stopped", "auto_merge_stopped")
        assertSays("New in your inbox", "New in your inbox", "celebrated")
    }

    @Test
    fun `says how a run ended`() {
        fun entry(event: String, run: String, issue: String) = """"type": "agent", "event": "$event", "run": {"id": "r1", $run}, "issue": $issue"""
        val work = """"kind": "work", "issueKey": "ENG-1""""
        val review = """"kind": "review", "issueKey": "#12""""
        val issue = """{"key": "ENG-1", "title": "Fix it", "status": "todo"}"""
        assertReads("Your agent finished its work", "ENG-1: Fix it", "/runs/r1", entry("finished", work, issue))
        assertReads("Your agent could not finish", "ENG-1: Deleted issue", "/runs/r1", entry("failed", work, "null"))
        assertReads("Your agent needs you", "ENG-1: Fix it", "/runs/r1", entry("needs_you", work, issue))
        assertReads("Your agent finished its review", "Review of pull request #12", "/runs/r1", entry("finished", review, "null"))
        assertReads("Your agent could not finish", "Review of pull request #12", "/runs/r1", entry("failed", review, "null"))
        assertReads("New in your inbox", "ENG-1: Fix it", "/runs/r1", entry("paused", work, issue))
    }

    @Test
    fun `has a general line for what it does not know`() {
        assertReads("New in your inbox", "ENG-1: Fix it", "/issues/ENG-1", """"type": "deadline", "issue": {"key": "ENG-1", "title": "Fix it"}""")
        assertReads("New in your inbox", "", "/inbox", """"type": "birthday", "person": {"name": "Ada"}""")
        assertReads("New in your inbox", "", "/inbox", """"type": null""")
        // What the server says cannot lead to another page than one of that kind.
        assertEquals("/issues/..%2Faccount%3Fx", read(""""type": "comment", "issue": {"key": "../account?x", "title": ""}""").path)
    }

    @Test
    fun `leaves out what makes no sense`() {
        assertEquals(emptyList<News>(), News.readAll(resources, """[1, null, "x", [], {}, {"id": "n1"}, {"id": "n1", "createdAt": "yesterday"}]"""))
        assertThrows(JSONException::class.java) { News.readAll(resources, """{"notifications": []}""") }
        assertThrows(JSONException::class.java) { News.readAll(resources, "<!doctype html>") }
    }

    @Test
    fun `knows what is read`() {
        assertTrue(read(""""type": "comment"""").isUnread)
        assertFalse(News.readAll(resources, """[{"id": "n1", "createdAt": "2026-01-02T03:04:05Z", "read": true}]""").single().isUnread)
    }
}
