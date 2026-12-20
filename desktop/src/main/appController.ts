import type { LeaveInfo, PickerState, RunningInfo, StartSessionRequest } from "@shared/ipc";
import type { DesktopStatus } from "@shared/desktopState";
import { t } from "@shared/i18n";
import { DEFAULT_BUFFER_MINUTES, DEFAULT_LEAVE_TIME, type LeaveDefaults } from "@shared/leave";
import type { EndReason } from "@shared/session";
import type { SyncInfo } from "@shared/sync";
import { LeaveScheduleService } from "./leaveScheduleService";
import { SessionService } from "./sessionService";
import { TaskService } from "./taskService";
import { TimerService } from "./timerService";

/** Window operations the controller needs. Implemented with Electron in windowManager.ts. */
export interface WindowPort {
  showPicker(): void;
  closePicker(): void;
  showManagement(): void;
  closeManagement(): void;
  showOverlay(): void;
  hideOverlay(): void;
  showLeave(mode: "warning" | "block"): void;
  closeLeave(): void;
}

export interface LifecyclePort {
  quit(): void;
  relaunch(): void;
  /** Quits and runs the downloaded update installer, which starts the new version. */
  installUpdate(): void;
}

/** none -> warned (5 minutes left) -> blocked (stop time reached) */
type LeavePhase = "none" | "warned" | "blocked";

export type { DesktopStatus };

/** What the PC is doing, written to users/{uid}/state/desktop (requirements D-02). */
export interface StatusSnapshot {
  status: DesktopStatus;
  /** The running task; for "stopped", the task whose session the exit cut short. */
  currentTaskId: string | null;
  currentTaskName: string | null;
  startedAt: Date | null;
  /** When the picker will be shown next (end of the 30-minute session or snooze). */
  nextPromptAt: Date | null;
}

export interface AppControllerOptions {
  intervalMs: number;
  snoozeMs: number;
  testMode: boolean;
  now?: () => Date;
  onStatusChange?: (snapshot: StatusSnapshot) => void;
  /** Runs after the last session is recorded and before quitting (e.g. flush to the server). */
  beforeQuit?: () => Promise<void>;
  syncInfo?: () => SyncInfo;
  /** The tray defaults (settings.json), read each time the picker loads. */
  leaveDefaults?: () => LeaveDefaults;
  /** After the user closes the block screen, it is shown again this much later (default 5 minutes). */
  blockReshowMs?: number;
  /** A screen off at least this long lifts the block: the user has really left (default 30 minutes). */
  blockReleaseMs?: number;
}

const DEFAULT_BLOCK_RESHOW_MS = 5 * 60_000;
const DEFAULT_BLOCK_RELEASE_MS = 30 * 60_000;

/**
 * Top-level orchestrator of the session flow:
 *
 *   picker --start--> running (overlay) --30 min / overlay click--> picker
 *   picker --snooze (Esc / close)--> snoozed --5 min--> picker
 *   any --leave warning--> warning window; --leave stop--> block window
 *   block window --close--> still blocked --5 min--> block window
 *   leave stop with a running session --> overtime session for the same task until screen off / exit / overlay click
 *   blocked --screen off for 30 min or more--> picker without a leave schedule
 *   any --screen off--> session recorded, nothing scheduled --screen on--> picker
 *
 * Every path that ends a session goes through finishSession(), which
 * records the session exactly once.
 */
export class AppController {
  private status: DesktopStatus = "idle";
  private leavePhase: LeavePhase = "none";
  /** Started without a leave time: later pickers open with an empty time until the app restarts. */
  private leaveSkipped = false;
  private intervalTimer: string | null = null;
  private snoozeTimer: string | null = null;
  private blockReshowTimer: string | null = null;
  private shuttingDown = false;
  private started = false;
  private screenOff = false;
  /** Wall-clock time of the last screen off, to measure how long the user was away. */
  private screenOffAt: Date | null = null;
  private nextPromptAt: Date | null = null;
  private readonly leave: LeaveScheduleService;
  private readonly now: () => Date;

  constructor(
    private readonly tasks: TaskService,
    private readonly sessions: SessionService,
    private readonly timer: TimerService,
    private readonly windows: WindowPort,
    private readonly lifecycle: LifecyclePort,
    private readonly options: AppControllerOptions,
  ) {
    this.now = options.now ?? (() => new Date());
    this.leave = new LeaveScheduleService(timer, {
      onWarning: () => this.onLeaveWarning(),
      onStop: () => void this.onLeaveStop(),
    });
  }

