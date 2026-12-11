// The server's HTTP API (ARCHITECTURE §4.3). Every change carries the page's header.

const HEADERS = { "X-SetMusicPlayer": "1" };

/**
 * @param {string} path
 * @returns {Promise<any>}
 */
export async function get(path) {
  const r = await fetch(path, { cache: "no-store" });
  if (!r.ok) throw new Error(`${path}: ${r.status}`);
  return r.json();
}

/**
 * Sends JSON; resolves to {ok, status, data} (errors included, never throws for HTTP errors).
 * @param {string} method
 * @param {string} path
 * @param {object} [body]
 */
export async function send(method, path, body) {
  const r = await fetch(path, {
    method,
    headers: { ...HEADERS, "Content-Type": "application/json" },
    body: JSON.stringify(body ?? {}),
  });
  let data = null;
  try {
    data = await r.json();
  } catch {
    data = null;
  }
  return { ok: r.ok, status: r.status, data };
}

/** Runs a core command (SEMANTICS §6). */
export const command = (cmd) => send("POST", "/api/commands", cmd);

/**
 * Copies files into the music folder and marks them.
 * @param {File[]} files
 * @returns {Promise<{name: string, status: string, song: string|null}[]>}
 */
export async function upload(files) {
  const form = new FormData();
  for (const f of files) form.append("files", f, f.name);
  const r = await fetch("/api/upload", { method: "POST", headers: HEADERS, body: form });
  if (!r.ok) throw new Error(`upload: ${r.status}`);
  return (await r.json()).results;
}

/**
 * Listens to the server's change events.
 * @param {(event: string) => void} onEvent
 */
export function listen(onEvent) {
  const source = new EventSource("/api/events");
  for (const name of ["library", "sync", "downloads"]) source.addEventListener(name, () => onEvent(name));
  source.onopen = () => onEvent("reconnected");
  return source;
}
