"""Keep the recorded, isolated run tied to its exact inputs."""
import hashlib
from html import escape as h
import json


def fingerprint(pm):
    trial = pm/'tests/mirel/organization'
    files = [trial/'domain.py', trial/'trial.py', trial/'classpath.gradle', trial/'verify.sh',
             pm/'patterns/feature-addition/proposal.json', pm/'report/additions.py']
    for root in [trial/'checks', trial/'inputs', trial/'expected',
                 *(pm/'stencils/mirel/java-foundation').glob('organization-*'), trial/'integration']:
        files.extend(path for path in root.rglob('*') if path.is_file())
    files.append(pm/'tests/mirel/verify-case.sh')
    digest = hashlib.sha256()
    for path in sorted(files):
        digest.update(path.relative_to(pm).as_posix().encode() + b'\0')
        digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def view(pm, revision):
    trial = pm/'tests/mirel/organization'
    data = json.loads((trial/'evidence.json').read_text())
    if data['snapshot'] != fingerprint(pm) or data['revision'] != revision:
        raise ValueError('工程5の入力変更あり。隔離試験を再実行して実測を更新してください')
    tests = dict(drivers=9, existing=6, pair=4, period=3, combined=9, service=2, chain=13)
    expected = {name:f'JUnit {n}/{n} passed' for name,n in tests.items()}
    expected.update(wrongId='JUnit 2/4 passed', wrongValue='JUnit 3/4 passed')
    if (data['results'] != expected or len(data['outputs']) != 10 or data['rejected'] != 7
            or data['passes'] != 2 or list(data['runs']) != list(tests)[1:5]):
        raise ValueError('工程5の実測値と判定が一致しません')
    paths = [p for group in data['runs'].values() for p in group]
    if len(paths) != 10:
        raise ValueError('生成件数の不一致')
    code = []
    for path, digest in zip(paths[-4:], data['outputs'][-4:]):
        name = path.split('/')[-1]
        source = data['samples'][name]
        if hashlib.sha256(source.encode()).hexdigest() != digest:
            raise ValueError('生成内容の不一致 ' + name)
        code.append(f'<details><summary>{h(name)}</summary><pre><code>{h(source)}</code></pre></details>')
    rows = []
    for key, label, inputs in [
            ('existing','既存に試験だけ追加','会社・組織・所属の一覧'),
            ('pair','一覧を新設','会社・組織の一覧'),
            ('period','単件を新設','会社設定の期間指定'),
            ('combined','一覧と単件を併用','一覧3操作 ＋ 期間指定')]:
        api = sum('/main/' in p for p in data['runs'][key])
        spec = len(data['runs'][key]) - api
        rows.append(f'<div><span><b>{label}</b><small>{inputs}</small></span>'
                    f'<span>{api or "—"}</span><span>{spec}</span><strong>{tests[key]} / {tests[key]}</strong></div>')
    return f"""
<div id="trial">
<div class="heading"><h2>組織管理の Controller と HTTP 試験</h2><span class="eyebrow">工程 5　·　隔離検証済み</span></div>
<div class="trial-head"><div><h3>同じ判定を保ち、型ごとの配線を生成</h3>
<p>手書きの基準試験は既存の一覧6例と期間指定3例が成功。期待値と HTTP の判定を ReadContract に集め、Controller と試験の2部品を独立させた。試験側で生成するのはモックの準備、引数の組み立て、Service と DTO の型指定。</p></div>
<div><b>22 / 22</b><span>生成後の HTTP 試験</span></div></div>
<div class="trial-grid"><div><b>組み合わせ</b><b>Controller</b><b>試験クラス</b><b>成功 / 実行</b></div>{''.join(rows)}</div>
<p class="note">4構成の延べ件数。既存の Service と DTO、共通の試験コードは出力数に含めていない。全10ファイルを2回生成し、内容がバイト単位で一致した。</p>
<div class="trial-checks">
<article><b>期待値を変えずに欠陥を再現</b><p>Service に渡す ID を変更すると空・2件の両方が失敗。2件目の通貨だけを USD から JPY に変えると2件の試験だけが失敗した。</p></article>
<article><b>単件と一覧を区別</b><p>会社設定の期間指定で、期間なしは 400、該当なしは 404、該当ありは 200。空の一覧は 200 と空配列。単件は隔離先だけの仮仕様。</p></article>
<article><b>7条件で計画を停止</b><p>選択なし、未登録 ID、重複、権限未決、既存パス、大小文字違い、未実装の単件への試験追加を拒否した。</p></article>
</div>
<div class="trial-code"><h3>混在構成の生成コード</h3>{''.join(code)}</div>
<p class="test-proof">既存システムで先に使える候補は試験部品。既存の Controller には更新系もあるため、試作版で置き換えると機能が失われる。新規でファイルを所有できる場合に限り Controller を組み合わせる。</p>
<p class="note">版 {revision[:8]} ／ 261219A　製品の TemplateEngineProcessor を直接実行。JSON で選んだ操作を文字列として渡し、MockMvc で検証した。管理サーバー、Excel・MCP、認可、画面との結合、実リポジトリへの適用は未検証。</p>
</div>{domain_view(data)}"""


