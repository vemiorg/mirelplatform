package jp.vemi.mirel.foundation.workflow;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import java.util.*;

final class Routes {
    private Routes() {}

    static void validate(Flow f, boolean publish) {
        require(
                f != null
                        && text(f.name(), 100)
                        && f.operation() != null
                        && f.operation().length() <= 100,
                "フロー名を入力してください");
        require(
                f.steps() != null
                        && f.steps().size() <= 50
                        && f.fields() != null
                        && f.fields().size() <= 30,
                "工程は50件、申請項目は30件までです");
        for (Step s : f.steps()) {
            require(
                    s != null
                            && s.source() != null
                            && s.kind() != null
                            && text(s.name(), 80)
                            && orEmpty(s.ref()).length() <= 100
                            && orEmpty(s.title()).length() <= 100,
                    "工程の設定を確認してください");
            if (s.kind() == Kind.SELF) require(s.source() == Source.APPLICANT, "自己確認は申請者本人に割り当てます");
            if (publish) {
                switch (s.source()) {
                    case GROUP, ROLE, ORGANIZATION, PERSON ->
                            require(text(s.ref(), 100), "処理者の条件を指定してください");
                    case OWNER -> require(!f.operation().isBlank(), "単独申請では業務対象の所有者を指定できません");
                    default -> {}
                }
            }
        }
        Set<String> keys = new HashSet<>();
        for (Field field : f.fields()) {
            require(
                    field != null
                            && text(field.label(), 80)
                            && field.required() != null
                            && field.key() != null
                            && field.key().matches("[a-zA-Z][a-zA-Z0-9_-]{0,48}")
                            && keys.add(field.key()),
                    "項目名と重複しない項目IDが必要です");
        }
        if (publish) {
            require(
                    !f.steps().isEmpty()
                            && f.steps().getLast().kind() == Kind.APPROVE
                            && !f.steps().getLast().highOnly(),
                    "最後に条件なしの承認が必要です");
            require(!f.checkOn() || text(f.checkLabel(), 200), "承認時の必須チェック項目を入力してください");
        }
    }

    static List<Choice> resolve(
            Flow flow, Context ctx, String applicant, String current, boolean high, String owner) {
        Person who = ctx.people().get(applicant);
        require(who != null, "有効な申請者が必要です");
        require(
                orEmpty(current).isEmpty()
                        || who.memberships().stream().anyMatch(m -> m.org().equals(current)),
                "選択した所属は無効です");
        List<Choice> route = new ArrayList<>();
        for (Step s : flow.steps()) {
            Set<String> raw = new LinkedHashSet<>();
            String basis = s.source().name();
            Map<String, String> excluded = new LinkedHashMap<>();
            boolean scoped = false;
            switch (s.source()) {
                case APPLICANT -> raw.add(applicant);
                case OWNER -> {
                    if (owner != null) raw.add(owner);
                }
                case PERSON -> raw.add(s.ref());
                case GROUP -> {
                    Group g = ctx.groups().get(s.ref());
                    if (g != null) raw.addAll(g.members());
                }
                case ROLE ->
                        ctx.people().values().stream()
                                .filter(p -> p.role().equals(s.ref()))
                                .forEach(p -> raw.add(p.id()));
                case PRIMARY, CURRENT, ORGANIZATION -> {
                    var primary =
                            who.memberships().stream()
                                    .filter(Assignment::primary)
                                    .map(Assignment::org)
                                    .distinct()
                                    .toList();
                    String org =
                            s.source() == Source.PRIMARY
                                    ? (primary.size() == 1 ? primary.getFirst() : null)
                                    : s.source() == Source.CURRENT ? current : s.ref();
                    scoped = true;
                    basis += " / " + (text(org, 100) ? org : "所属未確定") + " / " + orEmpty(s.title());
                    for (Person p : ctx.people().values())
                        for (Assignment m : p.memberships()) {
                            if (m.org().equals(org)
                                    && (orEmpty(s.title()).isBlank()
                                            || s.title().equals(m.title()))) {
                                if (s.kind() == Kind.APPROVE && !m.approve()) {
                                    if (!raw.contains(p.id())) excluded.put(p.id(), "対象組織の承認権限なし");
                                } else {
                                    raw.add(p.id());
                                    excluded.remove(p.id());
                                }
                            }
                        }
                }
            }
            if (!scoped && text(s.ref(), 100)) basis += " / " + s.ref();
            for (String id : raw) {
                Person person = ctx.people().get(id);
                if (person == null) excluded.put(id, "在籍・所属なし");
                else if (s.kind() == Kind.APPROVE) {
                    if (id.equals(applicant) && !flow.selfApproval()) excluded.put(id, "自己承認禁止");
                    else if (!person.approver()) excluded.put(id, "承認権限なし");
                }
            }
            raw.removeAll(excluded.keySet());
            route.add(
                    new Choice(
                            route.size(),
                            List.copyOf(raw),
                            excluded,
                            s.highOnly() && !high,
                            basis));
        }
        return route;
    }

    static Preview preview(
            Flow f, Context ctx, String id, String current, boolean high, String owner) {
        validate(f, true);
        var warnings = new ArrayList<Problem>();
        for (Person p : ctx.people().values()) {
            var orgs = new LinkedHashSet<String>();
            orgs.add("");
            p.memberships().forEach(m -> orgs.add(m.org()));
            for (String org : orgs)
                for (boolean risk : List.of(false, true)) {
                    for (Choice c : resolve(f, ctx, p.id(), org, risk, owner)) {
                        if (!c.skipped() && c.people().isEmpty()) {
                            String reason =
                                    c.excluded().isEmpty()
                                            ? "条件に該当する処理者なし"
                                            : String.join("、", c.excluded().values());
                            if (f.steps().get(c.index()).source() == Source.OWNER && owner == null)
                                reason = "申請対象の選択後に判定";
                            warnings.add(new Problem(p.id(), org, risk, c.index(), reason));
                        }
                    }
                }
        }
        return new Preview(resolve(f, ctx, id, current, high, owner), warnings);
    }
}
