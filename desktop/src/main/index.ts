import { hostname } from "node:os";
import { join } from "node:path";
import { app, dialog, shell } from "electron";
import { autoUpdater } from "electron-updater";
import { EMULATOR_PROJECT_ID, FIREBASE_CONFIG } from "@shared/firebaseConfig";
import { getLocale, setLocale, t } from "@shared/i18n";
import { IPC } from "@shared/ipc";
import type { DataEvent, SyncInfo } from "@shared/sync";
import { AppController } from "./appController";
import {
  APP_DIR_NAME,
  BLOCK_RELEASE_MS,
  BLOCK_RESHOW_MS,
  DEK_FILE_NAME,
  INTERVAL_MS,
  SNOOZE_MS,
  STORE_FILE_NAME,
  TEST_MODE,
} from "./config";
import { DataBridge } from "./dataBridge";
import { DesktopStateReporter } from "./desktopStateReporter";
import { FirestoreTaskRepository } from "./firestoreTaskRepository";
import { loadOAuthClient, signInWithGoogle } from "./googleOAuth";
import { EncryptionService } from "./encryptionService";
import { registerIpcHandlers, type EncryptionHooks } from "./ipc";
import { safeKeyStore } from "./keyStore";
import { findLocalData } from "./localMigration";
import { SessionService } from "./sessionService";
import {
  chooseLocale,
  loadLanguageSetting,
  loadLeaveDefaults,
  loadOverlayOffset,
  loadStorageSetting,
  saveLanguageSetting,
  saveLeaveDefaults,
  saveOverlayOffset,
  saveStorageSetting,
  type LanguageSetting,
  type StorageSetting,
} from "./settings";
import { JsonFileTaskRepository, type TaskRepository } from "./taskRepository";
import { TaskService } from "./taskService";
import { TimerService } from "./timerService";
import { watchScreenState } from "./screenStateMonitor";
import { createTray } from "./tray";
import { checkClockSkew } from "./clockCheck";
import { RELEASES_URL, startUpdateCheck } from "./updater";
import { WindowManager, type FlowRoute } from "./windowManager";

/**
 * Modes:
 *   default                       the choice saved in settings.json ("storage"); none yet: the welcome page
 *   storage "local"               local JSON file only, no sign-in
 *   storage "cloud"               Firebase (Google sign-in, end-to-end encrypted Firestore sync)
 *   TIMER_LOCAL=1                 local, whatever the setting (tests, development)
 *   TIMER_FIREBASE_EMULATOR=1     Firebase emulators with a fake Google account (tests)
 */
const LOCAL_MODE = process.env.TIMER_LOCAL === "1";
const EMULATOR_MODE = process.env.TIMER_FIREBASE_EMULATOR === "1";
const DEVICE = hostname();

// On Ubuntu (Wayland), apps cannot keep windows always-on-top or place them
// at a fixed position. Run through XWayland like v1 (Tk) did.
// The npm scripts and the packaged .desktop entry pass --ozone-platform=x11.
// It must be on the command line: the main process picks its Ozone platform
// before this code runs, so app.commandLine.appendSwitch() would only switch
// the child processes, and the GPU process could not draw into the windows.
if (
  process.platform === "linux" &&
  process.env.WAYLAND_DISPLAY &&
  app.commandLine.getSwitchValue("ozone-platform") !== "x11"
) {
  console.warn(
    "Running on Wayland: always-on-top and window placement may not work. " +
      "Start with --ozone-platform=x11 to use XWayland.",
  );
}

// The UI is a few simple windows and does not need the GPU. On Linux the GPU
// process often crashes under XWayland (exit_code=139) before Chromium falls
// back to software rendering, which slows startup and floods the log.
// Set TIMER_ENABLE_GPU=1 to use the GPU anyway.
if (process.platform === "linux" && !process.env.TIMER_ENABLE_GPU) {
  app.disableHardwareAcceleration();
}

app.setName(APP_DIR_NAME);
app.setPath("userData", join(app.getPath("appData"), EMULATOR_MODE ? `${APP_DIR_NAME}-emulator` : APP_DIR_NAME));

let quitting = false;

function storeFile(): string {
  return join(app.getPath("userData"), STORE_FILE_NAME);
}

