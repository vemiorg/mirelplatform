"""Static observations, one row per tracked path. Never execute repository code."""
import ast
import csv
from collections import Counter, defaultdict
import io
import json
from pathlib import PurePosixPath as Path
import posixpath
import re
import zipfile


def read_tree(git, rev):
    entries = {}
    for entry in git('ls-tree', '--full-tree', '-rlz', rev).split(b'\0'):
        if not entry:
            continue
        meta, raw = entry.split(b'\t', 1)
        mode, kind, oid, size = meta.decode().split()
        path = raw.decode()
        if kind != 'blob' or path in entries:
            raise ValueError('未対応の Git エントリまたは重複 ' + path)
        entries[path] = dict(mode=mode, oid=oid, bytes=int(size))
    raw = git('cat-file', '--batch', data=''.join(v['oid']+'\n' for v in entries.values()).encode())
    blobs = {}
    offset = 0
    for path, v in entries.items():
        end = raw.index(b'\n', offset)
        stop = end + 1 + v['bytes']
        if raw[offset:end].decode().split() != [v['oid'], 'blob', str(v['bytes'])] or raw[stop:stop+1] != b'\n':
            raise ValueError('Git オブジェクト不一致 ' + path)
        blobs[path] = raw[end+1:stop]
        offset = stop + 1
    if offset != len(raw):
        raise ValueError('Git オブジェクト数が一致しません')
    return entries, blobs


def audit(rows, entries):
    if Counter(r['path'] for r in rows) != Counter(entries.keys()):
        raise ValueError('全件台帳に欠落・重複・余分なパスがあります')
    for row in rows:
        p = row['path']
        if any(row[k] != v for k, v in entries[p].items()):
            raise ValueError('Git メタデータ不一致 ' + p)
        if not all(row[k] for k in ('role', 'area', 'analysis', 'observations', 'group')):
            raise ValueError('棚卸し記録の欠落 ' + p)


def names(values):
    return ' · '.join(dict.fromkeys(values)) or '0 件'


def java(p, text):
    code = re.sub(r'/\*.*?\*/|//[^\n]*', '', text, flags=re.S)
    types = re.findall(r'\b(?:class|interface|enum|record)\s+(\w+)', code)
    annotations = re.findall(r'@(\w+)', code)
    facts = ['型 ' + names(types)]
    methods = re.findall(r'^\s*(?:public|protected)\s+[\w<>,. ?\[\]]+?\s+(\w+)\s*\(', code, re.M)
    if methods:
        facts.append('メソッド候補 ' + names(methods))
    mappings = re.findall(r'@((?:Request|Get|Post|Put|Delete|Patch)Mapping)\s*\(\s*(?:(?:path|value)\s*=\s*)?"([/\w.{}:-]*)"', code)
    if mappings:
        facts.append('マッピング ' + names(a[:-7]+' '+b for a,b in mappings))
    tests = sum(a in ('Test','ParameterizedTest','RepeatedTest','TestFactory') for a in annotations)
    tags = {'SpringBootApplication':'起動', 'RestControllerAdvice':'例外処理',
            'RestController':'REST API', 'Controller':'画面制御', 'Entity':'永続化モデル',
            'Configuration':'構成定義', 'ConfigurationProperties':'設定値', 'Service':'サービス',
            'Repository':'リポジトリ', 'Component':'コンポーネント'}
    endings = {'Repository':'リポジトリ','Service':'サービス型','Filter':'フィルター','Exception':'例外',
               'Mapper':'変換','Dto':'データ転送型','DTO':'データ転送型','Request':'リクエスト',
               'Response':'レスポンス','Util':'ユーティリティ','Model':'モデル'}
    role = next((v for k,v in tags.items() if k in annotations), None)
    if not role:
        role = next((v for k,v in endings.items() if Path(p).stem.endswith(k)), 'Java 型')
    if role == 'Java 型':
        role = next((v for k,v in [('Parameter','入力モデル'), ('Result','結果モデル'),
                    ('Context','コンテキスト'),('Config','構成定義'),('ServiceImpl','サービス実装')]
                    if Path(p).stem.endswith(k)), role)
        if role == 'Java 型':
            role = next((v for k,v in [('enum','列挙型'),('interface','インターフェース'),
                        ('record','レコード')] if re.search(r'\b'+k+r'\s+\w+', code)), role)
    if p.endswith('/package-info.java'):
        role = 'パッケージ定義'
        facts = ['パッケージ ' + names(re.findall(r'\bpackage\s+([\w.]+)',code))]
    if tests or '/test/' in p:
        facts.insert(0, f'試験注釈 {tests} 件')
        role = 'Java 試験' if tests else '試験用 Java'
    imports = re.findall(r'^\s*import\s+(?:static\s+)?([\w.]+)\s*;', code, re.M)
    return role, facts, imports


