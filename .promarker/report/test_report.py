"""Regression checks for the editorial contract of Inventory & Rules."""
import json
import re
import file_inventory as ledger
import comparisons
from pathlib import Path
import unittest

import build
import additions


class ReportTest(unittest.TestCase):
    def setUp(self):
        self.data = json.loads((Path(__file__).parent / 'mirel.json').read_text(encoding='utf-8'))
        self.paths = list(self.data['sources'].values())
        self.paths.extend(path + 'example' for a in self.data['areas'] for path in a['paths'])

    def reject(self, pattern):
        with self.assertRaisesRegex(ValueError, pattern):
            build.validate(self.data, self.paths)

    def test_checked_in_snapshot(self):
        expected = (build.HERE.parent / 'inventory-rules.html').read_bytes()
        self.assertEqual(build.build(self.data).encode(), expected)

    def test_full_inventory(self):
        root = build.HERE.parent
        doc = json.loads((root/'inventory-files.json').read_text(encoding='utf-8'))
        html = (root/'inventory-rules.html').read_text(encoding='utf-8')
        embedded = re.search(r'id="ledger">(.*?)</script>', html).group(1)
        self.assertEqual(doc,json.loads(embedded))
        self.assertEqual(doc['revision'],self.data['revision'])
        rows = doc['files']
        paths = build.git('ls-tree','--name-only','-rz',doc['revision']).decode().split('\0')[:-1]
        self.assertEqual(paths,[r['path'] for r in rows])
        self.assertEqual(len(rows),1198)
        self.assertEqual(sum(r['bytes'] for r in rows),5420492)
        self.assertEqual(sum(r['lines'] is None for r in rows),6)
        self.assertEqual(sum(r['path'].endswith('.java') for r in rows),645)
        self.assertEqual(sum(r['path'].startswith('backend/test/java/') for r in rows),4)
        self.assertEqual(sum(r['analysis']=='未判定' for r in rows),0)
        self.assertEqual(len(set(r['oid'] for r in rows)),1197)
        ids = set(re.findall(r' id="([^"]+)"',html))
        index = {r['path']:r for r in rows}
        for r in rows:
            self.assertTrue(set(r['references']) <= ids)
            for q in r['imports']:
                self.assertIn(r['path'],index[q]['importedBy'])
            for q in r['importedBy']:
                self.assertIn(r['path'],index[q]['imports'])
        self.assertTrue(any('日本語' in p for p in paths))
        self.assertEqual(index['.nvmrc']['oid'],index['.node-version']['oid'])

    def test_inventory_rejects_partial_or_corrupt_rows(self):
        entries = {'a':{'mode':'100644','oid':'b'*40,'bytes':2}}
        row = dict(path='a',role='文書',analysis='テキスト解析',group='資料',
                   area='資料',observations=['1 行'],**entries['a'])
        ledger.audit([row], entries)
        for rows in [[],[row,row],[row,dict(row,path='extra')],[dict(row,path='x')],
                     [dict(row,oid='a'*40)],[dict(row,bytes=20)],[dict(row,mode='100755')],
                     [dict(row,observations=[])]]:
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                ledger.audit(rows,entries)

    def test_unknown_is_retained(self):
        self.assertEqual(ledger.inspect('unknown.bin',b'\xff')[0],'未判定')
        self.assertEqual(ledger.inspect('empty',b'')[0],'未判定')

    def test_html_safe_manifest(self):
        doc = {'path':'日本語/<script>&</script>.ts'}
        payload = ledger.embedded(doc)
        self.assertNotIn('<',payload)
        self.assertEqual(json.loads(payload),doc)

    def test_inventory_before_rules(self):
        data = {k:self.data[k] for k in ['areas','url','revision','inventoryGroups']}
        entries, blobs = build.scan(data)
        doc = ledger.manifest(data,entries,blobs,{})
        self.assertEqual(len(doc['files']),len(entries))
        self.assertFalse(any(r['references'] for r in doc['files']))

    def test_comparison_membership(self):
        rows = json.loads((build.HERE.parent/'inventory-files.json').read_text(encoding='utf-8'))['files']
        self.assertEqual(sum(bool(r['comparisons']) for r in rows),1013)
        self.assertEqual(sum(bool(r['references']) for r in rows),114)
        for q in self.data['comparisons']:
            observed = [r['comparisons'][q['id']] for r in rows if q['id'] in r['comparisons']]
            self.assertEqual(len(observed),sum(q['expected'].values()))
            self.assertEqual({k:observed.count(k) for k in q['expected']},q['expected'])
        self.assertEqual({r['path'].split('/')[-1] for r in rows if r['comparisons'].get('Q01')=='@Controller'},
                         {'IndexController.java','HomeController.java'})

    def test_compare_threshold_and_reclassification(self):
        q = self.data['comparisons'][0]
        p = 'backend/src/main/java/test/application/controller/ExampleController.java'
        rows = [dict(path=p,lines=1,imports=[])]
        def classify(content):
            return comparisons.compare([q], rows, {p:content}, self.data['rules'], measure=True)[0][1]
        self.assertEqual(classify(b'@RestController')[q['cases'][0]['label']],1)
        self.assertEqual(classify(b'@Controller')['@Controller'],1)
        self.assertEqual(classify(b'@RestControllerAdvice')[q['otherwise']],1)
        with self.assertRaisesRegex(ValueError,'再評価'):
            comparisons.compare([q],rows,{p:b'@Controller'},self.data['rules'])
        with self.assertRaisesRegex(ValueError,'母集団'):
            comparisons.compare([q],rows,{},self.data['rules'])

    def test_next_revision_changes_the_dependency_rule(self):
        change = self.data['followUp']
        self.assertEqual(change['counts']['Q03']['アプリを import'],2)
        self.assertEqual(change['rule'],'D01')
        entries, _ = build.scan(self.data)
        self.assertIn('StructuredWeb.java',build.follow_up(self.data,entries))
        change['counts'] = {}
        with self.assertRaisesRegex(ValueError,'後続版'):
            build.follow_up(self.data,entries)

    def test_unlinked_comparison(self):
        q = self.data['comparisons'][0]
        q['related'] = ['Z99']
        with self.assertRaisesRegex(ValueError,'比較と規約'):
            comparisons.compare([q],[],{},self.data['rules'])

    def test_review_revision(self):
        self.data['review']['revision'] = 'a'*40
        self.reject('版・日付')

    def test_review_date(self):
        self.data['review']['date'] = '2000-01-01'
        self.reject('版・日付')

    def test_review_duplicate_and_missing(self):
        rows = self.data['review']['rows']
        rows[0] = rows[1]
        self.reject('規約ID')

    def test_review_incomplete_operation(self):
        self.data['review']['rows'][0]['decisions'].pop()
        self.reject('操作別')

    def test_review_unknown_decision(self):
        self.data['review']['rows'][1]['decisions'][0] = '承認済み'
        self.reject('操作別')

    def test_review_requires_trigger(self):
        self.data['review']['rows'][0]['when'] = ' '
        self.reject('when')

    def test_review_requires_evidence_for_each_operation(self):
        self.data['review']['evidence'].pop(0)
        self.reject('検証根拠')

    def patterns(self):
        return json.loads((build.HERE.parent/'patterns/read-contract/operations.json').read_text(encoding='utf-8'))

    def test_pattern_without_registered_operation(self):
        registry = self.patterns()
        registry['operations'].pop()
        with self.assertRaisesRegex(ValueError,'操作台帳'):
            build.pattern_view(self.data,registry,lambda _:'')

    def test_pattern_duplicate_column(self):
        registry = self.patterns()
        registry['columns'][-1]['target'] = registry['columns'][-2]['target']
        with self.assertRaisesRegex(ValueError,'対応項目'):
            build.pattern_view(self.data,registry,lambda _:'')

    def test_unresolved_pattern(self):
        registry = self.patterns()
        registry['columns'][0]['operation'] = 'unknown'
        with self.assertRaisesRegex(ValueError,'未登録'):
            build.pattern_view(self.data,registry,lambda _:'')

    def test_pattern_excludes_unresolved_decisions(self):
        self.data['pattern']['related'].append('P01')
        with self.assertRaisesRegex(ValueError,'共通適用'):
            build.pattern_view(self.data,self.patterns(),lambda _:'')

    def test_unsupported_decision(self):
        self.data['rules'][0]['check'] = '影響範囲を確認する。'
        self.reject('判定条件')

    def test_assumptions_separate_from_evidence(self):
        rule = self.data['rules'][0]
        rule['proposal'] = rule['fact']
        self.reject(rule['id'])

    def test_missing_scope(self):
        self.data['investigation']['outside'] = ''
        self.reject('outside')

    def test_missing_handoff(self):
        for choice in self.data['next']:
            choice['related'] = [key for key in choice['related'] if key != 'B02']
        self.reject('規約と次工程')

    def test_missing_decision_criterion(self):
        self.data['next'][0]['gate'] = ''
        self.reject('gate')

    def test_missing_revisit_condition(self):
        self.data['findings'][0]['trigger'] = ''
        self.reject('trigger')

    def test_diagram_requires_evidence(self):
        self.data['diagram'][0]['columns'][0][0]['source'] = 'missing'
        self.reject('missing')

    def test_unlinked_system_entry(self):
        self.data['system']['channels'][0]['focus'] = 'absent'
        self.reject('基盤へのリンク切れ')

    def test_platform_requires_boundary(self):
        self.data['platform']['features'][0]['boundary'] = ''
        self.reject('boundary')

    def test_platform_rule_reference(self):
        self.data['platform']['features'][0]['related'] = ['X00']
        self.reject('基盤と規約')

    def test_missing_subpackage(self):
        self.data['platform']['groups'][0]['paths'].pop()
        with self.assertRaisesRegex(ValueError, '集計漏れ'):
            build.build(self.data)

    def test_generic_explainer(self):
        self.data['summary'] = '各項目を開くと、内容を比較できます。'
        self.reject('説明')

    def test_unassigned_responsibility(self):
        self.data['note']['owner'] = ''
        self.reject('owner')

    def test_promise_instead_of_request(self):
        self.data['note']['request'] = '別途判断します。'
        self.reject('依頼')


class AdditionTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = (build.HERE.parent/'patterns/feature-addition/proposal.json').read_text(encoding='utf-8')
        _, cls.tree = build.scan(json.loads(cls.source))

    def setUp(self):
        self.data = json.loads(self.source)
        self.scenes = self.data['scenarios']
        self.ops = additions.indexed(self.data['operations'])

    def test_two_owners_for_three_operations(self):
        files, reason = additions.plan(self.scenes[0], self.ops, self.tree)
        self.assertEqual(reason, '')
        self.assertEqual(files, [additions.TEST+name+'ControllerListTest.java'
                                 for name in ('OrganizationSettings','UserOrganization')])

    def test_simulated_creation_cannot_replace_real_controller(self):
        files, reason = additions.plan(self.scenes[1], self.ops, self.tree)
        self.assertEqual(files, [additions.WEB+'OrganizationSettingsController.java',
                                 additions.TEST+'OrganizationSettingsControllerListTest.java'])
        self.assertFalse(reason)
        self.assertIn(files[0], self.tree)
        self.assertEqual(additions.plan(self.scenes[2], self.ops, self.tree),
                         ([], '既存パス · '+files[0]))
        self.assertEqual(additions.plan(self.scenes[3], self.ops, self.tree), ([], '権限未決'))

    def test_partial_plan_is_never_returned(self):
        existing = set(self.tree) | {additions.TEST+'userorganizationcontrollerlisttest.java'}
        files, reason = additions.plan(self.scenes[0], self.ops, existing)
        self.assertFalse(files)
        self.assertIn('既存パス', reason)
        self.assertIn('出力重複', additions.collisions([], ['Café', 'CAFE\u0301']))
        self.assertIn('既存パス', additions.collisions(['p/q'], ['P']))
        self.assertIn('既存パス', additions.collisions(['p'], ['P/q']))

    def test_missing_and_duplicate_keys(self):
        for ids in ([], ['unknown'], ['company.list']*2):
            with self.assertRaisesRegex(ValueError, '操作選択'):
                additions.plan(dict(self.scenes[0], ids=ids), self.ops, self.tree)
        self.data['operations'].append(self.data['operations'][0])
        with self.assertRaisesRegex(ValueError, '重複'):
            additions.contracts(self.data, self.tree)

    def test_missing_owner_service_and_changed_contract(self):
        for field, value, error in [('owner', 'Other', '所有者'), ('type', 'Gone', '参照未解決'),
                                    ('method', 'findAll', '委譲'), ('field', 'absent', 'DTO 項目'),
                                    ('client', 'getUserOrganizations', 'クライアント')]:
            data = json.loads(self.source)
            data['operations'][0][field] = value
            with self.assertRaisesRegex(ValueError, error):
                additions.contracts(data, self.tree)
        self.data['owners'][0]['id'] = '../Other'
        with self.assertRaisesRegex(ValueError, 'ID 不正'):
            additions.contracts(self.data, self.tree)

    def test_history_classification(self):
        case = self.data['history'][0]
        case['M'] = [case['A'][0]]
        with self.assertRaisesRegex(ValueError, '追加・更新区分'):
            additions.changes(build.git, case, self.data['revision'])
        case['base'] = case['sha']
        with self.assertRaisesRegex(ValueError, '比較元'):
            additions.changes(build.git, case, self.data['revision'])

    def test_period_proposal_retired_if_implemented(self):
        tree = dict(self.tree)
        tree[additions.WEB+'OrganizationSettingsController.java'] += b'@GetMapping("/company/period")'
        with self.assertRaisesRegex(ValueError, '単件照会を再評価'):
            additions.period_lookup(tree)

    def test_named_client_usage_requires_review(self):
        tree = dict(self.tree)
        tree['apps/frontend-v3/src/NewPage.tsx'] = b'getCompanySettings(id)'
        with self.assertRaisesRegex(ValueError, 'Web の利用箇所'):
            additions.contracts(self.data, tree)


