package jp.vemi.mirel.foundation.workflow;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.persistence.EntityManagerFactory;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.function.Supplier;

@SpringJUnitConfig(WorkflowIntegrationTest.Config.class)
class WorkflowIntegrationTest {
    // Register only through @SpringJUnitConfig. Application component scans must not pick up this H2 factory.
    @EnableJpaRepositories(basePackageClasses = WorkflowRepository.class)
    static class Config {
        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory() {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(
                    new DriverManagerDataSource("jdbc:h2:mem:wf;DB_CLOSE_DELAY=-1", "sa", ""));
            var vendor = new HibernateJpaVendorAdapter();
            vendor.setGenerateDdl(true);
            factory.setJpaVendorAdapter(vendor);
            factory.setPackagesToScan(Workflow.class.getPackageName());
            return factory;
        }

        @Bean
        JpaTransactionManager transactionManager(EntityManagerFactory factory) {
            return new JpaTransactionManager(factory);
        }
    }

    @Autowired WorkflowRepository repository;
    @Autowired JpaTransactionManager manager;
    TransactionTemplate tx;
    WorkflowService service;
    WorkflowDispatcher dispatcher;
    WorkflowOperation plugin;
    WorkflowConfirmation confirmation;
    WorkflowDirectory directory;
    final Actor admin = new Actor("tenant", "a", true);
    final Actor bob = new Actor("tenant", "b", false);
    final Actor eve = new Actor("tenant", "e", false);
    final ResourceRef pin = new ResourceRef("web", "/x", "261219A", "hash", null, "0");
    final Step approval = new Step("最終承認", Kind.APPROVE, Source.PERSON, "a", "", false, false);

    @BeforeEach
    void setup() {
        repository.deleteAll();
        tx = new TransactionTemplate(manager);
        var store = new WorkflowStore(repository, new ObjectMapper().findAndRegisterModules());
        directory = mock(WorkflowDirectory.class);
        confirmation = mock(WorkflowConfirmation.class);
        when(directory.people("tenant"))
                .thenReturn(
                        Map.of(
                                "a",
                                        new Person(
                                                "a",
                                                "A",
                                                "OWNER",
                                                List.of(
                                                        new Assignment(
                                                                "one", "開発", "課長", true, true))),
                                "b",
                                        new Person(
                                                "b",
                                                "B",
                                                "MEMBER",
                                                List.of(
                                                        new Assignment(
                                                                "one", "開発", "担当", true, false),
                                                        new Assignment(
                                                                "two", "運用", "担当", false, false))),
                                "e",
                                        new Person(
                                                "e",
                                                "E",
                                                "MEMBER",
                                                List.of(
                                                        new Assignment(
                                                                "two", "運用", "課長", true, true)))));
        plugin = mock(WorkflowOperation.class);
        when(plugin.operation()).thenReturn("sample");
        when(plugin.inspect("tenant", "b", pin)).thenReturn(new Target("x 261219A", "e", pin));
        service = new WorkflowService(store, directory, confirmation, List.of(plugin));
        dispatcher = new WorkflowDispatcher(store, service, tx);
    }

    <T> T call(Supplier<T> action) {
        return tx.execute(status -> action.get());
    }

    Flow flow(boolean connected, boolean check, Step... steps) {
        return new Flow(
                "申請",
                connected ? "sample" : "",
                List.of(steps),
                List.of(new Field("reason", "理由", Required.HIGH)),
                false,
                check,
                "内容を確認",
                false);
    }

    void apply(Flow f) {
        call(() -> service.change(admin, new Change("f", -1, f, true)));
    }

    Submission input(boolean connected) {
        return new Submission("f", 1, "件名", "two", false, Map.of(), connected ? pin : null);
    }

    Command start(Submission s) {
        return new Command(UUID.randomUUID(), Action.SUBMIT, null, -1, s, "", false, null, null);
    }

    Command action(WorkflowService.View v, Action a, boolean checked) {
        return new Command(
                UUID.randomUUID(),
                a,
                v.data().id,
                v.revision(),
                a == Action.RESUBMIT ? input(false) : null,
                "理由",
                checked,
                a == Action.READ ? 0 : null,
                null);
    }

    WorkflowService.View send(Actor actor, Command c) {
        return call(() -> service.perform(actor, c, false));
    }

