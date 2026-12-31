package com.user.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * GitHub integration for linking PRs, issues, and commits to chats
 */
class GitHubIntegrationManager(
    private val githubToken: String,
    private val githubApiUrl: String = "https://api.github.com"
) {
    // GitHub redirects renamed repositories; OkHttp drops the token for another host.
    private val client = Transport.client.newBuilder().followRedirects(true).build()
    private val normalizedApiUrl = githubApiUrl.trimEnd('/')

    /**
     * GitHub Pull Request
     */
    data class PullRequest(
        val number: Int,
        val title: String,
        val state: String,
        val html_url: String,
        val user: String,
        val created_at: String,
        val additions: Int,
        val deletions: Int,
        val draft: Boolean
    )

    /**
     * GitHub Issue
     */
    data class Issue(
        val number: Int,
        val title: String,
        val state: String,
        val html_url: String,
        val user: String,
        val created_at: String,
        val body: String?
    )

    /**
     * GitHub Commit
     */
    data class Commit(
        val sha: String,
        val message: String,
        val html_url: String,
        val author: String?,
        val committed_at: String,
        val additions: Int,
        val deletions: Int
    )

    /**
     * Get open pull requests for a repository
     */
    suspend fun getPullRequests(owner: String, repo: String, state: String = "open"): List<PullRequest> =
        withContext(Dispatchers.IO) {
            try {
                val url = "$normalizedApiUrl/repos/$owner/$repo/pulls?state=$state&per_page=100"
                val request = Request.Builder()
                    .url(url)
                    .header("Authorization", "token $githubToken")
                    .header("Accept", "application/vnd.github.v3+json")
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext emptyList()

                    val body = response.body?.string() ?: return@withContext emptyList()
                    val jsonArray = org.json.JSONArray(body)
                    val prs = mutableListOf<PullRequest>()

                    for (i in 0 until jsonArray.length()) {
                        val pr = jsonArray.getJSONObject(i)
                        val userObj = pr.optJSONObject("user")
                        prs.add(PullRequest(
                            number = pr.optInt("number"),
                            title = pr.optString("title", ""),
                            state = pr.optString("state", ""),
                            html_url = pr.optString("html_url", ""),
                            user = userObj?.optString("login", "unknown") ?: "unknown",
                            created_at = pr.optString("created_at", ""),
                            additions = pr.optJSONObject("additions")?.optInt("total") ?: 0,
                            deletions = pr.optJSONObject("deletions")?.optInt("total") ?: 0,
                            draft = pr.optBoolean("draft", false)
                        ))
                    }
                    prs
                }
            } catch (e: Exception) {
                emptyList()
            }
        }

    /**
     * Get commit details
     */
    suspend fun getCommit(owner: String, repo: String, sha: String): Commit? =
        withContext(Dispatchers.IO) {
            try {
                val url = "$normalizedApiUrl/repos/$owner/$repo/commits/$sha"
                val request = Request.Builder()
                    .url(url)
                    .header("Authorization", "token $githubToken")
                    .header("Accept", "application/vnd.github.v3+json")
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext null

                    val body = response.body?.string() ?: return@withContext null
                    val json = JSONObject(body)
                    val authorObj = json.optJSONObject("author")
                    val commitObj = json.optJSONObject("commit")
                    val stats = json.optJSONObject("stats")
                    val committerObj = commitObj?.optJSONObject("committer")

                    Commit(
                        sha = sha,
                        message = commitObj?.optString("message", "") ?: "",
                        html_url = json.optString("html_url", ""),
                        author = authorObj?.optString("login"),
                        committed_at = committerObj?.optString("date", "") ?: "",
                        additions = stats?.optInt("additions") ?: 0,
                        deletions = stats?.optInt("deletions") ?: 0
                    )
                }
            } catch (e: Exception) {
                null
            }
        }

    /**
     * Search issues and PRs
     */
    suspend fun searchGitHub(query: String): SearchResult = withContext(Dispatchers.IO) {
        try {
            val encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
            val url = "$normalizedApiUrl/search/issues?q=$encodedQuery&per_page=10"
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "token $githubToken")
                .header("Accept", "application/vnd.github.v3+json")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext SearchResult(emptyList())

                val body = response.body?.string() ?: return@withContext SearchResult(emptyList())
                val json = JSONObject(body)
                val items = json.optJSONArray("items") ?: return@withContext SearchResult(emptyList())

                val results = mutableListOf<Issue>()
                for (i in 0 until items.length()) {
                    val item = items.getJSONObject(i)
                    val userObj = item.optJSONObject("user")
                    results.add(Issue(
                        number = item.optInt("number"),
                        title = item.optString("title", ""),
                        state = item.optString("state", ""),
                        html_url = item.optString("html_url", ""),
                        user = userObj?.optString("login", "unknown") ?: "unknown",
                        created_at = item.optString("created_at", ""),
                        body = item.optString("body")
                    ))
                }
                SearchResult(results)
            }
        } catch (e: Exception) {
            SearchResult(emptyList())
        }
    }

    data class SearchResult(val issues: List<Issue>)
}
