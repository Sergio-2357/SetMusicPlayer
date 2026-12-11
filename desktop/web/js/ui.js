// The building blocks every screen uses, mirroring the phone's (ARCHITECTURE §3.2):
// toolbar, search field, the one list row, buttons, dialogs, menus and the snackbar.

import { ICONS } from "../generated/icons.js";
import { filter } from "./search.js";
import { S } from "./strings.js";

/**
 * Creates an element. `props` keys: class, text, on<Event>, dataset, other attributes.
 * @param {string} tag
 * @param {Record<string, any>} [props]
 * @param {...(Node|string|null|undefined|false)} children
 * @returns {HTMLElement}
 */
export function h(tag, props = {}, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (v === undefined || v === null || v === false) continue;
    if (k === "class") el.className = v;
    else if (k === "text") el.textContent = v;
    else if (k === "dataset") Object.assign(el.dataset, v);
    else if (k.startsWith("on")) el.addEventListener(k.slice(2).toLowerCase(), v);
    else if (k in el && typeof v !== "string") el[k] = v;
    else el.setAttribute(k, v === true ? "" : v);
  }
  for (const c of children) if (c !== null && c !== undefined && c !== false) el.append(c);
  return el;
}

/** An SVG icon from design/tokens.json. */
export function icon(name, cls = "icon") {
  const ns = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(ns, "svg");
  svg.setAttribute("viewBox", "0 0 24 24");
  svg.setAttribute("class", cls);
  svg.setAttribute("aria-hidden", "true");
  const path = document.createElementNS(ns, "path");
  path.setAttribute("d", ICONS[name] ?? "");
  svg.append(path);
  return svg;
}

/** A round icon button. */
export function iconButton(name, label, onClick, cls = "") {
  return h("button", { class: `icon-button ${cls}`, title: label, "aria-label": label, onclick: (e) => {
    e.stopPropagation();
    onClick(e);
  } }, icon(name));
}

/** A pill button: "primary" (accent) or "tonal" (accent-soft). */
export function pill(text, onClick, { kind = "primary", iconName = null } = {}) {
  return h("button", { class: `pill ${kind}`, onclick: onClick }, iconName ? icon(iconName) : null, text);
}

/** Toolbar: [←] Title [⋮]. */
export function toolbar(title, { back = null, menu = null } = {}) {
  return h("header", { class: "toolbar" },
    back ? iconButton("back", S.back, back) : null,
    h("h1", { text: title }),
    menu ? iconButton("moreVert", S.more, (e) => showMenu(e.currentTarget, menu())) : null);
}

/**
 * The pill search field; calls `onChange(query)` as you type.
 * @param {(q: string) => void} onChange
 */
export function searchField(onChange, value = "") {
  const input = h("input", { type: "search", placeholder: S.search, value, "aria-label": S.search,
    oninput: () => {
      clear.hidden = !input.value;
      onChange(input.value);
    } });
  const clear = iconButton("close", S.cancel, () => {
    input.value = "";
    clear.hidden = true;
    onChange("");
    input.focus();
  }, "clear");
  clear.hidden = !value;
  return h("label", { class: "search" }, icon("search"), input, clear);
}

/**
 * The one list row: tile, two lines, trailing actions.
 * @param {{tile?: string, title: string, subtitle?: string, isNew?: boolean, accent?: boolean,
 *   warning?: boolean, dim?: boolean, trailing?: Node[], onClick?: () => void, checked?: boolean}} r
 */