def web(p, text):
    exports = re.findall(r'^\s*export\s+(?:default\s+)?(?:declare\s+)?(?:async\s+)?(?:const|function|class|enum|interface|type|let)\s+(\w+)', text, re.M)
    imports = re.findall(r'''(?:\bfrom\s*|\b(?:import|require)\s*\(?\s*)['"]([^'"\s]+)['"]''', text)
    tests = len(re.findall(r'^\s*(?:test|it)(?:\.\w+)?\s*\(',text,re.M))
    role = next((v for k,v in [
        ('.spec.', 'E2E 試験' if p.startswith('packages/e2e/') else '仕様試験'),
        ('.test.', 'Web 試験'),('/__tests__/','Web 試験'),('packages/e2e/','E2E 支援'),
        ('/test/','試験支援'),('.config.','ツール設定'),('/pages/','画面'),('/page.tsx','画面'),
        ('/api/', 'API クライアント'),('/stores/', '状態管理'),('/hooks/', 'フック'),
        ('/types/','型定義'),('/schemas/','スキーマ'),('/layouts/','レイアウト'),
        ('/utils/','ユーティリティ'),('/components/','UI 部品'),('/scripts/', '実行スクリプト'),
        ('/tools/', '開発支援'),('/index.ts','公開窓口'),('.tsx','画面・UI')] if k in p),
        'TS モジュール' if p.endswith('.ts') else 'JS モジュール')
    facts = []
    if tests:
        facts.append(f'試験宣言 {tests} 件')
    if exports:
        facts.append('公開宣言 ' + names(exports))
    facts.append('モジュール参照候補 ' + str(len(imports)) + ' 件')
    return role, facts, imports


def other(p, text):
    name, ext = Path(p).name, Path(p).suffix

    def matches(pattern):
        return re.findall(pattern,text,re.M|re.I)

    if ext == '.py':
        nodes = ast.parse(text).body
        types = [x.name for x in nodes if isinstance(x,(ast.ClassDef,ast.FunctionDef,ast.AsyncFunctionDef))]
        return ('Python 試験' if name.startswith('test_') else 'Python ツール'), 'トップレベル定義 ' + names(types)
    if ext == '.csv':
        rows = list(csv.reader(io.StringIO(text)))
        return ('サンプルデータ' if '/sample/' in p else '初期データ'), f'先頭行を含む {len(rows)} レコード · 先頭 {len(rows[0]) if rows else 0} 列'
    if ext == '.sql':
        objects = matches(r'\b(?:CREATE|ALTER)\s+(?:TABLE|INDEX|SEQUENCE|VIEW)\s+(?:IF NOT EXISTS\s+)?([\w.]+)')
        return 'DB 定義', 'DDL 対象候補 ' + names(objects)
    if ext == '.md':
        role = 'プロンプト' if '/prompts/' in p else '開発手順' if p.startswith(('.agent/', '.github/')) else '文書'
        return role, f"見出し候補 {len(matches('^#+ +'))} 件"
    if ext == '.ftl':
        fields = matches(r'\$\{\s*([\w.]+)')
        role = 'メール雛形' if '/email/' in p else '試験用雛形' if '/test/' in p else 'ステンシル雛形'
        return role, '展開式の先頭識別子 ' + names(fields)
    if ext == '.json':
        try:
            obj = json.loads(text)
        except ValueError:
            keys = matches(r'"[^"]+"\s*:')
            return 'JSON 系設定', f"キー候補 {len(keys)} 件"
        role = 'パッケージ定義' if name == 'package.json' else 'JSON 定義'
        return role, 'トップレベル ' + (names(list(obj)[:12]) if isinstance(obj,dict) else type(obj).__name__)
    if ext in ('.yml','.yaml','.disabled','.sample'):
        keys = matches(r'^([\w.-]+)\s*:')
        role = ('CI 休止中' if ext == '.disabled' else 'CI' if '/workflows/' in p else
                'ステンシル設定' if name == 'stencil-settings.yml' else '依存固定' if 'lock' in name else 'YAML 設定')
        return role, 'ルートキー候補 ' + names(keys)
    if ext in ('.sh','.bat') or name == 'gradlew':
        commands = sorted(set(matches(r'\b(pnpm|npm|gradlew|node|docker|git|gh|java|psql|curl|python3)\b')))
        return '実行スクリプト', 'ツール名の出現 ' + names(commands)
    if ext in ('.xml','.html'):
        tags = matches(r'<([a-z][\w:-]*)\b')
        return ('XML 設定' if ext == '.xml' else 'HTML 画面'), (f'先頭要素 {tags[0]} · 開始タグ候補 {len(tags)} 件' if tags else 'タグ抽出 0 件')
    if ext in ('.gradle','.css'):
        return ('ビルド定義' if ext == '.gradle' else 'スタイル'), f"ブロック候補 {text.count('{')} 件"
    if name.startswith('Dockerfile'):
        return 'コンテナ定義', f"ビルド段階 {len(matches('^FROM +'))} 件"
    roles = {'.gitignore':'Git 除外設定','.gitattributes':'Git 属性','.dockerignore':'ビルド除外設定',
             '.node-version':'Node 指定','.nvmrc':'Node 指定','VERSION':'版指定','LICENSE':'ライセンス',
             'robots.txt':'クロール設定','requirements.txt':'Python 依存','test-file.txt':'試験データ',
             'lombok.config':'Lombok 設定','.env.example':'環境変数例'}
    count = sum(bool(s.strip()) and not s.lstrip().startswith('#') for s in text.splitlines())
    return roles.get(name,'プロパティ' if ext=='.properties' else '未判定'), f'空白・# コメントを除く行 {count} 件'


