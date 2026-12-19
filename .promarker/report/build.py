"""Build a standalone Inventory & Rules review from a fixed Git tree. Python 3.9+."""
import argparse
import file_inventory as ledger
import comparisons
import additions
import architecture
import maintenance
import trial_report
from collections import Counter
from datetime import date
from html import escape
import json
from pathlib import Path
import re
from string import Template
import subprocess
from urllib.parse import quote, urlsplit

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
LEVELS = ('必須案', '推奨案', '条件付き')
PRIORITIES = ('要個別評価', '中', '低')
COLORS = ('#1c4960', '#158679', '#70acb3', '#6c85ad', '#9d8bb3', '#c39865', '#9aab93', '#adbbc4')


def require(test, message):
    if not test:
        raise ValueError(message)


def unique(pairs):
    obj = dict(pairs)
    require(len(obj) == len(pairs), 'JSON キーが重複しています')
    return obj


def git(*args, data=None):
    return subprocess.run(['git', '-C', str(ROOT), *args], input=data,
                          check=True, stdout=subprocess.PIPE).stdout


def check_text(obj, keys):
    for key in keys.split():
        require(isinstance(obj.get(key), str) and obj[key].strip(), f'{key} が未記入です')


def validate(d, paths):
    check_text(d, 'project url summary decision impact scope mapNote date')
    date.fromisoformat(d['date'])
    url = urlsplit(d['url'])
    require(url.scheme == 'https' and url.hostname and not (url.username or url.query or url.fragment),
            'ソース参照には HTTPS のリポジトリ URL が必要です')
    for name in ('examples', 'rules', 'areas', 'groups', 'diagram', 'next'):
        require(isinstance(d[name], list) and d[name], '空の一覧 ' + name)
    require(len(d['diagramHeaders']) == 4, '経路図の列名が必要です')
    check_text(d['investigation'], 'included outside')
    if d.get('note'):
        check_text(d['note'], 'owner when request')
        require(d['note']['request'].rstrip('。').endswith('ください'), '注意欄は依頼を明記してください')

    def review_copy(value):
        if isinstance(value, str):
            require(not re.search(r'各項目を開くと|比較できます|本レポートでは|このレポートでは|ここでの優先度は', value),
                    'レポート自身の説明を本文から除いてください')
        elif isinstance(value, list):
            for child in value:
                review_copy(child)
        elif isinstance(value, dict):
            for key, child in value.items():
                if key not in ('sources', 'anchors'):
                    review_copy(child)
    review_copy(d)
    for a in d['areas']:
        check_text(a, 'name')
        require(isinstance(a['paths'], list), a['name'])
        for prefix in a['paths']:
            require(prefix and any(p.startswith(prefix) for p in paths), '集計対象がありません ' + prefix)
    for group in d['groups']:
        check_text(group, 'name summary')
    for route in d['diagram']:
        check_text(route, 'name pattern')
        require(len(route['columns']) == 4, '経路は4段階で指定してください')
        for col in route['columns']:
            require(len(col) in (1, 2), '各段階は共有1つか並列2つです')
            for node in col:
                check_text(node, 'title detail source')
                require(node['source'] in d['sources'], node['source'])
    require([r['name'] for r in d['diagram']] == [ex['name'] for ex in d['examples']], '図と実例の順序が異なります')
    for path in d['sources'].values():
        require(path in paths, '対象版に根拠がありません ' + path)
    groups = [g['name'] for g in d['groups']]
    require(len(groups) == len(set(groups)) and set(groups) == {r['group'] for r in d['rules']},
            '規約グループが重複または不一致です')
    ids = set()
    for r in d['rules']:
        check_text(r, 'id title scope fact proposal exception check')
        for key in ('title', 'proposal', 'check'):
            require(not re.search(r'(確認|検討|整理|調査)(する|します|してください|が必要です)?[。！]?$',
                                  r[key].strip()), r['id'] + ' の判定条件がありません')
        require(len(set(r[k] for k in ('fact', 'proposal', 'exception', 'check'))) == 4, r['id'])
        require(set(r['sources']) & set(d['anchors']), r['id'] + ' に実装の根拠がありません')
        require(re.fullmatch('[A-Z][A-Z0-9-]*[0-9]', r['id']) and r['id'] not in ids, r['id'])
        require(r['level'] in LEVELS, r['level'])
        ids.add(r['id'])
    validate_system(d, ids)
    validate_review(d, ids)
    require({k for c in d['next'] for k in c['related']} == ids, '規約と次工程の対応が未定義です')
    for c in d['next']:
        check_text(c, 'rank name artifact common local gate')
        require(c['related'], c['name'])
    for ex in d['examples']:
        check_text(ex, 'name flow fact result takeaway')
        require(ex['related'] and set(ex['related']) <= ids, ex['name'])
    for f in d['findings']:
        check_text(f, 'name fact priority trigger')
        require(f['priority'] in PRIORITIES, f['name'])
    for r in d['rules'] + d['examples'] + d['findings']:
        require(isinstance(r['sources'], list) and r['sources'] and set(r['sources']) <= d['sources'].keys(),
                '根拠参照を確認してください ' + str(r.get('id', r.get('name'))))
    require(d['areas'][-1]['paths'] == [] and all(a['paths'] for a in d['areas'][:-1]),
            '集計の最後の領域だけを残りのパスにしてください')


