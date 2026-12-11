// Search (SEMANTICS §9), a direct port of core/search.py. Item texts arrive
// already normalized from the server; only the query is normalized here.

/**
 * NFKD → drop non-spacing marks → lowercase → collapse whitespace → trim.
 * @param {string} text
 * @returns {string}
 */
export function normalize(text) {
  return text.normalize("NFKD").replace(/\p{Mn}/gu, "").toLowerCase().split(/\s+/).filter(Boolean).join(" ");
}

/**
 * @param {string} query
 * @returns {string[]}
 */
export function queryWords(query) {
  const n = normalize(query);
  return n ? n.split(" ") : [];
}

/**
 * True if every query word is a substring of the (already normalized) text.
 * @param {string[]} words
 * @param {string} normalizedText
 */
export function matches(words, normalizedText) {
  return words.every((w) => normalizedText.includes(w));
}

/**
 * Keeps the items whose `search` text matches the query, in their own order.
 * @template {{search: string}} T
 * @param {T[]} items
 * @param {string} query
 * @returns {T[]}
 */
export function filter(items, query) {
  const words = queryWords(query);
  return words.length ? items.filter((i) => matches(words, i.search)) : items;
}
