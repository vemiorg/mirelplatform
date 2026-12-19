import { useRef, useState } from 'react';
import { Dialog, DialogContent, DialogTitle, DialogHeader } from '@mirel/ui';
import { useAuthStore } from '@/stores/authStore';
import { tagsOf, tagKey, uniqueTags } from '@/features/promarker/utils/tags';
import { ImagePlus, X, Plus } from 'lucide-react';
import { bundleIcon, isBundledIcon } from '@/features/promarker/utils/bundledIcon';
import { icons } from '@/features/promarker/utils/icons';
import { Glyph } from '@/features/promarker/components/Explorer';
import { iconKey, getUseCasePath } from '@/features/promarker/utils/catalog';
import type { StencilCategory, StencilListItem } from '../types';
import { loadStencil, saveStencil } from '../api/stencil-editor-api';
import { makeRequest } from '../utils/revision';
import '@/features/promarker/workspace.css';

interface Props {
  item?: StencilListItem;
  draft?: { files: Record<string, string>; save: (files: Record<string, string>) => Promise<void> };
  copy?: boolean;
  categories: StencilCategory[];
  suggestions?: string[];
  onClose: () => void;
  onSaved: (id: string, serial: string) => void;
}
export function StencilManageDialog({
  item,
  draft: work,
  copy,
  categories,
  suggestions = [],
  onClose,
  onSaved,
}: Props) {
  const creating = !item || !!copy;
  const user = useAuthStore((s) => s.user?.username);
  const [name, setName] = useState((item?.name || '') + (copy ? ' のコピー' : ''));
  const [category, setCategory] = useState(item?.categoryId || categories[0]?.id || '');
  const [slug, setSlug] = useState(copy ? item?.id.split('/').pop() + '-copy' : '');
  const [description, setDescription] = useState(item?.description || '');
  const [path, setPath] = useState(item ? getUseCasePath(item).join('/') : '');
  const [icon, setIcon] = useState(item ? iconKey(item) : 'code');
  const [tags, setTags] = useState(item ? tagsOf(item) : []);
  const [draft, setDraft] = useState('');
  const combined = uniqueTags([...tags, ...draft.split(/[,、，]/)]);
  const add = () => {
    setTags(combined);
    setDraft('');
  };
  const upload = useRef<HTMLInputElement>(null);
  const [converting, convert] = useState(false);
  const [custom, setCustom] = useState(isBundledIcon(icon) ? icon : '');
  const [busy, working] = useState(false);
  const [error, fail] = useState('');
  const id = creating ? category + '/' + slug : item.id;
  const submit = async () => {
    if (busy || converting) return;
    working(true);
    fail('');
    try {
      if (!name.trim() || !category) throw Error('名前とカテゴリを指定してください。');
      if (creating && !/^[a-z0-9][a-z0-9_-]{0,62}$/.test(slug))
        throw Error('ID には半角英小文字・数字・ハイフン・アンダースコアを使ってください。');
      if (path.trim() && path.split('/').some((s) => !s.trim()))
        throw Error('用途の階層に空の名前が含まれています。');
      const source = item && !work ? await loadStencil(item.id, item.latestSerial) : null;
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
        tags: combined,
        useCase: path
          .split('/')
          .map((s) => s.trim())
          .join('/'),
      };
      if (work) {
        const settings = work.files['stencil-settings.yml']!;
        const request = makeRequest(
          config,
          [
            {
              path: 'stencil-settings.yml',
              content: settings,
              name: 'stencil-settings.yml',
              type: 'stencil-settings',
              isEditable: true,
            },
          ],
          false,
        );
        await work.save({ ...work.files, 'stencil-settings.yml': request.files[0]!.content });
        onSaved(id, config.serial);
        return;
      }
      const result = await saveStencil(makeRequest(config, source?.files, creating));
      if (!result?.success || !result.newSerial) throw Error('保存結果を確認できませんでした。');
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
      <DialogContent className="pm-modal" aria-describedby={undefined}>
        <DialogHeader>
          <DialogTitle>
            {copy ? 'ステンシルを複製' : item ? 'ステンシル設定' : 'ステンシルを作成'}
          </DialogTitle>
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
          <fieldset disabled={busy}>
            <legend>タグ</legend>
            <div className="pm-edit-tags">
              {tags.map((t) => (
                <button
                  key={t}
                  type="button"
                  className="pm-tag"
                  aria-label={t + ' を削除'}
                  onClick={() => setTags(tags.filter((v) => v !== t))}
                >
                  {t}
                  <X size={13} />
                </button>
              ))}
              <input
                aria-label="タグを追加"
                list="pm-known-tags"
                placeholder="Java, Spring Boot"
                maxLength={120}
                value={draft}
                onChange={(e) => setDraft(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' && !e.nativeEvent.isComposing) {
                    e.preventDefault();
                    add();
                  }
                }}
              />
              <datalist id="pm-known-tags">
                {suggestions
                  .filter((name) => !tags.some((t) => tagKey(t) === tagKey(name)))
                  .map((name) => (
                    <option value={name} key={name} />
                  ))}
              </datalist>
              <button
                type="button"
                className="pm-ico"
                aria-label="タグを確定"
                disabled={!draft.trim()}
                onClick={add}
              >
                <Plus />
              </button>
            </div>
          </fieldset>
          <fieldset disabled={busy || converting}>
            <legend>アイコン</legend>
            <div className="pm-icons">
              {Object.keys(icons).map((key) => (
                <button
                  type="button"
                  key={key}
                  title={key}
                  aria-pressed={icon === key}
                  onClick={() => {
                    fail('');
                    setIcon(key);
                  }}
                >
                  <Glyph name={key} />
                </button>
              ))}
            </div>
            <div className="pm-upload">
              {custom && (
                <button
                  type="button"
                  title="同梱アイコン"
                  aria-pressed={icon === custom}
                  onClick={() => setIcon(custom)}
                >
                  <Glyph name={custom} />
                </button>
              )}
              <input
                type="file"
                ref={upload}
                hidden
                accept="image/png"
                aria-label="同梱するPNG"
                onChange={async (e) => {
                  const file = e.target.files?.[0];
                  e.target.value = '';
                  if (!file) return;
                  convert(true);
                  fail('');
                  try {
                    const png = await bundleIcon(file);
                    setCustom(png);
                    setIcon(png);
                  } catch (err) {
                    fail(err instanceof Error ? err.message : '画像を読み込めません。');
                  } finally {
                    convert(false);
                  }
                }}
              />
              <button className="pm-btn" type="button" onClick={() => upload.current?.click()}>
                <ImagePlus size={16} />
                {converting ? '変換中…' : custom ? 'PNG を差し替え' : 'PNG を同梱'}
              </button>
              <small>最大 1 MB・64 × 64 px で保存</small>
            </div>
            <small>再配布できる画像を選び、必要なクレジットは説明欄に記載してください。</small>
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
            <button className="pm-btn pm-primary" type="submit" disabled={busy || converting}>
              {busy ? '保存中…' : creating ? '作成して編集' : '作業版を保存'}
            </button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  );
}