DECISIONS = ('適用','個別','保留','対象外')


def validate_review(d, ids):
    r = d['review']
    require(r['revision'] == d['revision'] and r['date'] == d['date'], '適用判断の版・日付が不一致です')
    check_text(r, 'headline proposal scope gate handoff')
    ops = r['operations']
    require(len(ops)>=2 and len(set(ops)) == len(ops) and all(op.strip() for op in ops),
            '比較する操作が不足・重複しています')
    require(Counter(row['id'] for row in r['rows']) == Counter(ids), '適用判断の規約IDに欠落・重複があります')
    for row in r['rows']:
        check_text(row, 'label why when')
        require(len(row['decisions']) == len(ops) and all(k in DECISIONS for k in row['decisions']),
                '操作別の判定が不正です ' + row['id'])
    require({e['case'] for e in r['evidence']} == set(ops), '操作別の検証根拠が不足しています')
    for e in r['evidence']:
        check_text(e, 'input result status')
        require(e['status'] in ('適合','不一致','試験内で適合','未評価'), '検証結果の区分が不正です')
    if r.get('issue'):
        check_text(r,'issueName')
        require(urlsplit(r['issue']).scheme == 'https' and urlsplit(r['issue']).hostname,'課題URLが不正です')


def review_view(r):
    def esc(text):
        return escape(text, quote=True)
    ops = r['operations']
    proof = ''
    for e in r['evidence']:
        status = e['status']
        ink = {'不一致':'gap','適合':'pass'}.get(status,'trial')
        proof += (f'<div class="observation"><div><strong>{esc(e["case"])}</strong><small>{esc(e["input"])}</small></div>'
                  f'<span class="outcome {ink}">{esc(status)}</span><div>{esc(e["result"])}</div></div>')
    header = ''.join(f'<th scope="col">{esc(op)}</th>' for op in ops)
    rows = ''
    for row in r['rows']:
        key = row['id']
        marks = ''.join(f'<td data-op="{esc(op)}"><span class="verdict-{DECISIONS.index(v)}">{v}</span></td>'
                        for op,v in zip(ops,row['decisions']))
        rows += (f'<tr id="decision-{key}"><th scope="row"><a href="#{key}">{key}</a> {esc(row["label"])}</th>'
                 f'{marks}<td>{esc(row["why"])}<small>再判断　{esc(row["when"])}</small></td></tr>')
    count = Counter(v for row in r['rows'] for v in row['decisions'])
    totals = ''.join(f'<span class="verdict-{i}">{v} {count[v]}</span>' for i,v in enumerate(DECISIONS))
    issue = f' <a href="{esc(r["issue"])}">{esc(r["issueName"])}</a>' if r.get('issue') else ''
    return (f'<div class="review-intro"><h3>{esc(r["headline"])}</h3><p>{esc(r["proposal"])}</p></div>'
            f'<div class="observations">{proof}</div><p class="note">{esc(r["scope"])}</p>'
            f'<div class="pending">{esc(r["gate"])}{issue}</div>'
            f'<div class="decision-count"><h3>{len(r["rows"])} 案 × {len(ops)} 操作</h3>{totals}</div>'
            '<p class="note">適用は共通の合否条件、個別は操作ごとの条件。保留は追加の根拠が必要なもの、対象外は今回の変更範囲に含まれないもの。</p>'
            f'<table class="judgments"><thead><tr><th scope="col">規約候補</th>{header}'
            f'<th scope="col">判断の根拠と見直す時期</th></tr></thead><tbody>{rows}</tbody></table>'
            f'<p class="handoff">{esc(r["handoff"])}</p>')


