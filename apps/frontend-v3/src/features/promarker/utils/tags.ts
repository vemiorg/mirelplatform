import type { StencilListItem } from '@/features/stencil-editor/types';

type Tagged = Pick<StencilListItem, 'id' | 'tags'>;

// Do not modify the bytes of published samples. An explicit [] removes their suggested tags.
const defaults: Record<string, string[]> = {
  '/samples/hello-world': ['テキスト', '入門'],
  '/samples/python-boundary': ['Python', 'CI', 'テスト'],
  '/samples/springboot/spring-boot-service': ['Java', 'Spring Boot', 'API'],
};
export const tagKey = (value: string) => value.trim().normalize('NFKC').toLowerCase();
export function uniqueTags(values: string[]) {
  const result = new Map<string, string>();
  for (const value of values) {
    if (typeof value !== 'string') continue;
    const key = tagKey(value);
    if (key && !result.has(key)) result.set(key, value.trim());
  }
  return [...result.values()];
}
export function tagsOf(item: Tagged) {
  return uniqueTags(item.tags ?? defaults[item.id] ?? []);
}
export function tagOptions(items: Tagged[]) {
  const counts = new Map<string, { name: string; count: number }>();
  for (const item of items)
    for (const name of tagsOf(item)) {
      const key = tagKey(name);
      const current = counts.get(key);
      if (current) current.count++;
      else counts.set(key, { name, count: 1 });
    }
  return [...counts.values()].sort((a, b) => b.count - a.count || a.name.localeCompare(b.name, 'ja'));
}
export function withTags<T extends Tagged>(items: T[], selected: string[]) {
  if (!selected.length) return items;
  const keys = selected.map(tagKey);
  return items.filter((item) => {
    const values = tagsOf(item).map(tagKey);
    return keys.every((key) => values.includes(key));
  });
}
