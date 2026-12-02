package org.dallasmakerspace.askai.search

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.dallasmakerspace.core.LoggerFactory
import org.dallasmakerspace.discourse.DiscoursePostSearchResult
import org.dallasmakerspace.discourse.DiscourseSearchResponse
import org.dallasmakerspace.discourse.DiscourseTopicSearchResult
import org.dallasmakerspace.discourse.IDiscourseApiClient
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.slf4j.Logger

class DiscourseSearchSourceTest {
  private val loggerFactory = mock<LoggerFactory> { on { create(any()) } doReturn mock<Logger>() }

  private val response =
      DiscourseSearchResponse(
          topics =
              listOf(
                  DiscourseTopicSearchResult(1, "Open topic", "open-topic", categoryId = 10),
                  DiscourseTopicSearchResult(2, "Members only", "members-only", categoryId = 46),
                  DiscourseTopicSearchResult(3, "A message", "a-message", archetype = "private_message")),
          posts = listOf(DiscoursePostSearchResult(2, 2, "<b>hello</b>  there")))

  private fun source(client: IDiscourseApiClient) =
      DiscourseSearchSource(client, TalkViewer(mock(), client), loggerFactory)

  private fun client(
      result: DiscourseSearchResponse = response,
      publicIds: Set<Int> = setOf(10),
  ): IDiscourseApiClient =
      mock {
        onBlocking { searchTopicsAs(any(), anyOrNull()) } doReturn result
        onBlocking { publicCategoryIds() } doReturn publicIds
      }

  @Test
  fun `searches as the member and flags members-only categories and private messages`() = runBlocking<Unit> {
    val client = client()

    val hits = source(client).searchAs("jdoe_talk", "laser", 6)

    verify(client).searchTopicsAs(any(), eq("jdoe_talk"))
    assertEquals(3, hits.results.size)
    assertTrue(hits.hasPrivate)
    assertEquals("hello there", hits.results[1].snippet)
  }

  @Test
  fun `public-only results are not flagged`() = runBlocking<Unit> {
    val client = client(result = DiscourseSearchResponse(topics = response.topics.take(1)))

    assertFalse(source(client).searchAs(null, "laser", 6).hasPrivate)
  }

  @Test
  fun `the plain search is signed out`() = runBlocking<Unit> {
    val client = client()

    source(client).search("laser", 6)

    verify(client).searchTopicsAs(any(), eq(null))
  }

  @Test
  fun `a category list that failed to load makes every topic count as private`() = runBlocking<Unit> {
    val client = client(publicIds = emptySet())

    assertTrue(source(client).searchAs("jdoe_talk", "laser", 6).hasPrivate)
  }
}