def pattern_view(d, registry, refs):
    pattern = d['pattern']
    check_text(pattern, 'title result common local counter boundary')
    ops = registry['operations']
    columns = registry['columns']
    keys = pattern['operations']
    require(len(keys) == len(set(keys)) == len(d['review']['operations'])
            and Counter(op['id'] for op in ops) == Counter(keys), '操作台帳の欠落・重複があります')
    require(all(c['operation'] in keys for c in columns), '台帳に未登録の操作です')
    require(pattern['sources'] and set(pattern['sources']) <= d['anchors'].keys(), '変更パターンの根拠がありません')
    shared = {row['id'] for row in d['review']['rows'] if set(row['decisions']) == {'適用'}}
    require(shared == set(pattern['related']), '共通適用と変更パターンが不一致です')
    links = ''.join(f'<a href="#decision-{key}">{key}</a>' for key in pattern['related'])
    def arrows(pair):
        check_text(pair, 'source target kind')
        require(pair['kind'] in ('integer','text','array'), '未対応の判定型')
        return (f'<span><code>{escape(pair["source"])}</code> → '
                f'<code>{escape(pair["target"])}</code></span>')
    paths = ''
    for key,label in zip(keys,d['review']['operations']):
        op = next(o for o in ops if o['id']==key)
        check_text(op, 'url')
        pairs = [c for c in columns if c['operation']==key]
        require(len(pairs)==op['columns'] and (op['kind']=='array')==bool(pairs)
                and all(len({c[k] for c in pairs}) == len(pairs) for k in ('source','target')),
                '対応項目の件数・重複が不正です ' + key)
        paths += (f'<article><h3>{escape(label)}</h3><code>GET {escape(op["url"])}</code>'
                  f'<div>{arrows(op)}</div>' + ''.join(arrows(c) for c in pairs) + '</article>')
    return (f'<div class="heading"><h2>変更パターン</h2><span class="eyebrow">工程4　·　試作</span></div>'
            f'<h3>{escape(pattern["title"])}</h3><div class="contract-paths">{paths}</div>'
            f'<p class="test-proof">{escape(pattern["counter"])}</p>'
            f'<p class="note">{escape(pattern["boundary"])}</p>' + refs(pattern)
            + f'<div class="parts"><div><strong>{escape(pattern["result"])}</strong>'
            f'<div class="refs">{links}</div></div><div><b>共通処理</b><p>{escape(pattern["common"])}</p></div>'
            f'<div><b>機能ごとの準備</b><p>{escape(pattern["local"])}</p></div></div>')


def distribution(areas, paths):
    counts = Counter()
    for path in paths:
        found = [i for i, a in enumerate(areas) if path.startswith(tuple(a['paths']))]
        require(len(found) <= 1, '領域が重複しています ' + path)
        counts[found[0] if found else len(areas)-1] += 1
    bars, keys = [], []
    for i, area in enumerate(areas):
        color = COLORS[i % len(COLORS)]
        if counts[i]:
            bars.append(f'<span style="flex:{counts[i]};background:{color}"></span>')
        keys.append(f'<button data-area="{escape(area["name"])}"><i style="background:{color}"></i>{escape(area["name"])} <b>{counts[i]:,}</b></button>')
    return (f'<div class="dist"><strong>追跡ファイルの分布　{len(paths):,} 件</strong>'
            '<div class="bar" aria-hidden="true">' + ''.join(bars) + '</div><div class="key">'
            + ''.join(keys) + '</div></div>')


def java_stats(config, tree):
    src, tests, apps, features = [config[k] for k in ('src', 'tests', 'apps', 'features')]
    sources = sorted(p for p in tree if p.startswith(src) and p.endswith('.java'))
    require(sources, 'Java のソースがありません')
    patterns = [re.compile(p, re.M) for p in (rb'^\s*@RestController\b', rb'^\s*@Service\b',
                rb'\binterface\s+\w+Service\b', rb'\bextends\s+JpaRepository\b')]
    result, imports = {}, {}
    for path in sources:
        data = tree[path]
        imports[path] = set(re.findall(rb'^\s*import\s+(?:static\s+)?([\w.]+)', data, re.M))
        result[path] = [int(bool(p.search(data))) for p in patterns]
    base = src + apps
    names = sorted({p[len(base):].split('/')[0] for p in sources if p.startswith(base)})
    fe = Counter(p[len(features):].split('/')[0] for p in tree if p.startswith(features))
    require(names and fe, '機能の集計パスを確認してください')
    lines = []
    for name in names:
        group = [row for p, row in result.items() if p.startswith(base+name+'/')]
        count = sum(p.startswith(tests+apps+name+'/') and p.endswith('.java') for p in tree)
        nums = [len(group), *map(sum, zip(*group)), count]
        lines.append('<tr><td>'+escape(name)+'</td>'+''.join(f'<td>{v}</td>' for v in nums)+'</tr>')
    rest = sum(r[0] for r in result.values())
    in_apps = sum(r[0] for p,r in result.items() if p.startswith(base))
    matrix = import_matrix(config, names, result, imports)
    return matrix, (f'<details><summary>サーバー {len(names)} アプリと Web {len(fe)} 機能の内訳</summary>'
            f'<div class="inside">Java 本体 {len(sources)} 件のうち、REST コントローラー宣言を含むファイルは全体で {rest} 件です。'
            f'アプリ配下は {in_apps} 件で、共通基盤などのアプリ外にも {rest-in_apps} 件あります。'
            '<table><thead><tr><th>アプリ</th><th>Java</th><th>REST</th><th>Service</th><th>Service 型</th>'
            '<th>JPA</th><th>試験</th></tr></thead><tbody>' + ''.join(lines) + '</tbody></table>'
            '<p class="note">宣言を含むファイル単位で集計。REST・Service は注釈、Service 型は末尾が Service のインターフェース、'
            'JPA は JpaRepository の直接継承を数えます。試験は同名パッケージの Java 件数です。0 件でも他の場所の試験はあり得ます。</p>'
            f'<p><b>Web の機能別ファイル　{sum(fe.values())} 件</b></p>'
            + '　 / 　'.join(f'{escape(n)} {v}' for n,v in fe.most_common()) + '</div></details>')


