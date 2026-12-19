"""Display the maintenance checkpoint separately from generator acceptance."""
from html import escape
import json


def view(pm, revision):
    root = pm/'review/maintenance'
    evidence = json.loads((root/'evidence.json').read_text())
    test = json.loads((root/'baseline.json').read_text())
    main = evidence['master'][:8]
    candidate = evidence['candidate'][:8]
    plans = evidence['plans']
    if (evidence['source'] != revision or main != '427b6572' or candidate != 'ea4036ac'
            or plans[main]['upgrade'] or not plans[candidate]['upgrade']
            or len(plans[candidate]['updateTests']) != 9
            or len(evidence['lost']) != 5 or len(evidence['shared']) != 2
            or evidence['added'] != ['GET /company/period']):
        raise ValueError('改修ゲートの対象版と試験の再評価が必要です')
    for plan in plans.values():
        if (plan['handwritten'] != {'OrganizationSettingsController.java':'conflict',
                                     'OrganizationSettingsControllerReadTest.java':'create'}
                or list(plan['newTest'].values()) != ['create']
                or list(plan['historical'].values()) != ['conflict']
                or set(plan['identical'].values()) != {'unchanged'}):
            raise ValueError('適用計画の判断が変わりました')
    if (test['current'] != '9/9' or test['generated'] != '4/7' or test['missing'] != 'ReadContract'
            or test['period'] != [dict(before=405,after=x) for x in (200,400,404)]):
        raise ValueError('変更前の期待差を見直してください')
    lost = ''.join(f'<code>{escape(item)}</code>' for item in evidence['lost'])
    return f"""
<section id="gate">
<div class="heading"><h2>既存改修の開始判定</h2><span class="gate-status">保留　開発完了待ち</span></div>
<div class="gate-next"><strong>ProMarker を含む開発が完了した後、別セッションで比較する。</strong>
<p>統合担当が採用版と CI 結果を確定し、機能担当が変更対象と残す挙動を合意する。後続担当は同じ仕様で通常の AI 開発と ProMarker 併用を比較する。</p>
<a href="#comparisonPlan">比較条件と引き継ぎ →</a></div>
<h3>手書きの Controller を丸ごと置き換えると、7経路中5経路が失われる</h3>
<p>組織設定の期間指定を例に、既存クラスと試作版の HTTP メソッド・パスを照合した。両版の適用ツールとも既存との競合で全件を停止した。</p>
<div class="gate-path"><span>共通のパス</span> <code>{escape(evidence['base'])}</code></div>
<div class="gate-loss"><b>既存のみにある5経路</b><div>{lost}</div></div>
<div class="gate-path"><b>試作のみ</b> <code>GET /company/period</code>　会社設定の期間指定は要件未確定</div>
<div class="gate-probes">
<article><b>手書き・来歴不明</b><strong>差分を個別に判断</strong><p>組織設定と過去の <a href="https://github.com/vemiorg/mirelplatform/pull/85">PR #85</a> の FeatureFlagService は共に競合。保護する経路を先に試験で固定する。</p></article>
<article><b>試験だけ新規作成</b><strong>依存と仕様の差あり</strong><p>作成計画は通過。単体では ReadContract が不足。補うと一覧4例は成功し、期間指定3例は未実装のため 405。既存の基準試験は9例成功。</p></article>
<article><b>生成履歴あり</b><strong>統合候補で検証済み</strong><p>更新・取消の合成試験は9例成功。旧 ZIP と適用記録が必要。前回出力と手修正の両方が変わったファイルは自動更新を止める。</p></article>
</div>
<p class="note">2026-12-19 時点　基点 {main} ／ <a href="https://github.com/vemiorg/mirelplatform/pull/440">PR #440</a> {candidate} は未マージ。合成 ZIP の計画を各4回、計8回検証。更新・取消は候補版のみ。</p>
<div id="comparisonPlan">
<h3>次の検証　改修にかかる人の負担は減るか</h3>
<p><b>効果は未測定。</b> 既存機能の変更1件を同じ開始版・モデル・受入試験で2通りに実施する。管理者の準備を含めた総作業時間、初回 CI、トークン、レビュー指摘、手戻り、無関係な差分を記録する。</p>
<p>既存挙動の破壊と無関係な差分は許容しない。品質を保ち、管理者を含む総作業時間が短縮した変更種別だけを採用候補にする。</p>
<div class="gate-links"><a href="review/maintenance/README.md">引き継ぎ・計測表</a><a href="https://nyask.vemi.jp/items/01a26e6e-776b-7914-8901-a0de94194378">本比較 MIREL#3484</a><a href="#domain">試作の範囲</a></div>
</div>
</section>"""
