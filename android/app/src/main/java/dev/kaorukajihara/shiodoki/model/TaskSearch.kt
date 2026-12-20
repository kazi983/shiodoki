package dev.kaorukajihara.shiodoki.model

/*
 * Search or create on the focus screen (requirements §7.1, v0.36 / v0.38), with the same rules as the desktop
 * `src/shared/taskList.ts`: task names only, trimmed, case-insensitive.
 */

/** The text compared by every search: trimmed and lower-cased (`lowercase()` ignores the device language). */
fun searchKey(text: String): String = text.trim().lowercase()

/** The tasks whose name contains [query]; all of them for an empty query. Memos are not searched. */
fun matchingName(tasks: List<Task>, query: String): List<Task> {
  val q = searchKey(query)
  return tasks.filter { searchKey(it.name).contains(q) }
}

/** The first task named exactly [query] (trimmed, case-insensitive); none for an empty query. */
fun sameName(tasks: List<Task>, query: String): Task? {
  val q = searchKey(query)
  return if (q.isEmpty()) null else tasks.firstOrNull { searchKey(it.name) == q }
}

/** Whether to offer creating [query]: not for an empty input or a name an open task already has. */
fun offersCreate(openTasks: List<Task>, query: String): Boolean =
  searchKey(query).isNotEmpty() && sameName(openTasks, query) == null

/** How many completed matches the focus screen shows (the desktop picker shows as many). */
const val COMPLETED_MATCH_LIMIT = 5

/** The completed matches shown, and how many matched in all. */
data class CompletedMatches(val rows: List<Task>, val total: Int)

/**
 * The completed tasks shown for [query]: exactly that name first, then the newest completion first, at most
 * [COMPLETED_MATCH_LIMIT], so an exact name is never cut off. Nothing for an empty query.
 */
fun completedMatches(completed: List<Task>, query: String): CompletedMatches {
  val q = searchKey(query)
  if (q.isEmpty()) return CompletedMatches(emptyList(), 0)
  val matches = matchingName(completed, query).sortedWith(
    compareBy<Task> { if (searchKey(it.name) == q) 0 else 1 }.thenByDescending { it.completedAt },
  )
  return CompletedMatches(matches.take(COMPLETED_MATCH_LIMIT), matches.size)
}
