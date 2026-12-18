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
const arrows =
  'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAIAAAAlC+aJAAAA7klEQVR4nO3X0Q2DMBADUAZg205RiTm7RvioVFVAEcmZ+NwY+Tv4IcEd0/x4SmeiNzCA3cAAdgMD2A3EAKUUeQDWwAEADTQAysAEQAxkQNzABwQNhDmANXAGGdBAm8QoA3OVgBjIu1DcUAE4vNlNlzzgusEAAyLtB/sKJWzvScxu722U3T4FIHhgFLCU1yadn0gIsG+vBMjQvh2QpH0jIE/7FkCq9tWAbO3rAIftbwoe0LO9AX8JkH8HTgxVJ8Az2BxIaBhyF0plGPh/4JdBDLA36AE2BknAt0EV8DEIA94GbUD/GMCOAewYwI48YAXb7l8h3VfqXAAAAABJRU5ErkJggg==';
const program = ['appName', 'アプリ名', 'Shop'];
const route = ['route', 'リソース名', 'orders'];
const column = ['column', '列名', 'amount'];
const service = 'アプリ開発/バックエンド/API';
const cli = 'アプリ開発/コマンドライン';
const models = 'アプリ開発/バックエンド/データモデル';
const data = 'データ管理/変換・集計';
const tests = '品質管理/単体テスト';
const programs = [
  [
    'py-api',
    'FastAPI 一覧 API',
    service,
    'web',
    ['Python', 'FastAPI', 'API'],
    'GET のパスとアプリ名を指定し、起動用の依存定義を同梱します。',
    [program, route],
    {
      'main.py':
        'from fastapi import FastAPI\n\napp = FastAPI(title="${appName}")\n\n@app.get("/${route}")\ndef list_items():\n    return [{"id": 1, "name": "Sample"}]',
      'requirements.txt': 'fastapi[standard]',
    },
  ],
  [
    'py-csv',
    'CSV 列集計',
    data,
    'database',
    ['Python', 'CSV', 'CLI'],
    '標準入力の CSV を読み、指定列を十進数で合計します。',
    [column],
    {
      'total.py':
        'import csv\nimport sys\nfrom decimal import Decimal\n\nrows = csv.DictReader(sys.stdin)\nprint(sum(Decimal(row["${column}"]) for row in rows))',
      'sample.csv': 'id,${column}\n1,15.25\n2,20.75',
    },
  ],
  [
    'py-test',
    'unittest と実装',
    tests,
    'shield',
    ['Python', 'テスト'],
    '空白の正規化を検証するテストと対象関数を生成します。',
    [program],
    {
      'labels.py': 'def label(text):\n    return "${appName}: " + " ".join(text.split())',
      'test_labels.py':
        'import unittest\nfrom labels import label\n\nclass LabelTest(unittest.TestCase):\n    def test_spaces(self):\n        self.assertEqual(label("  A  B "), "${appName}: A B")\n\nif __name__ == "__main__":\n    unittest.main()',
    },
  ],
  [
    'node-api',
    'Node.js JSON サーバー',
    service,
    'web',
    ['JavaScript', 'Node.js', 'API'],
    '追加パッケージなしで動くローカル HTTP サーバーです。',
    [program, route],
    {
      'server.mjs':
        'import { createServer } from "node:http";\ncreateServer((req, res) => {\n  const ok = req.method === "GET" && req.url === "/${route}";\n  res.writeHead(ok ? 200 : 404, { "Content-Type": "application/json" });\n  res.end(JSON.stringify(ok ? { app: "${appName}", items: [] } : {error:"Not found"}));\n}).listen(3000, "127.0.0.1");',
    },
  ],
  [
    'node-test',
    'Node.js テストスイート',
    tests,
    'shield',
    ['JavaScript', 'Node.js', 'テスト'],
    'パス組み立て関数と node:test のテストを出力します。',
    [route],
    {
      'paths.mjs': 'export const pathFor = id => "/${route}/" + encodeURIComponent(id);',
      'paths.test.mjs':
        'import test from "node:test";\nimport assert from "node:assert/strict";\nimport {pathFor} from "./paths.mjs";\ntest("escapes slash", () => assert.equal(pathFor("a/b"), "/${route}/a%2Fb"));',
    },
  ],
  [
    'ts-client',
    'Fetch API クライアント',
    'アプリ開発/フロントエンド/通信',
    'braces',
    ['TypeScript', 'API'],
    'レスポンス検証とエラー処理を備えた一覧取得関数です。',
    [entity, route],
    {
      'client.ts':
        'export interface ${entity} { id: number }\nexport async function list${entity}(base: URL): Promise<${entity}[]> {\n  const res = await fetch(new URL("/${route}", base));\n  if (!res.ok) throw new Error(res.statusText);\n  const data: unknown = await res.json();\n  if (!Array.isArray(data) || !data.every(item => typeof item?.id === "number")) throw new Error("Invalid response");\n  return data;\n}',
    },
  ],
  [
    'vue',
    'Vue 一覧コンポーネント',
    'アプリ開発/フロントエンド/Vue',
    'boxes',
    ['TypeScript', 'Vue', 'UI'],
    '型付きの props から一覧を表示する単一ファイルコンポーネントです。',
    [entity],
    {
      'ItemList.vue':
        '<script setup lang="ts">\ntype ${entity} = {id:number; name:string};\ndefineProps<{ items: ${entity}[] }>();\n</script>\n<template>\n  <ul><li v-for="item in items" :key="item.id">{{item.name}}</li></ul>\n</template>',
    },
  ],
  [
    'java-record',
    'Java レコード',
    models,
    'leaf',
    ['Java', 'DTO'],
    'Java 17 で使えるレコードと生成例です。',
    [entity],
    {
      'Main.java':
        'public class Main {\n  record ${entity}(long id, String name) {}\n  public static void main(String[] args) {\n    System.out.println(new ${entity}(1L, "sample"));\n  }\n}',
    },
  ],
  [
    'java-cli',
    'Java 単語カウンター',
    cli,
    'terminal',
    ['Java', 'CLI'],
    '引数の出現回数を入力順に集計します。',
    [program],
    {
      'Counts.java':
        'import java.util.LinkedHashMap;\npublic class Counts {\n  public static void main(String[] args) {\n    var counts = new LinkedHashMap<String,Integer>();\n    for (var word : args) counts.merge(word, 1, Integer::sum);\n    System.out.println("${appName} " + counts);\n  }\n}',
    },
  ],
  [
    'go-api',
    'Go HTTP ハンドラー',
    service,
    'web',
    ['Go', 'API', 'テスト'],
    '標準ライブラリのハンドラーと httptest のテストを生成します。',
    [route],
    {
      'go.mod': 'module example.org/${route}\n\ngo 1.22',
      'main.go':
        'package main\nimport ("log"; "net/http")\nfunc router() http.Handler {\n  mux := http.NewServeMux()\n  mux.HandleFunc("GET /${route}",func(w http.ResponseWriter,r *http.Request){\n    w.Header().Set("Content-Type","application/json")\n    w.Write([]byte("[]"))\n  })\n  return mux\n}\nfunc main(){ log.Fatal(http.ListenAndServe("127.0.0.1:8080",router())) }',
      'main_test.go':
        'package main\nimport ("testing"; "net/http/httptest")\nfunc TestList(t *testing.T){\n  w := httptest.NewRecorder()\n  router().ServeHTTP(w,httptest.NewRequest("GET","/${route}",nil))\n  if w.Code != 200 || w.Body.String() != "[]" { t.Fatal(w.Code) }\n}',
    },
  ],
  [
    'go-json',
    'Go JSON モデル',
    models,
    'braces',
    ['Go', 'JSON', 'DTO'],
    '構造体と JSON のシリアライズ例を出力します。',
    [entity],
    {
      'main.go':
        'package main\nimport ("encoding/json";"os")\ntype ${entity} struct { ID int \x60json:"id"\x60; Name string \x60json:"name"\x60 }\nfunc main(){ json.NewEncoder(os.Stdout).Encode(${entity}{1,"Sample"}) }',
    },
  ],
  [
    'rust',
    'Rust 行フィルター',
    cli,
    'terminal',
    ['Rust', 'CLI'],
    '標準入力から指定の語を含む行だけを出力します。',
    [program],
    {
      'main.rs':
        'use std::io::{self, BufRead};\nfn main() -> io::Result<()> {\n    for line in io::stdin().lock().lines() {\n        let line = line?;\n        if line.contains("${appName}") { println!("{}", line); }\n    }\n    Ok(())\n}',
    },
  ],
  [
    'csharp',
    'C# JSON レコード',
    models,
    'braces',
    ['C#', '.NET', 'JSON'],
    'レコードの定義と JSON 出力を含む .NET プロジェクトです。',
    [entity],
    {
      'App.csproj':
        '<Project Sdk="Microsoft.NET.Sdk"><PropertyGroup><OutputType>Exe</OutputType><TargetFramework>net8.0</TargetFramework></PropertyGroup></Project>',
      'Program.cs':
        'using System;\nusing System.Text.Json;\nConsole.WriteLine(JsonSerializer.Serialize(new ${entity}(1,"Sample")));\nrecord ${entity}(int Id, string Name);',
    },
  ],
  [
    'swift',
    'Swift Codable',
    models,
    'braces',
    ['Swift', 'JSON', 'DTO'],
    'Codable な構造体を JSON に変換します。',
    [entity],
    {
      'main.swift':
        'import Foundation\nstruct ${entity}: Codable { let id: Int; let name: String }\nlet data = try JSONEncoder().encode(${entity}(id: 1, name: "Sample"))\nprint(String(decoding: data, as: UTF8.self))',
    },
  ],
  [
    'kotlin',
    'Kotlin データクラス',
    models,
    'leaf',
    ['Kotlin', 'DTO'],
    'データクラスとコピー操作の例を出力します。',
    [entity],
    {
      'Main.kt':
        'data class ${entity}(val id: Long, val name: String)\nfun main() {\n    val record = ${entity}(1L, "Sample")\n    println(record.copy(name = "Updated"))\n}',
    },
  ],
  [
    'ruby',
    'Ruby CSV 抽出',
    data,
    'database',
    ['Ruby', 'CSV', 'CLI'],
    '指定した列を CSV から抽出し、重複を除いて表示します。',
    [column],
    {
      'unique.rb':
        'require "csv"\nrows = CSV.new($stdin, headers: true)\nputs rows.map { |row| row.fetch("${column}") }.compact.uniq.sort',
      'sample.csv': '${column}\n12\n13\n12',
    },
  ],
  [
    'php',
    'PHP JSON エンドポイント',
    service,
    'web',
    ['PHP', 'API', 'JSON'],
    'JSON 形式の稼働状態を返します。',
    [program],
    {
      'index.php':
        '<?php\ndeclare(strict_types=1);\nheader("Content-Type: application/json");\necho json_encode(["name" => "${appName}", "status" => "ok"], JSON_THROW_ON_ERROR);',
    },
  ],
  [
    'c',
    'C 行数カウンター',
    cli,
    'terminal',
    ['C', 'CLI'],
    '標準入力の改行数をカウントします。',
    [program],
    {
      'count.c':
        '#include <stdio.h>\nint main(void) {\n    int c; long n = 0;\n    while ((c = getchar()) != EOF) if (c == 10) ++n;\n    printf("${appName}: %ld\\n", n);\n    return ferror(stdin);\n}',
    },
  ],
  [
    'cpp',
    'C++ 並べ替え',
    cli,
    'terminal',
    ['C++', 'CLI'],
    '入力された整数を昇順に並べて出力します。',
    [program],
    {
      'sort.cpp':
        '#include <algorithm>\n#include <iostream>\n#include <vector>\nint main() {\n    std::vector<int> values;\n    for(int n; std::cin >> n;) values.push_back(n);\n    std::sort(values.begin(), values.end());\n    std::cout << "${appName}:";\n    for (int n : values) std::cout << " " << n;\n    std::cout << std::endl;\n}',
    },
  ],
  [
    'sqlite',
    'SQLite 売上集計',
    'データ管理/データベース/SQLite',
    'database',
    ['SQL', 'SQLite', '集計'],
    'テーブル作成・サンプル投入・日別集計を行います。',
    [table],
    {
      'daily.sql':
        "CREATE TABLE ${tableName} (day TEXT, amount INTEGER);\nINSERT INTO ${tableName} VALUES ('2026-01-01', 10), ('2026-01-01', 20);\nSELECT day, SUM(amount) AS total FROM ${tableName} GROUP BY day ORDER BY day;",
    },
  ],
  [
    'sh',
    'シェル ログ集計',
    '運用/ログ分析',
    'terminal',
    ['Shell', 'CLI', '集計'],
    'ログレベル別に標準入力の行数を数えます。',
    [['level', 'ログレベル', 'ERROR', 'WARN', 'INFO']],
    {
      'count.sh': '#!/bin/sh\nawk \'$1 == "${level}" { n++ } END { print n+0 }\'',
      'sample.log': 'INFO ready\nWARN slow\nERROR unavailable',
    },
  ],
];