  get currentStatus(): DesktopStatus {
    return this.status;
  }

  start(): void {
    this.started = true;
    this.showPicker();
  }

  // -------------------------
  // picker
  // -------------------------

  async getPickerState(): Promise<PickerState> {
    const [tasks, completed, prefs] = await Promise.all([
      this.tasks.listIncomplete(),
      this.tasks.listCompleted(),
      this.tasks.getPreferences(),
    ]);
    const defaults = this.options.leaveDefaults?.() ?? {
      leaveTime: DEFAULT_LEAVE_TIME,
      bufferMinutes: DEFAULT_BUFFER_MINUTES,
    };
    return {
      tasks,
      completed,
      lastSelectedTaskId: prefs.lastSelectedTaskId,
      leave: this.leave.status(),
      leaveInput: this.leaveSkipped ? { ...defaults, leaveTime: null } : defaults,
      testMode: this.options.testMode,
      intervalMs: this.options.intervalMs,
      snoozeMs: this.options.snoozeMs,
      sync: this.syncInfo(),
    };
  }

  /** For the overlay: what is running and until when. */
  getRunningInfo(): RunningInfo | null {
    const current = this.sessions.current;
    if (!current) return null;
    const endsAt = this.nextPromptAt ?? new Date(current.startedAt.getTime() + this.options.intervalMs);
    return {
      taskName: current.taskName,
      startedAt: current.startedAt.toISOString(),
      endsAt: endsAt.toISOString(),
      stopAt: this.leave.status()?.stopAt ?? null,
      overtime: current.overtime,
    };
  }

  /** For the leave warning / block windows. */
  async getLeaveInfo(): Promise<LeaveInfo> {
    const current = this.sessions.current;
    // The overtime session runs while the block screen is up: count it too, as it would be recorded.
    const running = current?.overtime ? this.sessions.peek("completed", this.now()) : null;
    const [task, today] = await Promise.all([
      current ? this.tasks.get(current.taskId).catch(() => null) : Promise.resolve(null),
      this.tasks.todaySummary(running && running.elapsedMinutes > 0 ? running : null),
    ]);
    return { schedule: this.leave.status(), task, today, overtimeRunning: current?.overtime ?? false };
  }

  /**
   * Open the picker on user request (tray / back button). A running
   * session is completed first so its time is not lost.
   */
  async openPicker(): Promise<void> {
    if (this.leavePhase === "blocked") return;
    if (this.sessions.current) {
      this.timer.cancel(this.intervalTimer);
      this.intervalTimer = null;
      await this.finishSession("completed");
    }
    this.showPicker();
  }

  async startSession(req: StartSessionRequest): Promise<void> {
    if (this.leavePhase === "blocked") throw new Error(t().errors.stopTimePassed);
    const task = await this.tasks.get(req.taskId);
    if (task.completed) throw new Error(t().errors.taskAlreadyCompleted);

    if (!this.leave.isScheduled) {
      if (req.leave) {
        this.leave.scheduleLeave(req.leave, this.now());
        this.leavePhase = "none";
      }
      this.leaveSkipped = !req.leave;
    }

    // A session may still be running if the picker was opened from the tray.
    if (this.sessions.current) await this.finishSession("completed");

    await this.tasks.markLastSelected(task.id);
    this.cancelSnooze();
    this.timer.cancel(this.intervalTimer);

    this.windows.closePicker();
    this.sessions.start(task, this.now());
    this.windows.showOverlay();
    this.nextPromptAt = new Date(this.now().getTime() + this.options.intervalMs);
    this.setStatus("running");

    this.intervalTimer = this.timer.start(this.options.intervalMs, () => {
      this.intervalTimer = null;
      void this.onIntervalElapsed();
    });
  }

  snooze(): void {
    if (this.status !== "idle") return;
    this.windows.closePicker();
    this.cancelSnooze();
    this.nextPromptAt = new Date(this.now().getTime() + this.options.snoozeMs);
    this.setStatus("snoozed");
    this.snoozeTimer = this.timer.start(this.options.snoozeMs, () => {
      this.snoozeTimer = null;
      if (this.leavePhase === "blocked") return;
      this.showPicker();
    });
  }

