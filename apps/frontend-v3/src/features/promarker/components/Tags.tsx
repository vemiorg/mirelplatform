import { useState } from 'react';
import { Check, Tags, X } from 'lucide-react';
import { Popover, PopoverContent, PopoverTrigger } from '@mirel/ui';
import { tagKey, type tagOptions } from '../utils/tags';

export function TagList({ tags }: { tags: string[] }) {
  if (!tags.length) return null;
  return (
    <span className="pm-chips">
      {tags.map((t) => (
        <span className="pm-tag" key={t}>
          {t}
        </span>
      ))}
    </span>
  );
}
export function TagFilter({
  options,
  tags,
  setTags,
}: {
  options: ReturnType<typeof tagOptions>;
  tags: string[];
  setTags: (tags: string[]) => void;
}) {
  const [q, search] = useState('');
  const choices = options.filter(({ name }) => tagKey(name).includes(tagKey(q)));
  const preferred = ['python', 'java', 'typescript', 'go', 'api', 'cli'];
  const quick = [...options].sort((a, b) => {
    const rank = (name: string) => {
      const i = preferred.indexOf(tagKey(name));
      return i === -1 ? preferred.length : i;
    };
    return rank(a.name) - rank(b.name);
  });
  if (!options.length && !tags.length) return null;
  return (
    <div className="pm-tag-filter">
      <Popover onOpenChange={() => search('')}>
        <PopoverTrigger asChild>
          <button type="button" className="pm-btn" aria-label="タグで絞り込み">
            <Tags size={15} />
            タグ{tags.length ? ' ' + tags.length : ''}
          </button>
        </PopoverTrigger>
        <PopoverContent align="start" className="pm pm-options" aria-label="タグで絞り込み">
          <input
            className="pm-search"
            type="search"
            placeholder="タグを検索"
            aria-label="タグを検索"
            value={q}
            onChange={(e) => search(e.target.value)}
          />
          <div>
            {choices.map(({ name, count }) => {
              const selected = tags.includes(name);
              return (
                <button
                  type="button"
                  key={name}
                  aria-pressed={selected}
                  onClick={() => setTags(selected ? tags.filter((t) => t !== name) : [...tags, name])}
                >
                  <span>{name}</span>
                  <small>{count}</small>
                  {selected && <Check size={16} />}
                </button>
              );
            })}
            {!choices.length && <small>0 件</small>}
          </div>
          {!!tags.length && (
            <button type="button" className="pm-btn" onClick={() => setTags([])}>
              すべて解除
            </button>
          )}
        </PopoverContent>
      </Popover>
      {tags.length
        ? tags.map((tag) => (
            <button
              className="pm-tag"
              type="button"
              key={tag}
              aria-label={tag + ' を解除'}
              onClick={() => setTags(tags.filter((t) => t !== tag))}
            >
              {tag}
              <X size={13} />
            </button>
          ))
        : quick.slice(0, 6).map(({ name }) => (
            <button className="pm-tag pm-quick" key={name} type="button" onClick={() => setTags([name])}>
              {name}
            </button>
          ))}
    </div>
  );
}
