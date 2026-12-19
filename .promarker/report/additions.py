"""Read-only evidence and proposed outputs for the organization GET examples."""
from html import escape as h
from pathlib import PurePosixPath
import re
from unicodedata import normalize
from urllib.parse import quote

JAVA = 'backend/src/main/java/jp/vemi/mirel/foundation/'
DOMAIN = JAVA + 'organization/'
WEB = JAVA + 'web/api/organization/'
TEST = WEB.replace('/main/', '/test/')
CLIENT = 'apps/frontend-v3/src/features/organization/api.ts'


def check(ok, message):
    if not ok:
        raise ValueError(message)


def indexed(rows):
    index = {}
    for row in rows:
        key = row['id']
        check(re.fullmatch(r'[a-zA-Z][a-zA-Z0-9.]*', key) and key not in index,
              'ID 不正または重複 ' + key)
        index[key] = row
    return index


def changes(git, case, rev):
    base, sha = case['base'], case['sha']
    check(all(re.fullmatch('[a-f0-9]{40}', s) for s in (base, sha)), '履歴 SHA')
    check(git('rev-parse', sha+'^1').decode().strip() == base, '履歴の比較元')
    git('merge-base', '--is-ancestor', sha, rev)
    parts = iter(git('diff', '-M', '--name-status', '-z', base, sha, '--').decode().split('\0'))
    status = {}
    for flag in parts:
        if not flag:
            break
        if flag[0] in 'RC':
            next(parts)
        status[next(parts)] = flag[0]
    for flag in ('A', 'M'):
        for path in case.get(flag, []):
            check(status.get(path) == flag, '追加・更新区分の不一致 ' + path)


def dependencies(op):
    name = op['type']
    return DOMAIN+'service/'+name+'Service.java', DOMAIN+'dto/'+name+'Dto.java'


def contracts(data, tree):
    owners = indexed(data['owners'])
    operations = indexed(data['operations'])
    routes, methods = set(), set()
    for name in owners:
        check(re.fullmatch('[A-Z][A-Za-z0-9]*', name), 'クラス名が不正')
    for op in operations.values():
        owner, arg, name = op['owner'], op['argument'], op['type']
        check(owner in owners, '所有者未解決')
        for k in ('argument', 'type', 'method', 'action', 'field', 'client'):
            check(re.fullmatch('[A-Za-z][A-Za-z0-9]*', op[k]), '識別子が不正')
        base, suffix = owners[owner]['base'], op['suffix']
        route = base+suffix
        check(route.count('{'+arg+'}') == 1, 'パス変数')
        key = re.sub(r'\{[^}]+\}', '{}', route)
        method = (owner, op['action'])
        check(key not in routes and method not in methods, '操作が重複')
        routes.add(key)
        methods.add(method)
        service, dto = dependencies(op)
        ctrl = WEB+owner+'Controller.java'
        check(all(p in tree for p in (service, dto, ctrl)), '参照未解決 ' + name)
        client = tree[CLIENT].decode().partition('export async function '+op['client']+'(')[2].split('\n}')[0]
        check('apiClient.get<'+name+'[]>' in client and route.replace('{', '$'+'{') in client,
              'クライアントとの不一致 ' + name)
        uses = re.compile(rb'\b'+op['client'].encode()+rb'\b')
        count = sum(len(uses.findall(blob)) for path, blob in tree.items()
                    if path.startswith('apps/frontend-v3/src/') and path.endswith(('.ts','.tsx','.js','.jsx')))
        check(count == 1, 'Web の利用箇所を再評価 ' + name)
        mapping = '@GetMapping' + ('("'+suffix+'")' if suffix else '')
        signature = 'List<'+name+'Dto> '
        variable = name[0].lower()+name[1:]+'Service'
        call = op['method']+'('+arg+');'
        fragment = (mapping+' public '+signature+op['action']+'(@PathVariable String '+arg+
                    ') { return '+variable+'.'+call+' }')
        code = ' '.join(tree[ctrl].decode().split())
        check('@RequestMapping("'+base+'")' in code and fragment in code, 'GET 委譲の差異 ' + name)
        check(signature+op['method']+'(String '+arg+')' in tree[service].decode(),
              'Service の契約差異 ' + name)
        check(' '+op['field']+';' in tree[dto].decode(), 'DTO 項目未解決 ' + name)
    check(set(owners) == {op['owner'] for op in operations.values()}, '操作なしの所有者')
    return owners, operations


