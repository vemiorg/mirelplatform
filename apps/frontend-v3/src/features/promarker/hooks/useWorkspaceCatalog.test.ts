import { expect, it } from 'vitest';
import { publishedItem } from './useWorkspaceCatalog';
import { browse } from '../utils/catalog';

it('公開版と同じID・版番号のマスタを区別し、別の公開版も検索できる', () => {
  const id = '/samples/hello-world';
  const first = publishedItem({ id, serial: '261219A' });
  const next = publishedItem({ id, serial: '261219B' });
  const local = {
    ...first,
    id,
    name: 'Hello World',
    categoryName: 'サンプル',
    categoryId: '/samples',
    published: undefined,
  };
  const rows = [first, next, local];
  expect(new Set(rows.map((item) => item.id)).size).toBe(3);
  expect(browse(rows, [], id).items).toHaveLength(3);
  expect(browse(rows, [], '公開版 261219A').items).toEqual([first]);
  expect(browse(rows, [], '261219B').items).toEqual([next]);
});
