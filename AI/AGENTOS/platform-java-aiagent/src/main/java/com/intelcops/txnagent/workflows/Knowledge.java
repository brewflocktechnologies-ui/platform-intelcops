package com.intelcops.txnagent.workflows;

import com.intelcops.txnagent.memory.MemoryService;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityOptions;
import io.temporal.workflow.Workflow;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;

/** Knowledge ingestion on its own task queue, so re-indexing never competes with investigations. */
public final class Knowledge {
    private Knowledge() {}

    @WorkflowInterface
    public interface KnowledgeWorkflow {
        @WorkflowMethod
        int ingest();
    }

    @ActivityInterface
    public interface KnowledgeActivities {
        int ingestKnowledge();
    }

    public static class KnowledgeWorkflowImpl implements KnowledgeWorkflow {
        private final KnowledgeActivities acts = Workflow.newActivityStub(KnowledgeActivities.class,
                ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofMinutes(2)).build());

        @Override
        public int ingest() { return acts.ingestKnowledge(); }
    }

    @Component
    public static class KnowledgeActivitiesImpl implements KnowledgeActivities {
        private final MemoryService memory;

        public KnowledgeActivitiesImpl(MemoryService memory) { this.memory = memory; }

        @Override
        public int ingestKnowledge() {
            try { return memory.ingestKnowledge(); } catch (IOException e) { throw new UncheckedIOException(e); }
        }
    }
}