function settingsFile(): string {
  return join(app.getPath("userData"), "settings.json");
}

function main(): void {
  if (!app.requestSingleInstanceLock()) {
    app.quit();
    return;
  }

  // Keep running in the tray when every window is closed.
  app.on("window-all-closed", () => {});

  app.whenReady().then(() => {
    // app.getLocale() is only valid after "ready". SHIODOKI_LOCALE overrides everything (tests).
    setLocale(chooseLocale(loadLanguageSetting(settingsFile()), app.getLocale(), process.env.SHIODOKI_LOCALE));
    if (LOCAL_MODE || loadStorageSetting(settingsFile()) === "local") startLocal();
    else startFirebase();
  });
}

// ---------------------------------------------------------------------------
// local mode
// ---------------------------------------------------------------------------

function startLocal(): void {
  const repo = new JsonFileTaskRepository(storeFile());
  const wired = wire(repo, () => ({ status: "local", email: null }), {
    // After the restart the welcome page offers the sign-in; the first sign-in copies this PC's data (D-07).
    signInToSync: LOCAL_MODE ? undefined : () => void switchStorage("cloud", wired.controller),
  });
  wired.controller.start();
}

/** Save the storage choice and restart into it (the mode is fixed for the life of the process). */
async function switchStorage(value: StorageSetting, controller: AppController): Promise<void> {
  saveStorageSetting(settingsFile(), value);
  await controller.restart();
}

// ---------------------------------------------------------------------------
// Firebase mode
// ---------------------------------------------------------------------------

function startFirebase(): void {
  let email: string | null = null;
  let resolveFirstAuth!: (uid: string | null) => void;
  const firstAuth = new Promise<string | null>((resolve) => (resolveFirstAuth = resolve));

  let broadcastChanged = () => {};
  // Events only arrive after bridge.start(), when everything below exists.
  let repo!: FirestoreTaskRepository;

  const bridge = new DataBridge(
    {
      firebase: EMULATOR_MODE
        ? { apiKey: "demo-key", projectId: EMULATOR_PROJECT_ID, authDomain: "localhost" }
        : { ...FIREBASE_CONFIG },
      emulator: EMULATOR_MODE,
      device: DEVICE,
    },
    (event: DataEvent) => {
      if (event.type === "auth") {
        email = event.email;
        resolveFirstAuth(event.uid);
      } else if (event.type === "error") {
        console.error(`[data] ${event.message}`);
      } else {
        repo.handleEvent(event);
      }
    },
  );

  const encryption = new EncryptionService(bridge, safeKeyStore(join(app.getPath("userData"), DEK_FILE_NAME)));
  repo = new FirestoreTaskRepository(bridge, () => broadcastChanged(), encryption);

  /** Signed in: use the key this PC kept, or set up / unlock the encryption first (no syncing without a key). */
  async function openAccount(uid: string): Promise<void> {
    if (encryption.restore(uid)) return startSyncing(false);
    for (;;) {
      try {
        wired.windows.showFlow((await encryption.hasKeys()) ? "unlock" : "encryption-setup");
        return;
      } catch (error) {
        // The keys document is not cached yet and the PC is offline.
        console.error("Could not read the encryption keys:", error);
        const { common, encryption: text } = t();
        const { response } = await showMessageBox(wired.windows, {
          type: "warning",
          buttons: [text.retry, common.logout, common.quit],
          defaultId: 0,
          cancelId: 2,
          noLink: true,
          title: "Shiodoki",
          message: text.needsConnection,
        });
        if (response === 1) return signOut();
        if (response === 2) return wired.controller.exit();
      }
    }
  }

  async function startSyncing(firstOnThisPc: boolean): Promise<void> {
    repo.unlocked();
    wired.windows.closeFlow();
    if (firstOnThisPc) await offerMigration(bridge, repo);
    wired.controller.start();
  }

  function signOut(): Promise<void> {
    return wired.controller.restart(async () => {
      await bridge.request({ op: "signOut" }, 15_000).catch((e) => console.error(e));
      encryption.forget();
      // Back to the welcome page (plan Q2).
      saveStorageSetting(settingsFile(), null);
    });
  }

  const wired = wire(repo, () => ({ status: repo.status, email }), {
    firebase: {
      reporter: new DesktopStateReporter((state) => repo.setDesktopState(state), DEVICE),
      beforeQuit: async () => {
        // Best effort: if offline, the writes stay queued in IndexedDB and are sent next time.
        await repo.flush(2_000).catch(() => false);
      },
      signIn: async () => {
        const idToken = EMULATOR_MODE
          ? JSON.stringify({ sub: "e2e-user", email: "e2e@example.com", email_verified: true })
          : await googleIdToken();
        const user = await bridge.request<{ uid: string; email: string | null }>({ op: "signIn", idToken }, 30_000);
        email = user.email;
        saveStorageSetting(settingsFile(), "cloud");
        await openAccount(user.uid);
      },
      useLocal: () => switchStorage("local", wired.controller),
      onFlowClosed: (route) => void (route === "welcome" ? wired.controller.exit() : signOut()),
      logout: async () => {
        const { common, dialogs } = t();
        const ok = await showMessageBox(wired.windows, {
          type: "question",
          buttons: [common.logout, common.cancel],
          defaultId: 0,
          cancelId: 1,
          noLink: true,
          title: common.logout,
          message: dialogs.logoutConfirm(email ?? ""),
        });
        if (ok.response === 0) await signOut();
      },
      encryption: {
        create: (passphrase) => encryption.create(passphrase),
        finishSetup: () => startSyncing(true),
        unlock: async (kind, secret) => {
          const ok = await encryption.unlock(kind, secret);
          if (ok) void startSyncing(true);
          return ok;
        },
        changePassphrase: (kind, secret, passphrase) => encryption.changePassphrase(kind, secret, passphrase),
        createRecoveryKey: () => encryption.createRecoveryKey(),
        signOut,
      },
    },
  });
  broadcastChanged = () => wired.windows.broadcast(IPC.tasksChanged);

  bridge.start();
  let authKnown = false;
  void firstAuth.then((uid) => {
    authKnown = true;
    if (uid) void openAccount(uid);
    else wired.windows.showFlow("welcome");
  });

  // No window is shown until the data window reports the sign-in state.
  // If it never does (crash, script error), say so instead of showing nothing.
  setTimeout(() => {
    if (authKnown || quitting) return;
    void dialog
      .showMessageBox({
        type: "warning",
        buttons: [t().dialogs.wait, t().common.quit],
        defaultId: 0,
        cancelId: 0,
        noLink: true,
        title: "Shiodoki",
        message: t().dialogs.slowStart,
        detail: "Firebase has not started. Check the terminal for errors starting with [data].",
      })
      .then(({ response }) => {
        if (response === 1) void wired.controller.exit();
      });
  }, STARTUP_TIMEOUT_MS);
}

