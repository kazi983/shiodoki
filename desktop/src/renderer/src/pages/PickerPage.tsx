import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type CSSProperties,
  type KeyboardEvent,
  type ReactNode,
} from "react";
import { t } from "@shared/i18n";
import type { PickerState } from "@shared/ipc";
import { BUFFER_OPTIONS, buildLeaveSchedule, formatHHMM, normalizeTimeInput } from "@shared/leave";
import { DEFAULT_PRIORITY, PRIORITIES, PRIORITY_META, formatDuration, type Priority, type Task } from "@shared/task";
import {
  completedMatches,
  groupTasks,
  matchingName,
  offersCreate,
  sameName,
  type TaskListEntry,
} from "@shared/taskList";
import { alertError } from "../errors";
import { ChevronUpIcon, ClockIcon, EditIcon, PlayIcon, PlusIcon, PowerIcon, SnoozeIcon } from "../icons";
import { SyncBadge } from "../SyncBadge";
import { TaskDragContext, useSortableLine, useTaskDrag } from "../taskDrag";
import { useNow } from "../useNow";

/** "30分" / "5秒" (TASK_MODE=test uses seconds). */
function durationLabel(ms: number): string {
  const { units } = t();
  return ms >= 60_000 ? units.minutes(Math.round(ms / 60_000)) : units.seconds(Math.round(ms / 1000));
}

/** Stop time for the leave inputs, or null while the time is incomplete. */
function previewStop(leaveTime: string, bufferMinutes: number, now: Date): string | null {
  try {
    return formatHHMM(buildLeaveSchedule({ leaveTime, bufferMinutes }, now).stopAt);
  } catch {
    return null;
  }
}

/** The create row's key among the task ids the arrow keys move through. */
const CREATE_KEY = "create-row";

/** DOM id of a task option, for the input's aria-activedescendant. */
const optionId = (taskId: string) => `option-${taskId}`;

/** Categories collapsed into bars below the main list, top to bottom (requirements §7.1). */
const FOLDED = ["INBOX", "ROUTINE"] as const satisfies readonly Priority[];
type Folded = (typeof FOLDED)[number];
type FoldState = Record<Folded, boolean>;
const ALL_CLOSED: FoldState = { INBOX: false, ROUTINE: false };
const isFolded = (p: Priority | undefined): p is Folded => FOLDED.some((f) => f === p);
/** DOM id of a folded category's list. */
const foldListId = (f: Folded) => `picker-${f.toLowerCase()}`;
/** DOM id of the completed matches' list. */
const COMPLETED_LIST_ID = "picker-completed";

