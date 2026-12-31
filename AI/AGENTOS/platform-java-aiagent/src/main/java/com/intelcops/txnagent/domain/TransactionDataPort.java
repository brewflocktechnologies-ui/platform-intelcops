package com.intelcops.txnagent.domain;

import com.intelcops.txnagent.domain.Model.*;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Read-only boundary to the transaction source of truth. The local implementation is PostgreSQL;
 * a future OracleTransactionAdapter (read replica or query service) implements this same interface,
 * so tools and domain services never change. See docs/architecture/data-architecture.md.
 */
public interface TransactionDataPort {
    Optional<Txn> findTransaction(String tenantId, String transactionId);

    /** Applies every TxnQuery filter except exceptionCode and paging (those are applied by the domain service). */
    List<Txn> search(String tenantId, TxnQuery query, int hardLimit);

    List<TxnEvent> events(String tenantId, Collection<String> transactionIds);

    List<RelatedTxn> related(String tenantId, String transactionId);

    /** Events whose transaction_id has no transaction record. */
    List<TxnEvent> orphanEvents(String tenantId);

    long countEvents(String tenantId);

    List<LifecycleRule> lifecycleRules();
}