const STARTUP_TIMEOUT_MS = 15_000;

async function googleIdToken(): Promise<string> {
  const file = join(app.getAppPath(), "resources", "oauth-client.json");
  const client = loadOAuthClient(file);
  if (!client) {
    throw new Error(
      "The Google sign-in config file is missing.\n" +
        "Put resources/oauth-client.json in place as described in desktop/README.md (Google sign-in setup).",
    );
  }
  return signInWithGoogle(client, (url) => shell.openExternal(url));
}

/** First sign-in on this PC: copy its local tasks and sessions if the account has no tasks yet (requirements D-07). */
async function offerMigration(bridge: DataBridge, repo: FirestoreTaskRepository): Promise<void> {
  const local = await findLocalData(storeFile());
  if (!local) return;
  const remoteCount = await bridge.request<number>({ op: "countRemoteTasks" }, 30_000).catch(() => -1);
  if (remoteCount !== 0) return;

  const text = t().dialogs;
  const { response } = await dialog.showMessageBox({
    type: "question",
    buttons: [text.migrateCopy, text.migrateSkip],
    defaultId: 0,
    cancelId: 1,
    noLink: true,
    title: text.migrateTitle,
    message: text.migrateConfirm(local.tasks.length),
    detail: text.migrateDetail(local.source),
  });
  if (response !== 0) return;
  try {
    await repo.importData(local.tasks, local.sessions, { lastSelectedTaskId: local.lastSelectedTaskId });
    local.markMigrated();
  } catch (error) {
    await dialog.showMessageBox({
      type: "error",
      title: text.migrateTitle,
      message: text.migrateFailed(error instanceof Error ? error.message : String(error)),
    });
  }
}