def source_links(d, tree, root):
    urls = {}
    require(d['anchors'].keys() <= d['sources'].keys(), '根拠のキーが未登録です')
    for key, path in d['sources'].items():
        fragment = ''
        if key in d['anchors']:
            needle = d['anchors'][key].encode()
            lines = tree[path].splitlines()
            matches = [i for i, line in enumerate(lines, 1) if needle in line]
            require(matches and needle, '対象版で根拠を特定できません ' + key)
            fragment = f'#L{matches[0]}'
        urls[key] = escape(f'{root}/blob/{d["revision"]}/{quote(path)}{fragment}')
    return urls


# The diagram describes logical responsibilities. It does not imply separate deployments.
ICONS = {
    'browser': 'M2 4h20v16H2zM2 9h20M5 6.5h1m2 0h1M6 13h7m-7 3h11',
    'terminal': 'M2 4h20v16H2zM6 9l3 3-3 3m6 0h5',
    'database': 'M4 6a8 3 0 1 0 16 0a8 3 0 1 0-16 0v12a8 3 0 0 0 16 0V6M4 12a8 3 0 0 0 16 0',
    'folder': 'M2 6h8l2 2h10v12H2zM2 11h20',
    'stack': 'M2 7l10-5 10 5-10 5zM2 12l10 5 10-5M2 17l10 5 10-5',
    'cloud': 'M6 18a5 5 0 0 1-1-10 7 7 0 0 1 13 1 4.5 4.5 0 1 1 0 9z',
    'server': 'M3 4h18v6H3zM3 14h18v6H3zM6 7h1m-1 10h1',
}


def validate_system(d, ids):
    system, platform = d['system'], d['platform']
    check_text(system, 'intro runtime root source caption')
    check_text(platform, 'package headline coverage')
    require(platform['package'].endswith('/'), '基盤の集計パスが不正です')
    require(system['source'] in d['sources'], '起動点の根拠がありません')
    features = set()
    for f in platform['features']:
        check_text(f, 'id label kind title flow fact boundary evidence')
        require(re.fullmatch('[a-z][a-z0-9-]*', f['id']) and f['id'] not in features, f['id'])
        features.add(f['id'])
        require(f['related'] and set(f['related']) <= ids, '基盤と規約の対応がありません')
        require(not f.get('example') or f['example'] in {e['name'] for e in d['examples']}, '不明な実例')
        require(f['sources'] and set(f['sources']) <= d['sources'].keys()
                and set(f['sources']) & set(d['anchors']), '基盤の根拠がありません')
    for key, fields in [('channels', 'icon name client path entry detail'),
                        ('apps', 'key name source'), ('resources', 'icon name detail')]:
        require(system[key], key)
        for part in system[key]:
            check_text(part, fields + ' focus')
            require(part['focus'] in features, '基盤へのリンク切れ ' + part['focus'])
            if key == 'apps':
                require(part['source'] in d['sources'], part['name'])
            else:
                require(part['icon'] in ICONS, part['icon'])
                require(part['sources'] and set(part['sources']) <= d['sources'].keys(), part['name'])