  cancelLeaveSchedule(): void {
    if (this.leavePhase === "blocked") return;
    this.leave.cancel();
    this.leavePhase = "none";
  }

  // -------------------------
  // session end
  // -------------------------

  /** Overlay click: finish the current session and pick the next task (while blocked: only finish the overtime). */
  async completeFromOverlay(): Promise<void> {
    this.timer.cancel(this.intervalTimer);
    this.intervalTimer = null;
    await this.finishSession("completed");
    if (this.leavePhase === "blocked") return;
    this.showPicker();
  }

  private async onIntervalElapsed(): Promise<void> {
    await this.finishSession("interval");
    // After the leave warning, do not start nagging for a new session.
    if (this.leavePhase !== "none") {
      this.setStatus("idle");
      return;
    }
    this.showPicker();
  }

  private async finishSession(reason: EndReason): Promise<void> {
    this.windows.hideOverlay();
    const record = this.sessions.finish(reason, this.now());
    // Record before reporting the new status, so whoever sees "idle" in
    // state/desktop (the Android app) also finds the finished session.
    // An overtime under a minute is the user leaving right after the stop, not work: it is not a session.
    if (!(record?.overtime && record.elapsedMinutes === 0)) await this.tasks.recordSession(record);
    if (this.status === "running") {
      this.nextPromptAt = null;
      this.setStatus("idle");
    }
  }

  // -------------------------
  // leave schedule
  // -------------------------

  private onLeaveWarning(): void {
    // While the screen is off, onScreenOn() checks the times instead.
    if (this.screenOff || this.leavePhase !== "none") return;
    this.leavePhase = "warned";
    this.windows.closePicker();
    this.windows.showLeave("warning");
  }

  dismissWarning(): void {
    if (this.leavePhase === "warned") this.windows.closeLeave();
  }

  private async onLeaveStop(): Promise<void> {
    if (this.screenOff) return;
    this.leavePhase = "blocked";
    this.timer.cancel(this.intervalTimer);
    this.intervalTimer = null;
    this.cancelSnooze();
    const running = this.sessions.current;
    await this.finishSession("leave_stop");
    this.nextPromptAt = null;
    this.setStatus("leave_blocked");
    this.windows.closePicker();
    this.windows.closeManagement();
    this.windows.closeLeave();
    if (running) {
      // Work often goes on past the stop time: keep counting it for the same task, marked as overtime.
      // No 30-minute mark: it ends at screen off, app exit or an overlay click.
      this.sessions.start({ id: running.taskId, name: running.taskName }, this.now(), { overtime: true });
      this.windows.showOverlay();
    }
    this.windows.showLeave("block");
  }

  /**
   * The user closed the block screen. The app stays blocked (no picker, no
   * session) and the block screen comes back after a while.
   */
  closeBlock(): void {
    if (this.leavePhase !== "blocked") return;
    this.windows.closeLeave();
    this.cancelBlockReshow();
    this.blockReshowTimer = this.timer.start(this.options.blockReshowMs ?? DEFAULT_BLOCK_RESHOW_MS, () => {
      this.blockReshowTimer = null;
      if (this.leavePhase === "blocked" && !this.screenOff) this.windows.showLeave("block");
    });
  }

  // -------------------------
  // screen off / on
  // -------------------------

  /**
   * The screen blanked or locked, or the system is suspending: the user has
   * left. The running session ends here and nothing is shown until the
   * screen is back (like Android's focus screen).
   */
  async onScreenOff(): Promise<void> {
    if (!this.started || this.screenOff || this.shuttingDown) return;
    this.screenOff = true;
    this.screenOffAt = this.now();
    this.timer.cancel(this.intervalTimer);
    this.intervalTimer = null;
    this.cancelSnooze();
    this.cancelBlockReshow();
    await this.finishSession("screen_off");
    if (this.status === "snoozed") {
      this.nextPromptAt = null;
      this.setStatus("idle");
    }
  }

