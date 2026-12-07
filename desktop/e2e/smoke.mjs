// End-to-end smoke test (local mode, TIMER_LOCAL=1): launches the built app with Playwright, loads a
// seeded local store, adds a task, runs a session, completes it from the overlay and checks that the
// picker comes back and the time was recorded. Then relaunches with the language setting
// (settings.json) set to English and checks the translated UI. Saves screenshots to e2e/screenshots/.
//
//   npm run build && node e2e/smoke.mjs          (on a desktop)
//   npm run build && xvfb-run -a node e2e/smoke.mjs   (headless Linux)

import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createRequire } from "node:module";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import assert from "node:assert/strict";
import { _electron as electron } from "playwright";

const require = createRequire(import.meta.url);
const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const shots = join(root, "e2e", "screenshots");
mkdirSync(shots, { recursive: true });

const configHome = mkdtempSync(join(tmpdir(), "timer-e2e-"));
const dataDir = join(configHome, "shiodoki");
mkdirSync(dataDir, { recursive: true });
const seedTask = (fields) => ({
  memo: "",
  completed: false,
  completedAt: null,
  deleted: false,
  totalMinutes: 0,
  sessionCount: 0,
  createdAt: "2026-09-01T10:00:00.000Z",
  updatedAt: "2026-09-01T10:00:00.000Z",
  updatedBy: "desktop",
  ...fields,
});
writeFileSync(
  join(dataDir, "store_test.json"),
  JSON.stringify({
    version: 1,
    tasks: [
      seedTask({ id: "local-1", name: "既存タスク", priority: "SOONER", totalMinutes: 95, sessionCount: 3 }),
      seedTask({ id: "local-2", name: "いつかのタスク", priority: "SOMEDAY", createdAt: "2026-09-02T10:00:00.000Z" }),
      seedTask({
        id: "local-3",
        name: "完了済みタスク",
        priority: "NOW",
        completed: true,
        completedAt: "2026-09-03T10:00:00.000Z",
      }),
      seedTask({ id: "local-4", name: "削除済みタスク", priority: "NOW", deleted: true }),
    ],
    sessions: [],
    preferences: { lastSelectedTaskId: "local-1", nextTaskId: null },
  }),
);

/**
 * SHIODOKI_LOCALE fixes the UI language whatever the OS language is; an empty value leaves it
 * to settings.json.
 */
async function launch(locale, extraEnv = {}) {
  const launched = await electron.launch({
    executablePath: require("electron"),
    args: [
      join(root, "out/main/index.js"),
      "--ozone-platform=x11",
      ...(process.getuid?.() === 0 ? ["--no-sandbox"] : []),
    ],
    env: {
      ...process.env,
      TASK_MODE: "test",
      TIMER_LOCAL: "1",
      SHIODOKI_LOCALE: locale,
      XDG_CONFIG_HOME: configHome,
      ELECTRON_RENDERER_URL: "",
      ...extraEnv,
    },
  });
  // Native confirm dialogs cannot be clicked by Playwright: always answer "OK".
  await launched.evaluate(({ dialog }) => {
    dialog.showMessageBox = async () => ({ response: 0, checkboxChecked: false });
  });
  return launched;
}

let app = await launch("ja");

async function windowFor(route) {
  for (let i = 0; i < 100; i++) {
    const page = app.windows().find((w) => !w.isClosed() && w.url().endsWith(`#${route}`));
    if (page) return page;
    await new Promise((r) => setTimeout(r, 100));
  }
  throw new Error(`window #${route} did not open`);
}

/** Whether the open window for a route is sticky (shown on every workspace). */
async function visibleOnAllWorkspaces(route) {
  return app.evaluate(
    ({ BrowserWindow }, r) =>
      BrowserWindow.getAllWindows()
        .find((w) => !w.isDestroyed() && w.webContents.getURL().endsWith(`#${r}`))
        ?.isVisibleOnAllWorkspaces(),
    route,
  );
}

async function waitClosed(route) {
  for (let i = 0; i < 100; i++) {
    if (!app.windows().some((w) => !w.isClosed() && w.url().endsWith(`#${route}`))) return;
    await new Promise((r) => setTimeout(r, 100));
  }
  throw new Error(`window #${route} did not close`);
}