def inspect(p, data):
    def binary(role, detail):
        return role, [detail], [], None
    if data.startswith(b'\x89PNG\r\n\x1a\n'):
        return binary('画像比較用 PNG' if '-snapshots/' in p else 'PNG',
                      'PNG %d × %d px' % tuple(int.from_bytes(data[i:i+4],'big') for i in (16,20)))
    if data.startswith(b'\0\0\1\0') and p.endswith('.ico'):
        return binary('アイコン', f'ICO {data[6] or 256} × {data[7] or 256} px')
    if data.startswith(b'\xca\xfe\xba\xbe') and p.endswith('.class'):
        return binary('コンパイル済み Java', f'class 形式 · major {int.from_bytes(data[6:8],"big")}')
    if data.startswith(b'PK') and zipfile.is_zipfile(io.BytesIO(data)):
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            return binary('JAR' if p.endswith('.jar') else 'ZIP', f'アーカイブ内 {len(z.infolist())} 項目')
    try:
        text = data.decode('utf-8-sig')
    except UnicodeDecodeError:
        return binary('未判定', 'UTF-8 対象外')
    if '\0' in text or not data:
        return binary('未判定', 'NUL または空')
    if p.endswith('.java'):
        result = java(p,text)
    elif p.endswith(('.ts','.tsx','.js','.mjs','.cjs')):
        result = web(p,text)
    else:
        role, fact = other(p,text)
        result = role, [fact], []
    return (*result, len(text.splitlines()))


def resolve(p, ref, files, d):
    if p.endswith('.java'):
        base = ref.replace('.', '/')
        for root in (d.get('java',{}).get('src'),d.get('java',{}).get('tests')):
            if root:
                for name in (base, posixpath.dirname(base)):
                    if root+name+'.java' in files:
                        return root+name+'.java'
        return None
    if ref in d.get('webAliases', {}):
        return d['webAliases'][ref] if d['webAliases'][ref] in files else None
    if ref.startswith('.'):
        stem = posixpath.normpath(posixpath.join(posixpath.dirname(p),ref))
    elif ref.startswith('@/') and d.get('webRoot'):
        stem = d['webRoot'] + ref[2:]
    else:
        return None
    return next((stem+s for s in ('','.ts','.tsx','.js','/index.ts','/index.tsx') if stem+s in files),None)


def manifest(d, entries, blobs, citations):
    rows = []
    reverse = defaultdict(list)
    groups = sorted(d['inventoryGroups'],key=len,reverse=True)
    overrides = d.get('inventoryRoles',{})
    for path in overrides:
        if path not in entries:
            raise ValueError('役割の対象がありません ' + path)
    for prefix in groups:
        if not any(p.startswith(prefix) for p in entries):
            raise ValueError('内訳の対象がありません ' + prefix)
    for p, entry in entries.items():
        area = next(a['name'] for a in d['areas'] if not a['paths'] or p.startswith(tuple(a['paths'])))
        default = p.split('/')[0] if '/' in p else 'ルート直下'
        group = next((d['inventoryGroups'][s] for s in groups if p.startswith(s)), default)
        for prefix, label in d.get('inventorySubtrees',{}).items():
            if p.startswith(prefix):
                group = label + p[len(prefix):].split('/')[0]
        role, facts, imports, lines = inspect(p, blobs[p])
        if role != '未判定':
            role = overrides.get(p,role)
        analysis = '未判定' if role=='未判定' else '形式識別' if lines is None else 'テキスト解析'
        links = sorted({q for ref in imports if (q := resolve(p,ref,entries,d)) and q != p})
        for q in links:
            reverse[q].append(p)
        rows.append(dict(path=p, **entry, area=area, group=group, role=role, analysis=analysis,
                         lines=lines, observations=facts, roleSource='個別指定' if p in overrides and analysis!='未判定' else '自動分類',
                         imports=links, references=citations.get(p,{})))
    for r in rows:
        r['importedBy'] = reverse[r['path']]
    audit(rows,entries)
    return dict(revision=d['revision'], repository=d['url'], files=rows)


def embedded(doc):
    return (json.dumps(doc, ensure_ascii=False, separators=(',',':'))
            .replace('<',r'\u003c').replace('>',r'\u003e').replace('&',r'\u0026'))
