// Adding audio files from the PC: copied into the music folder and marked.

import { upload } from "./api.js";
import { S } from "./strings.js";
import { snackbar } from "./ui.js";

/** @param {File[]} files */
export async function addFiles(files) {
  if (!files.length) return;
  snackbar(S.uploading(files.length));
  try {
    const results = await upload(files);
    const count = (s) => results.filter((r) => r.status === s).length;
    snackbar(S.uploaded(count("added") + count("marked"), count("already"), count("not_audio")));
  } catch {
    snackbar(S.uploadFailed);
  }
}
