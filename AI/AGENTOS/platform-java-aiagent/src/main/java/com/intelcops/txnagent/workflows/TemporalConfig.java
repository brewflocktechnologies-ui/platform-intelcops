package com.intelcops.txnagent.workflows;

import com.intelcops.txnagent.config.AppProperties;
import com.intelcops.txnagent.evaluation.EvaluationActivities;
import com.intelcops.txnagent.evaluation.EvaluationWorkflowImpl;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import io.temporal.worker.WorkerFactory;
import io.temporal.worker.WorkerOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;

import java.util.concurrent.TimeUnit;

@Configuration
public class TemporalConfig {
    private static final Logger log = LoggerFactory.getLogger(TemporalConfig.class);
    public static final String INTERACTIVE = "txn-interactive", BACKGROUND = "txn-background", KNOWLEDGE = "txn-knowledge", EVALUATION = "txn-evaluation";

    @Bean(destroyMethod = "shutdown")
    WorkflowServiceStubs workflowServiceStubs(AppProperties props) {
        return WorkflowServiceStubs.newServiceStubs(WorkflowServiceStubsOptions.newBuilder().setTarget(props.temporal().target()).build());
    }

    @Bean
    WorkflowClient workflowClient(WorkflowServiceStubs stubs, AppProperties props) {
        return WorkflowClient.newInstance(stubs, WorkflowClientOptions.newBuilder().setNamespace(props.temporal().namespace()).build());
    }

    /** Workers exist only in the worker role, so API and worker scale and deploy independently from one image. */
    @Configuration
    @Profile("worker")
    static class Workers {
        private final WorkerFactory factory;
        private final WorkflowClient client;

        Workers(WorkflowClient client, AppProperties props, InvestigationActivities investigation, Knowledge.KnowledgeActivities knowledge, EvaluationActivities evaluation) {
            this.client = client;
            factory = WorkerFactory.newInstance(client);
            int parallel = Math.max(2, props.limits().maxParallelTasks() * 2);
            // Separate queues: a burst of background or evaluation work cannot starve interactive investigations.
            for (String queue : new String[]{INTERACTIVE, BACKGROUND, EVALUATION}) {
                var w = factory.newWorker(queue, WorkerOptions.newBuilder().setMaxConcurrentActivityExecutionSize(parallel * 2)
                        .setMaxConcurrentWorkflowTaskExecutionSize(parallel * 2).build());
                w.registerWorkflowImplementationTypes(InvestigationWorkflowImpl.class);
                w.registerActivitiesImplementations(investigation);
                if (queue.equals(EVALUATION)) {
                    w.registerWorkflowImplementationTypes(EvaluationWorkflowImpl.class);
                    w.registerActivitiesImplementations(evaluation);
                }
            }
            var k = factory.newWorker(KNOWLEDGE);
            k.registerWorkflowImplementationTypes(Knowledge.KnowledgeWorkflowImpl.class);
            k.registerActivitiesImplementations(knowledge);
        }

        @EventListener(ApplicationReadyEvent.class)
        void start() {
            factory.start();
            log.info("Temporal workers started on queues {}, {}, {}, {}", INTERACTIVE, BACKGROUND, KNOWLEDGE, EVALUATION);
            // Index the curated knowledge base on start. The upsert is idempotent, so every worker replica may do this.
            try {
                WorkflowClient.start(client.newWorkflowStub(Knowledge.KnowledgeWorkflow.class, io.temporal.client.WorkflowOptions.newBuilder()
                        .setWorkflowId("knowledge-ingest-" + java.util.UUID.randomUUID()).setTaskQueue(KNOWLEDGE).build())::ingest);
            } catch (RuntimeException e) {
                log.warn("Knowledge ingestion could not be scheduled: {}", e.getMessage());
            }
        }

        /** Graceful shutdown: stop polling, let in-flight activities finish, then exit. Unfinished work is retried by Temporal. */
        @jakarta.annotation.PreDestroy
        void stop() {
            factory.shutdown();
            factory.awaitTermination(20, TimeUnit.SECONDS);
        }
    }
}
