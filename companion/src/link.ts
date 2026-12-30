// The companion's core, from the window: the link's state (`link` events), pairing, and calls to an R1's allowed API
// (src-tauri/src/link.rs; r1d's crate::link decides what's allowed). In a plain browser (no Tauri) it's a demo R1, so
// the window can be designed and checked without one.

import { useCallback, useEffect, useRef, useState } from "react";
import { demo } from "./demo";

export interface R1Info {
  id: string;
  name: string;
  online: boolean;
  path: "direct" | "relay" | "none" | null;
}

export interface LinkState {
  me: { id: string; name: string };
  r1s: R1Info[];
  pairing: { uri: string; svg: string; left_s: number } | null;
  asking: { r1: string; name: string; code: string } | null;
}

/** An agent, as r1d's `/api/agents` gives it. */
export interface Agent {
  id: string;
  name: string;
  form: string;
  color: string;
  finish: string;
  eyes?: string;
  wear?: string[];
  role: string;
  /** One line the user added, at most 200 characters. */
  custom?: string;
  brain: string;
  personality: string;
  state?: string;
  unread?: number;
  can?: Record<string, "ask" | "allow" | "never">;
  /** Where it works: `r1`, or `computer:<key>` (a linked computer runs its turns). */
  works_on?: string;
  /** On a computer: the folders it may work in besides its own. */
  folders?: string[];
  /** On a computer: the permission mode its new chats start in. */
  mode?: string;
  /** On a computer: which, and whether it's connected now. */
  computer?: { name: string | null; connected: boolean };
}

export const inTauri = typeof window !== "undefined" && "__TAURI_INTERNALS__" in window;
/** The app on a Mac: macOS draws the window's buttons, and installing r1os over USB isn't there yet. */
export const onMac = inTauri && /Mac/.test(navigator.userAgent);

async function invoke<T>(cmd: string, args?: Record<string, unknown>): Promise<T> {
  if (!inTauri) return demo.invoke(cmd, args) as Promise<T>;
  const { invoke } = await import("@tauri-apps/api/core");
  return invoke<T>(cmd, args);
}

async function listen<T>(event: string, fn: (payload: T) => void): Promise<() => void> {
  if (!inTauri) return demo.listen(event, fn as (p: unknown) => void);
  const { listen } = await import("@tauri-apps/api/event");
  return listen<T>(event, (e) => fn(e.payload));
}

export const link = {
  state: () => invoke<LinkState>("link_state"),
  pair: () => invoke<LinkState>("pair_start"),
  stop: () => invoke<void>("pair_stop"),
  answer: (yes: boolean) => invoke<void>("pair_answer", { yes }),
  unlink: (id: string) => invoke<void>("unlink", { id }),
};

/** One of an R1's routes: its JSON, or an error with r1d's words. */
export async function api<T = unknown>(id: string, method: string, path: string, body?: unknown): Promise<T> {
  const r = await invoke<{ status: number; body: unknown }>("r1_api", { id, method, path, body: body ?? null });
  if (r.status >= 400) {
    const b = r.body as { error?: string } | string;
    throw new Error(typeof b === "string" ? b : (b?.error ?? `r1d said ${r.status}`));
  }
  return r.body as T;
}

/** A file from one of r1d's routes (a photo): a URL for it in this window. */
export async function apiFile(id: string, path: string): Promise<string> {
  const r = await invoke<{ status: number; mime?: string; base64?: string; body?: unknown }>("r1_api", { id, method: "GET", path, body: null });
  if (r.status >= 400 || !r.base64) throw new Error(`r1d said ${r.status}`);
  const bytes = Uint8Array.from(atob(r.base64), (c) => c.charCodeAt(0));
  return URL.createObjectURL(new Blob([bytes], { type: r.mime || "application/octet-stream" }));
}

/** The link's state, live. */
export function useLink(): LinkState | null {
  const [s, setS] = useState<LinkState | null>(null);
  useEffect(() => {
    let off: (() => void) | undefined;
    let gone = false;
    link.state().then((v) => !gone && setS(v));
    listen<LinkState>("link", (v) => setS(v)).then((f) => (gone ? f() : (off = f)));
    return () => {
      gone = true;
      off?.();
    };
  }, []);
  return s;
}

