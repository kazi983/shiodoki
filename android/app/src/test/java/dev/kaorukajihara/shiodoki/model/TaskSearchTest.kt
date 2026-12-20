package dev.kaorukajihara.shiodoki.model

import dev.kaorukajihara.shiodoki.task
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as the desktop `taskList.test.ts` for search or create. */
class TaskSearchTest {
  private val tasks = listOf(task("a", name = "Write Report"), task("b", name = "report review"), task("c", name = "牛乳"))

  @Test
  fun `matchingName is a trimmed case-insensitive substring of the name`() {
    assertEquals(listOf("a", "b"), matchingName(tasks, "  REPORT ").map { it.id })
    assertEquals(listOf("c"), matchingName(tasks, "牛").map { it.id })
    assertEquals(tasks, matchingName(tasks, " "))
  }

  @Test
  fun `the memo is not searched`() {
    assertTrue(matchingName(listOf(task("m", name = "x", memo = "report")), "report").isEmpty())
  }

  @Test
  fun `sameName needs the whole name and nothing matches an empty query`() {
    assertEquals("b", sameName(tasks, " Report Review ")?.id)
    assertNull(sameName(tasks, "report"))
    assertNull(sameName(tasks, "  "))
  }

  @Test
  fun `create is offered for a new name only`() {
    assertTrue(offersCreate(tasks, "report"))
    assertFalse(offersCreate(tasks, "write report"))
    assertFalse(offersCreate(tasks, "   "))
  }

  @Test
  fun `completed matches put exact names first, then the newest, and count them all`() {
    val completed = (1..6).map {
      task("d$it", name = "report $it", completed = true, completedAt = "2026-11-0${it}T00:00:00Z")
    } + task("old", name = "Report", completed = true, completedAt = "2026-01-01T00:00:00Z")

    val matches = completedMatches(completed, "report")
    assertEquals(listOf("old", "d6", "d5", "d4", "d3"), matches.rows.map { it.id })
    assertEquals(7, matches.total)
    assertEquals(CompletedMatches(emptyList(), 0), completedMatches(completed, ""))
  }
}
