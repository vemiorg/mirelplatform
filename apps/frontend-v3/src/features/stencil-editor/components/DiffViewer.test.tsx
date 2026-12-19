import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { DiffViewer } from './DiffViewer';

vi.mock('react-diff-viewer-continued', () => ({ default: () => null, DiffMethod: { WORDS: 'words' } }));
vi.mock('@/lib/hooks/useTheme', () => ({ useTheme: () => ({ isDark: false }) }));

describe('差分の集計', () => {
  afterEach(cleanup);
  it.each([
    ['a\nb\nc', 'a\nx\nb\nc', 1, 0],
    ['a\nb\nc', 'a\nc', 0, 1],
    ['a\nb\nc', 'a\nx\ny\nc', 2, 1],
    ['', 'a\nb\n', 2, 0],
    ['a\n', '', 0, 1],
  ])('追加と削除を行のずれに関係なく集計する (%#)', (oldValue, newValue, added, removed) => {
    render(<DiffViewer oldValue={oldValue} newValue={newValue} />);
    expect(screen.getByText('+' + added + ' 追加')).toBeInTheDocument();
    expect(screen.getByText('-' + removed + ' 削除')).toBeInTheDocument();
  });
  it('集計上限を超えた場合は件数を表示しない', () => {
    render(<DiffViewer oldValue="" newValue={'abc\n'.repeat(2100)} />);
    expect(screen.queryByText(/追加/)).toBeNull();
  });
});