/**
 * Tray "Move all NOW tasks to INBOX": NOW became "do today" in v0.35, so the NOW tasks from before are unsorted.
 * Asks first. One-time: remove it (and its tray item and texts) in the next release.
 */
async function moveNowToInbox(tasks: TaskService, windows: WindowManager): Promise<void> {
  const { common, dialogs } = t();
  try {
    const count = (await tasks.listIncomplete()).filter((task) => task.priority === "NOW").length;
    if (count === 0) {
      await showMessageBox(windows, { type: "info", title: dialogs.moveNowTitle, message: dialogs.moveNowNone });
      return;
    }
    const { response } = await showMessageBox(windows, {
      type: "question",
      buttons: [dialogs.moveNowButton, common.cancel],
      defaultId: 0,
      cancelId: 1,
      noLink: true,
      title: dialogs.moveNowTitle,
      message: dialogs.moveNowConfirm(count),
      detail: dialogs.moveNowDetail,
    });
    if (response === 0) await tasks.moveAll("NOW", "INBOX");
  } catch (error) {
    await showMessageBox(windows, {
      type: "error",
      title: dialogs.moveNowTitle,
      message: error instanceof Error ? error.message : String(error),
    });
  }
}

/** A native dialog above the app's always-on-top windows: parented to a visible one if any. */
function showMessageBox(windows: WindowManager, options: Electron.MessageBoxOptions) {
  const parent = windows.dialogParent();
  return parent ? dialog.showMessageBox(parent, options) : dialog.showMessageBox(options);
}

/** Save the tray choice; the new language applies after a restart (now or later). */
async function changeLanguage(
  value: LanguageSetting,
  controller: AppController,
  windows: WindowManager,
): Promise<void> {
  saveLanguageSetting(settingsFile(), value);
  if (chooseLocale(value, app.getLocale(), process.env.SHIODOKI_LOCALE) === getLocale()) return;
  const text = t().language;
  const { response } = await showMessageBox(windows, {
    type: "question",
    buttons: [text.restartNow, text.later],
    defaultId: 0,
    cancelId: 1,
    noLink: true,
    title: text.restartTitle,
    message: text.restartMessage,
  });
  if (response === 0) await controller.restart();
}

// ---------------------------------------------------------------------------
// shared wiring
// ---------------------------------------------------------------------------

interface FirebaseHooks {
  reporter: DesktopStateReporter;
  beforeQuit(): Promise<void>;
  signIn(): Promise<void>;
  useLocal(): Promise<void>;
  /** The user closed a window shown before the picker (welcome, encryption setup, unlock). */
  onFlowClosed(route: FlowRoute): void;
  logout(): Promise<void>;
  encryption: EncryptionHooks;
}

interface WireHooks {
  firebase?: FirebaseHooks;
  /** Local mode: tray "Sign in with Google to sync…". */
  signInToSync?: () => void;
}