export function row(r) {
  const second = h("div", { class: "subtitle" },
    r.isNew ? h("span", { class: "new-label", text: S.newLabel }) : null,
    r.subtitle ?? "");
  return h("div", {
    class: `row${r.accent ? " accent" : ""}${r.warning ? " warning" : ""}${r.dim ? " dim" : ""}${r.onClick ? " clickable" : ""}`,
    onclick: r.onClick, role: r.onClick ? "button" : null, tabindex: r.onClick ? "0" : null,
    onkeydown: r.onClick ? (e) => e.key === "Enter" && e.target === e.currentTarget && r.onClick() : null,
  },
  h("div", { class: "tile" }, icon(r.tile ?? "song")),
  h("div", { class: "lines" }, h("div", { class: "title", text: r.title }), second),
  r.checked !== undefined ? h("div", { class: `check${r.checked ? " on" : ""}` }, icon("check")) : null,
  ...(r.trailing ?? []));
}

/** One centered line of secondary text. */
export const empty = (text) => h("div", { class: "empty", text });

/**
 * A searchable list: renders `items` through `render`, filtered by the query.
 * Returns the element and an `update(items)` that keeps the query.
 */
export function searchableList({ render, emptyText, header = null, query = "" }) {
  let items = [];
  const list = h("div", { class: "list" });
  const draw = () => {
    const shown = filter(items, query);
    list.replaceChildren(...(shown.length ? shown.map(render) : [empty(items.length ? S.noResults : emptyText())]));
  };
  const field = searchField((q) => {
    query = q;
    draw();
  }, query);
  return {
    search: field,
    list,
    get query() {
      return query;
    },
    update(next) {
      items = next;
      draw();
    },
    header,
  };
}

// --- overlays ---------------------------------------------------------------------------------

const overlay = () => document.getElementById("overlay");

/**
 * Shows a centered modal card; `build(close)` returns its content.
 * Resolves with the value passed to close() (undefined when dismissed).
 */
export function modal(build, cls = "") {
  return new Promise((resolve) => {
    const scrim = h("div", { class: "scrim" });
    const card = h("div", { class: `card ${cls}`, role: "dialog", "aria-modal": "true" });
    const close = (value) => {
      document.removeEventListener("keydown", onKey, true);
      scrim.remove();
      resolve(value);
    };
    const onKey = (e) => {
      if (e.key === "Escape") {
        e.stopPropagation();
        close(undefined);
      }
    };
    scrim.addEventListener("mousedown", (e) => e.target === scrim && close(undefined));
    document.addEventListener("keydown", onKey, true);
    card.append(...[build(close)].flat());
    scrim.append(card);
    overlay().append(scrim);
    card.querySelector("input")?.focus();
  });
}

/** Text buttons at the bottom right of a dialog. */
export const actions = (...buttons) => h("div", { class: "actions" }, ...buttons);
export const textButton = (text, onClick, cls = "") => h("button", { class: `text-button ${cls}`, text, onclick: onClick });

/** A message with OK, or Cancel/confirm. Resolves true when confirmed. */
export function confirm({ title, message, confirmText = S.ok, cancel = true }) {
  return modal((close) => [
    h("h2", { text: title }),
    message ? h("p", { class: "message", text: message }) : null,
    actions(cancel ? textButton(S.cancel, () => close(false)) : null,
      textButton(confirmText, () => close(true))),
  ]).then((v) => v === true);
}

/** A name field; resolves with the trimmed name, or null when cancelled. */
export function promptName({ title, value = "", confirmText = S.save }) {
  return modal((close) => {
    const input = h("input", { class: "field", value, placeholder: S.playlistNameHint, "aria-label": S.playlistNameHint });
    const error = h("div", { class: "field-error" });
    const done = () => {
      if (!input.value.trim()) {
        error.textContent = S.errBlankName;
        return;
      }
      close(input.value.trim());
    };
    input.addEventListener("keydown", (e) => e.key === "Enter" && done());
    return [h("h2", { text: title }), input, error,
      actions(textButton(S.cancel, () => close(null)), textButton(confirmText, done))];
  }).then((v) => (typeof v === "string" ? v : null));
}

/** A list of choices; resolves with the chosen value. */
export function choose(title, choices) {
  return modal((close) => [
    h("h2", { text: title }),
    h("div", { class: "choices" }, ...choices.map((c) => h("button", { class: "choice", text: c.label, onclick: () => close(c.value) }))),
  ]);
}

