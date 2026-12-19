/**
 * コード差分表示コンポーネント
 */
import { diffLines } from 'diff';
import React, { useMemo } from 'react';
import ReactDiffViewer, { DiffMethod } from 'react-diff-viewer-continued';
import { useTheme } from '@/lib/hooks/useTheme';

interface DiffViewerProps {
  oldValue: string;
  newValue: string;
  oldTitle?: string;
  newTitle?: string;
  splitView?: boolean;
  language?: string;
}

export const DiffViewer: React.FC<DiffViewerProps> = ({
  oldValue,
  newValue,
  oldTitle = '変更前',
  newTitle = '変更後',
  splitView = true,
  // language, // 未使用のためコメントアウト
}) => {
  const { isDark } = useTheme();

  const changeStats = useMemo(() => {
    if (oldValue === newValue) return;
    const changes = diffLines(oldValue, newValue, { maxEditLength: 2000, timeout: 100 });
    if (!changes) return;
    let additions = 0;
    let deletions = 0;
    for (const part of changes) {
      if (part.added) additions += part.count;
      if (part.removed) deletions += part.count;
    }
    return { additions, deletions };
  }, [oldValue, newValue]);

  if (oldValue === newValue) {
    return (
      <div className="rounded border border-border bg-surface-subtle p-8 text-center">
        <p className="text-muted-foreground">変更はありません</p>
      </div>
    );
  }

  return (
    <div className="diff-viewer-container">
      {changeStats && (
        <div className="mb-2 flex items-center gap-4 text-sm">
          <span className="text-green-600 dark:text-green-400">+{changeStats.additions} 追加</span>
          <span className="text-red-600 dark:text-red-400">-{changeStats.deletions} 削除</span>
        </div>
      )}

      {/* 差分表示 */}
      <div className="overflow-auto rounded border border-border">
        <ReactDiffViewer
          oldValue={oldValue}
          newValue={newValue}
          leftTitle={oldTitle}
          rightTitle={newTitle}
          splitView={splitView}
          compareMethod={DiffMethod.WORDS}
          useDarkTheme={isDark}
          styles={{
            variables: {
              light: {
                diffViewerBackground: '#fff',
                diffViewerColor: '#212529',
                addedBackground: '#e6ffed',
                addedColor: '#24292e',
                removedBackground: '#ffeef0',
                removedColor: '#24292e',
                wordAddedBackground: '#acf2bd',
                wordRemovedBackground: '#fdb8c0',
                addedGutterBackground: '#cdffd8',
                removedGutterBackground: '#ffdce0',
                gutterBackground: '#f6f8fa',
                gutterBackgroundDark: '#f3f4f6',
                highlightBackground: '#fffbdd',
                highlightGutterBackground: '#fff5b1',
              },
            },
            line: {
              padding: '8px 2px',
              fontSize: '13px',
              fontFamily: 'Monaco, Courier, monospace',
            },
          }}
        />
      </div>
    </div>
  );
};