def system_view(d, tree, refs):
    sysmap, platform = d['system'], d['platform']
    def icon(kind):
        return ('<svg width="26" height="26" viewBox="0 0 24 24" fill="none" aria-hidden="true" '
                'stroke="currentColor" stroke-width="1.65" stroke-linejoin="round" stroke-linecap="round">'
                f'<path d="{ICONS[kind]}"/></svg>')

    def safe(item):
        return {k:escape(v) for k,v in item.items() if isinstance(v, str)}

    def linked(item, fmt):
        return ('<a href="#base-{focus}">' + fmt + '</a>').format(**safe(item), pic=icon(item.get('icon','stack')))

    clients = ''.join(linked(c, '{pic}<span><b>{name}</b><small>{client}</small></span>')
                      for c in sysmap['channels'])
    connectors = ''.join(f'<span>{escape(c["path"])}</span>' for c in sysmap['channels'])
    entries = ''.join(linked(c, '<b>{entry}</b><small>{detail}</small>') for c in sysmap['channels'])
    apps = ''.join(linked(a, '<b>{name}</b><small>{key}</small>') for a in sysmap['apps'])
    resources = ''.join(linked(r, '{pic}<span><b>{name}</b><small>{detail}</small></span>')
                        for r in sysmap['resources'])
    platform_links = ''.join(f'<a href="#base-{f["id"]}">{escape(f["label"])}</a>'
                             for f in platform['features'])
    evidence = [sysmap['source']]
    for item in sysmap['channels'] + sysmap['resources']:
        evidence.extend(item['sources'])
    evidence.extend(a['source'] for a in sysmap['apps'])
    if d.get('java'):
        src = d['java']['src'] + d['java']['apps']
        actual = {p[len(src):].split('/')[0] for p in tree if p.startswith(src) and p.endswith('.java')}
        require(sorted(actual) == sorted(a['key'] for a in sysmap['apps']), '構成図と実際のアプリが異なります')
        for app in sysmap['apps']:
            require(d['sources'][app['source']].startswith(src + app['key'] + '/'), app['name'])
    diagram = (f'<div class="system"><div class="channels">{clients}</div>'
               f'<div class="wires">{connectors}</div><div class="runtime">'
               f'<div class="server">{icon("server")}<b>{escape(sysmap["runtime"])}</b>'
               f'<code>{escape(sysmap["root"])}</code></div>'
               f'<div class="entries">{entries}</div><div class="applications">{apps}</div>'
               f'<div class="base-strip"><a href="#platform">{icon("stack")}共通基盤</a>'
               f'<div>{platform_links}</div></div></div>'
               f'<div class="resources">{resources}</div></div>'
               f'<figcaption>{escape(sysmap["caption"])}</figcaption>'
               '<details class="proof"><summary>起動設定・接続先の根拠</summary>'
               + refs({'sources':list(dict.fromkeys(evidence))}) + '</details>')

    prefix = platform['package']
    counts = Counter(p[len(prefix):].split('/')[0] for p in tree
                     if p.startswith(prefix) and p.endswith('.java'))
    classified = [p for g in platform['groups'] for p in g['paths']]
    require(counts and sorted(counts) == sorted(classified), '基盤パッケージの集計漏れ・重複があります')
    total = sum(counts.values())
    numbers = ''
    for g in platform['groups']:
        num = sum(counts[p] for p in g['paths'])
        numbers += (f'<div><span>{escape(g["label"])}</span><b>{num}</b>'
                    f'<i style="width:{num*100/total:.2f}%"></i></div>')
    focus = (f'<div class="platform-overview"><div><h3>foundation 配下の Java　{total} 件</h3>'
             f'<p>{escape(platform["headline"])}</p></div><div class="counts">{numbers}</div></div>')
    cases = [e['name'] for e in d['examples']]
    for f in platform['features']:
        links = ''.join(f'<a href="#{r}">{r}</a>' for r in f['related'])
        if f.get('example'):
            links += f'<a href="#case{cases.index(f["example"])}">{escape(f["example"])}の実例 →</a>'
        focus += ('<details class="capability" id="base-{id}"><summary><b>{label}</b>'
                  '<span>{title}</span><small>{kind}</small></summary>'
                  '<div class="inside"><p class="flow">{flow}</p><p>{fact}</p><p>{boundary}</p>'
                  '<p class="result">{evidence}</p><div class="refs">{links}</div>'.format(**safe(f),links=links)
                  + refs(f) + '</div></details>')
    focus += f'<p class="note coverage">{escape(platform["coverage"])}</p>'
    return diagram, focus


def draw_routes(d, urls):
    """A stage has one shared operation or two parallel ones, ordered top to bottom."""
    head = ''.join(f'<b>{escape(name)}</b>' for name in d['diagramHeaders'])
    html = f'<div class="axis"><span></span>{head}</div>'
    palette = [('#006f64', '#e5f5ee'), ('#235b97', '#eaf2fd'), ('#735195', '#f2ecf8')]
    for i, route in enumerate(d['diagram']):
        ink, pale = palette[i % len(palette)]
        cols = route['columns']
        ys = [[66] if len(col) == 1 else [35, 97] for col in cols]
        svg = (f'<svg class="route" viewBox="0 0 960 132" role="group" aria-label="{escape(route["name"])}">'
               f'<defs><marker id="head{i}" viewBox="0 0 8 8" refX="7" refY="4" markerWidth="5" '
               f'markerHeight="5" orient="auto"><path d="M0 0L8 4L0 8Z" fill="{ink}"/></marker></defs>')
        mobile = '<div class="mobile-route">'
        for j, col in enumerate(cols):
            x = 2 + j*245
            if j:
                left, right = ys[j-1], ys[j]
                for a in range(max(len(left), len(right))):
                    start, end = left[a % len(left)], right[a % len(right)]
                    svg += (f'<path d="M{x-27} {start} C{x-12} {start} {x-19} {end} {x-2} {end}" '
                            f'fill="none" stroke="{ink}" stroke-width="1.7" marker-end="url(#head{i})"/>')
            mobile += '<div>'
            for k, node in enumerate(col):
                y = ys[j][k]
                title, detail = escape(node['title']), escape(node['detail'])
                url = urls[node['source']]
                main = len(col) == 1 and j in (1, 2)
                fill, color = (ink, 'white') if main else (pale if j == 3 else 'white', ink)
                svg += (f'<a href="{url}" target="_blank" rel="noopener noreferrer">'
                        f'<rect x="{x}" y="{y-26}" width="218" height="52" rx="7" fill="{fill}" '
                        f'stroke="{ink}" stroke-opacity=".32"/>'
                        f'<text x="{x+109}" y="{y-4}" fill="{color}" font-weight="650">{title}</text>'
                        f'<text x="{x+109}" y="{y+15}" fill="{"white" if main else "#304961"}" '
                        f'font-size="13">{detail}</text></a>')
                mobile += f'<a href="{url}" target="_blank" rel="noopener noreferrer">{title}<small>{detail}</small></a>'
            mobile += '</div>'
        html += (f'<div class="band" style="--route:{ink}"><a class="topic" href="#case{i}">'
                 f'{escape(route["name"])}<small>{escape(route["pattern"])}</small></a>'
                 f'{svg}</svg>{mobile}</div></div>')
    return html


