"""Target architecture and fixed evidence for mirel features."""
import hashlib
import json
from html import escape as h


def fingerprint(pm):
    case = pm/'tests/mirel/feature-visibility'
    files = [case/name for name in ('trial.py','verify.sh','selection.json','expected.json','VisibilityTest.java')]
    files += [case.parent/'organization/checks/Render.java',case.parent/'organization/classpath.gradle']
    files.append(case/'fixtures/FeatureVisibilityService.java')
    files.extend(p for p in (pm/'stencils/mirel/java-application/feature-view').rglob('*') if p.is_file())
    files.append(pm/'tests/mirel/verify-case.sh')
    digest = hashlib.sha256()
    for path in sorted(files):
        digest.update(path.relative_to(pm).as_posix().encode()+b'\0')
        digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def classify(pm, tree):
    root = pm/'patterns/target-architecture'
    areas = json.loads((root/'areas.json').read_text())
    groups = json.loads((root/'paths.json').read_text())
    prefix = 'backend/src/main/java/jp/vemi/'
    candidates = {p[len(prefix):] for p in tree if p.startswith(prefix) and p.endswith('.java')}
    scope = {p for p in candidates if p.startswith(('framework/','mirel/'))
             and (not p.startswith('mirel/apps/') or p.startswith('mirel/apps/auth/'))}
    assignments = [p for paths in groups.values() for p in paths]
    if (set(assignments) != scope or len(assignments) != len(scope)
            or set(groups) != {row['id'] for row in areas} or len(groups) != len(areas)):
        raise ValueError('目標配置の対象に未分類、重複、余分なファイルがあります')
    return areas, groups, len(scope), sum(p.startswith('mirel/foundation/') for p in scope)


def view(pm, revision, tree):
    case = pm/'tests/mirel/feature-visibility'
    data = json.loads((case/'evidence.json').read_text())
    if (data['revision'] != revision or data['snapshot'] != fingerprint(pm)
            or data['results'] != 'JUnit 5/5 passed' or data['passes'] != 2 or data['rejected'] != 7
            or len(data['hashes']) != 2 or data['files'] != json.loads((case/'expected.json').read_text())):
        raise ValueError('機能フラグの入力・実測を再照合してください')
    code = []
    for path, digest in zip(data['files'], data['hashes']):
        name = path.split('/')[-1]
        source = data['samples'][name]
        if hashlib.sha256(source.encode()).hexdigest() != digest:
            raise ValueError('生成内容の不一致 ' + name)
        code.append(f'<details><summary>{h(name)}</summary><pre><code>{h(source)}</code></pre></details>')
    areas, groups, total, inside = classify(pm, tree)
    rows = []
    for area in areas:
        paths = groups[area['id']]
        files = ''.join(f'<li><code>{h(p)}</code></li>' for p in paths)
        rows.append(f"""<details><summary><span><b>{h(area['label'])}</b><small>{len(paths)} 件　{h(area['state'])}</small></span>
<code>{h(area['target'])}</code><span>{h(area['rule'])}</span></summary><ul>{files}</ul></details>""")
    return f"""
<section id="architecture">
<div class="heading"><h2>共通基盤の目標配置</h2><span class="eyebrow">15領域のうち2領域を試作</span></div>
<div class="target-banner"><h3>共通の判断は基盤に集め、アプリには利用側のコードを生成する</h3>
<p>現行の管理者 API 配下にある処理も、複数の入口が使うものは業務領域の Service に置く。旧パッケージの参照は移行まで基盤内の1か所に限定する。</p></div>
<div class="target-path">
<div><small>Java アプリ　·　java-application</small><b>コード生成 ／ ステンシル編集</b><code>apps.mste.application.feature</code></div>
<div><small>共通基盤案　·　試験用の手書き実装</small><b>FeatureVisibilityService</b><code>foundation.featureflag.service</code></div>
<div><small>現行の参照先　·　移行前</small><b>FeatureFlagService</b><code>foundation.web.api.admin.service</code></div>
</div>
<p class="note">移行案　基盤担当が FeatureFlagService の照会責務を foundation.featureflag.service に集約。管理者用・利用者用の各入口で移行前後の結果を照合してから、旧参照を外す。<a href="#visibility">生成結果と試験へ →</a></p>
<h3>共通基盤の候補　{total} ファイル・{len(areas)} 領域</h3>
<p>調査版 {revision[:8]} の foundation 内 {inside} 件と、外側の {total-inside} 件。範囲は mirel 直下と配下の共通処理、framework、apps/auth。</p>
<div class="destinations"><div><b>責務と段階</b><b>目標　foundation 配下</b><b>新規生成時の判断</b></div>{''.join(rows)}</div>
</section>
<section id="visibility">
<div class="heading"><h2>ProMarker の機能フラグ連携</h2><span class="eyebrow">隔離試作　·　未導入</span></div>
<div class="trial-head"><div><h3>生成する2クラスに共通サービスを注入</h3>
<p>ProMarker の4つの機能キーを初期データと照合し、Java から表示可否を返す。FeatureVisibilityService は試験用に用意した基盤案で、製品への導入は未決。</p></div>
<div><b>5 / 5</b><span>JUnit　うち1件は H2</span></div></div>
<div class="trial-checks">
<article><b>基盤で固定</b><p>ExecutionContext から利用者・テナントを取得。どちらかが欠ければ候補は空。FeatureFlagService でアプリ別に取得。取得エラーは呼び出し元に伝える。</p></article>
<article><b>アプリで選択</b><p>GenerationFeatures は基本生成と複数ファイル生成。EditorFeatures は編集とアップロード。</p></article>
<article><b>未決の仕様</b><p>公開前に機能担当が未ログイン・テナント未選択時の扱いを決める。</p></article>
</div>
<div class="trial-code"><h3>生成した2ファイル</h3>{''.join(code)}</div>
<p class="test-proof">同じ入力で2回生成し、全ファイルが一致。不正な入力と出力衝突の7条件を拒否。H2 では既存の Service と Repository を通し、既定表示・利用者指定・テナント指定・削除済み・別アプリの結果を照合した。</p>
<p class="note"><a href="#architecture">目標配置に戻る ↑</a></p>
</section>"""
