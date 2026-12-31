package com.intelcops.txnagent.persistence;

import com.intelcops.txnagent.domain.Model.*;
import com.intelcops.txnagent.domain.TransactionDataPort;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/** Local simulator of the transaction source of truth. Parameterised SQL only; the LLM never supplies SQL. */
@Repository
public class PostgresTransactionAdapter implements TransactionDataPort {
    private static final String TXN_COLS = "t.transaction_id, t.original_transaction_id, t.root_transaction_id, t.correlation_id, "
            + "t.merchant_id, t.merchant_name, t.acquirer_id, t.payment_rail, t.amount, t.currency, t.transaction_status, "
            + "t.created_at, t.source_system, t.customer_reference_masked";
    static final RowMapper<Txn> TXN = (rs, i) -> new Txn(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
            rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getBigDecimal(9), rs.getString(10).trim(),
            rs.getString(11), rs.getTimestamp(12).toInstant(), rs.getString(13), rs.getString(14));
    static final RowMapper<TxnEvent> EVENT = (rs, i) -> new TxnEvent(rs.getString("event_id"), rs.getString("transaction_id"),
            rs.getString("event_type"), rs.getString("event_status"), rs.getTimestamp("event_timestamp").toInstant(),
            rs.getTimestamp("ingestion_timestamp").toInstant(), rs.getBigDecimal("amount"),
            rs.getString("currency") == null ? null : rs.getString("currency").trim(), rs.getString("response_code"),
            rs.getString("source_system"), rs.getString("correlation_id"), rs.getString("description"));

    private final JdbcClient jdbc;

    public PostgresTransactionAdapter(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override
    public Optional<Txn> findTransaction(String tenantId, String transactionId) {
        return jdbc.sql("SELECT " + TXN_COLS + " FROM transactions t WHERE t.tenant_id = ? AND t.transaction_id = ?")
                .params(tenantId, transactionId).query(TXN).optional();
    }

    @Override
    public List<Txn> search(String tenantId, TxnQuery q, int hardLimit) {
        StringBuilder sql = new StringBuilder("SELECT " + TXN_COLS + " FROM transactions t WHERE t.tenant_id = :tenant");
        Map<String, Object> p = new HashMap<>(Map.of("tenant", tenantId, "limit", hardLimit));
        if (q != null) {
            like(sql, p, "t.transaction_id", "id", q.transactionId());
            if (has(q.merchant())) {
                sql.append(" AND (t.merchant_name ILIKE :merchant OR t.merchant_id ILIKE :merchant)");
                p.put("merchant", "%" + q.merchant() + "%");
            }
            eq(sql, p, "t.acquirer_id", "acquirer", q.acquirerId());
            eq(sql, p, "t.payment_rail", "rail", q.paymentRail());
            eq(sql, p, "t.transaction_status", "status", q.status());
            if (has(q.eventType())) {
                sql.append(" AND EXISTS (SELECT 1 FROM transaction_events e WHERE e.transaction_id = t.transaction_id AND upper(e.event_type) = upper(:eventType))");
                p.put("eventType", q.eventType());
            }
            if (q.minAmount() != null) { sql.append(" AND t.amount >= :minAmount"); p.put("minAmount", q.minAmount()); }
            if (q.maxAmount() != null) { sql.append(" AND t.amount <= :maxAmount"); p.put("maxAmount", q.maxAmount()); }
            if (q.from() != null) { sql.append(" AND t.created_at >= :from"); p.put("from", Timestamp.from(q.from())); }
            if (q.to() != null) { sql.append(" AND t.created_at <= :to"); p.put("to", Timestamp.from(q.to())); }
        }
        return jdbc.sql(sql.append(" ORDER BY t.created_at DESC, t.transaction_id LIMIT :limit").toString()).params(p).query(TXN).list();
    }

    @Override
    public List<TxnEvent> events(String tenantId, Collection<String> transactionIds) {
        if (transactionIds.isEmpty()) return List.of();
        return jdbc.sql("SELECT * FROM transaction_events WHERE tenant_id = :tenant AND transaction_id IN (:ids) ORDER BY event_timestamp, event_id")
                .param("tenant", tenantId).param("ids", transactionIds).query(EVENT).list();
    }

    @Override
    public List<RelatedTxn> related(String tenantId, String transactionId) {
        return jdbc.sql("SELECT " + TXN_COLS + ", r.relation_type FROM ("
                        + " SELECT related_transaction_id AS other, relation_type FROM related_transactions WHERE transaction_id = :id"
                        + " UNION SELECT transaction_id, relation_type FROM related_transactions WHERE related_transaction_id = :id) r"
                        + " JOIN transactions t ON t.transaction_id = r.other WHERE t.tenant_id = :tenant ORDER BY t.created_at")
                .param("id", transactionId).param("tenant", tenantId)
                .query((rs, i) -> new RelatedTxn(TXN.mapRow(rs, i), rs.getString("relation_type"))).list();
    }

    @Override
    public List<TxnEvent> orphanEvents(String tenantId) {
        return jdbc.sql("SELECT e.* FROM transaction_events e WHERE e.tenant_id = ? AND NOT EXISTS "
                + "(SELECT 1 FROM transactions t WHERE t.transaction_id = e.transaction_id) ORDER BY e.event_timestamp LIMIT 500")
                .param(tenantId).query(EVENT).list();
    }

    @Override
    public long countEvents(String tenantId) {
        return jdbc.sql("SELECT count(*) FROM transaction_events WHERE tenant_id = ?").param(tenantId).query(Long.class).single();
    }

    @Override
    public List<LifecycleRule> lifecycleRules() {
        return jdbc.sql("SELECT rule_id, from_stage, to_stage, sla_hours, severity, version FROM lifecycle_rules WHERE enabled")
                .query((rs, i) -> new LifecycleRule(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5), rs.getInt(6))).list();
    }

    private static boolean has(String s) { return s != null && !s.isBlank(); }

    private static void eq(StringBuilder sql, Map<String, Object> p, String col, String name, String value) {
        if (has(value)) { sql.append(" AND upper(").append(col).append(") = upper(:").append(name).append(")"); p.put(name, value.trim()); }
    }

    private static void like(StringBuilder sql, Map<String, Object> p, String col, String name, String value) {
        if (has(value)) { sql.append(" AND ").append(col).append(" ILIKE :").append(name); p.put(name, "%" + value.trim() + "%"); }
    }
}