/** An R1's events (the ones r1d forwards to computers), while `id` is set. */
export function useR1Events(id: string | null, fn: (event: { type: string; [k: string]: unknown }) => void) {
  const ref = useRef(fn);
  ref.current = fn;
  useEffect(() => {
    if (!id) return;
    let off: (() => void) | undefined;
    let gone = false;
    listen<{ r1: string; event: { type: string } }>("r1", (p) => p.r1 === id && ref.current(p.event)).then((f) =>
      gone ? f() : (off = f),
    );
    return () => {
      gone = true;
      off?.();
    };
  }, [id]);
}

/** The menu's "link an R1". */
export function onPairRequest(fn: () => void): Promise<() => void> {
  return listen("pair", fn);
}

export async function windowDo(what: "minimize" | "toggleMaximize" | "close") {
  if (!inTauri) return;
  const { getCurrentWindow } = await import("@tauri-apps/api/window");
  await getCurrentWindow()[what]();
}

/** Opens a sign-in page in the computer's browser. */
export async function openUrl(url: string) {
  if (!/^https?:\/\//.test(url)) return;
  if (!inTauri) {
    window.open(url, "_blank", "noopener");
    return;
  }
  const { openUrl } = await import("@tauri-apps/plugin-opener");
  await openUrl(url);
}

/** A photo or recording from the R1, as a URL in this window: fetched through the link once. */
const mediaUrls = new Map<string, Promise<string>>();
export function mediaUrl(id: string, media: string): Promise<string> {
  const key = `${id}/${media}`;
  let p = mediaUrls.get(key);
  if (!p) {
    p = apiFile(id, `/api/media/${media}/file`);
    p.catch(() => mediaUrls.delete(key));
    mediaUrls.set(key, p);
  }
  return p;
}

/** Bytes to one of r1d's routes (a photo dropped in): its answer's body. */
export async function upload<T = unknown>(id: string, method: string, path: string, mime: string, base64: string): Promise<T> {
  const r = await invoke<{ status: number; body: unknown }>("r1_api", { id, method, path, body: null, base64, mime });
  if (r.status >= 400) {
    const b = r.body as { error?: string } | string;
    throw new Error(typeof b === "string" ? b : (b?.error ?? `r1d said ${r.status}`));
  }
  return r.body as T;
}

/** A file from one of r1d's routes, as it came: its type and bytes (base64). */
export async function apiBytes(id: string, path: string): Promise<{ mime: string; base64: string }> {
  const r = await invoke<{ status: number; mime?: string; base64?: string }>("r1_api", { id, method: "GET", path, body: null });
  if (r.status >= 400 || !r.base64) throw new Error(`r1d said ${r.status}`);
  return { mime: r.mime ?? "application/octet-stream", base64: r.base64 };
}

/** Saves something in Downloads\r1os (`name` made free there) and shows it (in Explorer, or the Finder): where it went. Outside
 *  Tauri, the browser downloads it. */
export async function saveDownload(name: string, what: { base64?: string; text?: string; mime?: string }): Promise<string> {
  if (!inTauri) {
    const bytes = what.base64 ? Uint8Array.from(atob(what.base64), (c) => c.charCodeAt(0)) : new TextEncoder().encode(what.text ?? "");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([bytes], { type: what.mime ?? "application/octet-stream" }));
    a.download = name;
    a.click();
    return name;
  }
  const path = await invoke<string>("save_download", { name, base64: what.base64 ?? null, text: what.text ?? null });
  await reveal(path);
  return path;
}

/** Shows a file or folder in Explorer (or the Finder). */
export async function reveal(path: string) {
  if (!inTauri) return;
  const { revealItemInDir } = await import("@tauri-apps/plugin-opener");
  await revealItemInDir(path).catch(() => undefined);
}

