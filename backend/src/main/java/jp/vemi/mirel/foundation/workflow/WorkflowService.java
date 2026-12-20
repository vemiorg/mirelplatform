package jp.vemi.mirel.foundation.workflow;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional
public class WorkflowService {
    private final WorkflowStore store;
    private final WorkflowDirectory directory;
    private final WorkflowConfirmation confirmation;
    private final Map<String, WorkflowOperation> operations;

    WorkflowService(
            WorkflowStore store,
            WorkflowDirectory directory,
            WorkflowConfirmation confirmation,
            List<WorkflowOperation> handlers) {
        this.store = store;
        this.directory = directory;
        this.confirmation = confirmation;
        operations =
                handlers.stream()
                        .collect(
                                Collectors.toUnmodifiableMap(WorkflowOperation::operation, h -> h));
    }

    WorkflowOperation handler(String key) {
        var op = operations.get(key);
        require(op != null, "業務処理が未接続です。直接実行には切り替えません");
        return op;
    }

    record Versioned<T>(String id, long revision, T value) {}

    record Item(
            String id,
            String title,
            String target,
            String operation,
            ResourceRef resource,
            String applicant,
            String next,
            String status,
            boolean inbox,
            Instant modified) {}

    record Home(
            Actor me,
            Context directory,
            List<Versioned<Design>> designs,
            List<Definition> forms,
            Map<String, Preset> presets,
            Set<String> operations,
            List<Item> cases) {}

    record View(WorkflowCase data, long revision, boolean assigned, boolean inbox, String next) {}

    Context context(Actor a) {
        return new Context(
                directory.people(a.tenant()), store.list(a.tenant(), "GROUP", Group.class));
    }

    @Transactional(readOnly = true)
    public Home home(Actor a) {
        var ctx = context(a);
        var designs = new ArrayList<Versioned<Design>>();
        var forms = new ArrayList<Definition>();
        var items = new ArrayList<Item>();
        var bindings = store.list(a.tenant(), "BIND", String.class);
        for (var row : store.rows.findByTenantAndKindOrderByModifiedDesc(a.tenant(), "FLOW")) {
            var d = store.read(row, Design.class);
            if (a.manager()) designs.add(new Versioned<>(row.ref, row.revision, d));
            if (d.live() != null) {
                String op = d.live().flow().operation();
                if (op.isEmpty() || row.ref.equals(bindings.get(op))) forms.add(d.live());
            }
        }
        for (var row : store.rows.findByTenantAndKindOrderByModifiedDesc(a.tenant(), "CASE")) {
            var c = store.read(row, WorkflowCase.class);
            if (c.visible(a))
                items.add(
                        new Item(
                                c.id,
                                c.revision().input().title(),
                                c.revision().target().label(),
                                c.flow().operation(),
                                c.revision().target().resource(),
                                c.applicant,
                                c.next(),
                                c.status.name(),
                                c.inbox(a),
                                row.modified));
        }
        if (!a.manager()) {
            var visiblePeople = new TreeMap<String, Person>();
            ctx.people()
                    .forEach(
                            (id, p) ->
                                    visiblePeople.put(
                                            id,
                                            id.equals(a.id())
                                                    ? p
                                                    : new Person(id, p.name(), "", List.of())));
            ctx = new Context(visiblePeople, Map.of());
        }
        return new Home(
                a,
                ctx,
                designs,
                forms,
                a.manager() ? store.list(a.tenant(), "PRESET", Preset.class) : Map.of(),
                operations.keySet(),
                items);
    }

    public List<Definition> versions(Actor a, String id) {
        allow(a.manager());
        validId(id);
        return store.list(a.tenant(), "VERSION", Definition.class).values().stream()
                .filter(v -> v.id().equals(id))
                .toList();
    }

    @Transactional(readOnly = true)
    public boolean connected(Actor actor, String operation) {
        return operations.containsKey(operation)
                && store.find(actor.tenant(), "BIND", operation).isPresent();
    }

