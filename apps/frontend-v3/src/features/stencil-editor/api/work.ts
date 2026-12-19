import { parseDocument, isScalar } from 'yaml';
import { review, type Entry } from './draftReviews';
export type WorkKey = { id: string; serial: string; version: string | null };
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
export function nextSerial(previous: string) {
  const today = new Date().toLocaleDateString('sv-SE').replaceAll('-', '').slice(2);
  const letter =
    previous.startsWith(today) && previous[6] && previous[6] < 'Z'
      ? String.fromCharCode(previous.charCodeAt(6) + 1)
      : 'A';
  return today + letter;
}
export function workUrl(id: string, from?: string, settings = false) {
  const query = new URLSearchParams({ work: id });
  if (from) query.set('from', from);
  if (settings) query.set('settings', '1');
  return '/promarker/reviews?' + query;
}
export const settingsPath = 'stencil-settings.yml';
export function settingsOf(files: Files) {
  try {
    const doc = parseDocument(files[settingsPath] ?? '');
    if (doc.errors.length) return;
    const config = doc.toJS({ maxAliasCount: 0 })?.stencil?.config;
    if (!config || typeof config !== 'object') return;
    return config as Record<string, unknown>;
  } catch {
    return;
  }
}
export function checkHeader(files: Files, id: string, serial: string) {
  const c = settingsOf(files);
  if (!c) return;
  if (c.id !== id) throw new Error('stencil-settings.yml の id を ' + id + ' に戻してください。');
  if (c.serial !== serial)
    throw new Error(
      'stencil-settings.yml の serial（' +
        String(c.serial ?? '未設定') +
        '）を版番号 ' +
        serial +
        ' に合わせてください。',
    );
}
export async function createWork(
  tenant: string,
  id: string,
  files: Files,
  previous: string,
  createOnly = false,
) {
  const serial = nextSerial(previous);
  return review<WorkKey>(tenant, '/save', {
    key: { id, serial, version: null },
    createOnly,
    files: withSerial(files, serial),
  });
}