def import_matrix(config, names, result, imports):
    refs = config.get('references')
    if not refs:
        return ''
    base = refs['base']
    apps = base + config['apps'].replace('/', '.')
    area = config['src'] + config['apps']
    shared = config['src'] + refs['reverse'].replace('.', '/') + '/'

    def hits(folder, namespace):
        prefix = (namespace + '.').encode()
        return sum(p.startswith(folder) and any(imp.startswith(prefix) for imp in imports[p])
                   for p in result)

    labels = [ns.split('.')[-1] for ns in refs['prefixes']]
    html = '<div class="matrix"><table><thead><tr><th>アプリ</th>'
    html += ''.join(f'<th>{escape(label)}</th>' for label in labels)
    html += '<th>逆方向</th></tr></thead><tbody>'
    for app in names:
        values = [hits(area+app+'/', base+ns) for ns in refs['prefixes']]
        reverse = hits(shared, apps+app)
        html += f'<tr><td>{escape(app)}</td>'
        for count in values:
            shade = min(0.08 + count * 0.018, 0.45) if count else 0
            html += f'<td style="background:rgba(9,144,120,{shade:.3f})">{count or "·"}</td>'
        html += f'<td class="reverse">{reverse or "·"}</td></tr>'
    return html + '</tbody></table></div>'


def scan(d):
    rev = d['revision']
    require(re.fullmatch('[a-f0-9]{40}', rev), '対象コミットの完全な SHA を指定してください')
    require(git('cat-file', '-t', rev).strip() == b'commit', 'コミットを指定してください')
    entries, tree = ledger.read_tree(git,rev)
    return entries, tree


def follow_up(d, entries):
    change = d.get('followUp')
    if not change:
        return ''
    rev = change['revision']
    after, blobs = scan(dict(d,revision=rev))
    rows = ledger.manifest(dict(d,revision=rev),after,blobs,{})['files']
    measured = comparisons.compare(d['comparisons'],rows,blobs,d['rules'],measure=True)
    altered = {q['id']:counts for q,counts in measured if q['expected']!=counts}
    require(altered == change['counts'], '後続版の比較結果を再評価してください')
    affected = sorted(p for p in set(entries)|set(after) if entries.get(p)!=after.get(p))
    added = len(set(after)-set(entries))
    removed = len(set(entries)-set(after))
    links = []
    for p in affected:
        kind = '追加' if p not in entries else '削除' if p not in after else '更新'
        sha = rev if p in after else d['revision']
        url = escape(d['url'].rstrip('/')+'/blob/'+sha+'/'+quote(p))
        links.append(f'<li>{kind}　<a href="{url}" target="_blank" rel="noopener noreferrer">{escape(p)}</a></li>')
    ids = ' · '.join(f'<a href="#{k}">{k}</a>' for k in altered)
    checks = sum(bool(r['comparisons']) for r in rows)
    require(change['rule'] in {r['id'] for r in d['rules']}, '後続版の規約が未定義です')
    return (f'<aside class="revision" id="revisionDiff"><strong>後続版 {rev[:8]}　{len(rows):,} 件</strong>'
            f'<p>{escape(change["decision"])}</p><p>{escape(change["test"])}</p>'
            f'<div>比較対象 {checks:,} 件　集計が変わる条件　{ids}　<a href="#{change["rule"]}">{change["rule"]} の見直し</a></div>'
            f'<details><summary>追加 {added} 件・更新 {len(affected)-added-removed} 件・削除 {removed} 件</summary>'
            '<ul>'+''.join(links)+'</ul></details></aside>')


