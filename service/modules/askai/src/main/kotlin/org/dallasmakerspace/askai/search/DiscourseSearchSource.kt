package org.dallasmakerspace.askai.search

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import org.dallasmakerspace.core.LoggerFactory
import org.dallasmakerspace.discourse.IDiscourseApiClient
import org.dallasmakerspace.models.SearchResult

/** Talk results, and whether any came from a private message or a members-only category. */
data class TalkHits(val results: List<SearchResult>, val hasPrivate: Boolean)

private const val DISCOURSE_BASE_URL = "https://talk.dallasmakerspace.org"
private const val SEARCH_MONTHS_BACK = 18L

/**
 * Search source implementation for Discourse forum. Searches the DMS Talk forum for relevant topics
 * and posts. Results are limited to the past 18 months.
 */
class DiscourseSearchSource
@Inject
constructor(
    private val discourseClient: IDiscourseApiClient,
    private val viewer: TalkViewer,
    loggerFactory: LoggerFactory,
) : SearchSource {
  private val log = loggerFactory.create(javaClass)

  override fun getName(): String = "Talk"

  override fun getPriority(): Int = 2 // Community discussions after official docs

  /** Signed-out search: public topics only. */
  override suspend fun search(query: String, limit: Int): List<SearchResult> =
      searchAs(null, query, limit).results

  /** Searches as [talkUsername] (null: signed out), so only what that member may see comes back. */
  suspend fun searchAs(talkUsername: String?, query: String, limit: Int): TalkHits {
    val afterDate = LocalDate.now().minusMonths(SEARCH_MONTHS_BACK)
    val queryWithDateFilter = "$query after:${afterDate.format(DateTimeFormatter.ISO_LOCAL_DATE)}"

    log.debug("Searching Discourse for: $queryWithDateFilter")

    return try {
      val response = discourseClient.searchTopicsAs(queryWithDateFilter, talkUsername)
      val topics = response.topics.take(limit)
      val hasPrivate = topics.any { !viewer.isPublic(it.archetype, it.categoryId) }
      val results =
          topics.map { topic ->
            val matchingPost = response.posts.find { it.topicId == topic.id }
            val snippet = matchingPost?.blurb ?: "Discussion topic on ${topic.title}"
            SearchResult(
                title = topic.title,
                snippet = cleanSnippet(snippet),
                url = "$DISCOURSE_BASE_URL/t/${topic.slug}/${topic.id}",
                source = getName(),
                relevanceScore = null,
                sourceCategory = SearchResult.TALK_FORUM,
            )
          }
      log.debug("Found ${results.size} Discourse results")
      TalkHits(results, hasPrivate)
    } catch (e: Exception) {
      log.error("Failed to search Discourse for: $query", e)
      TalkHits(emptyList(), false)
    }
  }

  private fun cleanSnippet(snippet: String): String {
    // Remove HTML tags and clean up the snippet
    return snippet
        .replace(Regex("<[^>]+>"), "") // Remove HTML tags
        .replace(Regex("\\s+"), " ") // Normalize whitespace
        .trim()
        .take(300) // Limit snippet length
  }
}