def collisions(paths, targets):
    def key(path):
        return normalize('NFC', path).casefold()
    used = {key(p) for p in paths}
    planned = set()
    for path in targets:
        candidate = key(path)
        prefixes = {str(p) for p in PurePosixPath(candidate).parents}
        for group, reason in ((used, '既存パス'), (planned, '出力重複')):
            if (candidate in group or group & prefixes or
                    any(p.startswith(candidate+'/') for p in group)):
                return reason + ' · ' + path
        planned.add(candidate)
    return ''


def plan(scenario, operations, paths):
    ids, parts = scenario['ids'], scenario['parts']
    check(ids and len(ids) == len(set(ids)) and set(ids) <= operations.keys(), '操作選択の不整合')
    check(parts and len(parts) == len(set(parts)) and set(parts) <= {'test','api'}, '部品の不整合')
    check(scenario['mode'] in ('fixed','simulation'), '比較条件が不正')
    owners = list(dict.fromkeys(operations[i]['owner'] for i in ids))
    existing = set(paths)
    candidates = []
    for name in owners:
        controller = WEB+name+'Controller.java'
        if scenario['mode'] == 'simulation':
            existing.remove(controller)
        if 'api' in parts:
            candidates.append(controller)
        elif controller not in existing:
            return [], 'Controller 未解決'
        if 'test' in parts:
            candidates.append(TEST+name+'ControllerListTest.java')
    if scenario['access'] != ('fixture' if 'api' in parts else 'isolated'):
        return [], '権限未決'
    reason = collisions(existing, candidates)
    return ([] if reason else candidates), reason


def period_lookup(tree):
    ctrl = tree[WEB+'OrganizationSettingsController.java'].decode()
    svc = tree[DOMAIN+'service/CompanySettingsService.java'].decode()
    method = ctrl.partition('@GetMapping("/period")')[2].partition('\n    }')[0]
    check('@RequestParam String periodCode' in method
          and 'organizationSettingsService.findByOrganizationIdAndPeriodCode(organizationId, periodCode)' in method
          and 'ResponseEntity.notFound().build()' in method
          and 'Optional<CompanySettingsDto> findByOrganizationIdAndPeriodCode(String organizationId, String periodCode)' in svc
          and '/company/period' not in ctrl
          and 'companySettingsService.findByOrganizationIdAndPeriodCode' not in ctrl,
          '期間別の単件照会を再評価')