def render(d):
    rev = d['revision']
    entries, tree = scan(d)
    validate(d, tree)
    root = d['url'].rstrip('/')
    urls = source_links(d, tree, root)
    inventory = distribution(d['areas'], tree)
    citations = {}

    def cite(key, target, label):
        citations.setdefault(d['sources'][key], {})[target] = label

    for route in d['diagram']:
        for col in route['columns']:
            for node in col:
                cite(node['source'],'map','処理経路')

    def refs(record):
        links = []
        for key in record['sources']:
            path = d['sources'][key]
            if record is d.get('pattern'):
                cite(key, 'patterns', '変更パターン')
            elif 'query' in record:
                cite(key, 'connections', record['title'])
            elif 'level' in record:
                cite(key, record['id'], record['id'])
            elif 'boundary' in record:
                cite(key, 'base-'+record['id'], record['label'])
            elif 'takeaway' in record:
                cite(key, 'case'+str(d['examples'].index(record)), record['name'])
            elif 'priority' in record:
                cite(key, 'issues', '既存課題')
            elif record['sources'] == d.get('metaEvidence'):
                cite(key, 'platform', '基盤の依存')
            else:
                cite(key, 'overview', '構成図')
            url = urls[key]
            links.append(f'<a href="{url}" title="{escape(path)}" target="_blank" rel="noopener noreferrer">'
                         f'{escape(Path(path).name)}</a>')
        return '<div class="refs">参照 ' + ''.join(links) + '</div>'

    def text(record):
        return {k:escape(v) for k,v in record.items() if isinstance(v, str)}

    matrix = ''
    if d.get('java'):
        table, stats = java_stats(d['java'], tree)
        if table:
            reverse = escape(d['java']['references']['reverse'].split('.')[-1])
            matrix = ('<div class="dep"><div><h3>アプリと共通基盤の依存</h3>'
                      f'<p>{escape(d["dependencies"])}</p>' + refs({'sources':d['metaEvidence']}) +
                      f'</div><div>{table}<p class="note">参照先ごとの Java ファイル数。逆方向は {reverse} から各アプリへの参照。'
                      '明示的な import を集計し、該当なしは · で表記。</p></div></div>')
    system, platform = system_view(d, tree, refs)
    diagram = draw_routes(d, urls)
    candidates = ''
    for choice in d['next']:
        links = ''.join(f'<a href="#{k}">{k}</a>' for k in choice['related'])
        candidates += ('<article class="option"><div><span class="rank">{rank}</span><h3>{name}</h3>'
                       '<p>{artifact}</p><div class="refs">{links}</div></div><div>'
                       '<p><b>共通化の候補</b>{common}</p><p><b>個別に残す範囲</b>{local}</p>'
                       '<p><b>採否の条件</b>{gate}</p></div></article>'.format(links=links, **text(choice)))
    examples = ''
    for i, ex in enumerate(d['examples']):
        links = ' '.join(f'<a href="#{k}">{k}</a>' for k in ex['related'])
        examples += ('<article class="story" id="case{i}"><h3>{name}</h3><div><div class="flow">{flow}</div>'
                     '<p>{fact}</p><p class="result">{result}</p><strong>{takeaway}</strong>　'.format(i=i, **text(ex))
                     + links + refs(ex) + '</div></article>')
    counts = Counter(r['level'] for r in d['rules'])
    levels = ''.join(f'<span class="tag t{i}">{level}　{counts[level]}</span>'
                     for i,level in enumerate(LEVELS) if counts[level])
    rules = ''
    for group in d['groups']:
        rules += '<div class="group"><h3>{name}<span>{summary}</span></h3>'.format(**text(group))
        for r in d['rules']:
            matched = ''.join(f'<a href="#{q["id"]}">{escape(q["title"])}</a>'
                              for q in d['comparisons'] if r['id'] in q['related'])
            if matched:
                matched = '<div class="refs">比較 ' + matched + '</div>'
            if r['group'] != group['name']:
                continue
            rules += ('<details class="rule" id="{id}"><summary><span class="serial">{id}</span>'
                      '<span class="tag t{kind}">{level}</span><strong>{title}</strong>'
                      '<span class="small">{scope}</span></summary><div class="inside">'
                      '<p><b>現行の挙動</b>{fact}</p><p><b>規約案</b>{proposal}</p><p><b>例外・境界</b>{exception}</p>'
                      '<p><b>合格条件</b>{check}</p>'.format(kind=LEVELS.index(r['level']), **text(r))
                      + matched + refs(r) + f'<div class="refs"><a href="#decision-{r["id"]}">操作別の適用判断 →</a></div></div></details>')
        rules += '</div>'
    counts = Counter(f['priority'] for f in d['findings'])
    priorities = '　／　'.join(f'優先度 {p}　{counts[p]} 件' for p in PRIORITIES if counts[p])
    existing = '稼働中の機能への影響'
    if counts and set(counts) == {'低'}:
        existing = f'既存の課題　{counts["低"]} 件すべて優先度「低」'
    elif counts:
        existing = '既存の課題　' + priorities
    findings = ''
    for f in sorted(d['findings'], key=lambda f: PRIORITIES.index(f['priority'])):
        findings += ('<article class="finding"><div><b>{name}</b><span class="tag {style}">優先度 {priority}'
                     '</span></div><div>{fact}{refs}</div><div><small>見直すきっかけ</small>{trigger}</div></article>'
                     .format(**text(f), refs=refs(f), style='' if f['priority']=='低' else 'urgent'))
    caution = ''
    if d.get('note'):
        caution = ('<aside class="warning"><b>注意</b><span>{when}、{owner}は{request}</span></aside>'
                   .format(**text(d['note'])))
    connections = ''
    for f in d.get('inventoryFindings', []):
        check_text(f, 'title fact query')
        require(f['sources'] and all(k in d['anchors'] for k in f['sources'])
                and any(f['query'] in d['sources'][k] for k in f['sources']), '台帳の参照が不正です')
        connections += ('<div><h3>{title}</h3><p>{fact}</p>'.format(**text(f)) + refs(f)
                        + '<button data-query="{query}">参照元・参照先 →</button></div>'.format(**text(f)))
    pattern_section = ''
    if d.get('pattern'):
        key = d['pattern']['key']
        require(re.fullmatch(r'[a-z0-9-]+',key), 'パターン名が不正です')
        source = HERE.parent/'patterns'/key/'operations.json'
        pattern_section = pattern_view(d,json.loads(source.read_text(encoding='utf-8'),object_pairs_hook=unique),refs)
    proposal = ''
    if d.get('featureAddition'):
        source = HERE.parent/'patterns/feature-addition/proposal.json'
        proposal = additions.view(json.loads(source.read_text(encoding='utf-8'), object_pairs_hook=unique),
                                  rev, git, tree, root, citations, {r['id'] for r in d['rules']})
    ledger_data = ledger.manifest(d,entries,tree,citations)
    rows = ledger_data['files']
    results = comparisons.compare(d['comparisons'], rows, tree, d['rules'])
    stages = Counter(r['analysis'] for r in rows)
    used = len(citations)
    by_group = Counter(r['group'] for r in rows)
    cited = Counter(r['group'] for r in rows if r['references'])
    breakdown = ''.join(
        f'<button data-group="{escape(name)}"><span>{escape(name)}</span>'
        f'<strong>{count}</strong><span>{cited[name]}</span><span>{count-cited[name]}</span></button>'
        for name, count in by_group.most_common())
    trial = trial_report.view(HERE.parent, rev) if d.get('organizationTrial') else ''
    target = architecture.view(HERE.parent, rev, tree) if d.get('targetArchitecture') else ''
    gate = maintenance.view(HERE.parent, rev) if d.get('maintenanceGate') else ''
    page = Template((HERE/'template.html').read_text(encoding='utf-8')).substitute(
        **text(d), caution=caution, shortrev=rev[:8], tree=escape(root+'/tree/'+rev),
        systemDiagram=system, platformSection=platform, overview=escape(d['system']['intro']),
        diffLink='<a class="note" href="#revisionDiff">後続版の差分と規約の見直し →</a>' if d.get('followUp') else '',
        gateNav='<a href="#gate">改修判定</a>' if gate else '',
        gateSection=gate, gateLink=('<a class="gate-link" href="#gate"><b>既存改修　保留</b>'
            '<span>開発完了後の別セッションへ　判定根拠と比較条件 →</span></a>' if gate else ''),
        targetSection=target, targetLink='<a href="#architecture">共通基盤の目標配置 →</a>' if target else '',
        trial=trial, trialLink='<a href="#trial">HTTP 試験 →</a>　<a href="#domain">設定照会の3部品 →</a>' if trial else '',
        proposal=proposal, proposalLink='<a href="#proposal">新規追加案</a>' if proposal else '<a href="#next">部品化</a>',
        patternSection=pattern_section, reviewSection=review_view(d["review"]), followUp=follow_up(d,entries), compareView=comparisons.view(results, rows), breakdown=breakdown, groupsCount=len(by_group), connections=connections, ledger=ledger.embedded(ledger_data), total=f'{len(rows):,}', used=used, unused=f'{len(rows)-used:,}',
        analyzed=f'{stages["テキスト解析"]:,}', binary=stages['形式識別'], unknown=stages['未判定'],
        diagram=diagram, matrix=matrix+(stats if d.get('java') else ''), candidates=candidates, **text(d['investigation']), inventory=inventory, examples=examples, levels=levels, rules=rules,
        existing=existing, priorities=priorities or '今回の調査では該当なし。', findings=findings)
    return page, ledger_data