const demos = [
  ...programs,
  [
    'rest',
    'REST API 定義',
    'アプリ開発/バックエンド/API',
    'web',
    ['OpenAPI', 'YAML', 'API'],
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
    ['TypeScript', 'DTO'],
    'ID と名前を持つ型を定義します。',
    [entity],
    { 'types.ts': 'export interface ${entity} {\n  id: string;\n  name: string;\n}' },
  ],
  [
    'component',
    'React コンポーネント',
    'アプリ開発/フロントエンド/React',
    'boxes',
    ['TypeScript', 'React', 'UI'],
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
    ['HTML', 'UI'],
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
    ['SQL', 'PostgreSQL'],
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
    ['CSV'],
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
    ['HTTP', 'API', 'テスト'],
    'HTTP クライアント用のリクエストを生成します。',
    [table, ['port', 'ポート番号', '8080']],
    { 'requests.http': 'GET http://localhost:${port}/${tableName}\nAccept: application/json' },
  ],
  [
    'release',
    'リリースノート',
    'ドキュメント/リリース',
    'document',
    ['Markdown', 'リリース'],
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
    ['Markdown'],
    '概要、起動手順と担当者を記載します。',
    [project, ['summary', '概要', '受注管理アプリ'], ['owner', '担当者', '開発チーム']],
    { 'README.md': '# ${project}\n\n${summary}\n\n## 起動手順\n\n## 担当者\n\n${owner}' },
  ],
  [
    'env',
    '環境変数ファイル',
    '運用/環境構築',
    'terminal',
    ['環境設定'],
    'ローカル起動に使う設定例を出力します。',
    [project, ['port', 'ポート番号', '3000', '8080'], ['mode', '環境', 'development', 'production']],
    { 'example.env': 'APP_NAME=${project}\nPORT=${port}\nMODE=${mode}' },
  ],
  [
    'checklist',
    'デプロイ前チェックリスト',
    '運用/リリース',
    'workflow',
    ['Markdown', 'リリース'],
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
    ['テキスト', '入門'],
    '日本語の入力を試せるテキストファイルです。',
    [['noteText', 'メモ', 'おはようございます']],
    { 'memo.txt': '${noteText}' },
  ],
];
mkdirSync(directory, { recursive: true });
for (const [slug, name, useCase, icon, tags, description, fields, outputs] of demos) {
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
      tags,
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
        ...(['entity', 'tableName', 'column', 'appName', 'route'].includes(id) && {
          pattern: '^[a-zA-Z][a-zA-Z0-9_]*$',
        }),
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
