import { unzipSync } from 'fflate';
export type PreviewFile = { path: string; text: string | null };

// Bound decompression and rendering. Skipped files stay available in the original ZIP.
export function readPreview(data: Uint8Array): PreviewFile[] {
  if (data.length > 16 * 1024 * 1024) throw new Error('ZIP が 16 MB を超えています。');
  const names: string[] = [];
  let total = 0;
  const files = unzipSync(data, {
    filter: (entry) => {
      if (entry.name.endsWith('/')) return false;
      if (names.length >= 300) throw new Error('プレビューは300ファイルまでです。');
      names.push(entry.name);
      if (entry.originalSize > 512 * 1024 || total + entry.originalSize > 4 * 1024 * 1024) return false;
      total += entry.originalSize;
      return true;
    },
  });
  const root = names[0]?.split('/')[0] + '/';
  const strip = names.every((n) => n.startsWith(root));
  const decoder = new TextDecoder('utf-8', { fatal: true });
  return names.map((name) => {
    const bytes = files[name];
    let text = null;
    if (bytes && !bytes.includes(0)) {
      try {
        text = decoder.decode(bytes);
      } catch {
        /* non UTF-8 */
      }
    }
    return { path: strip ? name.slice(root.length) : name, text };
  });
}