/** Backs an R1's data up into the folder chosen for backups (Documents\r1os backups until one is), saying how far it's got. */
export async function backup(id: string, label: string, progress: (done: number, total: number) => void): Promise<{ dir: string; files: number; bytes: number }> {
  const off = await listen<{ r1: string; done: number; total: number }>("backup", (p) => p.r1 === id && progress(p.done, p.total));
  try {
    return await invoke("backup_r1", { id, label });
  } finally {
    off();
  }
}

/** One of an R1's routes, read and kept up to date: again whenever one of `events` comes from the R1. */
export function useGet<T>(id: string, path: string | null, events: string[] = []): { data: T | null; error: string | null; reload: () => void; set: (t: T) => void } {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);
  const reload = useCallback(() => {
    if (!path) return;
    api<T>(id, "GET", path)
      .then((d) => {
        setData(d);
        setError(null);
      })
      .catch((e) => setError(e instanceof Error ? e.message : String(e)));
  }, [id, path]);
  useEffect(reload, [reload]);
  useR1Events(id, (e) => events.includes(e.type) && reload());
  return { data, error, reload, set: setData };
}

/** The companion's settings: how long an R1's link stays once nothing's going on (seconds; 0: only while its screen
 *  is on; ADR-0049). */
export interface Settings {
  idle_s: number;
}
export const settings = {
  get: () => invoke<Settings>("settings_get"),
  set: (s: Settings) => invoke<void>("settings_set", { settings: s }),
};

/** Agents working on this computer (src-tauri/src/runner.rs): the CLIs here, turns running and the last ones. */
export interface PcStatus {
  claude: { path: string | null; version: string | null; signed_in: boolean };
  codex: { path: string | null; signed_in: boolean; account?: string | null; error?: string };
  workspaces: string;
  running: { r1: string; agent: string; chat: string; started: number; tools: string[] }[];
  log: { r1: string; agent: string; chat: string; at: number; ms: number; tools: string[]; ok: boolean; error?: string | null; quiet?: boolean }[];
}
export function usePcStatus(): PcStatus | null {
  const [s, setS] = useState<PcStatus | null>(null);
  useEffect(() => {
    let gone = false;
    let off: (() => void) | undefined;
    const load = () => invoke<PcStatus>("pc_status").then((v) => !gone && setS(v)).catch(() => undefined);
    load();
    listen("runner", load).then((f) => (gone ? f() : (off = f)));
    return () => {
      gone = true;
      off?.();
    };
  }, []);
  return s;
}

/** Signs Claude Code in on this computer: its own page opens in the browser; this resolves when it's done. */
export function claudeSignIn(): Promise<void> {
  return invoke<void>("claude_sign_in");
}

/** Signs the companion's own Codex in: Codex's page opens in the browser; this resolves when it's done. */
export function codexSignIn(): Promise<void> {
  return invoke<void>("codex_sign_in");
}

/** Picks a folder on this computer (for an agent working here, or Rabbit's release unpacked). */
export async function pickFolder(title = "a folder for your agent", demo = "C:\\Users\\you\\Projects\\garden"): Promise<string | null> {
  if (!inTauri) return demo;
  const { open } = await import("@tauri-apps/plugin-dialog");
  const picked = await open({ directory: true, multiple: false, title });
  return typeof picked === "string" ? picked : null;
}

/** Picks the folder the first setup's files come from: r1os's setup files from a release, unzipped, or a checkout. */
export async function pickSetupFiles(): Promise<string | null> {
  if (!inTauri) return String.raw`C:\Users\you\Downloads\r1os-setup-0.1.0`;
  return pickFolder("r1os's setup files (unzipped)");
}

/** Picks r1os's system image for the flash (a `.img`). */
export async function pickSystemImage(): Promise<string | null> {
  if (!inTauri) return String.raw`C:\Users\you\Downloads\r1os-0.2.18-system.img`;
  const { open } = await import("@tauri-apps/plugin-dialog");
  const picked = await open({ directory: false, multiple: false, title: "r1os's system image", filters: [{ name: "system image", extensions: ["img"] }] });
  return typeof picked === "string" ? picked : null;
}

// ---- installing r1os over USB (src-tauri/src/install.rs; docs/specs/companion.md §11) ----------------------------