    public String policy(Actor a, String operation, String expected, String selected) {
        allow(a.manager());
        require(text(operation, 100), "対象操作を指定してください");
        var op = handler(operation);
        if (selected == null) return op.policy(a, null, null);
        require("ON".equals(selected) || "OFF".equals(selected), "公開方法を指定してください");
        var binding = store.rows.lock(WorkflowRow.key(a.tenant(), "BIND", operation));
        if ("ON".equals(selected)) require(binding.isPresent(), "先にフローを適用してください");
        else {
            for (var row : store.rows.findByTenantAndKindOrderByModifiedDesc(a.tenant(), "CASE")) {
                var c = store.read(row, WorkflowCase.class);
                if (c.flow().operation().equals(operation))
                    require(
                            c.status != Status.PENDING
                                    && c.status != Status.RETURNED
                                    && (c.job == Job.NONE || c.job == Job.SUCCEEDED),
                            "未完了の案件があります。先に処理を完了してください");
            }
        }
        return op.policy(a, expected, selected);
    }

    private static void validId(String id) {
        require(id != null && id.matches("[A-Za-z0-9_-]{1,48}"), "識別子が不正です");
    }

    public Versioned<Design> change(Actor a, Change change) {
        allow(a.manager());
        validId(change.id());
        Flow f = change.flow();
        Routes.validate(f, change.publish());
        var row = store.locked(a.tenant(), "FLOW", change.id(), change.revision());
        var old = row.payload == null ? null : store.read(row, Design.class);
        Definition live = old == null ? null : old.live();
        var now = Instant.now();
        if (live != null)
            require(f.operation().equals(live.flow().operation()), "適用済みフローの対象は変更できません");
        if (change.publish()) {
            if (!f.operation().isEmpty()) {
                handler(f.operation());
                var bind =
                        store.rows
                                .lock(WorkflowRow.key(a.tenant(), "BIND", f.operation()))
                                .orElseGet(
                                        () -> new WorkflowRow(a.tenant(), "BIND", f.operation()));
                store.save(bind, row.ref);
            }
            live = new Definition(row.ref, live == null ? 1 : live.version() + 1, f, now, a.id());
            store.save(
                    new WorkflowRow(a.tenant(), "VERSION", row.ref + "." + live.version()), live);
        }
        var d = new Design(change.publish() ? null : f, live, now, a.id());
        row = store.save(row, d);
        return new Versioned<>(row.ref, row.revision, d);
    }

    public void remove(Actor a, String kind, String id, long revision) {
        allow(a.manager());
        validId(id);
        var row = store.locked(a.tenant(), kind, id, revision);
        require(row.payload != null, "対象が見つかりません");
        if ("FLOW".equals(kind)) {
            var d = store.read(row, Design.class);
            require(d.draft() != null, "適用中のフローは削除できません");
            if (d.live() != null) {
                store.save(row, new Design(null, d.live(), d.live().edited(), d.live().editor()));
                return;
            }
        }
        store.rows.delete(row);
    }

    public void preset(Actor a, String id, Preset p) {
        allow(a.manager());
        validId(id);
        Routes.validate(
                new Flow(p.name(), "", p.steps(), List.of(), false, false, "", false), false);
        require(!p.steps().isEmpty(), "工程を追加してください");
        store.save(store.locked(a.tenant(), "PRESET", id, -1), p);
    }

    public void group(Actor a, String id, Group g) {
        allow(a.manager());
        validId(id);
        require(
                text(g.name(), 80)
                        && g.members() != null
                        && !g.members().isEmpty()
                        && directory.people(a.tenant()).keySet().containsAll(g.members()),
                "有効なグループ名・メンバーを指定してください");
        var row =
                store.rows
                        .lock(WorkflowRow.key(a.tenant(), "GROUP", id))
                        .orElseGet(() -> new WorkflowRow(a.tenant(), "GROUP", id));
        store.save(row, g);
    }

    public Preview simulate(
            Actor a, Flow f, String applicant, String current, boolean high, ResourceRef resource) {
        allow(a.manager());
        var owner =
                resource == null
                        ? null
                        : handler(f.operation()).inspect(a.tenant(), a.id(), resource).owner();
        return Routes.preview(f, context(a), applicant, current, high, owner);
    }

    private WorkflowRow row(Actor a, String id) {
        validId(id);
        return store.find(a.tenant(), "CASE", id).orElseThrow(() -> new Invalid("案件が見つかりません"));
    }

    private View view(Actor a, WorkflowRow row) {
        var c = store.read(row, WorkflowCase.class);
        allow(c.visible(a));
        return new View(c, row.revision, c.pending(a.id()), c.inbox(a), c.next());
    }

    public View detail(Actor a, String id) {
        return view(a, row(a, id));
    }

