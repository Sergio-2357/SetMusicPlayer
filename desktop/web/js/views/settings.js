// Settings (UI.md §3): Google Drive sync first, then the volume settings
// (SEMANTICS §13, §14), then the PC's music folder.

import { get, send } from "../api.js";
import * as player from "../player.js";
import * as router from "../router.js";
import * as sound from "../sound.js";
import * as store from "../store.js";
import { ago, S } from "../strings.js";
import { chooseOne, confirm, h, pill, snackbar, toolbar } from "../ui.js";
import { NORMALIZATIONS } from "../volume.js";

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

  // --- volume ---------------------------------------------------------------------------------
  const switchRow = (title, detail, isOn, flipIt) => {
    const button = h("button", { class: "switch", role: "switch", "aria-label": title, onclick: flipIt });
    const el = h("div", { class: "setting", onclick: (e) => e.target !== button && flipIt() },
      h("div", { class: "setting-text" },
        h("div", { class: "setting-title", text: title }),
        h("div", { class: "setting-detail", text: detail })),
      button);
    return { el, draw: () => {
      button.classList.toggle("on", isOn());
      button.setAttribute("aria-checked", String(isOn()));
    } };
  };
  const slider = switchRow(S.volumeSliderTitle, S.volumeSliderDetail, () => sound.settings.volumeSlider,
    () => sound.update({ volumeSlider: !sound.settings.volumeSlider }));
  const boost = switchRow(S.volumeBoostTitle, S.volumeBoostDetail, () => sound.settings.volumeBoost,
    () => sound.update({ volumeBoost: !sound.settings.volumeBoost }));
  const normalizationValue = h("div", { class: "setting-value" });
  const normalization = h("div", { class: "setting", role: "button", tabindex: "0", onclick: async () => {
    const choice = await chooseOne(S.normalizationTitle,
      NORMALIZATIONS.map((value) => ({ value, label: S.normalizations[value] })), sound.settings.normalization);
    if (choice === null || choice === sound.settings.normalization) return;
    await sound.update({ normalization: choice });
    player.normalizationChanged();
  } },
  h("div", { class: "setting-text" },
    h("div", { class: "setting-title", text: S.normalizationTitle }),
    normalizationValue,
    h("div", { class: "setting-detail", text: S.normalizationDetail })));
  const drawVolume = () => {
    slider.draw();
    boost.draw();
    boost.el.hidden = !sound.settings.volumeSlider; // the 200% switch only while the slider is on
    normalizationValue.textContent = S.normalizations[sound.settings.normalization];
  };
  const stopSound = sound.subscribe(drawVolume);

  // --- playlist order (SEMANTICS §15): the root of the song count that divides a playlist's total
  const rootValue = h("div", { class: "setting-value" });
  const rootSlider = h("input", { type: "range", class: "seek", min: "1", max: "5", step: "0.5", value: "2",
    "aria-label": S.playlistOrderTitle });
  const drawRoot = () => {
    const k = rootSlider.valueAsNumber;
    rootValue.textContent = S.playlistOrderValue(k);
    rootSlider.style.setProperty("--fill", `${((k - 1) / 4) * 100}%`);
  };
  rootSlider.addEventListener("input", drawRoot);
  rootSlider.addEventListener("change", () => send("PUT", "/api/settings", { playlistSizeRoot: rootSlider.valueAsNumber }));
  const playlistOrder = h("div", { class: "playlist-order" },
    h("div", { class: "setting-title", text: S.playlistOrderTitle }),
    rootValue,
    h("div", { class: "setting-detail", text: S.playlistOrderDetail }),
    rootSlider);
  drawRoot();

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
      h("div", { class: "volume-settings" }, slider.el, boost.el, normalization),
      playlistOrder,
      h("div", { class: "setting-title", text: S.musicFolder }),
      h("div", { class: "setting-detail", text: S.musicFolderDetail }),
      h("div", { class: "folder-row" }, folderInput, pill(S.save, saveFolder, { kind: "tonal" })),
      folderError));

  get("/api/settings").then((s) => {
    folderInput.value = s.musicFolder;
    rootSlider.value = String(s.playlistSizeRoot ?? 2);
    drawRoot();
  });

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
  drawVolume();
  return { update, destroy: stopSound };
}