/** An R1 on USB, as the scan finds it: named by a hash of its serial, never the serial. */
export interface UsbR1 {
  id: string;
  mode: "preloader" | "adb" | "unauthorized" | "fastboot" | "fastbootd" | "no_driver";
  /** In the bootloader. */
  unlocked: boolean | null;
  slot: string | null;
  /** Booted into r1os: its image's version. */
  r1os: string | null;
}
/** What the scan found; `busy` while something else is talking to the R1 (nothing was asked). */
export interface UsbScan {
  busy?: boolean;
  tools?: boolean;
  r1s?: UsbR1[];
}
export interface UsbTools {
  version: string | null;
  pinned: string | null;
  size: number | null;
  terms: string;
}
export interface Drivers {
  r1: boolean;
  mtk: boolean;
}
export interface BackupStatus {
  tools: boolean;
  mtk_driver: boolean;
  /** Where backups go: the folder chosen (ADR-0069), else `default_root`. */
  root: string;
  /** Whether a folder was chosen. */
  chosen: boolean;
  /** Whether that folder is there (a chosen drive can be unplugged). */
  root_there: boolean;
  /** `Documents\r1os backups`. */
  default_root: string;
  /** This R1's newest backup that verifies, in the chosen folder or the default. */
  latest: string | null;
  skip_phrase: string;
}
export interface BackupMade {
  dir: string;
  identity: string;
  date: string;
  parts: [string, number][];
}
export interface StockStatus {
  ready: boolean;
  bytes: number;
  files: string[];
  release: string;
}
/** A Rabbit update's merge status, from `para`: only `none` lets the flash go ahead. */
export type Merge = "none" | "unknown" | "snapshotted" | "merging" | "cancelled";
export interface ReadStatus {
  read: boolean;
  /** When it was read (ms). */
  at?: number | null;
  merge?: Merge | null;
  vendor_a?: number | null;
  vendor_b?: number | null;
  r1?: string;
}
export interface Checked {
  r1: string;
  slot: string;
  vendor_bytes: number;
  other_vendor_bytes: number;
  merge: Merge;
}
export interface FlashWrite {
  what: "flash" | "erase" | "unlock" | "boot";
  part: string | null;
  bytes: number;
}
export interface FlashPlan {
  r1: string;
  slot: string;
  system: string | null;
  system_bytes: number;
  /** The plan in words, as the flash itself says it. */
  lines: string[];
  writes: FlashWrite[];
  bytes: number;
  /** What has to be typed. */
  confirm: string;
}
/** One of the first setup's inputs in a checkout: which, where under it, whether it's there, and whether the setup
 *  goes on without it. */
export interface SetupInput {
  key: "r1d" | "shell" | "speech_libs" | "speech_model" | "system1" | "translator" | "alpine" | "codex" | "codex_host" | "busybox";
  path: string | null;
  here: boolean;
  optional: boolean;
}
/** Where the first setup's files come from: an r1os checkout, for now (`from` is null until one is picked). */
export interface SetupInputs {
  from: string | null;
  found: SetupInput[];
  /** What's wrong with them, in words. */
  error: string | null;
  ready: boolean;
}
/** What's on a booted R1 for the setup (r1-usb's `setup::Status`). */
export interface SetupStatus {
  /** r1os's image version, if it's r1os's image. */
  image: string | null;
  data: { device: string; kind: string; fs_bytes: number; partition_bytes: number; grown: boolean };
  restarter: "Init" | "Magisk" | "None";
  r1d: { sha256: string; version: string | null } | null;
  r1d_running: boolean;
  online: boolean | null;
  agent_box: {
    rootfs: boolean;
    user: boolean;
    packages: boolean;
    codex: boolean;
    codex_host: boolean;
    alpine: string | null;
    claude: string | null;
    agent_exec: boolean;
    busybox: "Magisk" | "Ours" | "None";
  };
  /** A just-flashed R1 as it's assumed to be, not read from one. */
  assumed: boolean;
}
export interface SetupStep {
  what: "grow" | "speech" | "system1" | "translator" | "r1d" | "shell" | "restart" | "agent_exec" | "busybox" | "agent_box";
  /** The step as the setup itself says it. */
  words: string;
  /** What it sends over USB. */
  bytes: number;
}
export interface SetupPlan {
  /** The R1 it was read from; null for an assumed just-flashed one (with why no R1 was read), which can't be run. */
  r1: string | null;
  assumed: boolean;
  why: string | null;
  steps: SetupStep[];
  /** What's there already, and left alone. */
  already: string[];
  /** The R1 isn't online: the agent box waits for Wi-Fi and a new plan. */
  box_later: boolean;
  status: SetupStatus;
}
/** A booted R1 by its identity, and what the setup read from it. */
export interface SetupR1 {
  r1: string;
  status: SetupStatus;
}

