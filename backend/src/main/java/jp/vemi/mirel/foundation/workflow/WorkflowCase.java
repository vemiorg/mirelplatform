package jp.vemi.mirel.foundation.workflow;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import java.time.Instant;
import java.util.*;

/** One persisted aggregate per case; only the server constructs or changes it. */
public final class WorkflowCase {
    public String id;
    public String applicant;
    public Map<String, String> participantNames = new LinkedHashMap<>();
    public Definition definition;
    public Status status;
    public int step;
    public List<Revision> revisions = new ArrayList<>();
    public Set<String> answered = new LinkedHashSet<>();
    public List<Notice> notices = new ArrayList<>();
    public List<Event> history = new ArrayList<>();
    public Job job = Job.NONE;
    public String executionId;
    public String result;
    public int attempts;

    Revision revision() {
        return revisions.getLast();
    }

    Flow flow() {
        return definition.flow();
    }

    Choice choice() {
        return revision().route().get(step);
    }

    Step current() {
        return flow().steps().get(step);
    }

    boolean visible(Actor a) {
        return a.manager()
                || a.id().equals(applicant)
                || notices.stream().anyMatch(n -> n.user().equals(a.id()))
                || history.stream().anyMatch(e -> e.requestId() != null && e.actor().equals(a.id()))
                || pending(a.id());
    }

    boolean pending(String user) {
        return status == Status.PENDING
                && choice().people().contains(user)
                && !answered.contains(user);
    }

    boolean inbox(Actor a) {
        return pending(a.id())
                || (status == Status.RETURNED && a.id().equals(applicant))
                || notices.stream().anyMatch(n -> !n.read() && n.user().equals(a.id()))
                || (a.manager() && (job == Job.FAILED || job == Job.UNKNOWN));
    }

    String next() {
        return switch (status) {
            case RETURNED -> "修正待ち ／ " + participantNames.getOrDefault(applicant, applicant);
            case DENIED -> "否決";
            case CANCELLED -> "取消済み";
            case PENDING ->
                    current().name()
                            + " 待ち ／ "
                            + String.join(
                                    "、",
                                    choice().people().stream()
                                            .filter(u -> !answered.contains(u))
                                            .map(u -> participantNames.getOrDefault(u, u))
                                            .toList());
            case APPROVED ->
                    switch (job) {
                        case NONE -> "承認完了";
                        case READY, RUNNING -> "承認済み・業務処理中";
                        case UNKNOWN -> "承認済み・結果照会待ち";
                        case FAILED -> "承認済み・業務処理失敗";
                        case SUCCEEDED -> "業務処理完了 ／ " + result;
                    };
        };
    }

    void event(String by, String message, int at, Command cmd) {
        history.add(
                new Event(
                        Instant.now(),
                        by,
                        message,
                        at,
                        revisions.size(),
                        cmd == null ? "" : orEmpty(cmd.comment()),
                        cmd != null && cmd.action() == Action.APPROVE && flow().checkOn()
                                ? flow().checkLabel()
                                : null,
                        cmd == null ? null : cmd.requestId(),
                        next(),
                        revision().target().label()));
    }

