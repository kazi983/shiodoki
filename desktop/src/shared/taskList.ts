/**
 * Task lists grouped by priority as one flat list of headings and tasks, so that a task dragged past a heading
 * lands in that priority (requirements §5.5). The drag itself is in the renderer (taskDrag.tsx).
 */

import { PRIORITIES, type Priority, type Task, type TaskDrop } from "./task";

export interface PriorityGroup {
  priority: Priority;
  tasks: Task[];
}

/** A line of a grouped task list: a heading, or a task under the closest heading above it. */
export type TaskListEntry =
  { kind: "heading"; key: string; priority: Priority } | { kind: "task"; key: string; task: Task };

/** `tasks` under their priorities in the fixed order, keeping their order within each; empty ones left out. */
export function groupTasks(tasks: readonly Task[]): PriorityGroup[] {
  return PRIORITIES.map((p) => ({ priority: p, tasks: tasks.filter((t) => t.priority === p) })).filter(
    (g) => g.tasks.length > 0,
  );
}

/** The picker's search key: trimmed and case-insensitive (requirements §7.1). */
function searchKey(text: string): string {
  return text.trim().toLowerCase();
}

/** The tasks whose name contains `query`; all of them for an empty query. Memos are not searched. */
export function matchingName(tasks: readonly Task[], query: string): Task[] {
  const q = searchKey(query);
  return tasks.filter((t) => searchKey(t.name).includes(q));
}

/** The first task named exactly `query` (trimmed, case-insensitive); none for an empty query. */
export function sameName(tasks: readonly Task[], query: string): Task | undefined {
  const q = searchKey(query);
  return q === "" ? undefined : tasks.find((t) => searchKey(t.name) === q);
}

/** Whether the picker offers to create `query`: not for an empty input or a name that already exists. */
export function offersCreate(tasks: readonly Task[], query: string): boolean {
  return searchKey(query) !== "" && !sameName(tasks, query);
}

/** How many completed matches the picker shows; the rest are in the management screen (requirements §7.1). */
export const COMPLETED_MATCH_LIMIT = 5;

/**
 * The completed tasks the picker shows for `query`: tasks with exactly that name first, then the newest completion
 * first, at most COMPLETED_MATCH_LIMIT. `total` counts every match. Nothing for an empty query.
 */
export function completedMatches(completed: readonly Task[], query: string): { rows: Task[]; total: number } {
  const q = searchKey(query);
  if (q === "") return { rows: [], total: 0 };
  const exact = (t: Task) => (searchKey(t.name) === q ? 0 : 1);
  const matches = matchingName(completed, query).sort(
    (a, b) => exact(a) - exact(b) || (b.completedAt ?? "").localeCompare(a.completedAt ?? ""),
  );
  return { rows: matches.slice(0, COMPLETED_MATCH_LIMIT), total: matches.length };
}

/** Each group's heading followed by its tasks. `allHeadings` adds the priorities without tasks too. */
export function entriesOf(groups: readonly PriorityGroup[], allHeadings: boolean): TaskListEntry[] {
  const priorities = allHeadings ? PRIORITIES : groups.map((g) => g.priority);
  return priorities.flatMap((priority): TaskListEntry[] => [
    { kind: "heading", key: `heading:${priority}`, priority },
    ...(groups.find((g) => g.priority === priority)?.tasks ?? []).map((task): TaskListEntry => ({
      kind: "task",
      key: task.id,
      task,
    })),
  ]);
}

/** The entry at `from` moved to `to`. Nothing goes above the first heading. */
export function moved(entries: readonly TaskListEntry[], from: number, to: number): TaskListEntry[] {
  if (from === to || from < 0 || from >= entries.length || to < 1 || to >= entries.length) return [...entries];
  const next = [...entries];
  next.splice(to, 0, ...next.splice(from, 1));
  return next;
}

/** Without the headings that have no tasks under them: the list as shown when not dragging. */
export function withoutEmptyHeadings(entries: readonly TaskListEntry[]): TaskListEntry[] {
  return entries.filter((e, i) => e.kind !== "heading" || entries[i + 1]?.kind === "task");
}

/** Where `taskId` is: the heading above it and the tasks under that heading. null when it is not listed. */
export function dropOf(entries: readonly TaskListEntry[], taskId: string): TaskDrop | null {
  const index = entries.findIndex((e) => e.key === taskId);
  let h = index;
  while (h >= 0 && entries[h].kind !== "heading") h--;
  const heading = entries[h];
  if (index < 0 || heading?.kind !== "heading") return null;
  const orderedIds: string[] = [];
  for (let i = h + 1; i < entries.length && entries[i].kind === "task"; i++) orderedIds.push(entries[i].key);
  return { taskId, priority: heading.priority, orderedIds };
}

/**
 * One step up or down for the keyboard (Alt+↑/↓): past a heading the task moves to the neighboring priority. null
 * at the ends.
 */
export function stepDrop(groups: readonly PriorityGroup[], taskId: string, step: -1 | 1): TaskDrop | null {
  const entries = entriesOf(groups, true);
  const from = entries.findIndex((e) => e.key === taskId);
  const to = from + step;
  if (from < 0 || to < 1 || to >= entries.length) return null;
  return dropOf(moved(entries, from, to), taskId);
}
