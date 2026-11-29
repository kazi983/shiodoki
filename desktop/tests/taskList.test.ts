import { describe, expect, test } from "vitest";
import type { Task } from "@shared/task";
import {
  COMPLETED_MATCH_LIMIT,
  completedMatches,
  dropOf,
  entriesOf,
  groupTasks,
  matchingName,
  moved,
  offersCreate,
  sameName,
  stepDrop,
  withoutEmptyHeadings,
} from "@shared/taskList";

function task(id: string, priority: Task["priority"] = "NOW"): Task {
  return {
    id,
    name: id,
    memo: "",
    priority,
    completed: false,
    completedAt: null,
    deleted: false,
    totalMinutes: 0,
    sessionCount: 0,
    createdAt: "2026-10-01T00:00:00.000Z",
    updatedAt: "2026-10-01T00:00:00.000Z",
    updatedBy: "desktop",
  };
}

const groups = groupTasks([task("n1"), task("n2"), task("s1", "SOMEDAY")]);
const keys = (entries: { key: string }[]) => entries.map((e) => e.key);

describe("task list entries", () => {
  test("headings of the groups with their tasks; all headings while dragging", () => {
    expect(keys(entriesOf(groups, false))).toEqual(["heading:NOW", "n1", "n2", "heading:SOMEDAY", "s1"]);
    expect(keys(entriesOf(groups, true))).toEqual([
      "heading:NOW",
      "n1",
      "n2",
      "heading:ROUTINE",
      "heading:SOONER",
      "heading:ANYTIME",
      "heading:SOMEDAY",
      "s1",
      "heading:BREAK",
      "heading:INBOX",
    ]);
  });

  test("a task moved past a heading lands under it; nothing goes above the first heading", () => {
    const entries = entriesOf(groups, true);
    const next = moved(entries, 2, 3);
    expect(keys(next).slice(0, 4)).toEqual(["heading:NOW", "n1", "heading:ROUTINE", "n2"]);
    expect(dropOf(next, "n2")).toEqual({ taskId: "n2", priority: "ROUTINE", orderedIds: ["n2"] });
    expect(dropOf(next, "n1")).toEqual({ taskId: "n1", priority: "NOW", orderedIds: ["n1"] });
    expect(keys(moved(entries, 1, 0))).toEqual(keys(entries));
    expect(dropOf(entries, "missing")).toBeNull();
  });

  test("Alt+arrow steps one line, into the neighboring priority past a heading", () => {
    expect(stepDrop(groups, "n1", 1)).toEqual({ taskId: "n1", priority: "NOW", orderedIds: ["n2", "n1"] });
    expect(stepDrop(groups, "n2", 1)).toEqual({ taskId: "n2", priority: "ROUTINE", orderedIds: ["n2"] });
    expect(stepDrop(groups, "s1", -1)).toEqual({ taskId: "s1", priority: "ANYTIME", orderedIds: ["s1"] });
    expect(stepDrop(groups, "n1", -1)).toBeNull();
    expect(stepDrop(groups, "s1", 1)).toEqual({ taskId: "s1", priority: "BREAK", orderedIds: ["s1"] });
  });

  test("after a drop only the headings with tasks stay", () => {
    const dropped = moved(entriesOf(groups, true), 2, 3);
    expect(keys(withoutEmptyHeadings(dropped))).toEqual([
      "heading:NOW",
      "n1",
      "heading:ROUTINE",
      "n2",
      "heading:SOMEDAY",
      "s1",
    ]);
  });
});

describe("picker search (requirements §7.1)", () => {
  const named = (id: string, name: string) => ({ ...task(id), name, memo: "review notes" });
  const tasks = [named("a", "Code Review"), named("b", "Write docs"), named("c", "review PR #12")];
  const ids = (list: Task[]) => list.map((t) => t.id);

  test("matches the name by a trimmed, case-insensitive substring, not the memo", () => {
    expect(ids(matchingName(tasks, "  REVIEW "))).toEqual(["a", "c"]);
    expect(ids(matchingName(tasks, "notes"))).toEqual([]);
    expect(ids(matchingName(tasks, "   "))).toEqual(["a", "b", "c"]);
  });

  test("offers to create unless the input is empty or a task has exactly that name", () => {
    expect(offersCreate(tasks, "review")).toBe(true);
    expect(offersCreate(tasks, " write DOCS ")).toBe(false);
    expect(offersCreate(tasks, "  ")).toBe(false);
    expect(offersCreate([], "new")).toBe(true);
  });

  test("finds the first task with exactly that name", () => {
    expect(sameName(tasks, " code REVIEW ")?.id).toBe("a");
    expect(sameName(tasks, "review")).toBeUndefined();
    expect(sameName(tasks, "  ")).toBeUndefined();
  });

  describe("completed matches", () => {
    const done = (id: string, name: string, day: number) => ({
      ...named(id, name),
      completed: true,
      completedAt: `2026-11-${String(day).padStart(2, "0")}T00:00:00.000Z`,
    });

    test("newest completion first, nothing for an empty input", () => {
      const list = [done("old", "Report draft", 1), done("new", "Monthly report", 20), done("x", "Docs", 25)];
      expect(completedMatches(list, "report")).toEqual({ rows: [list[1], list[0]], total: 2 });
      expect(completedMatches(list, "  ")).toEqual({ rows: [], total: 0 });
    });

    test("at most the limit, exact names first so they are never cut off", () => {
      const list = [done("exact", "Report", 1), ...[2, 3, 4, 5, 6, 7].map((d) => done(`r${d}`, `Report ${d}`, d))];
      const { rows, total } = completedMatches(list, "report");
      expect(total).toBe(7);
      expect(ids(rows)).toEqual(["exact", "r7", "r6", "r5", "r4"]);
      expect(rows).toHaveLength(COMPLETED_MATCH_LIMIT);
    });
  });
});