    public Map<String, Map<String, String>> diff(Actor a, String id) {
        var c = detail(a, id).data();
        return handler(c.flow().operation())
                .changes(a.tenant(), a.id(), c.revision().target().resource());
    }

    private Definition active(Actor a, Submission s) {
        require(s != null, "申請内容が必要です");
        validId(s.flowId());
        var row =
                store.rows
                        .lock(WorkflowRow.key(a.tenant(), "FLOW", s.flowId()))
                        .orElseThrow(() -> new Invalid("フローが未接続です"));
        var def = store.read(row, Design.class).live();
        require(def != null && def.version() == s.version(), "適用版を再確認してください");
        String operation = def.flow().operation();
        if (!operation.isEmpty()) {
            require(
                    store.rows
                            .lock(WorkflowRow.key(a.tenant(), "BIND", operation))
                            .map(r -> store.read(r, String.class))
                            .filter(def.id()::equals)
                            .isPresent(),
                    "適用先が変わりました");
        }
        return def;
    }

    /** The caller supplies a UUID before sending. Repeating it cannot advance a second step. */
    public View perform(Actor a, Command cmd, boolean sendCode) {
        require(
                cmd != null
                        && cmd.requestId() != null
                        && cmd.action() != null
                        && orEmpty(cmd.comment()).length() <= 1000,
                "操作内容が不正です");
        boolean start = cmd.action() == Action.SUBMIT;
        String id = start ? cmd.requestId().toString() : cmd.caseId();
        validId(id);
        var row =
                store.rows
                        .lock(WorkflowRow.key(a.tenant(), "CASE", id))
                        .orElseGet(() -> new WorkflowRow(a.tenant(), "CASE", id));
        WorkflowCase c =
                row.payload == null ? new WorkflowCase() : store.read(row, WorkflowCase.class);
        if (row.payload != null
                && c.history.stream()
                        .anyMatch(
                                e ->
                                        cmd.requestId().equals(e.requestId())
                                                && a.id().equals(e.actor()))) return view(a, row);
        if (start) {
            require(row.payload == null, "申請番号が使用済みです");
            c.definition = active(a, cmd.submission());
            c.id = id;
            c.applicant = a.id();
        } else {
            require(
                    row.payload != null && row.revision == cmd.revision(),
                    "案件が更新されました。再読み込みしてください");
            allow(c.visible(a));
        }
        boolean submitting = start || cmd.action() == Action.RESUBMIT;
        if (submitting) {
            allow(start || c.status == Status.RETURNED && c.applicant.equals(a.id()));
            var input = cmd.submission();
            require(input != null, "申請内容が必要です");
            Target target;
            if (c.flow().operation().isEmpty()) {
                require(input.resource() == null, "単独申請に外部操作は指定できません");
                target =
                        new Target(
                                input.title() + " 第" + (c.revisions.size() + 1) + "版", null, null);
            } else {
                require(input.resource() != null, "対象版が必要です");
                target =
                        handler(c.flow().operation()).inspect(a.tenant(), a.id(), input.resource());
            }
            c.submit(cmd, target, context(a));
        } else if (cmd.action() == Action.RETRY || cmd.action() == Action.QUERY) {
            allow(a.manager() && c.status == Status.APPROVED);
            boolean retry = cmd.action() == Action.RETRY;
            require(c.job == (retry ? Job.FAILED : Job.UNKNOWN), "処理結果を再確認してください");
            if (retry) c.job = Job.READY;
            else {
                var outcome =
                        handler(c.flow().operation())
                                .query(WorkflowDispatcher.request(a.tenant(), c));
                require(
                        outcome.job() == Job.SUCCEEDED
                                || outcome.job() == Job.FAILED
                                || outcome.job() == Job.UNKNOWN,
                        "照会に失敗しました");
                c.job = outcome.job();
                c.result = outcome.detail();
            }
            c.event(a.id(), retry ? "業務処理の再試行を受け付けました" : "実行結果を照会しました", c.step, cmd);
        } else c.decide(a, cmd, context(a));
        boolean verify =
                c.flow().reauth()
                        && (submitting
                                || switch (cmd.action()) {
                                    case CONFIRM, APPROVE, RETURN, DENY -> true;
                                    default -> false;
                                });
        if (sendCode) require(verify, "本人確認は不要です");
        if (verify) confirmation.check(a, cmd, sendCode);
        if (sendCode) return null;
        return view(a, store.save(row, c));
    }
}