/** "Quick Start": asks what to work on next. */
export function PickerPage() {
  const [state, setState] = useState<PickerState | null>(null);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [newName, setNewName] = useState("");
  // The category of the next added task; back to INBOX after each add (requirements §5.5).
  const [addPriority, setAddPriority] = useState<Priority>(DEFAULT_PRIORITY);
  // INBOX and ROUTINE are collapsed below the list; they close each time the picker opens (requirements §7.1).
  const [foldOpen, setFoldOpen] = useState<FoldState>(ALL_CLOSED);
  const resetFolds = useRef(true);
  const selectedRef = useRef<string | null>(null);
  // While searching, the create row can be the selected row instead of a task (requirements §7.1).
  const [createActive, setCreateActive] = useState(false);
  // The selection and open bars before the search started, restored when the input is cleared.
  const preSearch = useRef<{ id: string | null; foldOpen: FoldState } | null>(null);
  // What Esc does right now: clear the input, or snooze.
  const escape = useRef(() => {});
  const [leaveTime, setLeaveTime] = useState("");
  const [bufferMinutes, setBufferMinutes] = useState(0);
  // The leave inputs are filled once per picker window, so a later reload never overwrites what the user typed.
  const leaveInputFilled = useRef(false);
  const [busy, setBusy] = useState(false);
  const inputRef = useRef<HTMLInputElement>(null);
  const listRef = useRef<HTMLDivElement>(null);
  // The main list and the folded lists, to find the selected row in any of them.
  const listsRef = useRef<HTMLDivElement>(null);
  // The first selection and a task just added are centered in the list; other selections only scroll into view.
  const firstSelectionShown = useRef(false);
  const centerTaskId = useRef<string | null>(null);
  const now = useNow(10_000);
  const { common, picker: text, priority } = t();

  const load = useCallback(async (selectId?: string) => {
    const next = await window.api.picker.getState();
    setState(next);
    if (!leaveInputFilled.current) {
      leaveInputFilled.current = true;
      setLeaveTime(next.leaveInput.leaveTime ?? "");
      setBufferMinutes(next.leaveInput.bufferMinutes);
    }
    const ids = next.tasks.map((t) => t.id);
    const current = selectedRef.current;
    let id: string | null = ids[0] ?? null;
    if (selectId && ids.includes(selectId)) id = selectId;
    else if (current && ids.includes(current)) id = current;
    else if (next.lastSelectedTaskId && ids.includes(next.lastSelectedTaskId)) id = next.lastSelectedTaskId;
    selectedRef.current = id;
    setSelectedId(id);
    // A newly opened picker starts with the bars closed, except the one holding the selected task.
    if (resetFolds.current) {
      resetFolds.current = false;
      const p = next.tasks.find((t) => t.id === id)?.priority;
      setFoldOpen(isFolded(p) ? { ...ALL_CLOSED, [p]: true } : ALL_CLOSED);
    }
  }, []);

  useEffect(() => {
    document.title = "Quick Start";
    void load();
    inputRef.current?.focus();
    const offChanged = window.api.tasks.onChanged(() => void load());
    const offRefresh = window.api.picker.onRefresh(() => {
      resetFolds.current = true;
      setAddPriority(DEFAULT_PRIORITY);
      void load();
      inputRef.current?.focus();
    });
    return () => {
      offChanged();
      offRefresh();
    };
  }, [load]);

  // Esc: clear the search, or remind me again later.
  useEffect(() => {
    const onKey = (e: globalThis.KeyboardEvent) => {
      if (e.key === "Escape" && !e.isComposing) escape.current();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const tasks = useMemo(() => state?.tasks ?? [], [state]);
  const completed = useMemo(() => state?.completed ?? [], [state]);
  // The input filters every list by name; an empty input shows everything (requirements §7.1).
  const searching = newName.trim() !== "";
  // Completed tasks are only shown while searching, below the bars (requirements §7.1).
  const done = useMemo(() => completedMatches(completed, newName), [completed, newName]);
  const selected = [...tasks, ...done.rows].find((t) => t.id === selectedId) ?? null;
  const mainTasks = useMemo(() => tasks.filter((t) => !isFolded(t.priority)), [tasks]);
  const mainMatches = useMemo(() => matchingName(mainTasks, newName), [mainTasks, newName]);
  // The rows each bar shows: all its tasks, or only its matches while searching.
  const foldRows = useMemo(() => {
    const byFold = (f: Folded) =>
      matchingName(
        tasks.filter((t) => t.priority === f),
        newName,
      );
    return { INBOX: byFold("INBOX"), ROUTINE: byFold("ROUTINE") } satisfies Record<Folded, Task[]>;
  }, [tasks, newName]);
  const showCreate = offersCreate(tasks, newName);
  const creating = showCreate && createActive;
  // A bar opens by itself while it has matches; its own open state comes back when the search ends.
  const expanded = useMemo<FoldState>(
    () => (searching ? { INBOX: foldRows.INBOX.length > 0, ROUTINE: foldRows.ROUTINE.length > 0 } : foldOpen),
    [searching, foldRows, foldOpen],
  );
  // Arrow keys move through the rows on screen: a bar's rows only while it is open, then the completed matches.
  const navTasks = useMemo(
    () => [...mainMatches, ...FOLDED.flatMap((f) => (expanded[f] ? foldRows[f] : [])), ...done.rows],
    [expanded, mainMatches, foldRows, done],
  );

  // A task changed elsewhere can leave the selection on a row the search hides: select what Enter would act on.
  useEffect(() => {
    if (!searching || (createActive ? showCreate : navTasks.some((t) => t.id === selectedId))) return;
    const first = navTasks[0];
    setCreateActive(!first);
    if (first) {
      selectedRef.current = first.id;
      setSelectedId(first.id);
    }
  }, [searching, createActive, showCreate, navTasks, selectedId]);

  // A selected task in a bar (just added, or picked by arrow keys) must be visible. A completed task is not in a bar.
  const selectedPriority = selected?.completed ? undefined : selected?.priority;
  const selectedFold = isFolded(selectedPriority) ? selectedPriority : null;
  useEffect(() => {
    if (selectedFold) setFoldOpen((open) => (open[selectedFold] ? open : { ...open, [selectedFold]: true }));
  }, [selectedId, selectedFold]);

  useEffect(() => {
    if (selectedId === null) return;
    // Not rendered yet (the bar opens in the next render): wait for `expanded` to change.
    const row = listsRef.current?.querySelector('[aria-selected="true"]');
    if (!row) return;
    const first = !firstSelectionShown.current;
    firstSelectionShown.current = true;
    const added = selectedId === centerTaskId.current;
    if (added) centerTaskId.current = null;
    // The list opens already centered, without an animation.
    row.scrollIntoView({ block: first || added ? "center" : "nearest", behavior: added ? "smooth" : "auto" });
  }, [selectedId, expanded]);

  const select = (id: string | null) => {
    selectedRef.current = id;
    setSelectedId(id);
  };
  const lastTask = tasks.find((t) => t.id === state?.lastSelectedTaskId) ?? null;
  const intervalLabel = durationLabel(state?.intervalMs ?? 30 * 60_000);
  const snoozeLabel = durationLabel(state?.snoozeMs ?? 5 * 60_000);
  // INBOX and ROUTINE have their own collapsed lists below; while dragging, their headings still show as drop targets.
  const groups = useMemo(() => groupTasks(mainMatches), [mainMatches]);
  // A row dragged under another heading changes priority (requirements §5.5). Not while searching, like management.
  const drag = useTaskDrag(groups, (drop) => window.api.tasks.move(drop, true), !searching);

  async function run(action: () => Promise<void>) {
    if (busy) return;
    setBusy(true);
    try {
      await action();
    } catch (error) {
      await alertError(error);
    } finally {
      setBusy(false);
    }
  }

  /** Start `task`; a completed one goes back to the chosen chip category first (requirements §7.1). */
  async function begin(task: Task) {
    if (task.completed) await window.api.tasks.reopen(task.id, addPriority);
    // An empty time means working without a leave schedule.
    const leave =
      state?.leave || !leaveTime.trim() ? undefined : { leaveTime: normalizeTimeInput(leaveTime), bufferMinutes };
    await window.api.picker.startSession({ taskId: task.id, leave });
  }

  const addTask = () =>
    run(async () => {
      if (!newName.trim()) return;
      // A completed task with this name: reopen it, so its time stays on one task, or create a new one anyway.
      const same = sameName(completed, newName);
      if (same) {
        const choice = await window.api.dialog.choose(common.sameNameTitle, common.sameNameMessage(same.name), [
          text.reopenAndStart,
          common.createNew,
        ]);
        if (choice < 0) return;
        if (choice === 0) return begin(same);
      }
      const task = await window.api.tasks.add({ name: newName, priority: addPriority, memo: "" });
      setNewName("");
      setAddPriority(DEFAULT_PRIORITY);
      // The search ends with the new task selected, not the one from before the search.
      setCreateActive(false);
      if (preSearch.current) setFoldOpen(preSearch.current.foldOpen);
      preSearch.current = null;
      centerTaskId.current = task.id;
      await load(task.id);
    });

  const startSession = (task: Task | null) =>
    run(async () => {
      if (!task) {
        await window.api.dialog.alert(text.notSelectedTitle, text.notSelectedMessage);
        return;
      }
      const confirmed = task.completed
        ? await window.api.dialog.confirm(
            text.reopenAndStart,
            text.reopenStartConfirm(task.name, PRIORITY_META[addPriority].shortName),
          )
        : await window.api.dialog.confirm(text.startTitle, text.startConfirm(task.name));
      if (confirmed) await begin(task);
    });

  const completeTask = (task: Task | null) =>
    run(async () => {
      if (!task || task.completed) return;
      if (!(await window.api.dialog.confirm(text.completeTitle, text.completeConfirm(task.name)))) return;
      await window.api.tasks.complete(task.id);
    });

  const changeLeave = () =>
    run(async () => {
      if (state?.leave) {
        setLeaveTime(formatHHMM(new Date(state.leave.leaveAt)));
        setBufferMinutes(state.leave.bufferMinutes);
      }
      await window.api.picker.cancelLeaveSchedule();
      await load();
    });

  const exitApp = () =>
    run(async () => {
      if (await window.api.dialog.confirm(common.quit, common.quitConfirm)) await window.api.nav.exit();
    });

  /**
   * Move an INBOX task to the end of another category (the chips under the INBOX list). The next INBOX task is
   * selected, so the INBOX can be sorted one chip press after another (requirements §7.1).
   */
  const sortTask = (task: Task, priority: Priority) =>
    run(async () => {
      // Selected before the move: the moved task would otherwise stay selected in the main list and scroll to it.
      select(nextInboxTask(foldRows.INBOX, task.id)?.id ?? mainTasks[0]?.id ?? null);
      await window.api.tasks.move({ taskId: task.id, priority, orderedIds: [task.id] }, false);
    });

  /**
   * A category chip (or Alt+1..7) also shows that category: its heading at the top of the main list, or its bar
   * opened. Nothing moves for a category without tasks; while searching, the bars follow the matches.
   */
  function revealCategory(p: Priority) {
    if (isFolded(p)) {
      if (!searching && foldRows[p].length > 0) setFoldOpen((open) => (open[p] ? open : { ...open, [p]: true }));
      return;
    }
    const list = listRef.current;
    const heading = list?.querySelector(`[data-priority="${p}"]`);
    if (!list || !heading) return;
    const top = heading.getBoundingClientRect().top - list.getBoundingClientRect().top;
    list.scrollBy({ top, behavior: "smooth" });
  }

  function chooseCategory(p: Priority) {
    setAddPriority(p);
    revealCategory(p);
  }

  const toggleFold = (f: Folded) => {
    // While searching, a bar follows its matches.
    if (searching) return;
    // Closing hides the selected task in it, so the selection goes back to the main list.
    if (foldOpen[f] && selectedFold === f) select(mainTasks[0]?.id ?? null);
    setFoldOpen({ ...foldOpen, [f]: !foldOpen[f] });
  };

  /**
   * Typing selects the first match (main list, then INBOX, then ROUTINE). Without an open match it selects a
   * completed task with exactly that name (the newest), else the create row: a partial match more likely means a new
   * task.
   */
  function changeQuery(value: string) {
    const wasSearching = searching;
    const nowSearching = value.trim() !== "";
    if (!wasSearching && nowSearching) preSearch.current = { id: selectedRef.current, foldOpen };
    setNewName(value);
    if (nowSearching) {
      const first =
        [mainTasks, ...FOLDED.map((f) => tasks.filter((t) => t.priority === f))]
          .map((list) => matchingName(list, value)[0])
          .find((task) => task !== undefined) ?? sameName(completed, value);
      setCreateActive(!first);
      if (first) select(first.id);
    } else if (wasSearching) {
      // Back to the selection from before the search, so Enter on the empty input still resumes it.
      const saved = preSearch.current;
      preSearch.current = null;
      setCreateActive(false);
      if (saved) {
        setFoldOpen(saved.foldOpen);
        if (saved.id && tasks.some((t) => t.id === saved.id)) select(saved.id);
      }
    }
  }

  useEffect(() => {
    escape.current = newName ? () => changeQuery("") : () => void window.api.picker.snooze();
  });

  /** One row up or down; the create row comes first, and only the input can reach it. */
  function moveSelection(step: -1 | 1, withCreate: boolean) {
    const keys = [...(withCreate && showCreate ? [CREATE_KEY] : []), ...navTasks.map((t) => t.id)];
    const index = keys.indexOf((creating ? CREATE_KEY : selectedId) ?? "");
    const next = keys[index < 0 ? 0 : Math.min(Math.max(index + step, 0), keys.length - 1)];
    if (!next) return;
    setCreateActive(next === CREATE_KEY);
    if (next !== CREATE_KEY) select(next);
  }

  function onListKeyDown(e: KeyboardEvent<HTMLDivElement>) {
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      e.preventDefault();
      moveSelection(e.key === "ArrowDown" ? 1 : -1, false);
    } else if (e.key === "Enter") {
      e.preventDefault();
      void startSession(selected);
    } else if (e.key === "Backspace" || e.key === "Delete") {
      e.preventDefault();
      void completeTask(selected);
    }
  }

  function onInputKeyDown(e: KeyboardEvent<HTMLInputElement>) {
    // Alt+1..7 picks the category chip with that number (the display order).
    const digit = /^Digit(\d)$/.exec(e.code);
    const chosen = digit ? PRIORITIES[Number(digit[1]) - 1] : undefined;
    if (e.altKey && chosen) {
      e.preventDefault();
      chooseCategory(chosen);
      return;
    }
    // The IME uses the arrow keys and Enter while composing.
    if (e.nativeEvent.isComposing) return;
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      e.preventDefault();
      moveSelection(e.key === "ArrowDown" ? 1 : -1, true);
    } else if (e.key === "Enter") {
      e.preventDefault();
      // Shift+Enter always creates, even when a task has that name. Enter acts on the selected row: on an empty
      // input that is the selected task (the previous one by default).
      if (e.shiftKey || creating) void addTask();
      else void startSession(selected);
    }
  }

  const stopPreview = state?.leave
    ? formatHHMM(new Date(state.leave.stopAt))
    : previewStop(leaveTime, bufferMinutes, now);

  return (
    <main className="picker">
      <div className="topbar">
        <SyncBadge />
        {state?.testMode && <span className="test-badge">TEST MODE</span>}
        <span className="clock">{formatHHMM(now)}</span>
      </div>

      <header className="picker-header">
        <h1>{text.title}</h1>
        <p className="sub">{text.subtitle(intervalLabel)}</p>
      </header>

      {lastTask && (
        <button type="button" className="resume-card" onClick={() => void startSession(lastTask)} disabled={busy}>
          <span className="resume-play">
            <PlayIcon />
          </span>
          <span className="resume-body">
            <span className="resume-label">{text.resumeLabel}</span>
            <span className="resume-name ellipsis">{lastTask.name}</span>
            <span className="resume-meta">
              {text.resumeMeta(formatDuration(lastTask.totalMinutes), lastTask.sessionCount)}
            </span>
          </span>
          {selectedId === lastTask.id && !searching && (
            <span className="resume-kbd" title={text.resumeKbdTitle}>
              Enter
            </span>
          )}
        </button>
      )}

      <section className="leave-row" aria-label={text.leaveSchedule}>
        <ClockIcon />
        {state?.leave ? (
          <>
            <span>
              {text.leaveAtSet(
                <span key="time" className="mono">
                  {formatHHMM(new Date(state.leave.leaveAt))}
                </span>,
                state.leave.bufferMinutes,
              )}
            </span>
            <button type="button" className="link-btn" onClick={changeLeave}>
              {text.change}
            </button>
          </>
        ) : (
          <>
            <label>
              {text.leaveAt}
              <input
                className="field-sm input-time"
                value={leaveTime}
                onChange={(e) => setLeaveTime(e.target.value)}
                aria-label={text.leaveAt}
                placeholder="--:--"
              />
            </label>
            <label>
              {text.bufferJoiner}
              <select
                className="field-sm"
                value={bufferMinutes}
                onChange={(e) => setBufferMinutes(Number(e.target.value))}
                aria-label={text.bufferLabel}
              >
                {BUFFER_OPTIONS.map((m) => (
                  <option key={m} value={m}>
                    {text.bufferOption(m)}
                  </option>
                ))}
              </select>
            </label>
          </>
        )}
        {(state?.leave || leaveTime.trim()) && (
          <span className="leave-stop" title={text.stopTimeTitle}>
            {stopPreview
              ? text.workUntil(
                  <span key="time" className="mono">
                    {stopPreview}
                  </span>,
                )
              : text.enterTime}
          </span>
        )}
      </section>

      <div className="add-row">
        <input
          ref={inputRef}
          className="field"
          value={newName}
          onChange={(e) => changeQuery(e.target.value)}
          onKeyDown={onInputKeyDown}
          placeholder={text.searchPlaceholder}
          aria-label={text.searchLabel}
          // A combobox: focus stays here while the arrow keys move the selection through the lists below.
          role="combobox"
          aria-expanded
          aria-autocomplete="list"
          aria-controls={[
            showCreate && "picker-create",
            "picker-tasks",
            ...FOLDED.map((f) => foldRows[f].length > 0 && foldListId(f)),
            done.rows.length > 0 && COMPLETED_LIST_ID,
          ]
            .filter(Boolean)
            .join(" ")}
          aria-activedescendant={
            creating ? CREATE_KEY : selected && navTasks.includes(selected) ? optionId(selected.id) : undefined
          }
          aria-keyshortcuts="Shift+Enter"
        />
        <button type="button" className="btn btn-icon" onClick={addTask} aria-label={text.createTask}>
          <PlusIcon />
        </button>
      </div>
      <div className="category-chips" role="group" aria-label={text.addCategory}>
        {PRIORITIES.map((p, i) => (
          <button
            key={p}
            type="button"
            className="category-chip"
            style={{ "--chip": PRIORITY_META[p].dot } as CSSProperties}
            aria-pressed={p === addPriority}
            aria-keyshortcuts={`Alt+${i + 1}`}
            title={text.categoryChipTitle(priority[p], i + 1)}
            onClick={() => {
              chooseCategory(p);
              inputRef.current?.focus();
            }}
          >
            {PRIORITY_META[p].shortName}
          </button>
        ))}
      </div>

      {/* Pinned above the list so it never scrolls away; it shows the category the task is created in. */}
      {showCreate && (
        <div id="picker-create" role="listbox" aria-label={text.createTask}>
          <div
            id={CREATE_KEY}
            className="task-option create-row"
            role="option"
            aria-selected={creating}
            // Keep the focus in the input.
            onMouseDown={(e) => e.preventDefault()}
            onClick={() => void addTask()}
          >
            <PlusIcon />
            {/* Flex items centered on one line: the text parts shrink with an ellipsis, the chip keeps its size. */}
            <span className="create-text" title={newName.trim()}>
              {text
                .createRow(
                  newName.trim(),
                  // The chosen chip itself, shown as it looks pressed above (a span: an option holds no buttons).
                  <span
                    key="category"
                    className="category-chip chosen"
                    style={{ "--chip": PRIORITY_META[addPriority].dot } as CSSProperties}
                  >
                    {PRIORITY_META[addPriority].shortName}
                  </span>,
                )
                .map((part, i) =>
                  typeof part === "string" ? (
                    <span key={i} className="ellipsis">
                      {part}
                    </span>
                  ) : (
                    part
                  ),
                )}
            </span>
            <kbd className="kbd">Shift+Enter</kbd>
          </div>
        </div>
      )}

      <div ref={listsRef} className="task-lists">
        <div
          ref={listRef}
          id="picker-tasks"
          className="scroll-fade task-list scroll"
          role="listbox"
          tabIndex={0}
          aria-label={common.taskList}
          onKeyDown={onListKeyDown}
        >
          {tasks.length === 0 && !searching && <p className="list-empty">{text.empty}</p>}
          <TaskDragContext drag={drag}>
            {drag.entries.map((entry, index) => (
              <PickerLine
                key={entry.key}
                entry={entry}
                first={index === 0}
                selected={entry.key === selectedId && !creating}
                dropPriority={entry.key === drag.activeId ? drag.overPriority : null}
                onSelect={select}
                onStart={(task) => void startSession(task)}
              />
            ))}
          </TaskDragContext>
        </div>

        {FOLDED.map((f) => (
          <FoldBar
            key={f}
            priority={f}
            rows={foldRows[f]}
            open={expanded[f]}
            selectedId={creating ? null : selectedId}
            onToggle={() => toggleFold(f)}
            onSelect={select}
            onStart={(task) => void startSession(task)}
            onKeyDown={onListKeyDown}
          >
            {/* Only INBOX tasks wait to be sorted. */}
            {f === "INBOX" && selected && selectedFold === "INBOX" && !creating && (
              <div className="sort-chips" role="group" aria-label={text.sortTo}>
                <span aria-hidden>{text.sortTo}</span>
                {PRIORITIES.filter((p) => p !== "INBOX").map((p) => (
                  <button
                    key={p}
                    type="button"
                    className="category-chip"
                    style={{ "--chip": PRIORITY_META[p].dot } as CSSProperties}
                    aria-label={text.sortChipLabel(selected.name, PRIORITY_META[p].shortName)}
                    title={priority[p]}
                    onClick={() => void sortTask(selected, p)}
                    disabled={busy}
                  >
                    {PRIORITY_META[p].shortName}
                  </button>
                ))}
              </div>
            )}
          </FoldBar>
        ))}

        <CompletedMatches
          rows={done.rows}
          total={done.total}
          selectedId={creating ? null : selectedId}
          onSelect={select}
          onStart={(task) => void startSession(task)}
          onKeyDown={onListKeyDown}
        />
      </div>

      <footer className="picker-actions">
        <button
          type="button"
          className="btn btn-primary btn-large start-btn"
          onClick={() => void startSession(selected)}
          disabled={busy}
        >
          <PlayIcon />
          {text.start(intervalLabel)}
        </button>
        <div className="secondary-row">
          <button type="button" className="btn-outline btn" onClick={() => void window.api.picker.snooze()}>
            <SnoozeIcon />
            {text.snooze(
              snoozeLabel,
              <span key="kbd" className="kbd">
                Esc
              </span>,
            )}
          </button>
          <button type="button" className="btn-outline btn" onClick={() => void window.api.nav.openManagement()}>
            <EditIcon />
            {common.manageTasks}
          </button>
          <button type="button" className="btn-outline btn" onClick={exitApp}>
            <PowerIcon />
            {common.quit}
          </button>
        </div>
      </footer>
    </main>
  );
}

/** The INBOX task to select after `taskId` is sorted out: the one below it, else the one above. */
function nextInboxTask(rows: readonly Task[], taskId: string): Task | undefined {
  const i = rows.findIndex((t) => t.id === taskId);
  return i < 0 ? undefined : (rows[i + 1] ?? rows[i - 1]);
}

/** A category collapsed into a bar below the main list: its heading with a count, and its rows while open. */
function FoldBar({
  priority: p,
  rows,
  open,
  selectedId,
  onToggle,
  onSelect,
  onStart,
  onKeyDown,
  children,
}: {
  priority: Folded;
  rows: Task[];
  open: boolean;
  /** null while the create row is selected. */
  selectedId: string | null;
  onToggle: () => void;
  onSelect: (id: string) => void;
  onStart: (task: Task) => void;
  onKeyDown: (e: KeyboardEvent<HTMLDivElement>) => void;
  /** Shown under the rows while open. */
  children?: ReactNode;
}) {
  const { priority, picker: text } = t();
  // No bar for a category without tasks (or without matches while searching).
  if (rows.length === 0) return null;
  return (
    <details className={`fold ${p.toLowerCase()}`} open={open}>
      {/* React owns the open state: the summary toggles it instead of the browser. */}
      <summary
        onClick={(e) => {
          e.preventDefault();
          onToggle();
        }}
      >
        <span className="group-dot" style={{ background: PRIORITY_META[p].dot }} />
        {PRIORITY_META[p].shortName}
        {text.showPriorityLabel && <span className="jp">{priority[p]}</span>}
        <span className="fold-count" style={{ "--chip": PRIORITY_META[p].dot } as CSSProperties}>
          {rows.length}
        </span>
        <span className="fold-hint">
          {open ? text.foldClose : p === "INBOX" ? text.inboxOpen : text.foldOpen}
          <ChevronUpIcon />
        </span>
      </summary>
      <div
        id={foldListId(p)}
        className="fold-list scroll"
        role="listbox"
        tabIndex={0}
        aria-label={text.foldTasks(PRIORITY_META[p].shortName)}
        onKeyDown={onKeyDown}
      >
        {rows.map((task) => (
          <div
            key={task.id}
            id={optionId(task.id)}
            className="task-option"
            role="option"
            aria-selected={task.id === selectedId}
            onClick={() => onSelect(task.id)}
            onDoubleClick={() => onStart(task)}
          >
            <span className="task-name ellipsis" title={task.name}>
              {task.name}
            </span>
            <span className="task-time">{formatDuration(task.totalMinutes)}</span>
          </div>
        ))}
      </div>
      {children}
    </details>
  );
}

/**
 * The completed tasks matching the search, below the bars (requirements §7.1). Always open while it has rows; Enter
 * on a row reopens and starts it. Not draggable.
 */
function CompletedMatches({
  rows,
  total,
  selectedId,
  onSelect,
  onStart,
  onKeyDown,
}: {
  rows: Task[];
  /** Every completed match; more than `rows` when some are left out. */
  total: number;
  /** null while the create row is selected. */
  selectedId: string | null;
  onSelect: (id: string) => void;
  onStart: (task: Task) => void;
  onKeyDown: (e: KeyboardEvent<HTMLDivElement>) => void;
}) {
  const { dates, picker: text } = t();
  if (rows.length === 0) return null;
  return (
    <section className="fold completed" aria-labelledby="picker-completed-heading">
      <h2 id="picker-completed-heading" className="fold-heading">
        {text.completedSection}
        <span className="fold-count">{total}</span>
        {total > rows.length && <span className="fold-hint">{text.completedMore(rows.length)}</span>}
      </h2>
      <div
        id={COMPLETED_LIST_ID}
        className="fold-list scroll"
        role="listbox"
        tabIndex={0}
        aria-label={text.completedTasks}
        onKeyDown={onKeyDown}
      >
        {rows.map((task) => (
          <div
            key={task.id}
            id={optionId(task.id)}
            className="task-option completed-option"
            role="option"
            aria-selected={task.id === selectedId}
            onClick={() => onSelect(task.id)}
            onDoubleClick={() => onStart(task)}
          >
            <span className="task-name ellipsis" title={task.name}>
              {task.name}
            </span>
            {task.completedAt && (
              <span className="task-time">{text.completedOn(dates.short(new Date(task.completedAt)))}</span>
            )}
          </div>
        ))}
      </div>
    </section>
  );
}

/** A priority heading or a task option of the picker list; task options can be dragged. */
function PickerLine({
  entry,
  first,
  selected,
  dropPriority,
  onSelect,
  onStart,
}: {
  entry: TaskListEntry;
  first: boolean;
  selected: boolean;
  /** While dragged: the priority it would land in, shown as a color bar. */
  dropPriority: Priority | null;
  onSelect: (id: string) => void;
  onStart: (task: Task) => void;
}) {
  const { priority, picker: text } = t();
  const { ref, listeners, style, isDragging } = useSortableLine(entry, first);
  if (entry.kind === "heading") {
    return (
      <div ref={ref} style={style} className="group-label" data-priority={entry.priority}>
        <span className="group-dot" style={{ background: PRIORITY_META[entry.priority].dot }} />
        {PRIORITY_META[entry.priority].shortName}
        {text.showPriorityLabel && <span className="jp">{priority[entry.priority]}</span>}
      </div>
    );
  }
  const { task } = entry;
  return (
    <div
      ref={ref}
      style={
        dropPriority ? { ...style, boxShadow: `inset 4px 0 0 ${PRIORITY_META[dropPriority].dot}, var(--lift)` } : style
      }
      id={optionId(task.id)}
      className={isDragging ? "task-option dragging" : "task-option"}
      role="option"
      aria-selected={selected}
      onClick={() => onSelect(task.id)}
      onDoubleClick={() => onStart(task)}
      {...listeners}
    >
      <span className="task-name ellipsis" title={task.name}>
        {task.name}
      </span>
      <span className="task-time">{formatDuration(task.totalMinutes)}</span>
    </div>
  );
}
