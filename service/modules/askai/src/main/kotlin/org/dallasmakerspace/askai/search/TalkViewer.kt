package org.dallasmakerspace.askai.search

import javax.inject.Inject
import javax.inject.Singleton
import org.dallasmakerspace.discourse.IDiscourseApiClient
import org.dallasmakerspace.members.IMemberRepository

/** Who Talk is read as for a member, and whether a topic is open to everyone. */
@Singleton
open class TalkViewer
@Inject
constructor(
    private val members: IMemberRepository,
    private val discourse: IDiscourseApiClient,
) {
  /** The member's linked Talk username, or null when none, which reads Talk signed out. */
  open suspend fun talkUsernameFor(username: String): String? =
      members.getMembersByUsernames(listOf(username)).values.firstOrNull()?.discourseUsername

  /** False for private messages and for topics in categories only some groups can read. */
  open suspend fun isPublic(archetype: String, categoryId: Int?): Boolean =
      archetype != PRIVATE_MESSAGE && categoryId != null && categoryId in discourse.publicCategoryIds()

  companion object {
    const val PRIVATE_MESSAGE = "private_message"
    const val PRIVATE_REASON = "Read a members-only Talk topic or private message"
  }
}
