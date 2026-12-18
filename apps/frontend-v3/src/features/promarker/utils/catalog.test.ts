import { tagOptions, tagsOf, uniqueTags, withTags } from './tags';
import { describe, it, expect } from 'vitest';
import { isBundledIcon } from './bundledIcon';
import { browseLevel, browse, preferenceKey, getUseCasePath } from './catalog';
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
  it('replaces a parent with its immediate children and keeps search scoped', () => {
    const parent = { ...a, name: 'JDK', id: '/api/jdk', useCase: '開発/Java' };
    const source = [a, b, c, parent];
    expect(browseLevel(source, [], '').items).toEqual([]);
    expect(browseLevel(source, ['開発', 'Java'], '').items).toEqual([parent]);
    expect(browseLevel(source, ['開発', 'Java'], '').folders.map((f) => f.name)).toEqual(['会計', '注文']);
    expect(browseLevel(source, null, '')).toEqual({ items: source, folders: [] });
    expect(browseLevel(source, ['開発', 'Java'], 'orders')).toEqual({ items: [a], folders: [] });
    expect(browseLevel(source, ['開発', 'Java'], 'React').items).toEqual([]);
  });
  it('only renders size-limited embedded PNGs', () => {
    const png =
      'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=';
    expect(isBundledIcon(png)).toBe(true);
    for (const bad of [
      'https://example.org/a.png',
      'data:image/svg+xml;base64,PHN2Zy8+',
      'data:image/png;base64,AAAA',
      png + '#',
      png + 'A'.repeat(33000),
      png.replace('UgAAAAE', 'UgABAAE'),
    ])
      expect(isBundledIcon(bad)).toBe(false);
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

describe('stencil tags', () => {
  const rows = [{ ...a, tags: ['Java', 'Spring Boot', 'ＪＡＶＡ'] }, { ...b, tags: ['java', 'API'] }, c];
  it('deduplicates normalized tags and supports intersecting tags and scoped search', () => {
    expect(uniqueTags([' Java ', 'java', '', 'Ｊａｖａ', 'C#', 'C++'])).toEqual(['Java', 'C#', 'C++']);
    expect(tagOptions(rows)[0]).toEqual({ name: 'Java', count: 2 });
    expect(withTags(rows, ['JAVA', 'api'])).toEqual([rows[1]]);
    expect(browse(rows, ['開発'], 'spring boot').items).toEqual([rows[0]]);
    expect(browseLevel(withTags(rows, ['Java']), [], '', true).folders).toEqual([]);
  });
  it('keeps explicitly removed defaults empty and writes tags to the revision', () => {
    const id = '/samples/python-boundary';
    expect(tagsOf({ id })).toContain('Python');
    expect(tagsOf({ id, tags: [] })).toEqual([]);
    const config = { ...a, serial: '260101A', tags: ['Go', 'API'] };
    const source = makeRequest(config);
    const settings = (files: typeof source.files) =>
      parse(files.find((f) => f.path === 'stencil-settings.yml')!.content).stencil.config;
    expect(settings(source.files).tags).toEqual(config.tags);
    expect(settings(makeRequest({ ...config, tags: [] }, source.files).files).tags).toEqual([]);
    expect(settings(source.files).tags).toEqual(config.tags);
  });
});