export const install = {
  tools: () => invoke<UsbTools>("usb_tools"),
  fetchTools: () => invoke<{ version: string }>("usb_fetch_tools"),
  scan: () => invoke<UsbScan>("usb_scan"),
  drivers: () => invoke<Drivers>("drivers_status"),
  installDrivers: () => invoke<{ status: Drivers; log: string }>("drivers_install", { mtk: true, usbdk: false }),
  undoDrivers: () => invoke<{ status: Drivers; log: string }>("drivers_undo"),
  backupStatus: (identity: string | null) => invoke<BackupStatus>("backup_status", { identity }),
  fetchBackupTools: () => invoke<void>("backup_fetch_tools"),
  backup: () => invoke<BackupMade>("backup_run"),
  stopBackup: () => invoke<void>("backup_stop"),
  /** The backup skipped for [identity]'s R1 (`null`: before one was seen), if [typed] is the phrase. */
  skipBackup: (typed: string, identity: string | null) => invoke<boolean>("backup_skip", { typed, identity }),
  /** Where backups go from now on: a folder, or `null` for `Documents\r1os backups`. */
  backupFolder: (folder: string | null) => invoke<void>("backup_folder", { folder }),
  stock: () => invoke<StockStatus>("flash_stock_status"),
  fetchStock: (from: string | null) => invoke<void>("flash_fetch_stock", { from }),
  readStatus: (identity: string) => invoke<ReadStatus>("flash_read_status", { identity }),
  readR1: () => invoke<ReadStatus>("flash_read_r1"),
  toBootloader: () => invoke<void>("flash_to_bootloader"),
  leaveBootloader: () => invoke<void>("flash_leave_bootloader"),
  enterFastboot: () => invoke<void>("flash_enter_fastboot"),
  stopEnterFastboot: () => invoke<void>("flash_enter_fastboot_stop"),
  unlockAbility: () => invoke<{ r1: string; unlocked: boolean | null; ability: number | null }>("flash_unlock_ability"),
  check: () => invoke<Checked>("flash_check"),
  prepare: (system: string) => invoke<FlashPlan>("flash_prepare", { system }),
  prepared: () => invoke<{ checked: Checked | null; plan: FlashPlan | null }>("flash_prepared"),
  run: (typed: string) => invoke<void>("flash_run", { typed }),
  /** The first setup's inputs: [from] a checkout just picked, or (null) the one picked before. */
  setupInputs: (from: string | null) => invoke<SetupInputs>("setup_inputs", { from }),
  setupStatus: () => invoke<SetupR1>("setup_status"),
  setupPlan: () => invoke<SetupPlan>("setup_plan"),
  setupPlanned: () => invoke<SetupPlan | null>("setup_planned"),
  setupRun: () => invoke<SetupR1>("setup_run"),
  /** One of the install's progress events, while `fn` is wanted. */
  on: <T>(event: string, fn: (payload: T) => void) => listen<T>(event, fn),
};

/** Starting with the computer (minimised to the tray, or the menu bar): the companion's own setting. */
export const autostart = {
  async get(): Promise<boolean> {
    if (!inTauri) return false;
    const { isEnabled } = await import("@tauri-apps/plugin-autostart");
    return isEnabled();
  },
  async set(on: boolean) {
    if (!inTauri) return;
    const { enable, disable } = await import("@tauri-apps/plugin-autostart");
    await (on ? enable() : disable());
  },
};