try {
  // ---- picker with the seeded tasks ----
  const picker = await windowFor("picker");
  await picker.waitForSelector(".task-list [role=option]");
  const names = await picker.locator(".task-list .task-name").allTextContents();
  assert.deepEqual(names, ["既存タスク", "いつかのタスク"]);
  assert.match(await picker.locator(".resume-card").textContent(), /前回の続き既存タスク累計 1h 35m · 3 セッション/);
  assert.deepEqual(await picker.locator(".group-label").allTextContents(), ["SOON近いうち", "SOMEDAYいつか"]);
  await picker.screenshot({ path: join(shots, "1-picker.png") });

  // ---- drag a task above another one under another heading: it moves there and changes category ----
  const from = await picker.locator('[role=option]:has-text("いつかのタスク")').boundingBox();
  const to = await picker.locator('[role=option]:has-text("既存タスク")').boundingBox();
  await picker.mouse.move(from.x + from.width / 2, from.y + from.height / 2);
  await picker.mouse.down();
  await picker.mouse.move(to.x + to.width / 2, to.y + 4, { steps: 12 });
  await picker.screenshot({ path: join(shots, "1b-picker-dragging.png") });
  await picker.mouse.up();
  await picker.waitForFunction(
    () =>
      [...document.querySelectorAll(".task-list .task-name")].map((e) => e.textContent).join() ===
      "いつかのタスク,既存タスク",
  );
  assert.deepEqual(await picker.locator(".group-label").allTextContents(), ["SOON近いうち"]);
  assert.equal(await visibleOnAllWorkspaces("picker"), true, "picker is on every workspace");

  // ---- add from the picker: Alt+1 picks NOW for one task, then the chips go back to INBOX ----
  const newTask = 'input[aria-label="タスクを検索または作成"]';
  assert.equal(await picker.textContent(".category-chip[aria-pressed=true]"), "INBOX");
  await picker.press(newTask, "Alt+1");
  assert.equal(await picker.textContent(".category-chip[aria-pressed=true]"), "NOW");
  await picker.fill(newTask, "E2Eで追加したタスク");
  await picker.press(newTask, "Enter");
  await picker.waitForSelector('.task-list [aria-selected=true]:has-text("E2Eで追加したタスク")');
  assert.equal(await picker.textContent(".category-chip[aria-pressed=true]"), "INBOX");

  // ---- a task added without a choice goes to INBOX, which opens to show it ----
  await picker.fill(newTask, "INBOXに追加したタスク");
  await picker.press(newTask, "Enter");
  await picker.waitForSelector('.inbox[open] .fold-list [aria-selected=true]:has-text("INBOXに追加したタスク")');
  assert.equal(await picker.textContent(".inbox .fold-count"), "1");
  await picker.screenshot({ path: join(shots, "1c-picker-inbox.png") });

  // ---- search or create (requirements §7.1) ----
  // Confirmations are cancelled here and their messages recorded, so Enter does not start a session.
  await app.evaluate(({ dialog }) => {
    globalThis.confirmed = [];
    dialog.showMessageBox = async (...args) => {
      const options = args.at(-1);
      globalThis.confirmed.push(options.message);
      // Cancel: 1 for OK / Cancel, the last button when there are more choices.
      return { response: options.cancelId, checkboxChecked: false };
    };
  });
  // The messages asked so far, after waiting for `count` of them.
  const confirmed = async (count) => {
    for (let i = 0; i < 50 && (await app.evaluate(() => globalThis.confirmed.length)) < count; i++) {
      await new Promise((r) => setTimeout(r, 100));
    }
    return app.evaluate(() => globalThis.confirmed.splice(0));
  };
  await picker.click(".inbox > summary");
  await picker.waitForSelector(".inbox:not([open])");
  await picker.waitForSelector(".inbox .fold-list", { state: "hidden" });
  // A partial match is selected first, and Enter asks to start it; the create row stays pinned above.
  await picker.fill(newTask, "既存");
  assert.deepEqual(await picker.locator(".task-list .task-name").allTextContents(), ["既存タスク"]);
  assert.equal(await picker.locator(".inbox").count(), 0, "no INBOX bar without INBOX matches");
  assert.equal(await picker.textContent(".create-row .create-text"), "「既存」を INBOX に作成");
  await picker.waitForSelector('.task-list [aria-selected=true]:has-text("既存タスク")');
  await picker.press(newTask, "Enter");
  assert.deepEqual(await confirmed(1), ["既存タスク を開始しますか？"]);
  await picker.waitForSelector(".start-btn:not([disabled])");
  // ↑ moves to the create row, which Enter creates; Alt+1 shows its category in the row.
  await picker.press(newTask, "ArrowUp");
  await picker.waitForSelector(".create-row[aria-selected=true]");
  await picker.press(newTask, "Alt+1");
  assert.equal(await picker.textContent(".create-row .create-text"), "「既存」を NOW に作成");
  // The text and the chip share one vertical center.
  const centers = await picker.$$eval(".create-text > *", (parts) =>
    parts.map((p) => {
      const r = p.getBoundingClientRect();
      return r.top + r.height / 2;
    }),
  );
  assert.ok(Math.max(...centers) - Math.min(...centers) < 1, `create row parts centered: ${centers}`);
  await picker.screenshot({ path: join(shots, "1d-picker-search.png") });
  await picker.press(newTask, "Escape");
  assert.equal(await picker.inputValue(newTask), "", "Esc clears the search first");
  // An INBOX match opens INBOX for the search only.
  await picker.fill(newTask, "INBOXに");
  await picker.waitForSelector('.inbox[open] .fold-list [aria-selected=true]:has-text("INBOXに追加したタスク")');
  assert.equal(await picker.locator(".create-row").count(), 1, "a partial match still offers to create");
  await picker.press(newTask, "Escape");
  await picker.waitForSelector(".inbox:not([open])");
  // A category chip (here Alt+7) opens a closed bar; a second press leaves it open.
  await picker.press(newTask, "Alt+7");
  await picker.waitForSelector(".inbox[open]");
  await picker.press(newTask, "Alt+7");
  await picker.waitForSelector(".inbox[open]");
  await picker.click(".inbox > summary");
  await picker.waitForSelector(".inbox:not([open])");
  // An exact name (in any case) hides the create row; Shift+Enter still creates (in INBOX again: Alt+7).
  await picker.fill(newTask, "inboxに追加したタスク");
  assert.equal(await picker.locator(".create-row").count(), 0, "no create row for an existing name");
  await picker.press(newTask, "Alt+7");
  await picker.press(newTask, "Shift+Enter");
  await picker.waitForFunction(() => document.querySelectorAll(".inbox[open] .fold-list [role=option]").length === 2);
  assert.equal(await picker.inputValue(newTask), "");
  assert.deepEqual(await confirmed(0), [], "creating asks nothing");
  // Complete the duplicate (Backspace in the list), then select the INBOX task again for the sort chips below.
  await app.evaluate(({ dialog }) => {
    dialog.showMessageBox = async () => ({ response: 0, checkboxChecked: false });
  });
  await picker.press(".inbox .fold-list", "Backspace");
  await picker.waitForFunction(() => document.querySelectorAll(".inbox .fold-list [role=option]").length === 1);
  await picker.fill(newTask, "仕分けるタスク");
  await picker.press(newTask, "Enter");
  await picker.waitForFunction(() => document.querySelectorAll(".inbox .fold-list [role=option]").length === 2);
  await picker.click('.inbox .fold-list [role=option]:has-text("INBOXに追加したタスク")');
  // A sort chip moves it to the end of that category and selects the next INBOX task.
  await picker.click('.sort-chips button:has-text("SOMEDAY")');
  await picker.waitForSelector('.inbox[open] .fold-list [aria-selected=true]:has-text("仕分けるタスク")');
  await picker.waitForSelector('.task-list [role=option]:has-text("INBOXに追加したタスク")');
  // Sorting the last one selects the top of the main list.
  await picker.click('.sort-chips button:has-text("ANYTIME")');
  await picker.waitForSelector('.task-list [aria-selected=true]:has-text("E2Eで追加したタスク")');
  await picker.waitForSelector(".inbox", { state: "detached" });
  // A category chip scrolls its heading to the top of the list (or as far as the list scrolls).
  await picker.click('.category-chips button:has-text("SOMEDAY")');
  await picker.waitForFunction(() => {
    const list = document.querySelector(".task-list");
    const heading = list.querySelector('[data-priority="SOMEDAY"]');
    const atTop = Math.abs(heading.getBoundingClientRect().top - list.getBoundingClientRect().top) < 2;
    return atTop || list.scrollTop >= list.scrollHeight - list.clientHeight - 1;
  });
  assert.equal(await picker.textContent(".category-chip[aria-pressed=true]"), "SOMEDAY");
  await picker.press(newTask, "Alt+7");

  // ---- ROUTINE is folded below the list like INBOX, without sort chips ----
  await picker.press(newTask, "Alt+2");
  await picker.fill(newTask, "定期のタスク");
  await picker.press(newTask, "Enter");
  await picker.waitForSelector('.routine[open] .fold-list [aria-selected=true]:has-text("定期のタスク")');
  assert.equal(await picker.locator('.task-list :text("定期のタスク")').count(), 0, "ROUTINE is not in the main list");
  assert.equal(await picker.locator(".sort-chips").count(), 0, "no sort chips for ROUTINE");
  // Closing hides its rows and moves the selection to the main list.
  await picker.click(".routine > summary");
  await picker.waitForSelector(".routine:not([open])");
  await picker.waitForSelector(".routine .fold-list", { state: "hidden" });
  await picker.waitForSelector(".task-list [aria-selected=true]");
  // Complete it in the list (the dialog answers OK).
  await picker.click(".routine > summary");
  await picker.click('.routine .fold-list [role=option]:has-text("定期のタスク")');
  await picker.press(".routine .fold-list", "Backspace");
  await picker.waitForSelector(".routine", { state: "detached" });

  // ---- completed tasks while searching (requirements §7.1); the dialogs are cancelled again ----
  await app.evaluate(({ dialog }) => {
    dialog.showMessageBox = async (...args) => {
      const options = args.at(-1);
      globalThis.confirmed.push(options.message);
      return { response: options.cancelId, checkboxChecked: false };
    };
  });
  // A partial match is listed under "completed", but the create row is selected first; ↓ reaches the completed row.
  await picker.fill(newTask, "定期の");
  await picker.waitForSelector('.completed [role=option]:has-text("定期のタスク")');
  assert.equal(await picker.textContent(".completed .fold-count"), "1");
  assert.match(await picker.textContent(".completed [role=option]"), /定期のタスク\d{2}-\d{2} 完了/);
  await picker.waitForSelector(".create-row[aria-selected=true]");
  await picker.press(newTask, "ArrowDown");
  await picker.waitForSelector('.completed [aria-selected=true]:has-text("定期のタスク")');
  // An exact name selects the completed task; Enter asks to reopen it into the chosen category and start it.
  await picker.fill(newTask, "定期のタスク");
  await picker.waitForSelector('.completed [aria-selected=true]:has-text("定期のタスク")');
  assert.equal(await picker.locator(".create-row").count(), 1, "a completed name still offers to create");
  await picker.press(newTask, "Enter");
  assert.deepEqual(await confirmed(1), ["定期のタスク は完了済みです。INBOX に戻して開始しますか？"]);
  await picker.waitForSelector(".start-btn:not([disabled])");
  // Creating it asks reopen / create new / cancel; cancelled, nothing is created.
  await picker.press(newTask, "Shift+Enter");
  assert.deepEqual(await confirmed(1), ["定期のタスク は完了済みにあります。未完了に戻しますか、新しく作成しますか？"]);
  await picker.waitForSelector(".start-btn:not([disabled])");
  assert.equal(await picker.inputValue(newTask), "定期のタスク", "cancel keeps the input");
  await picker.screenshot({ path: join(shots, "1e-picker-completed.png") });
  await picker.press(newTask, "Escape");
  await picker.waitForSelector(".completed", { state: "detached" });
  await app.evaluate(({ dialog }) => {
    dialog.showMessageBox = async () => ({ response: 0, checkboxChecked: false });
  });

  // ---- management ----
  await picker.click("text=タスク管理");
  const management = await windowFor("management");
  await waitClosed("picker");
  await management.waitForSelector(".task-table tbody tr");
  assert.equal(await visibleOnAllWorkspaces("management"), true, "management is on every workspace");
  const rows = await management.locator(".task-table tbody tr[aria-selected]").count();
  assert.equal(rows, 8, "3 seeded (1 completed) + 5 added (2 completed); deleted one is skipped");
  // Category headings, then the completed tasks under their own heading.
  assert.deepEqual(await management.locator(".task-table .group-label").allTextContents(), [
    "NOW今すぐ",
    "SOON近いうち",
    "ANYTIMEいつでも",
    "SOMEDAYいつか",
    "NOW今すぐ",
    "ROUTINE定期",
    "INBOX未分類",
  ]);
  await management.click('tr:has-text("いつかのタスク")');
  assert.equal(await management.getAttribute(".prio-option[aria-pressed=true]", "title"), "SOON");
  // Alt+↓ moves the selected task one line: below 既存タスク, the last one in SOON.
  await management.press(".task-table tbody", "Alt+ArrowDown");
  await management.waitForFunction(
    () =>
      [...document.querySelectorAll(".task-table tbody tr[aria-selected] .cell-name")]
        .map((e) => e.textContent)
        .slice(1, 3)
        .join() === "既存タスク,いつかのタスク",
  );
  // Autosave: a priority click saves at once, typing saves after a pause.
  await management.click('.prio-option[title="ANYTIME"]');
  await management.waitForSelector('tr:has-text("いつかのタスク") .prio-chip:has-text("いつでも")');
  await management.fill('textarea[aria-label="メモ"]', "メモも保存される");
  await management.waitForSelector('.save-status:has-text("未保存の変更")');
  await management.waitForSelector('.cell-memo:has-text("メモも保存される")');
  await management.waitForSelector('.save-status:has-text("保存済み")');
  await management.fill('input[aria-label="タスクを検索"]', "メモも");
  assert.equal(await management.locator(".task-table tbody tr[aria-selected]").count(), 1, "search matches the memo");
  await management.fill('input[aria-label="タスクを検索"]', "");
  await management.screenshot({ path: join(shots, "2-management.png") });

  // Adding the name of a completed task offers to reopen it (the first button): it goes to INBOX and is selected.
  await management.fill('input[aria-label="新しいタスク"]', " 定期のタスク ");
  await management.press('input[aria-label="新しいタスク"]', "Enter");
  await management.waitForSelector('tr[aria-selected=true]:has-text("定期のタスク") .prio-chip:has-text("未分類")');
  assert.equal(await management.locator(".task-table tbody tr[aria-selected]").count(), 8, "reopened, not added");
  await management.click('tr:has-text("いつかのタスク")');

  // Leaving before the pause is over still saves (checked in the store below).
  await management.fill('textarea[aria-label="メモ"]', "戻るときに保存される");

  // ---- back to picker, start a session (TASK_MODE=test: 5 second interval) ----
  await management.click('button[aria-label="Quick Start に戻る"]');
  const picker2 = await windowFor("picker");
  await picker2.waitForSelector('.task-list [role=option]:has-text("E2Eで追加したタスク")');
  await picker2.click('.task-list [role=option]:has-text("E2Eで追加したタスク")');
  assert.equal(await picker2.inputValue('input[aria-label="離席時刻"]'), "23:00", "the built-in default");
  await picker2.fill('input[aria-label="離席時刻"]', "2359");
  await picker2.click(".start-btn");
  const overlay = await windowFor("overlay");
  await waitClosed("picker");
  await overlay.waitForSelector(".overlay-tab");
  await overlay.screenshot({ path: join(shots, "3-overlay.png") });

  // ---- hover the overlay and complete the session; the picker returns ----
  await overlay.hover(".overlay-tab");
  await overlay.click(".overlay-complete");
  const picker3 = await windowFor("picker");
  await picker3.waitForSelector('.leave-row:has-text("23:59")');
  await picker3.screenshot({ path: join(shots, "4-picker-after-session.png") });

  const store = JSON.parse(readFileSync(join(dataDir, "store_test.json"), "utf8"));
  assert.equal(store.sessions.length, 1);
  assert.equal(store.sessions[0].endReason, "completed");
  assert.equal(store.sessions[0].taskName, "E2Eで追加したタスク");
  assert.equal(store.tasks.find((t) => t.name === "E2Eで追加したタスク").sessionCount, 1);
  assert.equal(store.tasks.find((t) => t.name === "いつかのタスク").memo, "戻るときに保存される");
  assert.deepEqual(
    store.tasks.filter((t) => t.name === "定期のタスク").map((t) => [t.completed, t.priority]),
    [[false, "INBOX"]],
    "reopened once, no second task",
  );

  // ---- English UI from the language setting: same data, translated text ----
  await app.close();
  writeFileSync(join(dataDir, "settings.json"), JSON.stringify({ language: "en" }));
  // The OS says Japanese, so English can only come from the setting.
  app = await launch("", { LANG: "ja_JP.UTF-8", LANGUAGE: "ja" });
  assert.match(await app.evaluate(({ app: electronApp }) => electronApp.getLocale()), /^ja/);
  const pickerEn = await windowFor("picker");
  await pickerEn.waitForSelector(".task-list [role=option]");
  assert.equal(await pickerEn.locator("h1").textContent(), "What's your focus now?");
  assert.equal(await pickerEn.evaluate(() => document.documentElement.lang), "en");
  assert.match(await pickerEn.locator(".resume-card").textContent(), /Continue last task.* · 1 session(?!s)/);
  // English shows only the priority key in group headings.
  assert.deepEqual(await pickerEn.locator(".group-label").allTextContents(), ["NOW", "SOON", "ANYTIME", "SOMEDAY"]);
  await pickerEn.screenshot({ path: join(shots, "5-picker-en.png") });

  await pickerEn.click("text=Manage tasks");
  const managementEn = await windowFor("management");
  await managementEn.waitForSelector(".task-table tbody tr");
  assert.equal(await managementEn.locator('tr:has-text("既存タスク") .cell-date').textContent(), "Sep 1");
  assert.equal(await managementEn.locator('tr:has-text("既存タスク") .prio-chip').textContent(), "Soon");
  await managementEn.screenshot({ path: join(shots, "6-management-en.png") });

  // ---- the previous task opens in the middle of a long list, or as close as the list's ends allow ----
  const longList = Array.from({ length: 60 }, (_, i) =>
    seedTask({
      id: `long-${i}`,
      name: `長い一覧 ${i}`,
      priority: "NOW",
      createdAt: new Date(Date.UTC(2026, 8, 1, 0, i)).toISOString(),
    }),
  );
  for (const [lastSelectedTaskId, where] of [
    ["long-30", "middle"],
    ["long-0", "top"],
    ["long-59", "bottom"],
  ]) {
    await app.close();
    const preferences = { lastSelectedTaskId, nextTaskId: null };
    writeFileSync(
      join(dataDir, "store_test.json"),
      JSON.stringify({ version: 1, tasks: longList, sessions: [], preferences }),
    );
    app = await launch("ja");
    const pickerLong = await windowFor("picker");
    await pickerLong.waitForSelector(".task-list [aria-selected=true]");
    // The fonts and the window manager may still change the layout right after the window opens.
    await pickerLong.evaluate(() => document.fonts.ready);
    await pickerLong.waitForTimeout(1000);
    const view = await pickerLong.evaluate(() => {
      const list = document.querySelector(".task-list");
      const row = list.querySelector("[aria-selected=true]");
      const [l, r] = [list.getBoundingClientRect(), row.getBoundingClientRect()];
      return {
        name: row.querySelector(".task-name").textContent,
        offCenter: (r.top + r.bottom - l.top - l.bottom) / 2,
        scrollTop: list.scrollTop,
        maxScroll: list.scrollHeight - list.clientHeight,
      };
    });
    assert.equal(view.name, `長い一覧 ${lastSelectedTaskId.slice("long-".length)}`);
    assert.ok(view.maxScroll > 500, "the list scrolls");
    if (where === "middle") assert.ok(Math.abs(view.offCenter) <= 2, `middle: ${JSON.stringify(view)}`);
    if (where === "top") assert.equal(view.scrollTop, 0);
    if (where === "bottom") assert.ok(view.maxScroll - view.scrollTop <= 1, `bottom: ${JSON.stringify(view)}`);
    await pickerLong.screenshot({ path: join(shots, `7-picker-long-${where}.png`) });
  }

  console.log("E2E smoke test passed. Screenshots:", shots);
} finally {
  await app.close().catch(() => {});
  rmSync(configHome, { recursive: true, force: true });
}
