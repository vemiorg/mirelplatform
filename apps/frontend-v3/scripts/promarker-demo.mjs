// node scripts/promarker-demo.mjs <local mirel.storage-dir>, then reload the ProMarker master.
// Opt-in only. Existing stencil IDs are skipped, including locally edited revisions.
import { existsSync, mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { stringify } from 'yaml';

const root = process.argv[2];
if (!root || !existsSync(join(root, 'apps/promarker/stencil')))
  throw Error('Specify the local mirel.storage-dir');
const directory = join(root, 'apps/promarker/stencil/user/samples');
const entity = ['entity', 'エンティティ名', 'Order'];
const table = ['tableName', 'テーブル名', 'orders'];
const project = ['project', 'プロジェクト名', 'Shop'];
const version = ['releaseVersion', 'リリース番号', '1.0.0'];
// Original two-arrow PNG for comparing an embedded icon with the web preset.
const arrows = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAIAAAAlC+aJAAAA7klEQVR4nO3X0Q2DMBADUAZg205RiTm7RvioVFVAEcmZ+NwY+Tv4IcEd0/x4SmeiNzCA3cAAdgMD2A3EAKUUeQDWwAEADTQAysAEQAxkQNzABwQNhDmANXAGGdBAm8QoA3OVgBjIu1DcUAE4vNlNlzzgusEAAyLtB/sKJWzvScxu722U3T4FIHhgFLCU1yadn0gIsG+vBMjQvh2QpH0jIE/7FkCq9tWAbO3rAIftbwoe0LO9AX8JkH8HTgxVJ8Az2BxIaBhyF0plGPh/4JdBDLA36AE2BknAt0EV8DEIA94GbUD/GMCOAewYwI48YAXb7l8h3VfqXAAAAABJRU5ErkJggg==';
const demos = [
  [
    'rest',
    'REST API 定義',
    'アプリ開発/バックエンド/API',
    'web',
    '一覧取得用の OpenAPI 定義を作成します。',
    [entity, table],
    {
      'openapi.yaml':
        'openapi: 3.0.3\ninfo:\n  title: ${entity} API\n  version: 1.0.0\npaths:\n  /${tableName}:\n    get:\n      operationId: list${entity}\n      responses:\n        "200":\n          description: OK',
    },
  ],
  [
    'dto',
    'TypeScript DTO',
    'アプリ開発/バックエンド/API',
    'braces',
    'ID と名前を持つ型を定義します。',
    [entity],
    { 'types.ts': 'export interface ${entity} {\n  id: string;\n  name: string;\n}' },
  ],
  [
    'component',
    'React コンポーネント',
    'アプリ開発/フロントエンド/React',
    'boxes',
    '見出しコンポーネントと CSS をまとめて生成します。',
    [entity, ['heading', '見出し', '注文一覧']],
    {
      'Header.tsx':
        'import "./header.css";\nexport function ${entity}Header() {\n  return <h1 className="heading">{"${heading?js_string}"}</h1>;\n}',
      'header.css': '.heading { font-size: 1.5rem; }',
    },
  ],
  [
    'page',
    'HTML ページ',
    'アプリ開発/フロントエンド/HTML',
    'web',
    'タイトルと本文を持つページを出力します。',
    [project, ['body', '本文', 'ようこそ']],
    {
      'index.html':
        '<!doctype html>\n<html lang="ja"><meta charset="utf-8"><title>${project?html}</title>\n<h1>${project?html}</h1><p>${body?html}</p></html>',
    },
  ],
  [
    'sql',
    'テーブル作成 SQL',
    'データ管理/データベース/PostgreSQL',
    'database',
    'テーブル作成とロールバックの SQL を生成します。',
    [table],
    {
      'up.sql': 'CREATE TABLE ${tableName} (id BIGINT PRIMARY KEY, name TEXT NOT NULL);',
      'down.sql': 'DROP TABLE ${tableName};',
    },
  ],
  [
    'csv',
    'CSV 入力サンプル',
    'データ管理/インポート',
    'braces',
    'ヘッダー付きのサンプルデータを作成します。',
    [
      ['column', 'カラム名', 'product'],
      ['value', 'サンプル値', 'Notebook'],
    ],
    { 'sample.csv': 'id,${column}\n1,"${value?replace(\'"\',\'""\')}"' },
  ],
  [
    'test',
    'API 動作確認',
    '品質管理/結合テスト',
    'shield',
    'HTTP クライアント用のリクエストを生成します。',
    [table, ['port', 'ポート番号', '8080']],
    { 'requests.http': 'GET http://localhost:${port}/${tableName}\nAccept: application/json' },
  ],
  [
    'release',
    'リリースノート',
    'ドキュメント/リリース',
    'document',
    '変更点と確認項目を Markdown でまとめます。',
    [project, version, ['change', '変更点', '注文検索を追加']],
    {
      'release.md':
        '# ${project} v${releaseVersion}\n\n## 変更点\n\n- ${change}\n\n## 確認項目\n\n- [ ] 動作確認',
    },
  ],
  [
    'readme',
    'README',
    'ドキュメント/プロジェクト',
    'document',
    '概要、起動手順と担当者を記載します。',
    [project, ['summary', '概要', '受注管理アプリ'], ['owner', '担当者', '開発チーム']],
    { 'README.md': '# ${project}\n\n${summary}\n\n## 起動手順\n\n## 担当者\n\n${owner}' },
  ],
  [
    'env',
    '環境変数ファイル',
    '運用/環境構築',
    'terminal',
    'ローカル起動に使う設定例を出力します。',
    [project, ['port', 'ポート番号', '3000', '8080'], ['mode', '環境', 'development', 'production']],
    { 'example.env': 'APP_NAME=${project}\nPORT=${port}\nMODE=${mode}' },
  ],
  [
    'checklist',
    'デプロイ前チェックリスト',
    '運用/リリース',
    'workflow',
    '環境ごとの確認手順を作成します。',
    [project, version, ['mode', '環境', 'staging', 'production']],
    {
      'check.md':
        '# ${project} v${releaseVersion} (${mode})\n\n- [ ] バックアップ\n- [ ] リリース\n- [ ] ヘルスチェック',
    },
  ],
  [
    'memo',
    'メモ',
    'はじめての生成/サンプル',
    'document',
    '日本語の入力を試せるテキストファイルです。',
    [['noteText', 'メモ', 'おはようございます']],
    { 'memo.txt': '${noteText}' },
  ],
];
mkdirSync(directory, { recursive: true });
for (const [slug, name, useCase, icon, description, fields, outputs] of demos) {
  const key = 'demo-' + slug;
  if (existsSync(join(directory, key))) continue;
  const versions = slug === 'rest' ? ['261218A', '261218B'] : ['261218A'];
  for (const serial of versions) {
    const dir = join(directory, key, serial);
    mkdirSync(join(dir, 'files'), { recursive: true });
    const config = {
      id: '/samples/' + key,
      categoryId: '/samples',
      categoryName: 'Sample Stencils',
      name,
      useCase,
      icon: slug === 'rest' && serial === '261218B' ? arrows : icon,
      description,
      serial,
      lastUpdate: '2026/12/18',
      lastUpdateUser: 'mirel-demo',
    };
    const dataDomain = fields.map(([id, name, value, ...others]) => ({
      id,
      name,
      value,
      type: others.length ? 'select' : 'text',
      ...(others.length && { options: [value, ...others].map((value) => ({ value, text: value })) }),
      validation: {
        required: true,
        ...(['entity', 'tableName', 'column'].includes(id) && { pattern: '^[a-zA-Z][a-zA-Z0-9_]*$' }),
      },
    }));
    writeFileSync(
      join(dir, 'stencil-settings.yml'),
      stringify({ stencil: { config, dataDomain, dataElement: dataDomain.map(({ id }) => ({ id })) } }),
      { flag: 'wx' },
    );
    for (const [file, text] of Object.entries(outputs)) {
      writeFileSync(
        join(dir, 'files', file + '.ftl'),
        text.replace('1.0.0', serial === '261218B' ? '1.1.0' : '1.0.0') + '\n',
        { flag: 'wx' },
      );
    }
  }
}