def view(data, rev, git, tree, root, citations, rules):
    check(data['revision'] == rev, '新規追加案の対象版')
    owners, operations = contracts(data, tree)
    period_lookup(tree)
    lookup = data['lookup']

    def link(path, commit=rev):
        if commit == rev:
            check(path in tree, '根拠パスの不一致 ' + path)
            citations.setdefault(path, {})['proposal'] = '新規追加案'
        return (f'<a href="{h(root)}/blob/{commit}/{quote(path)}" title="{h(path)}">'
                f'{h(PurePosixPath(path).name)}</a>')

    cards = []
    for case in data['history']:
        changes(git, case, rev)
        sha = case['sha']
        groups = ''.join('<div><b>'+label+'</b> '+' '.join(link(p, sha) for p in case[k])+'</div>'
                         for k, label in (('A','追加'), ('M','更新')) if k in case)
        cards.append(f'<article><a href="{h(root)}/commit/{sha}">{sha[:8]}</a>'
                     f'<h4>{h(case["title"])}</h4><p>{h(case["note"])}</p>{groups}</article>')
    flow = []
    for owner, row in owners.items():
        body = []
        for op in operations.values():
            if op['owner'] != owner:
                continue
            svc, dto = dependencies(op)
            body.append(f'<div><span>{h(op["label"])}</span> <code>GET {h(op["suffix"] or "（直下）")}</code>'
                        f'<div>{link(svc)}<br><code>{op["method"]}({op["argument"]})</code></div>'
                        f'<div>{link(dto)}<br>照合項目　<code>{op["field"]}</code></div></div>')
        flow.append('<article><div class="owner">'+link(WEB+owner+'Controller.java')+'<code>'+h(row['base'])+
                    '</code></div>'+''.join(body)+'</article>')
    choices, panels = [], []
    for i, scenario in enumerate(data['scenarios']):
        paths, reason = plan(scenario, operations, tree)
        check(len(paths) == scenario['expected'] and
              reason.split(' · ')[0] == scenario.get('reason',''), '計画と期待値の不一致')
        title = h(scenario['title'])
        choices.append(f'<label for="plan{i}">{title}</label>')
        files = ''.join('<code>'+h(p)+'</code>' for p in paths)
        if reason:
            files = '<strong>停止　'+h(reason)+'</strong>'
        selected = ' ＋ '.join(h(operations[k]['label']) for k in scenario['ids'])
        panels.append(f'<article class="scene{i}"><h4>{title}</h4><b>{selected}　→　{len(paths)} ファイル</b>'
                      f'<p>{h(scenario["note"])}</p>{files}</article>')
    check(len(choices) == 4, '比較条件の件数')
    radios = ''.join(f'<input type="radio" name="output-plan" id="plan{i}"'+
                     (' checked' if not i else '')+'>' for i in range(4))
    rows = []
    for part, rank, basis, scope, *refs in data['comparison']:
        check(refs and set(refs) <= rules, '参照規約が不正')
        links = ' '.join(f'<a href="#{r}">{r}</a>' for r in refs)
        rows.append(f'<div><div><b>{h(part)}</b><span>{h(rank)}</span></div>'
                    f'<p>{h(basis)}</p><p>{h(scope)}　{links}</p></div>')
    common = '　'.join(link(p) for p in data['common'])
    check('baseURL: \'/mapi\'' in tree['apps/frontend-v3/src/lib/api/client.ts'].decode(),
          'Web の接頭辞を再評価')
    return f"""
<div id="proposal">
<div class="heading"><h2>新規機能の追加案</h2><span class="eyebrow">工程 4　·　試作時の仮説</span></div>
<div class="goal"><h3>{h(data['headline'])}</h3><p>{h(data['lead'])}</p></div>
<h3>3つの追加履歴と既存コードの変更</h3>
<div class="changes">{''.join(cards)}</div>
<h3>組織管理の3操作　<span>2つの入口から3種類の DTO へ</span></h3>
<div class="wiring">{''.join(flow)}</div>
<p class="note">{h(data['commonNote'])}<br>{link(CLIENT)}　{common}</p>
<h3>台帳から選んだ操作と出力先　<span>計画のみ</span></h3>
<div class="scenario" role="group" aria-label="出力条件">{radios}<div class="picks">{''.join(choices)}</div>{''.join(panels)}</div>
<div class="ranking"><div><b>部品と優先順</b><b>反復と既存手段</b><b>適用条件と試験</b></div>{''.join(rows)}</div>
<div class="goal"><h3>試作前に定めた判定条件</h3><p>{h(data['trial'])}</p><p>{h(data['decision'])}</p></div>
<div class="period">
<h3>{h(lookup['title'])}　<span>要件未確定</span></h3>
<p>{h(lookup['observation'])}</p>
<p>{h(lookup['proposal'])}</p>
<p>{h(lookup['cases'])}</p>
<p class="note">{link(WEB+'OrganizationSettingsController.java')}　{link(DOMAIN+'service/CompanySettingsService.java')}　<a href="#B01">B01</a></p>
</div>
</div>"""
