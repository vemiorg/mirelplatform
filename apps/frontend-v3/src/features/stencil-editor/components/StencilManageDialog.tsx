import { useState } from 'react';
import { Dialog, DialogContent, DialogTitle, DialogDescription, DialogHeader, toast } from '@mirel/ui';
import { useAuthStore } from '@/stores/authStore';
import { icons } from '@/features/promarker/utils/icons';
import { Glyph } from '@/features/promarker/components/Explorer';
import { iconKey, getUseCasePath } from '@/features/promarker/utils/catalog';
import type { StencilCategory, StencilListItem } from '../types';
import { loadStencil, saveStencil } from '../api/stencil-editor-api';
import { makeRequest } from '../utils/revision';
import '@/features/promarker/workspace.css';

interface Props {
  item?: StencilListItem;
  copy?: boolean;
  categories: StencilCategory[];
  onClose: () => void;
  onSaved: (id: string, serial: string) => void;
}
export function StencilManageDialog({ item, copy, categories, onClose, onSaved }: Props) {
  const creating = !item || !!copy;
  const user = useAuthStore((s) => s.user?.username);
  const [name, setName] = useState((item?.name || '') + (copy ? ' のコピー' : ''));
  const [category, setCategory] = useState(item?.categoryId || categories[0]?.id || '');
  const [slug, setSlug] = useState(copy ? item?.id.split('/').pop() + '-copy' : '');
  const [description, setDescription] = useState(item?.description || '');
  const [path, setPath] = useState(item ? getUseCasePath(item).join('/') : '');
  const [icon, setIcon] = useState(item ? iconKey(item) : 'code');
  const [busy, working] = useState(false);
  const [error, fail] = useState('');
  const id = creating ? category + '/' + slug : item.id;
  const submit = async () => {
    if (busy) return;
    working(true);
    fail('');
    try {
      if (!name.trim() || !category) throw Error('名前とカテゴリを指定してください。');
      if (creating && !/^[a-z0-9][a-z0-9_-]{0,62}$/.test(slug))
        throw Error('ID には半角英小文字・数字・ハイフン・アンダースコアを使ってください。');
      if (path.trim() && path.split('/').some((s) => !s.trim()))
        throw Error('用途の階層に空の名前が含まれています。');
      const source = item ? await loadStencil(item.id, item.latestSerial) : null;
      const config = {
        id,
        name: name.trim(),
        categoryId: category,
        categoryName: categories.find((x) => x.id === category)?.name || item?.categoryName || category,
        serial: item?.latestSerial || '000000A',
        lastUpdate: new Date().toLocaleDateString('sv-SE').replaceAll('-', '/'),
        lastUpdateUser: user || '',
        description,
        icon,
        useCase: path
          .split('/')
          .map((s) => s.trim())
          .join('/'),
      };
      const result = await saveStencil(makeRequest(config, source?.files, creating));
      if (!result?.success || !result.newSerial) throw Error('保存結果を確認できませんでした。');
      toast({
        title: creating ? 'ステンシルを作成しました' : '新しい版を保存しました',
        description: result.newSerial,
        variant: 'success',
      });
      onSaved(id, result.newSerial);
    } catch (e) {
      fail(e instanceof Error ? e.message : '保存できませんでした。');
      working(false);
    }
  };
  return (
    <Dialog
      open
      onOpenChange={(v) => {
        if (!v && !busy) onClose();
      }}
    >
      <DialogContent className="pm-modal">
        <DialogHeader>
          <DialogTitle>
            {copy ? 'ステンシルを複製' : item ? 'ステンシル設定・改版' : 'ステンシルを作成'}
          </DialogTitle>
          <DialogDescription>
            {!item
              ? '入力例とテンプレートを作成し、エディタで開きます。'
              : copy
                ? '定義とテンプレート一式を別の ID で保存します。'
                : item.latestSerial + ' のファイル一式を引き継ぎます。新しいシリアル番号は自動採番されます。'}
          </DialogDescription>
        </DialogHeader>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submit();
          }}
          className="pm-form"
        >
          <label>
            ステンシル名
            <input required maxLength={200} value={name} onChange={(e) => setName(e.target.value)} />
          </label>
          {creating && (
            <>
              <label>
                カテゴリ
                <select required value={category} onChange={(e) => setCategory(e.target.value)}>
                  {categories.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name}
                    </option>
                  ))}
                </select>
              </label>
              <label>
                ステンシル ID
                <input
                  placeholder="order-service"
                  required
                  value={slug}
                  onChange={(e) => setSlug(e.target.value)}
                />
              </label>
            </>
          )}
          <small>{id}</small>
          <label>
            用途の階層
            <input
              maxLength={180}
              placeholder="アプリ開発/バックエンド/サービス層"
              value={path}
              onChange={(e) => setPath(e.target.value)}
            />
          </label>
          <fieldset>
            <legend>アイコン</legend>
            <div className="pm-icons">
              {Object.keys(icons).map((key) => (
                <button
                  type="button"
                  key={key}
                  title={key}
                  aria-pressed={icon === key}
                  onClick={() => setIcon(key)}
                >
                  <Glyph name={key} />
                </button>
              ))}
            </div>
          </fieldset>
          <label>
            説明
            <textarea rows={3} value={description} onChange={(e) => setDescription(e.target.value)} />
          </label>
          {error && (
            <div role="alert" className="pm-error">
              {error}
            </div>
          )}
          <div className="pm-tools">
            <button type="button" className="pm-btn" disabled={busy} onClick={onClose}>
              キャンセル
            </button>
            <button className="pm-btn pm-primary" type="submit" disabled={busy}>
              {busy ? '保存中…' : creating ? '作成して編集' : '新しい版として保存'}
            </button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  );
}
