package jp.vemi.mirel.foundation.workflow;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import jp.vemi.mirel.foundation.abst.dao.repository.*;
import jp.vemi.mirel.foundation.feature.tenant.dto.TenantStatus;
import jp.vemi.mirel.foundation.organization.model.PositionType;
import jp.vemi.mirel.foundation.organization.repository.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.*;

@Component
@RequiredArgsConstructor
public class WorkflowDirectory {
    private final UserTenantRepository links;
    private final TenantRepository tenants;
    private final UserRepository users;
    private final SystemUserRepository accounts;
    private final OrganizationRepository organizations;
    private final UserOrganizationRepository assignments;

    public Actor actor(String tenant, String id) {
        allow(
                tenants.findById(tenant)
                        .filter(
                                t ->
                                        Boolean.TRUE.equals(t.getIsActive())
                                                && Boolean.FALSE.equals(t.getDeleteFlag())
                                                && t.getStatus() == TenantStatus.ACTIVE)
                        .isPresent());
        var link =
                links.findByUserIdAndTenantId(id, tenant)
                        .filter(l -> l.getLeftAt() == null && memberRole(l.getRoleInTenant()));
        allow(link.isPresent());
        allow(
                users.findById(id)
                        .filter(
                                u ->
                                        Boolean.TRUE.equals(u.getIsActive())
                                                && Boolean.FALSE.equals(u.getDeleteFlag())
                                                && u.getSystemUserId() != null)
                        .flatMap(u -> accounts.findById(u.getSystemUserId()))
                        .filter(
                                a ->
                                        Boolean.TRUE.equals(a.getIsActive())
                                                && Boolean.FALSE.equals(a.getAccountLocked()))
                        .isPresent());
        return new Actor(tenant, id, managerRole(link.get().getRoleInTenant()));
    }

    String email(Actor actor) {
        return users.findById(actor.id())
                .flatMap(u -> accounts.findById(u.getSystemUserId()))
                .filter(a -> Boolean.TRUE.equals(a.getEmailVerified()))
                .map(a -> a.getEmail())
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> new Invalid("本人確認には確認済みメールアドレスが必要です"));
    }

    private boolean active(LocalDate start, LocalDate end, LocalDate now) {
        return (start == null || !start.isAfter(now)) && (end == null || !end.isBefore(now));
    }

    Map<String, Person> people(String tenant) {
        var roles = new TreeMap<String, String>();
        for (var link : links.findByTenantId(tenant))
            if (memberRole(link.getRoleInTenant()))
                roles.put(link.getUserId(), link.getRoleInTenant());
        var orgs = new HashMap<String, String>();
        var now = LocalDate.now();
        for (var o : organizations.findByTenantIdAndIsActiveTrue(tenant))
            if (Boolean.FALSE.equals(o.getDeleteFlag())
                    && active(o.getStartDate(), o.getEndDate(), now))
                orgs.put(o.getId(), o.getName());
        var byUser = new HashMap<String, List<Assignment>>();
        if (!orgs.isEmpty())
            for (var m : assignments.findByOrganizationIdIn(new ArrayList<>(orgs.keySet()))) {
                if (!Boolean.FALSE.equals(m.getDeleteFlag())
                        || !active(m.getStartDate(), m.getEndDate(), now)) continue;
                byUser.computeIfAbsent(m.getUserId(), k -> new ArrayList<>())
                        .add(
                                new Assignment(
                                        m.getOrganizationId(),
                                        orgs.get(m.getOrganizationId()),
                                        m.getJobTitle(),
                                        m.getPositionType() == PositionType.PRIMARY,
                                        Boolean.TRUE.equals(m.getCanApprove())));
            }
        var out = new TreeMap<String, Person>();
        var people = users.findAllById(roles.keySet());
        Set<UUID> enabled = new HashSet<>();
        for (var a :
                accounts.findAllById(
                        people.stream()
                                .map(u -> u.getSystemUserId())
                                .filter(Objects::nonNull)
                                .toList()))
            if (Boolean.TRUE.equals(a.getIsActive()) && Boolean.FALSE.equals(a.getAccountLocked()))
                enabled.add(a.getId());
        for (var u : people)
            if (Boolean.TRUE.equals(u.getIsActive())
                    && Boolean.FALSE.equals(u.getDeleteFlag())
                    && enabled.contains(u.getSystemUserId())) {
                String id = u.getUserId();
                out.put(
                        id,
                        new Person(
                                id,
                                Objects.toString(u.getDisplayName(), id),
                                roles.get(id),
                                byUser.getOrDefault(id, List.of())));
            }
        return out;
    }
}
