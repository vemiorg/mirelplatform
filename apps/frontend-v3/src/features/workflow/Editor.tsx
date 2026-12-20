import { useState } from 'react';
import {
  ArrowDown,
  ArrowUp,
  ArrowLeft,
  Plus,
  Save,
  Check,
  Trash2,
  Send,
  Users,
  ShieldCheck,
  UserCheck,
  Workflow,
  FileText,
  FlaskConical,
  Settings,
  Blocks,
} from 'lucide-react';
import {
  api,
  conditions,
  fresh,
  kinds,
  operation,
  person,
  sources,
  step,
  uid,
  type Design,
  type Flow,
  type Home,
  type Preview,
  type Run,
  type Step,
} from './model';

export function Toggle({
  value,
  set,
  label,
  hint,
}: {
  value: boolean;
  set: (v: boolean) => void;
  label: string;
  hint?: string;
}) {
  return (
    <label className="switch">
      <input role="switch" type="checkbox" checked={value} onChange={(e) => set(e.target.checked)} />
      <span>
        {label}
        {hint && <small>{hint}</small>}
      </span>
    </label>
  );
}
export function Affiliation({
  home,
  id,
  value,
  set,
}: {
  home: Home;
  id: string;
  value: string;
  set: (v: string) => void;
}) {
  const memberships = home.directory.people[id]?.memberships || [];
  return (
    <label>
      申請時の所属
      <select value={value} onChange={(e) => set(e.target.value)}>
        <option value="">所属を指定しない</option>
        {memberships.map((m) => (
          <option key={m.org} value={m.org}>
            {m.name}
            {m.primary ? '（主所属）' : ''}
          </option>
        ))}
      </select>
    </label>
  );
}
const icons = {
  APPROVE: ShieldCheck,
  NOTICE: Send,
  CONFIRM: Users,
  SELF: UserCheck,
};
const tabs = ['基本情報', '工程と処理者', 'フォーム', '業務処理', '経路テスト'];
const symbols = [Settings, Workflow, FileText, Blocks, FlaskConical];
function initialStep(home: Home, kind: Step['kind'] = 'APPROVE'): Step {
  const roles = new Set(Object.values(home.directory.people).map((p) => p.role));
  const role = ['OWNER', 'ADMIN', 'MANAGER'].find((r) => roles.has(r)) || 'OWNER';
  return kind === 'SELF' ? step(kind) : { ...step(kind), ref: role };
}
const standard = (home: Home) => [
  { name: '承認のみ', steps: [initialStep(home)] },
  { name: '確認と承認', steps: [step('SELF'), initialStep(home, 'CONFIRM'), initialStep(home)] },
  {
    name: '二段階承認',
    steps: [
      { ...initialStep(home), name: '一次承認', source: 'PRIMARY' as const, ref: '' },
      { ...initialStep(home), name: '最終承認' },
    ],
  },
];
function rules(h: Home, s: Step): Record<string, string> {
  const people = Object.values(h.directory.people);
  switch (s.source) {
    case 'GROUP':
      return Object.fromEntries(Object.entries(h.directory.groups).map(([id, g]) => [id, g.name]));
    case 'PERSON':
      return Object.fromEntries(people.map((p) => [p.id, p.name]));
    case 'ROLE':
      return {
        OWNER: 'オーナー',
        MANAGER: 'マネージャー',
        ADMIN: '管理者',
        MEMBER: 'メンバー',
        USER: 'ユーザー',
      };
    case 'ORGANIZATION':
      return Object.fromEntries(people.flatMap((p) => p.memberships.map((m) => [m.org, m.name])));
    default:
      return {};
  }
}
function describe(h: Home, s: Step) {
  return [
    sources[s.source],
    rules(h, s)[s.ref] || s.ref,
    s.title,
    s.highOnly ? '影響大のみ' : '',
    s.kind === 'NOTICE' ? '配信のみ' : s.all ? '全員' : '',
  ]
    .filter(Boolean)
    .join(' ・ ');
}
function Group({ home, update, run }: { home: Home; update: (id: string) => Promise<void>; run: Run }) {
  const [name, set] = useState(''),
    [members, select] = useState<string[]>([]);
  return (
    <details>
      <summary>グループを新規作成</summary>
      <label>
        グループ名
        <input value={name} onChange={(e) => set(e.target.value)} />
      </label>
      {Object.values(home.directory.people).map((p) => (
        <label className="line" key={p.id}>
          <input
            type="checkbox"
            checked={members.includes(p.id)}
            onChange={(e) =>
              select(e.target.checked ? [...members, p.id] : members.filter((x) => x !== p.id))
            }
          />
          {p.name}
        </label>
      ))}
      <button
        disabled={!name.trim() || !members.length}
        onClick={() =>
          run(async () => {
            const id = uid();
            await api(home.me.tenant, '/groups/' + id, { name, members });
            await update(id);
            set('');
            select([]);
          })
        }
      >
        作成して選択
      </button>
    </details>
  );
}
export function Editor({
  home,
  design,
  mark,
  run,
  done,
  reload,
  back,
}: {
  home: Home;
  design?: Design;
  mark: (dirty: boolean) => void;
  run: Run;
  done: (m: string) => Promise<void>;
  reload: () => Promise<void>;
  back: () => void;
}) {
  const [id] = useState(() => design?.id || uid());
  const [flow, edit] = useState<Flow>(
    () => design?.value.draft || design?.value.live?.flow || { ...fresh(), steps: [initialStep(home)] },
  );
  const [tab, open] = useState(0),
    [index, choose] = useState(0),
    [applicant, as] = useState(home.me.id),
    [current, org] = useState(''),
    [high, risk] = useState(false);
  const [preview, test] = useState<Preview>(),
    [preset, namePreset] = useState(''),
    [saved, notify] = useState(''),
    [filter, search] = useState('');
  const tenant = home.me.tenant;
  const s = flow.steps[index];
  function update(next: Partial<Flow>) {
    mark(true);
    edit({ ...flow, ...next });
    test(undefined);
    notify('');
  }
  function modify(next: Partial<Step>) {
    update({
      steps: flow.steps.map((x, i) => (i === index ? { ...x, ...next } : x)),
    });
  }
  function move(from: number, to: number) {
    const a = flow.steps.slice();
    a.splice(to, 0, ...a.splice(from, 1));
    update({ steps: a });
    choose(to);
  }
  function insert(at: number) {
    const a = flow.steps.slice();
    a.splice(at, 0, initialStep(home));
    update({ steps: a });
    choose(at);
  }
  function simulate() {
    open(4);
    test(undefined);
    run(
      async () =>
        test(
          await api<Preview>(tenant, '/preview', {
            flow,
            applicant,
            current,
            high,
          }),
        ),
      '経路を検証中',
    );
  }
  function save(publish: boolean) {
    run(
      async () => {
        const d = await api<Design>(tenant, '/flows', {
          id,
          revision: design?.revision ?? -1,
          flow,
          publish,
        });
        await done(
          publish
            ? flow.name + ' v' + d.value.live?.version + ' を適用しました。新規申請から有効です'
            : flow.name + ' の下書きを保存しました',
        );
      },
      publish ? '適用中' : '保存中',
    );
  }
  const other = home.forms.find((x) => flow.operation && x.flow.operation === flow.operation && x.id !== id);
  return (
    <>
      <header>
        <button onClick={back}>
          <ArrowLeft />
          一覧へ
        </button>
        <h2>{flow.name || '新しいフロー'}</h2>
        <small>{design?.value.live ? 'v' + design.value.live.version + ' を編集' : '下書き'}</small>
        <i />
        <button onClick={() => save(false)}>
          <Save />
          下書き保存
        </button>
        <button className="primary" onClick={simulate}>
          <Check />
          検証して適用へ
        </button>
      </header>
      <nav>
        {tabs.map((t, i) => {
          const Icon = symbols[i]!;
          return (
            <button key={t} aria-pressed={tab === i} onClick={() => open(i)}>
              <Icon />
              {t}
            </button>
          );
        })}
      </nav>
      {tab === 0 && (
        <section className="panel">
          <h2>フローの基本情報</h2>
          <label>
            フロー名
            <input
              maxLength={100}
              placeholder="例 社内規程の改定申請"
              value={flow.name}
              onChange={(e) => update({ name: e.target.value })}
            />
          </label>
          <h3>どこから申請しますか</h3>
          <div className="line">
            {[...new Set(['', 'promarker.publish', ...home.operations])].map((op) => (
              <button
                key={op}
                disabled={!!design?.value.live && op !== flow.operation}
                aria-pressed={op === flow.operation}
                onClick={() => update({ operation: op })}
              >
                {operation(op)}
                <small>
                  {op
                    ? home.operations.includes(op)
                      ? '対象版から申請'
                      : '未接続 ・ 下書きのみ'
                    : 'ワークフローの申請メニュー'}
                </small>
              </button>
            ))}
          </div>
          <h3>初期経路</h3>
          <p>選択すると現在の工程を置き換えます。処理者や条件は次の画面で変更できます。</p>
          {[...standard(home), ...Object.values(home.presets)].map((p, i) => (
            <button
              className="preset"
              key={i}
              onClick={() => {
                update({ steps: p.steps });
                choose(0);
                open(1);
              }}
            >
              <b>{p.name}</b>
              <span>{p.steps.map((x) => x.name + '（' + describe(home, x) + '）').join(' → ')}</span>
            </button>
          ))}
          <button className="primary" onClick={() => open(1)}>
            現在の経路を編集
          </button>
        </section>
      )}
      {tab === 1 && (
        <div className="split">
          <div className="canvas">
            <strong>{flow.name || '申請'}</strong>
            {flow.steps.map((x, i) => {
              const Icon = icons[x.kind];
              return (
                <div key={i} className="node">
                  <button
                    className="insert"
                    aria-label={i + 1 + '番目に工程を挿入'}
                    onClick={() => insert(i)}
                  >
                    <Plus />
                  </button>
                  <button
                    draggable
                    onDragStart={(e) => e.dataTransfer.setData('application/x-step', String(i))}
                    onDragOver={(e) => e.preventDefault()}
                    onDrop={(e) => {
                      const v = e.dataTransfer.getData('application/x-step');
                      if (v && flow.steps[+v]) move(+v, i);
                    }}
                    aria-pressed={i === index}
                    onClick={() => {
                      choose(i);
                      search('');
                    }}
                  >
                    <Icon className={x.kind} />
                    <span>
                      {x.name}
                      <small>{describe(home, x)}</small>
                    </span>
                  </button>
                </div>
              );
            })}
            <button onClick={() => insert(flow.steps.length)}>
              <Plus />
              工程を追加
            </button>
            <strong>{flow.operation ? operation(flow.operation) : '承認完了'}</strong>
          </div>
          <aside>
            {s && (
              <>
                <header>
                  <b>
                    工程 {index + 1} / {flow.steps.length}
                  </b>
                  <i />
                  <button aria-label="上に移動" disabled={!index} onClick={() => move(index, index - 1)}>
                    <ArrowUp />
                  </button>
                  <button
                    aria-label="下に移動"
                    disabled={index === flow.steps.length - 1}
                    onClick={() => move(index, index + 1)}
                  >
                    <ArrowDown />
                  </button>
                  <button
                    aria-label="工程を削除"
                    onClick={() => {
                      update({
                        steps: flow.steps.filter((_, i) => i !== index),
                      });
                      choose(Math.max(0, index - 1));
                    }}
                  >
                    <Trash2 />
                  </button>
                </header>
                <label>
                  工程名
                  <input value={s.name} onChange={(e) => modify({ name: e.target.value })} />
                </label>
                <div className="options">
                  {(Object.keys(kinds) as Step['kind'][]).map((k) => (
                    <button
                      key={k}
                      aria-pressed={k === s.kind}
                      onClick={() => {
                        if (k !== s.kind) modify(initialStep(home, k));
                      }}
                    >
                      {kinds[k]}
                    </button>
                  ))}
                </div>
                <h3>処理者</h3>
                {s.kind === 'SELF' ? (
                  <p>申請者本人が内容を確認します。</p>
                ) : (
                  <>
                    <div className="options">
                      {(Object.keys(sources) as Step['source'][])
                        .filter((k) => k !== 'OWNER' || flow.operation)
                        .map((k) => (
                          <button
                            key={k}
                            aria-pressed={k === s.source}
                            onClick={() => {
                              modify({ source: k, ref: '', title: '' });
                              search('');
                            }}
                          >
                            {sources[k]}
                          </button>
                        ))}
                    </div>
                    {['PERSON', 'ROLE', 'GROUP', 'ORGANIZATION'].includes(s.source) && (
                      <>
                        <input
                          aria-label="候補を検索"
                          placeholder="候補を検索"
                          value={filter}
                          onChange={(e) => search(e.target.value)}
                        />
                        <div className="scroll">
                          {Object.entries(rules(home, s))
                            .filter(([key, n]) => (n + ' ' + key).includes(filter))
                            .map(([key, n]) => (
                              <button
                                aria-pressed={s.ref === key}
                                key={key}
                                onClick={() => modify({ ref: key })}
                              >
                                {n}
                                {s.source === 'PERSON' && <small>{key}</small>}
                              </button>
                            ))}
                        </div>
                      </>
                    )}
                    {s.source === 'GROUP' && (
                      <Group
                        home={home}
                        run={run}
                        update={async (ref) => {
                          await reload();
                          modify({ ref });
                        }}
                      />
                    )}
                    {['PRIMARY', 'CURRENT', 'ORGANIZATION'].includes(s.source) && (
                      <label>
                        役職で絞り込む（任意）
                        <input
                          list="titles"
                          value={s.title}
                          onChange={(e) => modify({ title: e.target.value })}
                        />
                        <datalist id="titles">
                          {[
                            ...new Set(
                              Object.values(home.directory.people).flatMap((p) =>
                                p.memberships.map((m) => m.title),
                              ),
                            ),
                          ].map((t) => (
                            <option value={t} key={t} />
                          ))}
                        </datalist>
                      </label>
                    )}
                    {s.kind === 'NOTICE' ? (
                      <p>全員へ配信し、既読を待たずに進みます。</p>
                    ) : (
                      <>
                        <h3>完了条件</h3>
                        <div className="options">
                          <button aria-pressed={!s.all} onClick={() => modify({ all: false })}>
                            いずれか1名
                          </button>
                          <button aria-pressed={s.all} onClick={() => modify({ all: true })}>
                            全員
                          </button>
                        </div>
                      </>
                    )}
                  </>
                )}
                <Toggle
                  label="影響が大きい場合のみ実施"
                  value={s.highOnly}
                  set={(highOnly) => modify({ highOnly })}
                />
              </>
            )}
            <details>
              <summary>テナントの経路プリセット</summary>
              <label>
                プリセット名
                <input value={preset} onChange={(e) => namePreset(e.target.value)} />
              </label>
              <button
                onClick={() =>
                  run(async () => {
                    await api(tenant, '/presets/' + uid(), {
                      name: preset,
                      steps: flow.steps,
                    });
                    await reload();
                    notify('経路を保存しました');
                    namePreset('');
                  })
                }
              >
                この経路を保存
              </button>
              {Object.entries(home.presets).map(([key, p]) => (
                <div className="line" key={key}>
                  {p.name}
                  <button
                    onClick={() =>
                      run(async () => {
                        await api(tenant, '/presets/' + key, undefined, 'DELETE');
                        await reload();
                      })
                    }
                  >
                    削除
                  </button>
                </div>
              ))}
              <p role="status">{saved}</p>
            </details>
          </aside>
        </div>
      )}
      {tab === 2 && (
        <section className="panel">
          <h2>申請フォーム</h2>
          <p>件名と影響度は共通項目です。追加項目の回答は申請ごとに保存します。</p>
          {flow.fields.map((f, i) => (
            <div className="line" key={f.key}>
              <label>
                項目名
                <input
                  value={f.label}
                  onChange={(e) =>
                    update({
                      fields: flow.fields.map((x) => (x === f ? { ...x, label: e.target.value } : x)),
                    })
                  }
                />
              </label>
              <label>
                入力条件
                <select
                  value={f.required}
                  onChange={(e) =>
                    update({
                      fields: flow.fields.map((x) =>
                        x === f
                          ? {
                              ...x,
                              required: e.target.value as typeof f.required,
                            }
                          : x,
                      ),
                    })
                  }
                >
                  {Object.entries(conditions).map(([k, n]) => (
                    <option value={k} key={k}>
                      {n}
                    </option>
                  ))}
                </select>
              </label>
              <button
                aria-label={'項目' + (i + 1) + 'を削除'}
                onClick={() => update({ fields: flow.fields.filter((x) => x !== f) })}
              >
                <Trash2 />
              </button>
            </div>
          ))}
          <button
            onClick={() =>
              update({
                fields: [...flow.fields, { key: 'f' + uid(), label: '', required: 'OPTIONAL' }],
              })
            }
          >
            <Plus />
            項目を追加
          </button>
          <h3>承認時の確認</h3>
          <Toggle
            value={flow.checkOn}
            set={(checkOn) => update({ checkOn })}
            label="承認チェックを有効にする"
            hint="有効にすると各承認者のチェックを必須とし、確認内容を履歴に残します。"
          />
          {flow.checkOn && (
            <label>
              チェック項目（必須）
              <input
                maxLength={200}
                value={flow.checkLabel}
                onChange={(e) => update({ checkLabel: e.target.value })}
              />
            </label>
          )}
        </section>
      )}
      {tab === 3 && (
        <section className="panel">
          <h2>最終承認後の処理</h2>
          <h3>{operation(flow.operation)}</h3>
          <p>
            {flow.operation
              ? home.operations.includes(flow.operation)
                ? '登録済みの処理に申請時の対象を渡します。処理結果は案件履歴に記録します。'
                : '未接続のため適用できません。'
              : '承認結果を記録して完了します。外部処理は実行しません。'}
          </p>
          {flow.operation === 'promarker.publish' && (
            <details>
              <summary>公開ポリシーと実行条件</summary>
              <p>
                公開先の設定が ON
                の場合、版管理で対象を選んで申請します。最終承認後に権限と版を再検証します。接続や検証に失敗した場合は公開を止めます。OFF
                の場合だけ権限者が直接公開できます。
              </p>
            </details>
          )}
          <Toggle
            label="自己承認を許可"
            hint="申請者が処理者の条件と承認権限を満たす場合に限ります。"
            value={flow.selfApproval}
            set={(selfApproval) => update({ selfApproval })}
          />
          <Toggle
            label="申請と判断のたびに本人確認"
            hint="確認済みのメールアドレスに有効期限5分のコードを送信します。"
            value={flow.reauth}
            set={(reauth) => update({ reauth })}
          />
        </section>
      )}
      {tab === 4 && (
        <section className="panel">
          <h2>経路テスト</h2>
          <div className="line">
            <label>
              申請者
              <select
                value={applicant}
                onChange={(e) => {
                  as(e.target.value);
                  org('');
                  test(undefined);
                }}
              >
                {Object.values(home.directory.people).map((p) => (
                  <option key={p.id} value={p.id}>
                    {p.name} ・ {p.id}
                  </option>
                ))}
              </select>
            </label>
            <Affiliation
              home={home}
              id={applicant}
              value={current}
              set={(x) => {
                org(x);
                test(undefined);
              }}
            />
          </div>
          <Toggle
            label="影響が大きい申請"
            value={high}
            set={(v) => {
              risk(v);
              test(undefined);
            }}
          />
          <button onClick={simulate}>
            <FlaskConical />
            経路を検証
          </button>
          {preview && (
            <>
              <h3>{person(home, applicant)} さんの経路</h3>
              {preview.route.map((c) => (
                <div className="row" key={c.index}>
                  <b>
                    {c.index + 1}. {flow.steps[c.index]?.name}
                  </b>
                  <div>
                    {c.skipped ? '対象外' : c.people.map((u) => person(home, u)).join('、') || '処理者未確定'}
                    <small>{describe(home, flow.steps[c.index]!)}</small>
                    {Object.entries(c.excluded).map(([u, reason]) => (
                      <small key={u}>
                        {person(home, u)} を除外 ・ {reason}
                      </small>
                    ))}
                  </div>
                </div>
              ))}
              {preview.warnings.length ? (
                <details className="warning" open>
                  <summary>要確認の組み合わせ {preview.warnings.length} 件</summary>
                  <p>処理者が決まらない申請だけを止めます。適用は可能です。</p>
                  <div className="scroll">
                    {preview.warnings.map((w, i) => (
                      <p key={i}>
                        {person(home, w.applicant)} ／{' '}
                        {home.directory.people[w.applicant]?.memberships.find((m) => m.org === w.current)
                          ?.name || '所属なし'}{' '}
                        ・ {w.high ? '影響大' : '通常'} ・ {flow.steps[w.step]?.name} ／ {w.reason}
                      </p>
                    ))}
                  </div>
                </details>
              ) : (
                <p>全員の経路で処理者を確認できました。</p>
              )}
              {other && (
                <p className="warning">
                  現在の「{other.flow.name}
                  」から切り替えます。進行中の案件は変更されません。
                </p>
              )}
              <div className="target">
                <b>適用内容</b>
                <p>
                  {operation(flow.operation)} ／ {flow.name} v{(design?.value.live?.version || 0) + 1}
                </p>
                <p>
                  承認チェック {flow.checkOn ? flow.checkLabel + '（承認ごとに必須）' : 'なし'} 本人確認{' '}
                  {flow.reauth ? 'あり' : 'なし'}
                </p>
                <p>
                  進行中の案件は申請時の設定を維持します。
                  {flow.operation && '公開方法はフロー一覧で別途設定します。'}
                </p>
              </div>
              <button className="primary" onClick={() => save(true)}>
                この内容を適用
              </button>
            </>
          )}
        </section>
      )}
    </>
  );
}