  /** The screen is back (unlocked, or resumed without a lock): ask what to work on next. */
  onScreenOn(): void {
    if (!this.screenOff || this.shuttingDown) return;
    this.screenOff = false;
    const now = this.now();
    const awayMs = this.screenOffAt ? now.getTime() - this.screenOffAt.getTime() : 0;
    this.screenOffAt = null;

    if (this.leavePhase === "blocked") {
      if (awayMs < (this.options.blockReleaseMs ?? DEFAULT_BLOCK_RELEASE_MS)) {
        // A short break does not lift the block, even if the block screen was closed.
        this.windows.showLeave("block");
        return;
      }
      // Away long enough: the user has left, so start over without a schedule (like P-03).
      this.leave.cancel();
      this.leavePhase = "none";
      this.windows.closeLeave();
      this.showPicker();
      return;
    }

    const schedule = this.leave.current;
    if (schedule && schedule.stopAt.getTime() <= now.getTime()) {
      // The stop time passed while away: the user stopped in time, so start over without a schedule.
      this.leave.cancel();
      this.leavePhase = "none";
      this.windows.closeLeave();
    } else if (schedule) {
      this.leave.rearm(now);
      if (schedule.warnAt.getTime() <= now.getTime()) this.leavePhase = "warned";
    }

    // Same as the 30-minute mark: after the warning, show it again instead of the picker.
    if (this.leavePhase === "warned") {
      this.windows.closePicker();
      this.windows.showLeave("warning");
      return;
    }
    this.showPicker();
  }

  // -------------------------
  // navigation
  // -------------------------

  openManagement(): void {
    if (this.leavePhase === "blocked") return;
    this.windows.closePicker();
    this.windows.showManagement();
  }

  /** Back button / close on the management window. */
  backToPicker(): void {
    this.windows.closeManagement();
    if (this.leavePhase === "blocked") return;
    if (this.sessions.current) return; // keep the running session; the overlay is still there
    this.showPicker();
  }

  // -------------------------
  // lifecycle
  // -------------------------

  async exit(): Promise<void> {
    await this.shutdown();
    this.lifecycle.quit();
  }

  /** `beforeRelaunch` runs after the session is recorded (e.g. sign out). */
  async restart(beforeRelaunch?: () => Promise<void>): Promise<void> {
    await this.shutdown();
    await beforeRelaunch?.();
    this.lifecycle.relaunch();
  }

  /** Like exit(), but the installer of a downloaded update runs after the session is recorded. */
  async installUpdate(): Promise<void> {
    await this.shutdown();
    this.lifecycle.installUpdate();
  }

  private async shutdown(): Promise<void> {
    if (this.shuttingDown) return;
    this.shuttingDown = true;
    this.timer.cancelAll();
    // Copied before finishSession() clears it, so Android can show which task was cut short.
    const interrupted = this.sessions.current ? { ...this.sessions.current } : null;
    await this.finishSession("app_exit");
    this.nextPromptAt = null;
    this.setStatus("stopped", interrupted);
    try {
      await this.options.beforeQuit?.();
    } catch (error) {
      console.error("beforeQuit failed:", error);
    }
  }

  get isShuttingDown(): boolean {
    return this.shuttingDown;
  }

  private showPicker(): void {
    this.cancelSnooze();
    if (!this.sessions.current) this.nextPromptAt = null;
    this.setStatus(this.sessions.current ? "running" : "idle");
    this.windows.closeManagement();
    this.windows.showPicker();
  }

  syncInfo(): SyncInfo {
    return this.options.syncInfo?.() ?? { status: "local", email: null };
  }

  /**
   * The task fields carry the running session, or for "stopped" the session the exit cut short
   * (`interrupted`); otherwise they are null.
   */
  private setStatus(
    status: DesktopStatus,
    interrupted: { taskId: string; taskName: string; startedAt: Date } | null = null,
  ): void {
    this.status = status;
    const session = status === "running" ? this.sessions.current : status === "stopped" ? interrupted : null;
    this.options.onStatusChange?.({
      status,
      currentTaskId: session?.taskId ?? null,
      currentTaskName: session?.taskName ?? null,
      startedAt: session?.startedAt ?? null,
      nextPromptAt: this.nextPromptAt,
    });
  }

  private cancelSnooze(): void {
    this.timer.cancel(this.snoozeTimer);
    this.snoozeTimer = null;
  }

  private cancelBlockReshow(): void {
    this.timer.cancel(this.blockReshowTimer);
    this.blockReshowTimer = null;
  }
}