/**
 * A single choice with radio buttons and Cancel; resolves to the chosen value,
 * or null when cancelled.
 * @param {string} title
 * @param {{label: string, value: string}[]} options
 * @param {string} selected
 */
export function chooseOne(title, options, selected) {
  return modal((close) => [
    h("h2", { text: title }),
    h("div", { class: "radios", role: "radiogroup" }, ...options.map((o) => h("button", {
      class: `radio${o.value === selected ? " on" : ""}`, role: "radio", "aria-checked": String(o.value === selected),
      onclick: () => close(o.value),
    }, h("span", { class: "radio-mark" }), o.label))),
    actions(textButton(S.cancel, () => close(null))),
  ]);
}

/**
 * A popup menu next to `anchor`.
 * @param {HTMLElement} anchor
 * @param {{label: string, action: () => void}[]} items
 */
export function showMenu(anchor, items) {
  const scrim = h("div", { class: "menu-scrim", onmousedown: (e) => e.target === scrim && scrim.remove() });
  const menu = h("div", { class: "menu", role: "menu" },
    ...items.map((it) => h("button", { class: "menu-item", role: "menuitem", text: it.label, onclick: () => {
      scrim.remove();
      it.action();
    } })));
  scrim.append(menu);
  overlay().append(scrim);
  const a = anchor.getBoundingClientRect();
  const m = menu.getBoundingClientRect();
  menu.style.top = `${Math.min(a.bottom - 8, innerHeight - m.height - 8)}px`;
  menu.style.left = `${Math.max(8, a.right - m.width)}px`;
  menu.querySelector("button")?.focus();
}

let snackTimer = 0;

/** A short message above the mini player. */
export function snackbar(text) {
  const bar = document.getElementById("snackbar");
  bar.textContent = text;
  bar.hidden = false;
  clearTimeout(snackTimer);
  snackTimer = setTimeout(() => (bar.hidden = true), 3500);
}

/**
 * Lets the user reorder `list`'s rows by dragging their handles.
 * `onMove(id, toIndex)` gets the index among the other rows (SEMANTICS §6 moveSong).
 * @param {HTMLElement} list rows carry data-id and contain a .drag-handle
 */
export function enableReorder(list, onMove) {
  let dragged = null;
  list.addEventListener("dragstart", (e) => {
    const r = e.target.closest?.(".row");
    if (!r || !r.dataset.id) return;
    dragged = r;
    r.classList.add("dragging");
    e.dataTransfer.effectAllowed = "move";
    e.dataTransfer.setData("text/x-setmusicplayer-row", r.dataset.id);
  });
  list.addEventListener("dragover", (e) => {
    if (!dragged) return;
    e.preventDefault();
    const over = e.target.closest?.(".row");
    if (!over || over === dragged) return;
    const box = over.getBoundingClientRect();
    over.parentNode.insertBefore(dragged, e.clientY < box.top + box.height / 2 ? over : over.nextSibling);
  });
  list.addEventListener("drop", (e) => dragged && e.preventDefault());
  list.addEventListener("dragend", () => {
    if (!dragged) return;
    const rows = [...list.querySelectorAll(".row[data-id]")];
    const id = dragged.dataset.id;
    dragged.classList.remove("dragging");
    dragged.removeAttribute("draggable");
    dragged = null;
    onMove(id, rows.findIndex((r) => r.dataset.id === id));
  });
}

/** The drag handle of a reorderable row (only the handle starts a drag). */
export function dragHandle() {
  const handle = h("div", { class: "drag-handle", title: "Drag to reorder" }, icon("dragHandle"));
  handle.addEventListener("mousedown", () => handle.closest(".row")?.setAttribute("draggable", "true"));
  handle.addEventListener("mouseup", () => handle.closest(".row")?.removeAttribute("draggable"));
  handle.addEventListener("click", (e) => e.stopPropagation());
  return handle;
}
