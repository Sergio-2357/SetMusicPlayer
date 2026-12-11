// The dynamic playlist editor (UI.md §3): one operation over a list of
// playlists. Deeper nesting comes from using another dynamic playlist.
// With `playOnly` it plays the combination instead of saving it (no name field).

import * as player from "../player.js";
import * as router from "../router.js";
import * as store from "../store.js";
import { S } from "../strings.js";
import { dragHandle, empty, enableReorder, h, iconButton, pill, row, snackbar, toolbar } from "../ui.js";
import { pickOperand, playlistTile, refName, run } from "./common.js";

const OPS = ["union", "intersection", "difference", "symmetric_difference"];

export function mountDynamicEditor(root, id, { playOnly = false } = {}) {
  const editing = !playOnly && id && id !== "new" ? store.playlist(id) : null;
  const flat = editing?.expr?.args?.every((a) => a.ref);
  let op = flat ? editing.expr.op : "union";
  /** @type {string[]} */
  let operands = flat ? editing.expr.args.map((a) => a.ref) : [];

  const nameInput = h("input", { class: "field", value: editing?.name ?? "", "aria-label": S.playlistNameHint });
  const nameLabel = h("label", { class: "field-box" }, h("span", { class: "field-label", text: S.playlistNameHint }), nameInput);
  const chips = h("div", { class: "chips" });
  const help = h("p", { class: "help" });
  const rows = h("div", { class: "list" });
  const error = h("div", { class: "field-error" });
  const save = pill(playOnly ? S.play : S.save, playOnly ? onPlay : onSave, { kind: "primary wide" });

  enableReorder(rows, (ref, toIndex) => {
    operands = operands.filter((o) => o !== ref);
    operands.splice(toIndex, 0, ref);
    draw();
  });

  function draw() {
    chips.replaceChildren(...OPS.map((o) => h("button", { class: `chip${o === op ? " on" : ""}`, text: S.ops[o], onclick: () => {
      op = o;
      draw();
    } })));
    help.textContent = S.opsHelp[op];
    rows.replaceChildren(...(operands.length
      ? operands.map((ref, i) => {
          const p = ref === "all" ? null : store.playlist(ref);
          const r = row({
            tile: ref === "all" ? "allSongs" : p ? playlistTile(p) : "warning",
            title: refName(ref),
            subtitle: op === "difference" ? (i === 0 ? S.operandKeep : S.operandRemove) : "",
            warning: ref !== "all" && !p,
            trailing: [iconButton("close", S.remove, () => {
              operands = operands.filter((o) => o !== ref);
              draw();
            }), dragHandle()],
          });
          r.dataset.id = ref;
          return r;
        })
      : [empty(S.emptyOperands)]));
    save.disabled = operands.length < 2;
  }

  async function onPlay() {
    if (await player.playExpression({ op, args: operands.map((ref) => ({ ref })) })) router.back();
    else snackbar(S.nothingToPlay);
  }

  async function onSave() {
    const name = nameInput.value.trim();
    if (!name) {
      error.textContent = S.errBlankName;
      return;
    }
    const expr = { op, args: operands.map((ref) => ({ ref })) };
    if (!editing) {
      const res = await run({ type: "createDynamicPlaylist", name, expr });
      if (res) router.back();
      return;
    }
    const res = await run({ type: "setExpression", playlist: editing.id, expr });
    if (!res) return;
    if (name !== editing.name && !(await run({ type: "renamePlaylist", playlist: editing.id, name }))) return;
    router.back();
  }

  root.append(
    toolbar(playOnly ? S.playCombination : editing ? S.editDynamic : S.newDynamic, { back: () => router.back() }),
    h("div", { class: "editor" },
      playOnly ? null : nameLabel, playOnly ? null : error,
      h("div", { class: "section-label", text: S.combine }), chips, help,
      h("div", { class: "section-head" },
        h("div", { class: "section-label", text: S.operands }),
        pill(S.addPlaylist, async () => {
          const ref = await pickOperand(editing?.id ?? null, operands);
          if (ref) {
            operands.push(ref);
            draw();
          }
        }, { kind: "tonal", iconName: "add" })),
      rows),
    h("div", { class: "bottom-action" }, save),
  );
  draw();
  return {};
}
