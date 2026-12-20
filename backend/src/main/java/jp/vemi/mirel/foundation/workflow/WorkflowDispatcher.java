package jp.vemi.mirel.foundation.workflow;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;
import static jp.vemi.mirel.foundation.workflow.WorkflowOperation.*;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.concurrent.*;

/**
 * Claim a committed outbox entry under lock. A lost response must be reconciled, never blindly
 * resent.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class WorkflowDispatcher implements SmartLifecycle {
    private final WorkflowStore store;
    private final WorkflowService service;
    private final TransactionTemplate transaction;
    private volatile ScheduledExecutorService worker;

    @Override
    public void start() {
        worker =
                Executors.newSingleThreadScheduledExecutor(
                        Thread.ofPlatform().daemon().name("workflow-delivery").factory());
        worker.scheduleWithFixedDelay(
                () -> {
                    try {
                        poll();
                    } catch (RuntimeException ex) {
                        log.error("Workflow polling failed: {}", ex.getClass().getSimpleName());
                    }
                },
                2,
                3,
                TimeUnit.SECONDS);
    }

    @Override
    public void stop() {
        if (worker != null) worker.shutdown();
    }

    @Override
    public boolean isRunning() {
        return worker != null && !worker.isShutdown();
    }

    static Execution request(String tenant, WorkflowCase c) {
        return new Execution(
                tenant,
                c.applicant,
                c.id,
                c.executionId,
                c.flow().operation(),
                c.revision().target(),
                c.revision().input().answers());
    }

    void poll() {
        for (var row :
                store.rows.findTop20ByDispatchAndModifiedBeforeOrderByModified(
                        "RUNNING", Instant.now().minusSeconds(180)))
            finish(row, new Outcome(Job.UNKNOWN, "応答を確認できません。結果を照会してください"));
        for (var candidate : store.rows.findTop20ByDispatchOrderByModified("READY")) {
            var claimed =
                    transaction.execute(
                            tx -> {
                                var row = store.rows.lock(candidate.id).orElseThrow();
                                var c = store.read(row, WorkflowCase.class);
                                if (c.job != Job.READY || c.status != Status.APPROVED) return null;
                                c.job = Job.RUNNING;
                                c.attempts++;
                                return store.save(row, c);
                            });
            if (claimed == null) continue;
            var c = store.read(claimed, WorkflowCase.class);
            Outcome outcome;
            try {
                outcome = service.handler(c.flow().operation()).execute(request(claimed.tenant, c));
                if (outcome.job() != Job.FAILED
                        && outcome.job() != Job.SUCCEEDED
                        && outcome.job() != Job.UNKNOWN) throw new IllegalStateException();
            } catch (RuntimeException ex) {
                outcome = new Outcome(Job.UNKNOWN, "業務処理の結果を照会してください");
            }
            finish(claimed, outcome);
        }
    }

    private void finish(WorkflowRow claim, Outcome outcome) {
        transaction.executeWithoutResult(
                tx -> {
                    var row = store.rows.lock(claim.id).orElseThrow();
                    var c = store.read(row, WorkflowCase.class);
                    if (c.job != Job.RUNNING
                            || c.attempts != store.read(claim, WorkflowCase.class).attempts) return;
                    c.job = outcome.job();
                    c.result = outcome.detail();
                    c.event("system", c.result, c.step, null);
                    store.save(row, c);
                });
    }
}