    @Test
    void draftRevisionAndIsolation() {
        var f = flow(false, false, approval);
        var change = new Change("f", -1, f, false);
        assertThatThrownBy(() -> call(() -> service.change(bob, change)))
                .isInstanceOf(AccessDeniedException.class);
        var draft = call(() -> service.change(admin, change));
        assertThat(draft.value().edited()).isNotNull();
        assertThat(service.home(bob).forms()).isEmpty();
        assertThatThrownBy(() -> call(() -> service.change(admin, change)))
                .isInstanceOf(Invalid.class);
        call(() -> service.change(admin, new Change("f", draft.revision(), f, true)));
        var v = send(bob, start(input(false)));
        assertThat(service.home(eve).cases()).isEmpty();
        assertThatThrownBy(() -> service.detail(new Actor("other", "a", true), v.data().id))
                .isInstanceOf(Invalid.class);
        assertThatThrownBy(() -> service.detail(eve, v.data().id))
                .isInstanceOf(AccessDeniedException.class);
        var live = service.home(admin).designs().getFirst();
        call(
                () ->
                        service.change(
                                admin,
                                new Change(
                                        "f", live.revision(), flow(false, true, approval), true)));
        assertThatThrownBy(() -> send(bob, start(input(false)))).isInstanceOf(Invalid.class);
        var done = send(admin, action(v, Action.APPROVE, false));
        assertThat(done.data().status).isEqualTo(Status.APPROVED);
        assertThat(done.data().job).isEqualTo(Job.NONE);
        assertThat(done.data().history.getLast().check()).isNull();
    }

    @Test
    void requiredChecksEveryTimeAndResubmission() {
        apply(flow(false, true, approval, approval));
        var bad = new Submission("f", 1, "件名", "", true, Map.of(), null);
        assertThatThrownBy(() -> send(bob, start(bad))).hasMessageContaining("理由");
        var v = send(bob, start(input(false)));
        var returned = send(admin, action(v, Action.RETURN, false));
        var again = send(bob, action(returned, Action.RESUBMIT, false));
        assertThat(again.data().revisions).hasSize(2);
        var approve = action(again, Action.APPROVE, true);
        var one = send(admin, approve);
        assertThat(send(admin, approve).revision()).isEqualTo(one.revision());
        assertThatThrownBy(() -> send(admin, action(again, Action.APPROVE, true)))
                .isInstanceOf(Invalid.class);
        assertThatThrownBy(() -> send(admin, action(one, Action.APPROVE, false)))
                .isInstanceOf(Invalid.class);
        assertThat(send(admin, action(one, Action.APPROVE, true)).data().history)
                .filteredOn(e -> e.check() != null)
                .hasSize(2);
    }

    @Test
    void noDeliveryBeforeFinalAndRetryOnlyBusinessStep() {
        apply(
                flow(
                        true,
                        true,
                        new Step("自己確認", Kind.SELF, Source.APPLICANT, "", "", false, false),
                        new Step("関係者", Kind.CONFIRM, Source.OWNER, "", "", false, false),
                        new Step("回覧", Kind.NOTICE, Source.PERSON, "e", "", false, false),
                        approval));
        var cmd = start(input(true));
        var v = send(bob, cmd);
        assertThat(send(bob, cmd).data().history).hasSize(1);
        var verified = send(bob, action(v, Action.CONFIRM, false));
        var waiting = send(eve, action(verified, Action.CONFIRM, false));
        assertThat(waiting.data().notices).hasSize(1);
        dispatcher.poll();
        verify(plugin, never()).execute(any());
        var approved = send(admin, action(waiting, Action.APPROVE, true));
        var id = approved.data().id;
        var request = WorkflowDispatcher.request("tenant", approved.data());
        when(plugin.execute(request))
                .thenReturn(new WorkflowOperation.Outcome(Job.FAILED, "未反映"))
                .thenThrow(new IllegalStateException());
        dispatcher.poll();
        var failed = service.detail(admin, id);
        assertThat(failed.data().job).isEqualTo(Job.FAILED);
        assertThat(failed.data().status).isEqualTo(Status.APPROVED);
        send(admin, action(failed, Action.RETRY, false));
        dispatcher.poll();
        var unknown = service.detail(admin, id);
        assertThat(unknown.data().job).isEqualTo(Job.UNKNOWN);
        assertThatThrownBy(() -> send(admin, action(unknown, Action.RETRY, false)))
                .isInstanceOf(Invalid.class);
        when(plugin.query(request))
                .thenReturn(new WorkflowOperation.Outcome(Job.SUCCEEDED, "公開しました"));
        var done = send(admin, action(unknown, Action.QUERY, false));
        assertThat(done.data().job).isEqualTo(Job.SUCCEEDED);
        assertThat(send(eve, action(done, Action.READ, false)).data().notices.getFirst().read())
                .isTrue();
        dispatcher.poll();
        verify(plugin, times(2)).execute(request);
    }

    @Test
    void differentOrganizationsAndWarningsDoNotBlockApply() {
        var primary = new Step("主所属", Kind.APPROVE, Source.PRIMARY, "", "課長", false, false);
        var current = new Step("選択所属", Kind.APPROVE, Source.CURRENT, "", "課長", false, false);
        var f = flow(false, false, primary, current);
        var preview = service.simulate(admin, f, "b", "two", false, null);
        assertThat(preview.route().getFirst().people()).containsExactly("a");
        assertThat(preview.route().getLast().people()).containsExactly("e");
        assertThat(preview.warnings()).anyMatch(w -> w.applicant().equals("a"));
        apply(f);
        assertThatThrownBy(
                        () ->
                                send(
                                        admin,
                                        start(
                                                new Submission(
                                                        "f", 1, "件名", "one", false, Map.of(),
                                                        null))))
                .hasMessageContaining("自己承認");
        assertThat(send(bob, start(input(false))).data().step).isZero();
    }

