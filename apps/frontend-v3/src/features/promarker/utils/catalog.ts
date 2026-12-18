import { tagsOf } from './tags';
import type { StencilListItem } from '@/features/stencil-editor/types';

// Older bundled revisions must remain byte-identical for pinned MCP publications.
const examples: Record<string, [string, string]> = {
  '/samples/hello-world': ['はじめての生成/サンプル', 'terminal'],
  '/samples/python-boundary': ['品質管理/依存関係の検査/Python', 'shield'],
  '/samples/springboot/spring-boot-service': ['アプリ開発/バックエンド/サービス層', 'leaf'],
};
type Entry = Pick<StencilListItem, 'id' | 'categoryName' | 'categoryId' | 'useCase' | 'icon'>;
export function getUseCasePath(item: Entry) {
  const path = (item.useCase?.trim() || examples[item.id]?.[0] || item.categoryName || item.categoryId || '')
    .split('/')
    .map((s) => s.trim())
    .filter(Boolean);
  return path.length ? path : ['未分類'];
}
export const iconKey = (item: Entry) => item.icon || examples[item.id]?.[1] || 'code';
export function browse(all: StencilListItem[], path: string[], query: string) {
  const counts = new Map<string, number>();
  const words = query.normalize('NFKC').toLowerCase().split(/\s+/).filter(Boolean);
  const items = all.filter((item) => {
    const tags = getUseCasePath(item);
    if (path.some((segment, i) => tags[i] !== segment)) return false;
    const haystack = [
      item.name,
      item.id,
      item.description,
      item.categoryName,
      item.latestSerial,
      ...tags,
      ...tagsOf(item),
    ]
      .join(' ')
      .normalize('NFKC')
      .toLowerCase();
    if (!words.every((word) => haystack.includes(word))) return false;
    const child = tags[path.length];
    if (child) counts.set(child, (counts.get(child) ?? 0) + 1);
    return true;
  });
  return { items, folders: [...counts.entries()].sort(([a], [b]) => a.localeCompare(b, 'ja')) };
}

export const preferenceKey = (tenant: string, user: string) =>
  'promarker:v1:' + JSON.stringify([tenant, user]);
export const workspaceUrl = (item: StencilListItem, serial = item.latestSerial) =>
  '/promarker?' + new URLSearchParams({ category: item.categoryId, stencil: item.id, serial });
export const editorUrl = (id: string, serial: string, mode: 'view' | 'edit') =>
  '/promarker/editor' + id + '/' + serial + '?mode=' + mode;

// null selects a flat list. A search includes every descendant of the active folder.
export function browseLevel(source: StencilListItem[], path: string[] | null, query: string, flat = false) {
  const { items, folders } = browse(source, path ?? [], query);
  if (flat || !path || query.trim()) return { items, folders: [] };
  const children = new Map<string, Set<string>>();
  const direct = items.filter((item) => {
    const tags = getUseCasePath(item);
    const child = tags[path.length];
    if (!child) return true;
    if (!children.has(child)) children.set(child, new Set());
    children.get(child)?.add(tags[path.length + 1] ?? item.name);
    return false;
  });
  return {
    items: direct,
    folders: folders.map(([name, count]) => ({
      name,
      count,
      preview: Array.from(children.get(name) ?? [])
        .slice(0, 3)
        .join('・'),
    })),
  };
}
