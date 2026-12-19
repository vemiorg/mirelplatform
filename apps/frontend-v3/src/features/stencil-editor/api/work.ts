import { parseDocument, isScalar } from 'yaml';
import { review, type Entry } from './draftReviews';
export type WorkKey = { id: string; serial: string; version: string };
export type Files = Record<string, string>;
export type Work = { key: WorkKey; files: Files };
export type Destination = {
  scope: string;
  workflow: 'ON' | 'OFF' | null;
  publisher: boolean;
};
export type Versions = {
  entries: Entry[];
  live: { scope: string; id: string; serial: string }[];
  work: WorkKey[];
  destinations: Destination[];
  editable: boolean;
  managed?: string[];
};

export function withSerial(files: Files, serial: string) {
  const path = 'stencil-settings.yml';
  const doc = parseDocument(files[path] ?? '');
  if (doc.errors.length) throw new Error('stencil-settings.yml の構文を確認してください。');
  const value = doc.getIn(['stencil', 'config', 'serial'], true);
  if (isScalar(value) && value.range && !value.anchor) {
    return {
      ...files,
      [path]: files[path]!.slice(0, value.range[0]) + serial + files[path]!.slice(value.range[1]),
    };
  }
  doc.setIn(['stencil', 'config', 'serial'], serial);
  return { ...files, [path]: doc.toString({ lineWidth: 0 }) };
}
export async function createWork(
  tenant: string,
  id: string,
  files: Files,
  previous: string,
  createOnly = false,
) {
  const today = new Date().toLocaleDateString('sv-SE').replaceAll('-', '').slice(2);
  const letter =
    previous.startsWith(today) && previous[6] && previous[6] < 'Z'
      ? String.fromCharCode(previous.charCodeAt(6) + 1)
      : 'A';
  const serial = today + letter;
  return review<WorkKey>(tenant, '/save', {
    key: { id, serial, version: null },
    createOnly,
    files: withSerial(files, serial),
  });
}