    @Test
    void cancelReturnDenyNeverDeliverOrAllowPolicyBypass() {
        apply(flow(true, false, approval));
        var a = send(bob, start(input(true)));
        assertThatThrownBy(() -> call(() -> service.policy(admin, "sample", "ON", "OFF")))
                .isInstanceOf(Invalid.class);
        assertThatThrownBy(() -> send(eve, action(a, Action.APPROVE, false)))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(send(bob, action(a, Action.CANCEL, false)).data().status)
                .isEqualTo(Status.CANCELLED);
        var b = send(bob, start(input(true)));
        assertThat(send(admin, action(b, Action.DENY, false)).data().status)
                .isEqualTo(Status.DENIED);
        var c = send(bob, start(input(true)));
        assertThat(send(admin, action(c, Action.RETURN, false)).data().status)
                .isEqualTo(Status.RETURNED);
        dispatcher.poll();
        verify(plugin, never()).execute(any());
    }

    @Test
    void selfApprovalIsConfigurableAndOtpChallengeCannotCommit() {
        var f = new Flow("申請", "", List.of(approval), List.of(), true, false, "", true);
        apply(f);
        var c = start(new Submission("f", 1, "件名", "one", false, Map.of(), null));
        assertThat(call(() -> service.perform(admin, c, true))).isNull();
        assertThat(service.home(admin).cases()).isEmpty();
        verify(confirmation).check(admin, c, true);
        var pending = send(admin, c);
        verify(confirmation).check(admin, c, false);
        var approve = action(pending, Action.APPROVE, false);
        assertThat(send(admin, approve).data().status).isEqualTo(Status.APPROVED);
        verify(confirmation).check(admin, approve, false);
    }

    @Test
    void groupUnanimityAndHighOnlyStep() {
        tx.executeWithoutResult(
                status -> service.group(admin, "group", new Group("審査", List.of("a", "e"))));
        apply(
                flow(
                        false,
                        false,
                        new Step("追加確認", Kind.CONFIRM, Source.APPLICANT, "", "", false, true),
                        new Step("合議", Kind.APPROVE, Source.GROUP, "group", "", true, false)));
        var low = send(bob, start(input(false)));
        assertThat(low.data().step).isOne();
        var one = send(admin, action(low, Action.APPROVE, false));
        assertThat(one.data().status).isEqualTo(Status.PENDING);
        assertThatThrownBy(() -> send(admin, action(one, Action.APPROVE, false)))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(send(eve, action(one, Action.APPROVE, false)).data().status)
                .isEqualTo(Status.APPROVED);
        var high =
                send(
                        bob,
                        start(
                                new Submission(
                                        "f", 1, "件名", "two", true, Map.of("reason", "変更"), null)));
        assertThat(high.data().step).isZero();
    }

    @Test
    void bindingRequiresAnInstalledOperationAndAnAppliedFlowForThisTenant() {
        var f = flow(true, false, approval);
        assertThat(service.connected(bob, "sample")).isFalse();
        apply(f);
        assertThat(service.connected(bob, "sample")).isTrue();
        assertThat(service.connected(new Actor("other", "b", false), "sample")).isFalse();
        assertThat(service.connected(bob, "missing")).isFalse();
    }

    @Test
    void unavailablePluginCannotBeAppliedAndNewBindingReplacesOldForNewSubmissions() {
        var missing =
                new Flow("申請", "missing", List.of(approval), List.of(), false, false, "", false);
        assertThatThrownBy(() -> apply(missing)).hasMessageContaining("未接続");
        var f = flow(true, false, approval);
        apply(f);
        var v = send(bob, start(input(true)));
        call(() -> service.change(admin, new Change("new", -1, f, true)));
        assertThatThrownBy(() -> send(bob, start(input(true)))).hasMessageContaining("適用先");
        assertThat(send(admin, action(v, Action.APPROVE, false)).data().job).isEqualTo(Job.READY);
    }

    @Test
    void simultaneousDecisionsOnlyAdvanceOnce() throws Exception {
        apply(flow(false, false, approval, approval));
        var v = send(bob, start(input(false)));
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<Boolean> attempt =
                () -> {
                    barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    try {
                        send(admin, action(v, Action.APPROVE, false));
                        return true;
                    } catch (Invalid conflict) {
                        return false;
                    }
                };
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a = pool.submit(attempt);
            var b = pool.submit(attempt);
            assertThat(List.of(a.get(), b.get())).containsExactlyInAnyOrder(true, false);
        }
        assertThat(service.detail(admin, v.data().id).data().step).isOne();
    }
}
