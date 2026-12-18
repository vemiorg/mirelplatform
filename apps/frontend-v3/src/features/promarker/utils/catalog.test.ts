import { describe, it, expect } from 'vitest';
import { browse, preferenceKey, getUseCasePath } from './catalog';
import { makeRequest } from '../../stencil-editor/utils/revision';
import { parse } from 'yaml';
import { zipSync, strToU8 } from 'fflate';
import { readPreview } from './preview';
const a = {
  id: '/api/orders',
  categoryId: '/api',
  categoryName: 'API',
  name: 'Orders',
  useCase: '開発 / Java / 注文',
  icon: 'leaf',
  description: '注文処理',
  latestSerial: '260101A',
  versionCount: 1,
  lastUpdate: '',
  lastUpdateUser: '',
};
const b = { ...a, name: 'Billing', id: '/api/bill', useCase: '開発/Java/会計' };
const c = { ...a, name: 'React', id: '/ui/index', useCase: '開発/UI' };
describe('catalog', () => {
  it('walks by path segment, counts descendants and searches inside the current scope', () => {
    const root = browse([a, b, c], [], '');
    expect(root.folders).toEqual([['開発', 3]]);
    expect(browse([a, b, c], ['開発'], '').folders).toEqual([
      ['Java', 2],
      ['UI', 1],
    ]);
    expect(browse([a, b, c], ['開発', 'Java'], '会計 billing').items).toEqual([b]);
    expect(browse([a, b, c], ['開発', 'Java', '注文'], '').items).toEqual([a]);
    expect(browse([a, b, c], ['開発', 'Java'], 'react').items).toEqual([]);
    expect(getUseCasePath({ ...b, useCase: null })).toEqual(['API']);
  });
  it('partitions preferences even with separators in usernames', () => {
    expect(preferenceKey('a:b', 'c')).not.toEqual(preferenceKey('a', 'b:c'));
  });
  it('creates a new id with metadata, preserving files and source comments on copy', () => {
    const form = {
      ...a,
      serial: '260101A',
      name: 'Order',
      lastUpdate: '2026/12/18',
      lastUpdateUser: 'tester',
    };
    const seed = makeRequest(form);
    expect(seed.createOnly).toBe(true);
    expect(seed.files.find((f) => f.path.endsWith('.ftl'))?.content).toContain('${');
    const yaml = seed.files.find((f) => f.path === 'stencil-settings.yml')!;
    yaml.content = '# keep this\n' + yaml.content;
    const copy = makeRequest({ ...form, id: '/api/order-copy' }, seed.files, true);
    const text = copy.files.find((f) => f.path === yaml.path)!.content;
    expect(text).toContain('# keep this');
    expect(parse(text).stencil.config).toMatchObject({
      icon: 'leaf',
      id: '/api/order-copy',
      useCase: a.useCase,
    });
    expect(parse(yaml.content).stencil.config.id).toBe(a.id);
    expect(makeRequest(form, seed.files).createOnly).toBe(false);
  });
  it('previews text from the actual archive without rendering binary content or oversized files', () => {
    const zip = zipSync({
      'id/a.txt': strToU8('注文'),
      'id/b': new Uint8Array([0, 4]),
      'id/big': new Uint8Array(600000),
    });
    expect(readPreview(zip)).toEqual([
      { path: 'a.txt', text: '注文' },
      { path: 'b', text: null },
      { path: 'big', text: null },
    ]);
  });
});