    void submit(Command cmd, Target target, Context directory) {
        Submission s = cmd.submission();
        require(
                s != null
                        && definition.id().equals(s.flowId())
                        && s.version() == definition.version()
                        && text(s.title(), 160)
                        && s.answers() != null,
                "申請先・版・件名を確認してください");
        require(
                s.answers().keySet().stream()
                        .allMatch(k -> flow().fields().stream().anyMatch(f -> f.key().equals(k))),
                "未定義の項目があります");
        for (Field f : flow().fields()) {
            String answer = orEmpty(s.answers().get(f.key()));
            require(answer.length() <= 3000, "入力は3000文字までです");
            if (f.required() == Required.ALWAYS || f.required() == Required.HIGH && s.high())
                require(!answer.isBlank(), f.label() + " は必須です");
        }
        if (!revisions.isEmpty() && revision().input().resource() != null) {
            var before = revision().input().resource();
            require(
                    s.resource() != null
                            && before.id().equals(s.resource().id())
                            && Objects.equals(before.scope(), s.resource().scope()),
                    "再申請で対象・公開先は変更できません");
        }
        var route =
                Routes.resolve(flow(), directory, applicant, s.current(), s.high(), target.owner());
        for (Choice c : route)
            require(
                    c.skipped() || !c.people().isEmpty(),
                    "工程 "
                            + (c.index() + 1)
                            + " の処理者がいません。"
                            + String.join("、", c.excluded().values()));
        participantNames.put(applicant, directory.people().get(applicant).name());
        for (Choice c : route)
            if (!c.skipped())
                for (String id : c.people())
                    participantNames.put(id, directory.people().get(id).name());
        revisions.add(new Revision(revisions.size() + 1, s, target, route));
        status = Status.PENDING;
        step = 0;
        answered.clear();
        advance(cmd, applicant, revisions.size() == 1 ? "申請しました" : "再申請しました", -1);
    }

    private void advance(Command cmd, String user, String message, int from) {
        int first = step;
        while (step < flow().steps().size()) {
            if (choice().skipped()) {
                step++;
                continue;
            }
            if (current().kind() != Kind.NOTICE) break;
            for (String recipient : choice().people())
                notices.add(new Notice(revisions.size(), step, recipient, false));
            step++;
        }
        if (step == flow().steps().size()) {
            require(cmd.action() == Action.APPROVE, "最終承認が必要です");
            status = Status.APPROVED;
            if (!flow().operation().isEmpty()) {
                job = Job.READY;
                executionId = UUID.randomUUID().toString();
            }
        }
        event(user, message, from, cmd);
        for (int i = first; i < step; i++)
            if (!revision().route().get(i).skipped()) event("system", "回覧を配信しました", i, null);
    }

    void decide(Actor a, Command cmd, Context ctx) {
        String user = a.id();
        if (cmd.action() == Action.READ) {
            Integer i = cmd.notice();
            require(i != null && i >= 0 && i < notices.size(), "回覧を指定してください");
            Notice n = notices.get(i);
            allow(user.equals(n.user()) && !n.read());
            notices.set(i, new Notice(n.round(), n.step(), user, true));
            history.add(
                    new Event(
                            Instant.now(),
                            user,
                            "回覧を既読にしました",
                            n.step(),
                            n.round(),
                            "",
                            null,
                            cmd.requestId(),
                            next(),
                            revisions.get(n.round() - 1).target().label()));
            return;
        }
        if (cmd.action() == Action.CANCEL) {
            allow(
                    user.equals(applicant)
                            && (status == Status.PENDING || status == Status.RETURNED));
            status = Status.CANCELLED;
            event(user, "取り消しました", step, cmd);
            return;
        }
        allow(pending(user));
        boolean approval = current().kind() == Kind.APPROVE;
        var fresh =
                Routes.resolve(
                        flow(),
                        ctx,
                        applicant,
                        revision().input().current(),
                        revision().input().high(),
                        revision().target().owner());
        allow(fresh.get(step).people().contains(user));
        if (cmd.action() == Action.RETURN || cmd.action() == Action.DENY) {
            allow(approval);
            require(text(cmd.comment(), 1000), "差戻し・否決には理由が必要です");
            status = cmd.action() == Action.RETURN ? Status.RETURNED : Status.DENIED;
            event(user, status == Status.RETURNED ? "差し戻しました" : "否決しました", step, cmd);
            return;
        }
        allow(cmd.action() == (approval ? Action.APPROVE : Action.CONFIRM));
        require(!approval || !flow().checkOn() || cmd.checked(), "承認前に必須項目を確認してください");
        int from = step;
        answered.add(user);
        String message = approval ? "承認しました" : "確認しました";
        if (current().all() && !answered.containsAll(choice().people())) {
            event(user, message, step, cmd);
            return;
        }
        step++;
        answered.clear();
        advance(cmd, user, message, from);
    }
}