function wire(repo: TaskRepository, syncInfo: () => SyncInfo, { firebase, signInToSync }: WireHooks = {}) {
  let windows: WindowManager | null = null;
  const tasks = new TaskService(repo, () => windows?.broadcast(IPC.tasksChanged));
  const timer = new TimerService();
  const sessions = new SessionService(DEVICE);

  let controller!: AppController;
  windows = new WindowManager(
    {
      onPickerClosedByUser: () => controller.snooze(),
      onManagementClosedByUser: () => controller.backToPicker(),
      onWarningClosedByUser: () => controller.dismissWarning(),
      onBlockClosedByUser: () => controller.closeBlock(),
      onFlowClosedByUser: (route) => (firebase ? firebase.onFlowClosed(route) : void controller.exit()),
      onOverlayMoved: (offsetY) => saveOverlayOffset(settingsFile(), offsetY),
      isQuitting: () => quitting,
    },
    loadOverlayOffset(settingsFile()),
  );
  const wm = windows;
  let stopScreenWatch = (): void => {};
  const quitWith = (quit: () => void) => {
    quitting = true;
    stopScreenWatch();
    firebase?.reporter.stop();
    wm.destroyAll();
    quit();
  };

  controller = new AppController(
    tasks,
    sessions,
    timer,
    wm,
    {
      quit: () => quitWith(() => app.quit()),
      installUpdate: () =>
        quitWith(() => {
          // Silent install, then start the new version. quitAndInstall() quits only when the installer started;
          // quit anyway so a failed start does not leave the app running without windows.
          autoUpdater.quitAndInstall(true, true);
          app.quit();
        }),
      relaunch: () => {
        quitting = true;
        stopScreenWatch();
        app.relaunch();
        app.exit(0);
      },
    },
    {
      intervalMs: INTERVAL_MS,
      snoozeMs: SNOOZE_MS,
      blockReshowMs: BLOCK_RESHOW_MS,
      blockReleaseMs: BLOCK_RELEASE_MS,
      testMode: TEST_MODE,
      syncInfo,
      onStatusChange: firebase ? (s) => firebase.reporter.report(s) : undefined,
      beforeQuit: firebase?.beforeQuit,
      leaveDefaults: () => loadLeaveDefaults(settingsFile()),
    },
  );

  // Electron's own time zone data can lag behind the OS (clockCheck.ts): check at startup and on screen on.
  let clockSkew = 0;
  const checkClock = () =>
    void checkClockSkew().then((skew) => {
      if (skew === clockSkew) return;
      clockSkew = skew;
      tray?.refresh();
    });

  stopScreenWatch = watchScreenState({
    onOff: () => void controller.onScreenOff(),
    onOn: () => {
      controller.onScreenOn();
      checkClock();
    },
  });

  registerIpcHandlers(
    controller,
    tasks,
    wm,
    {
      signIn: firebase?.signIn ?? (async () => {}),
      useLocal: firebase?.useLocal ?? (async () => {}),
    },
    firebase?.encryption,
  );

  const tray = createTray(
    {
      openPicker: () => void controller.openPicker(),
      openManagement: () => controller.openManagement(),
      moveNowToInbox: () => void moveNowToInbox(tasks, wm),
      restart: () => void controller.restart(),
      exit: () => void controller.exit(),
      logout: firebase ? () => void firebase.logout() : undefined,
      openEncryption: firebase ? () => wm.showEncryption() : undefined,
      signInToSync,
      language: {
        current: () => loadLanguageSetting(settingsFile()),
        change: (value) => void changeLanguage(value, controller, wm),
      },
      leaveDefaults: {
        current: () => loadLeaveDefaults(settingsFile()),
        change: (patch) => saveLeaveDefaults(settingsFile(), patch),
      },
      clockSkewMinutes: () => clockSkew,
    },
    TEST_MODE,
  );
  checkClock();

  // Windows only: the Linux .deb is updated by hand (_docs/desktop-update.md).
  // There is no app-update.yml outside the packaged app, so the check would fail in development.
  if (process.platform === "win32" && app.isPackaged) {
    startUpdateCheck({
      updater: autoUpdater,
      currentVersion: app.getVersion(),
      ask: async ({ message, detail, buttons }) => {
        const { response } = await showMessageBox(wm, {
          type: "info",
          buttons,
          defaultId: 0,
          cancelId: buttons.length - 1,
          noLink: true,
          title: t().update.title,
          message,
          detail,
        });
        return response;
      },
      showError: (message) => void showMessageBox(wm, { type: "error", title: t().update.title, message }),
      openReleasePage: (version) => void shell.openExternal(`${RELEASES_URL}/tag/v${version}`),
      restartToInstall: () => void controller.installUpdate(),
    });
  }

  // A second launch: ask whether to bring this instance to front or restart it.
  app.on("second-instance", async () => {
    const { response } = await showMessageBox(wm, {
      type: "question",
      buttons: [t().dialogs.bringToFront, t().common.restart, t().common.cancel],
      defaultId: 0,
      cancelId: 2,
      noLink: true,
      title: "Shiodoki",
      message: t().dialogs.alreadyRunning,
    });
    if (response === 0) void controller.openPicker();
    if (response === 1) void controller.restart();
  });

  // Ctrl+C in the terminal or OS logout: record the running session first.
  app.on("before-quit", (event) => {
    if (controller.isShuttingDown) return;
    event.preventDefault();
    void controller.exit();
  });

  return { controller, windows: wm };
}

main();