def build(d):
    return render(d)[0]


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--data', type=Path, default=HERE/'mirel.json')
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--measure', action='store_true', help='Print observed counts before reviewing expected totals')
    mode.add_argument('--inventory-only', action='store_true', help='Print JSON before editorial review')
    mode.add_argument('--check', action='store_true', help='Verify without writing')
    args = parser.parse_args()
    output = HERE.parent/'inventory-rules.html'
    try:
        data = json.loads(args.data.read_text(encoding='utf-8'), object_pairs_hook=unique)
        if args.inventory_only or args.measure:
            entries, tree = scan(data)
            distribution(data['areas'],tree)
            doc = ledger.manifest(data,entries,tree,{})
            if args.measure:
                measured = comparisons.compare(data['comparisons'],doc['files'],tree,data['rules'],measure=True)
                doc = {q['id']:counts for q,counts in measured}
            print(json.dumps(doc, ensure_ascii=False, indent=2))
            raise SystemExit(0)
        page, doc = render(data)
        manifest = HERE.parent/'inventory-files.json'
        for path, content in [(manifest, json.dumps(doc, ensure_ascii=False, indent=2)+'\n'), (output, page)]:
            if args.check:
                require(path.read_bytes() == content.encode(), f'{path.name} と入力が異なります。再生成してください')
            else:
                path.write_bytes(content.encode())
            print('OK', path)
    except (ValueError, re.error, KeyError, TypeError, OSError, subprocess.CalledProcessError) as err:
        parser.error(str(err))
