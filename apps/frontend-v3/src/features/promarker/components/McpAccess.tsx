import { useState } from 'react';
import { Check, Copy, ExternalLink, Plug } from 'lucide-react';
import { Dialog, DialogContent, DialogTitle, DialogDescription } from '@mirel/ui';
import type { Catalog } from '../hooks/useCatalog';

function CopyValue({ value, label }: { value: string; label: string }) {
  const [status, setStatus] = useState<'idle' | 'done' | 'failed'>('idle');
  return (
    <div className="pm-copy">
      <pre>{value}</pre>
      <button
        type="button"
        aria-label={label + 'をコピー'}
        title={status === 'done' ? 'コピーしました' : label + 'をコピー'}
        className="pm-ico"
        onClick={async () => {
          try {
            await navigator.clipboard.writeText(value);
            setStatus('done');
          } catch {
            setStatus('failed');
          }
        }}
      >
        {status === 'done' ? <Check /> : <Copy />}
      </button>
      {status === 'failed' && <small role="alert">選択してコピーしてください</small>}
    </div>
  );
}

export function McpAccess({ catalog, id, serial }: { catalog: Catalog; id?: string; serial?: string }) {
  const [open, show] = useState(false);
  const { mcp, status } = catalog;
  const tool = id && serial ? 'promarker_describe' : 'promarker_search';
  const args = id && serial ? { id, serial } : { query: '' };
  const example = JSON.stringify({ name: tool, arguments: args }, null, 2);
  return (
    <>
      <button className="pm-btn" onClick={() => show(true)}>
        <Plug size={16} />
        MCP
      </button>
      <Dialog open={open} onOpenChange={show}>
        <DialogContent className="pm-modal pm-mcp">
          <DialogTitle>MCP 接続</DialogTitle>
          <DialogDescription>ProMarker · Streamable HTTP · OAuth 2.0</DialogDescription>
          {status === 'loading' ? (
            <span role="status">確認中…</span>
          ) : status === 'failed' || !mcp ? (
            <span role="alert">接続設定を取得できませんでした。</span>
          ) : mcp.enabled ? (
            <>
              <strong>サーバー URL</strong>
              <CopyValue label="サーバー URL" value={mcp.resource} />
              <small>対応スコープ {mcp.scopes.join(' / ')}</small>
              <a href={mcp.resource + '/connections'} target="_blank" rel="noreferrer">
                接続を管理 <ExternalLink size={15} />
              </a>
            </>
          ) : (
            <div className="pm-mcp-off">この環境では MCP が無効です。</div>
          )}
          <strong>ツール呼び出し例</strong>
          <CopyValue label="呼び出し例" value={example} />
          <small>対象はクライアントに公開された版のみです。</small>
          <div className="pm-links">
            <a
              href="https://github.com/vemiorg/mirelplatform/blob/master/docs/platform/mcp/README.md"
              target="_blank"
              rel="noreferrer"
            >
              接続設定 <ExternalLink size={14} />
            </a>
            <a
              href="https://github.com/vemiorg/mirelplatform/blob/master/docs/promarker/04_CLI_MCP.md"
              target="_blank"
              rel="noreferrer"
            >
              ツール・公開手順 <ExternalLink size={14} />
            </a>
          </div>
        </DialogContent>
      </Dialog>
    </>
  );
}