def domain_view(data):
    domain = data['domain']
    files = domain['files']
    if (list(files) != ['dto','repository','service','chain']
            or [len(items) for items in files.values()] != [1,1,1,8]
            or domain['rejected'] != 5):
        raise ValueError('設定照会の検証条件に差異があります')
    contents = domain['samples']
    if set(contents) != {'CompanySettingsRead'+name+'.java' for name in ['Service','Repository','Dto']}:
        raise ValueError('設定照会の生成コード不足')
    rendered = []
    for path, digest in files['chain'].items():
        name = path.split('/')[-1]
        if name in contents:
            code = contents[name]
            if hashlib.sha256(code.encode()).hexdigest() != digest:
                raise ValueError('設定照会の生成内容に差異 ' + name)
            rendered.append(f'<details><summary>{h(name)}</summary><pre><code>{h(code)}</code></pre></details>')
    if len(rendered) != 3:
        raise ValueError('設定照会の生成先に差異があります')
    return f"""
<div id="domain">
<div class="heading"><h2>Java 共通基盤　組織管理の設定照会</h2><span class="eyebrow">工程 5　·　H2 隔離検証</span></div>
<p>organization は共通基盤で会社設定・組織設定・ユーザー所属を管理する領域。今回追加した3部品は会社設定と組織設定の読取に限定した。所属先を解決する処理と更新系は既存の実装に残す。</p>
<div class="scope-map">
<div><small>管理上の分類</small><code>mirel / java-foundation</code></div>
<div><small>HTTP の入口</small><code>foundation.web.api.organization</code></div>
<div><small>検索・変換・返却型</small><code>foundation.organization</code></div>
</div>
<h3>3操作を1つの Controller と2つの検索対象にまとめる</h3>
<div class="domain-path">
<div><b>設定照会 Controller</b><span>GET のみ</span></div>
<div><b>会社設定</b><span>組織 ID で一覧<br>組織 ID ＋ 期間で単件</span></div>
<div><b>組織設定</b><span>組織 ID で一覧</span></div>
<div><b>会社設定の3部品</b><span>Service 1 ／ Repository 1 ／ DTO 1</span></div>
<div><b>組織設定の3部品</b><span>Service 1 ／ Repository 1 ／ DTO 1</span></div>
</div>
<p class="note">Controller 1、読取用の3部品を各2、HTTP 試験1の計8ファイルを生成。Entity は既存の2クラスを参照する。</p>
<div class="trial-checks">
<article><b>Service</b><p>同じ対象の一覧と期間照会を1クラスにまとめる。単独生成でも既存の Repository と DTO を参照して2例が成功。</p></article>
<article><b>Repository</b><p>台帳から選んだ問い合わせだけを生成。会社設定は2種類、組織設定は1種類。保存と削除のメソッドは公開しない。</p></article>
<article><b>DTO</b><p>各7項目。通貨・会計年度、承認要否・拡張設定を分け、作成者、削除フラグ、バージョンを返却対象から外す。</p></article>
</div>
<h3>試験の結果</h3>
<p>5部品を組み合わせた構成は <b>13 / 13</b>。生成した HTTP 試験7例と、H2 を使う試験クラス6例が成功した。後者は実際に組織・期間を絞る5例と、Repository の公開メソッドを照合する1例。</p>
<p class="test-proof">同じ期間に異なる通貨を持つ2組織を登録。A の第2四半期は USD、B は EUR。A の照会で USD だけが返り、存在しない組織の一覧は空、該当しない期間は 404 となった。</p>
<div class="trial-code"><h3>会社設定の生成コード</h3>{''.join(rendered)}</div>
<p class="note">3部品それぞれの単独生成と併用で計11ファイル。再生成は全件一致。未許可列、重複列、未知の列、空の項目、ユーザー所属の流用は検査で停止。試作の URL は既存と重なるため、稼働環境への追加には経路の調整が必要。PostgreSQL、本番権限、テナント境界、論理削除の扱いは未検証。</p>
</div>"""
