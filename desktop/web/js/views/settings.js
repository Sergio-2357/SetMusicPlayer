// Settings (UI.md §3): Google Drive sync first, then the PC's music folder.

import { get, send } from "../api.js";
import * as router from "../router.js";
import * as store from "../store.js";
import { ago, S } from "../strings.js";
import { confirm, h, pill, snackbar, toolbar } from "../ui.js";

export function mountSettings(root) {
  const toggle = h("button", { class: "switch", role: "switch", "aria-label": S.syncTitle, onclick: () => flip() });
  const status = h("div", { class: "sync-status" });
  const folderInput = h("input", { class: "field", "aria-label": S.musicFolder });
  const folderError = h("div", { class: "field-error" });

  async function flip() {
    if (store.syncStatus.state === "off") {
      await send("POST", "/api/sync/on");
    } else if (await confirm({ title: S.syncTurnOff, message: S.syncTurnOffConfirm, confirmText: S.syncTurnOff })) {
      await send("POST", "/api/sync/off");
    }
    store.refreshSync();
  }

  async function saveFolder() {
    const r = await send("PUT", "/api/settings", { musicFolder: folderInput.value });
    folderError.textContent = r.ok ? "" : r.data?.detail?.message ?? S.errGeneric(r.status);
    if (r.ok) {
      folderInput.value = r.data.musicFolder;
      snackbar(S.musicFolderSaved);
    }
  }
  folderInput.addEventListener("keydown", (e) => e.key === "Enter" && saveFolder());

  root.append(
    toolbar(S.settings, { back: () => router.back() }),
    h("div", { class: "settings" },
      h("div", { class: "setting", onclick: (e) => e.target !== toggle && flip() },
        h("div", { class: "setting-text" },
          h("div", { class: "setting-title", text: S.syncTitle }),
          h("div", { class: "setting-detail", text: S.syncDetail })),
        toggle),
      status,
      h("p", { class: "explanation", text: S.syncExplanation }),
      h("div", { class: "setting-title", text: S.musicFolder }),
      h("div", { class: "setting-detail", text: S.musicFolderDetail }),
      h("div", { class: "folder-row" }, folderInput, pill(S.save, saveFolder, { kind: "tonal" })),
      folderError));

  get("/api/settings").then((s) => (folderInput.value = s.musicFolder));

  const update = () => {
    const s = store.syncStatus;
    const on = s.state !== "off" && s.state !== "signing_in";
    toggle.classList.toggle("on", on || s.state === "signing_in");
    toggle.setAttribute("aria-checked", String(on));
    const last = s.lastSyncAt ? S.syncLast(ago(s.lastSyncAt)) : "";
    const lines = {
      off: s.error ? [h("div", { class: "status-title warning", text: S.syncSignInFailed }), h("div", { class: "status-detail warning", text: s.error })] : [],
      signing_in: [h("div", { class: "status-title", text: S.syncSigningIn })],
      running: [h("div", { class: "status-title", text: S.syncRunning }), last && h("div", { class: "status-detail", text: last })],
      idle: [h("div", { class: "status-title", text: s.lastSyncAt ? S.syncIdle : S.syncNever }), last && h("div", { class: "status-detail", text: last })],
      failed: [h("div", { class: "status-title warning", text: S.syncFailed }), h("div", { class: "status-detail warning", text: s.error }),
        last && h("div", { class: "status-detail", text: last })],
      needs_sign_in: [h("div", { class: "status-title warning", text: S.syncNeedsSignIn }),
        h("div", { class: "status-detail", text: s.error || S.syncNeedsSignInDetail })],
      needs_app_update: [h("div", { class: "status-title warning", text: S.syncNeedsUpdate })],
    }[s.state] ?? [];
    const button = s.state === "needs_sign_in"
      ? pill(S.syncSignIn, async () => {
          await send("POST", "/api/sync/signin");
          store.refreshSync();
        })
      : ["idle", "failed", "running"].includes(s.state)
        ? pill(S.syncNow, async () => {
            await send("POST", "/api/sync/now");
          }, { kind: "tonal" })
        : null;
    if (button && s.state === "running") button.disabled = true;
    status.replaceChildren(...lines.filter(Boolean), button ?? "");
  };
  update();
  return { update };
}
