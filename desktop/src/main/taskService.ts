import { randomUUID } from "node:crypto";
import { t } from "@shared/i18n";
import { startOfWorkDay, summarizeSessions, type DaySummary, type SessionRecord } from "@shared/session";
import {
  compareTasks,
  compareTasksForManagement,
  endSortOrder,
  isPriority,
  normalizeTaskInput,
  reorderPatches,
  SORT_ORDER_STEP,
  type Priority,
  type Task,
  type TaskDrop,
  type TaskInput,
  type TaskPatch,
} from "@shared/task";
import type { Preferences, TaskRepository } from "./taskRepository";

const INPUT_FIELDS = ["name", "priority", "memo"] as const;

/**
 * Task use cases. Every mutation notifies `onChanged` so open windows
 * can refresh.
 */
export class TaskService {
  constructor(
    private readonly repo: TaskRepository,
    private readonly onChanged: () => void = () => {},
    private readonly now: () => Date = () => new Date(),
  ) {}

  async listIncomplete(): Promise<Task[]> {
    const tasks = await this.repo.listTasks();
    return tasks.filter((t) => !t.deleted && !t.completed).sort(compareTasks);
  }

  /** Completed tasks, newest completion first: the picker searches them too (requirements §7.1). */
  async listCompleted(): Promise<Task[]> {
    const tasks = await this.repo.listTasks();
    return tasks
      .filter((t) => !t.deleted && t.completed)
      .sort((a, b) => (b.completedAt ?? "").localeCompare(a.completedAt ?? ""));
  }

  async listAll(): Promise<Task[]> {
    const tasks = await this.repo.listTasks();
    return tasks.filter((t) => !t.deleted).sort(compareTasksForManagement);
  }

  async get(id: string): Promise<Task> {
    const task = await this.repo.getTask(id);
    if (!task || task.deleted) throw new Error(t().errors.taskNotFound);
    return task;
  }

  async add(input: TaskInput): Promise<Task> {
    const v = normalizeTaskInput(input);
    const date = this.now();
    const now = date.toISOString();
    const task: Task = {
      id: randomUUID(),
      name: v.name,
      memo: v.memo,
      priority: v.priority,
      completed: false,
      completedAt: null,
      deleted: false,
      totalMinutes: 0,
      sessionCount: 0,
      createdAt: now,
      updatedAt: now,
      updatedBy: "desktop",
      // New tasks go to the end of their priority (requirements §5.5).
      sortOrder: endSortOrder(await this.repo.listTasks(), v.priority, date),
    };
    await this.repo.createTask(task);
    this.onChanged();
    return task;
  }

  /** Write only the given fields, validated together with the stored values of the others. */
  async update(id: string, patch: Partial<TaskInput>): Promise<Task> {
    const current = await this.get(id);
    const v = normalizeTaskInput({ name: current.name, priority: current.priority, memo: current.memo, ...patch });
    const fields = INPUT_FIELDS.filter((field) => patch[field] !== undefined);
    if (fields.length === 0) return current;
    const write = Object.fromEntries(fields.map((field) => [field, v[field]])) as TaskPatch;
    // A task moved to another priority goes to the end of it (requirements §5.5).
    if (v.priority !== current.priority) {
      write.sortOrder = endSortOrder(await this.repo.listTasks(), v.priority, this.now(), id);
    }
    await this.repo.updateTask(id, write);
    this.onChanged();
    return this.get(id);
  }

  /**
   * A task dropped after a drag. With `keepPosition` false (the completed rows of the management table) only the
   * priority changes, and the task goes to the end of it. Returns whether anything was written.
   */
  async move(drop: TaskDrop, keepPosition: boolean): Promise<boolean> {
    if (!isPriority(drop.priority)) throw new Error(t().validation.invalidPriority);
    const tasks = await this.repo.listTasks();
    const task = await this.get(drop.taskId);
    const now = this.now();
    let patches = new Map<string, TaskPatch>();
    if (keepPosition) patches = reorderPatches(tasks, task.id, drop.priority, drop.orderedIds, now);
    else if (drop.priority !== task.priority) {
      patches.set(task.id, { priority: drop.priority, sortOrder: endSortOrder(tasks, drop.priority, now, task.id) });
    }
    if (patches.size === 0) return false;
    for (const [id, patch] of patches) await this.repo.updateTask(id, patch);
    this.onChanged();
    return true;
  }

  /**
   * Move every open task of `from` to the end of `to`, keeping their order. Completed tasks stay. Returns how many
   * moved. Used once by the tray item that moves NOW to INBOX (requirements v0.35).
   */
  async moveAll(from: Priority, to: Priority): Promise<number> {
    const tasks = await this.repo.listTasks();
    const moving = tasks.filter((t) => !t.deleted && !t.completed && t.priority === from).sort(compareTasks);
    if (moving.length === 0 || from === to) return 0;
    const start = endSortOrder(tasks, to, this.now());
    for (const [i, task] of moving.entries()) {
      await this.repo.updateTask(task.id, { priority: to, sortOrder: start + i * SORT_ORDER_STEP });
    }
    this.onChanged();
    return moving.length;
  }

  async complete(id: string): Promise<void> {
    await this.get(id);
    await this.repo.updateTask(id, { completed: true, completedAt: this.now().toISOString() });
    this.onChanged();
  }

  /**
   * Back to the open tasks. With `priority` the task also moves to the end of it, in the same write, so it never
   * stays reopened in its old category when the move fails (requirements §7.1).
   */
  async reopen(id: string, priority?: Priority): Promise<void> {
    await this.get(id);
    const patch: TaskPatch = { completed: false, completedAt: null };
    if (priority !== undefined) {
      if (!isPriority(priority)) throw new Error(t().validation.invalidPriority);
      patch.priority = priority;
      patch.sortOrder = endSortOrder(await this.repo.listTasks(), priority, this.now(), id);
    }
    await this.repo.updateTask(id, patch);
    this.onChanged();
  }

  async remove(id: string): Promise<void> {
    await this.get(id);
    await this.repo.updateTask(id, { deleted: true });
    this.onChanged();
  }

  async recordSession(session: SessionRecord | null): Promise<void> {
    if (!session) return;
    await this.repo.recordSession(session);
    this.onChanged();
  }

  /** Time worked per task since the start of the work day; `running` adds a session not recorded yet. */
  async todaySummary(running: SessionRecord | null = null): Promise<DaySummary> {
    const sessions = await this.repo.listSessionsSince(startOfWorkDay(this.now()));
    return summarizeSessions(running ? [...sessions, running] : sessions);
  }

  async getPreferences(): Promise<Preferences> {
    return this.repo.getPreferences();
  }

  async markLastSelected(id: string): Promise<void> {
    await this.repo.setPreferences({ lastSelectedTaskId: id });
  }
}
