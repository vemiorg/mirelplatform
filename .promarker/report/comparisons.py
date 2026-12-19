"""Reproducible comparisons across the pinned file manifest. Python 3.9+."""
from collections import Counter
from html import escape
import re


def compare(questions, rows, blobs, rules, *, measure=False):
    ids = {r['id'] for r in rules}
    if len({q['id'] for q in questions}) != len(questions):
        raise ValueError('比較 ID の重複')
    if not questions or len(rows) != len(blobs) or {r['path'] for r in rows} != set(blobs):
        raise ValueError('比較母集団と全件台帳が不一致です')
    for row in rows:
        row['comparisons'] = {}
    summaries = []
    for q in questions:
        key = q['id']
        if not re.fullmatch('Q[0-9]+',key) or not q['related'] or not set(q['related']) <= ids:
            raise ValueError('比較と規約の対応が不正です ' + key)
        if not all(q[k].strip() for k in ('title','scope','decision','limit','otherwise','path')):
            raise ValueError('比較の範囲・判断・限界が不足 ' + key)
        scope = re.compile(q['path'])
        labels = [c['label'] for c in q['cases']] + [q['otherwise']]
        if len(labels) < 2 or not all(labels) or len(set(labels)) != len(labels):
            raise ValueError('分類名が不正です ' + key)
        tests = []
        for c in q['cases']:
            if not c['when'] or not set(c['when']) <= {'path','text','imports'} or not all(c['when'].values()):
                raise ValueError('分類条件が不正です ' + key)
            tests.append([(field,re.compile(pattern,re.M)) for field,pattern in c['when'].items()])
        counts = Counter()
        for r in rows:
            p = r['path']
            if not scope.search(p):
                continue
            fields = {'path':p, 'text':blobs[p].decode('utf-8-sig') if r['lines'] is not None else '',
                      'imports':'\n'.join(r['imports'])}
            name = next((label for label,test in zip(labels,tests)
                         if all(pattern.search(fields[field]) for field,pattern in test)),labels[-1])
            r['comparisons'][key] = name
            counts[name] += 1
        actual = {name:counts[name] for name in labels}
        if not sum(counts.values()) or (not measure and q.get('expected') != actual):
            raise ValueError(f'{key} の比較結果が変わりました。判断を再評価してください {actual}')
        summaries.append((q,actual))
    return summaries


def view(summaries, rows):
    total = len(rows)
    missing = sum(not r['comparisons'] for r in rows)
    remaining = Counter(r['area'] for r in rows if not r['comparisons'])
    coverage = '　'.join(f'{escape(k)} {v}' for k,v in remaining.items())
    parts = [f'<div class="check-head"><h3>規約の適用範囲</h3><span>{len(summaries)} つの比較　'
             f'対象 {total-missing:,} / {total:,} 件</span></div>']
    for q,counts in summaries:
        key = q['id']
        tags = ''.join(f'<a href="#{r}">{r}</a>' for r in q['related'])
        options = ''.join(f'<button data-cohort="{key}" data-label="{escape(name)}">'
                          f'{escape(name)} <b>{count}</b></button>' for name,count in counts.items() if count)
        parts.append(f'<article id="{key}"><div><h3>{escape(q["title"])}</h3>'
                     f'<p class="note">{escape(q["scope"])}　{sum(counts.values())} 件</p>'
                     f'<div class="cohorts">{options}</div></div>'
                     f'<div><strong>{escape(q["decision"])}</strong><p>{escape(q["limit"])}</p>'
                     f'<div class="refs">{tags}</div></div></article>')
    parts.append(f'<div class="uncovered"><button data-cohort="outside">比較対象外　{missing:,} 件</button> '
                 f'{coverage}</div>')
    return ''.join(parts)