class FoundationTrialTest(unittest.TestCase):
    def test_category_and_identifiers_match(self):
        root = build.HERE.parent/'stencils/mirel/java-foundation'
        for kind in ('controller','http-test','service','repository','dto'):
            stem = 'organization-'+kind
            settings = (root/stem/'261219A/stencil-settings.yml').read_text()
            self.assertIn('    id: /mirel/java-foundation/'+stem+'\n',settings)
            self.assertIn('    categoryId: /mirel/java-foundation\n',settings)
            self.assertIn('    serial: 261219A\n',settings)

    def test_domain_evidence_rejects_edited_sample(self):
        data = json.loads((build.HERE.parent/'tests/mirel/organization/evidence.json').read_text())
        self.assertIn('13 / 13',build.trial_report.domain_view(data))
        data['domain']['samples']['CompanySettingsReadService.java'] += 'x'
        with self.assertRaisesRegex(ValueError, '生成内容'):
            build.trial_report.domain_view(data)


class TargetArchitectureTest(unittest.TestCase):
    def test_coverage_and_removed_source(self):
        pm = build.HERE.parent
        data = json.loads((build.HERE/'mirel.json').read_text())
        _, tree = build.scan(data)
        areas, groups, total, inside = build.architecture.classify(pm,tree)
        self.assertEqual((len(areas),total,inside),(15,283,204))
        self.assertEqual(len(groups['featureflag']),9)
        tree.pop('backend/src/main/java/jp/vemi/mirel/foundation/context/ExecutionContext.java')
        with self.assertRaisesRegex(ValueError, '目標配置'):
            build.architecture.classify(pm,tree)

    def test_consumer_uses_shared_service(self):
        root = build.HERE.parent/'tests/mirel/feature-visibility'
        data = json.loads((root/'evidence.json').read_text())
        self.assertEqual(set(data['samples']), {'GenerationFeatures.java', 'EditorFeatures.java'})
        self.assertFalse((build.HERE.parent/'stencils/mirel/java-foundation/feature-visibility').exists())
        fixture = (root/'fixtures/FeatureVisibilityService.java').read_text()
        self.assertIn('getAvailableFeaturesForApplication(applicationId, userId, tenantId)', fixture)
        for code in data['samples'].values():
            self.assertIn('FeatureVisibilityService visibility', code)
            self.assertEqual(code.count('visibility.visibleKeys(APPLICATION_ID)'), 1)
            self.assertNotIn('web.api.admin', code)
            self.assertNotIn('getCurrentUserId', code)

    def test_settings_start_with_purpose(self):
        root = build.HERE.parent/'stencils'
        for settings in root.rglob('stencil-settings.yml'):
            with self.subTest(path=settings):
                first = settings.read_text().splitlines()[0]
                self.assertTrue(first.startswith('# ') and first[2:].strip())

    def test_template_review_notes(self):
        pm = build.HERE.parent
        index = (pm/'README.md').read_text()
        for template in (pm/'stencils').rglob('*.ftl'):
            with self.subTest(path=template):
                note, end, _ = template.read_text().partition('-->')
                self.assertTrue(note.startswith('<#--') and end and note[4:].strip())
                self.assertIn(template.relative_to(pm).as_posix(), index)


class MaintenanceTest(unittest.TestCase):
    def test_gate_is_an_explicit_stop(self):
        pm = build.HERE.parent
        doc = (pm/'inventory-rules.html').read_text()
        self.assertIn('保留　開発完了待ち',doc)
        self.assertIn('href="#gate">改修判定',doc)
        self.assertIn('効果は未測定',doc)
        with self.assertRaisesRegex(ValueError,'対象版'):
            build.maintenance.view(pm,'0'*40)

    def test_which_operations_are_not_preserved(self):
        data = json.loads((build.HERE.parent/'review/maintenance/evidence.json').read_text())
        self.assertEqual(set(data['lost']), {'GET /period','POST /company','POST /',
                                              'PUT /company/{settingsId}','PUT /{settingsId}'})
        self.assertEqual(set(data['shared']),{'GET /','GET /company'})


if __name__ == '__main__':
    unittest.main()
