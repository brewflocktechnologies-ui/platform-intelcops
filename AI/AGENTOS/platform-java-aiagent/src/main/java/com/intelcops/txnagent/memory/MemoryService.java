package com.intelcops.txnagent.memory;

import com.intelcops.txnagent.config.AppProperties;
import com.intelcops.txnagent.config.UserContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Session, episodic and semantic memory on PostgreSQL + pgvector. (Procedural memory is the playbook registry.)
 * Only APPROVED items are ever retrieved; nothing the model or a user writes becomes trusted without review.
 */
@Service
public class MemoryService {
    static final int DIM = 256;
    public static final String SHARED = "*";

    public record Item(UUID id, String type, String title, String content, String source, String sourceRef, String status,
                       String classification, Instant createdAt, Double score) {}

    public record Turn(String role, String content) {}

    private final JdbcClient jdbc;
    private final AppProperties props;

    public MemoryService(JdbcClient jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    // ---- session memory -------------------------------------------------------------------------------------------

    public void appendTurn(UserContext user, String sessionId, String role, String content) {
        jdbc.sql("DELETE FROM session_messages WHERE expires_at < now()").update();
        jdbc.sql("INSERT INTO session_messages (tenant_id, user_id, session_id, role, content, expires_at) VALUES (?, ?, ?, ?, ?, ?)")
                .params(user.tenantId(), user.userId(), sessionId, role, content,
                        Timestamp.from(Instant.now().plus(props.memory().sessionTtl()))).update();
    }

    /**
     * Recent turns for exactly this tenant + user + session. Compaction: only the newest N turns are kept and each
     * is clipped. ponytail: clip-and-drop, not summarisation; add a summarising step if sessions grow long.
     */
    public List<Turn> recentTurns(UserContext user, String sessionId) {
        List<Turn> turns = new ArrayList<>(jdbc.sql("SELECT role, content FROM session_messages WHERE tenant_id = ? AND user_id = ? AND session_id = ? "
                        + "AND expires_at > now() ORDER BY id DESC LIMIT ?")
                .params(user.tenantId(), user.userId(), sessionId, props.memory().sessionMaxMessages())
                .query((rs, i) -> new Turn(rs.getString(1), clip(rs.getString(2), 600))).list());
        Collections.reverse(turns);
        return turns;
    }

    // ---- semantic + episodic memory ---------------------------------------------------------------------------------

    /** Vector search over approved items the caller is scoped for, in the caller's tenant or the shared space. */
    public List<Item> search(UserContext user, String query, int limit) {
        return jdbc.sql("SELECT id, memory_type, title, content, source, source_ref, status, classification, created_at, "
                        + "1 - (embedding <=> CAST(:q AS vector)) AS score FROM memory_items "
                        + "WHERE status = 'APPROVED' AND tenant_id IN (:tenant, '*') AND required_scope IN (:scopes) "
                        + "ORDER BY embedding <=> CAST(:q AS vector) LIMIT :limit")
                .param("q", vector(query)).param("tenant", user.tenantId()).param("scopes", user.scopes().isEmpty() ? Set.of("") : user.scopes())
                .param("limit", limit).query(MemoryService::map).list();
    }

    public List<Item> list(UserContext user, String status) {
        return jdbc.sql("SELECT id, memory_type, title, content, source, source_ref, status, classification, created_at, NULL::float8 AS score "
                        + "FROM memory_items WHERE tenant_id IN (?, '*') AND status <> 'DELETED' AND (?::text IS NULL OR status = ?) ORDER BY memory_type, title")
                .params(user.tenantId(), status, status).query(MemoryService::map).list();
    }

    /** Idempotent upsert keyed by provenance (tenant, source, source_ref). */
    public void upsert(String tenant, String type, String title, String content, String source, String sourceRef, String status, String reviewedBy) {
        jdbc.sql("INSERT INTO memory_items (id, tenant_id, memory_type, title, content, source, source_ref, status, reviewed_by, embedding) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::vector) ON CONFLICT (tenant_id, source, source_ref) DO UPDATE SET "
                        + "title = EXCLUDED.title, content = EXCLUDED.content, embedding = EXCLUDED.embedding, updated_at = now() "
                        + "WHERE memory_items.status <> 'DELETED' AND memory_items.content <> EXCLUDED.content")
                .params(UUID.randomUUID(), tenant, type, title, content, source, sourceRef, status, reviewedBy, vector(title + " " + content)).update();
    }

    /** A completed investigation is only ever *proposed* as episodic memory; an administrator must approve it. */
    public void proposeEpisode(UserContext user, String investigationId, String question, String summary) {
        upsert(user.tenantId(), "EPISODIC", clip(question, 120), summary, "investigation", investigationId, "PENDING_REVIEW", null);
    }

    public boolean review(UserContext admin, UUID id, String status) {
        if (!Set.of("APPROVED", "REJECTED", "DELETED").contains(status)) throw new IllegalArgumentException("status must be APPROVED, REJECTED or DELETED");
        return jdbc.sql("UPDATE memory_items SET status = ?, reviewed_by = ?, updated_at = now() WHERE id = ? AND tenant_id = ?")
                .params(status, admin.userId(), id, admin.tenantId()).update() == 1;
    }

    /** Loads the curated markdown knowledge base: one item per "## " section. Repository files are the trusted source. */
    @Transactional
    public int ingestKnowledge() throws IOException {
        int count = 0;
        try (Stream<Path> files = Files.list(Path.of(props.paths().knowledge()))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".md")).sorted().toList()) {
                String doc = Files.readString(file), docTitle = file.getFileName().toString();
                for (String section : doc.split("(?m)^## ")) {
                    if (section.isBlank()) continue;
                    String[] parts = section.split("\n", 2);
                    String title = parts[0].replaceFirst("^#\\s*", "").trim();
                    if (parts.length < 2 || parts[1].isBlank()) { docTitle = title; continue; }
                    upsert(SHARED, "SEMANTIC", docTitle + ": " + title, parts[1].trim(), "knowledge-file",
                            file.getFileName() + "#" + title.toLowerCase().replaceAll("[^a-z0-9]+", "-"), "APPROVED", "repository");
                    count++;
                }
            }
        }
        return count;
    }

    private static Item map(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        Object score = rs.getObject("score");
        return new Item(rs.getObject("id", UUID.class), rs.getString("memory_type"), rs.getString("title"), rs.getString("content"),
                rs.getString("source"), rs.getString("source_ref"), rs.getString("status"), rs.getString("classification"),
                rs.getTimestamp("created_at").toInstant(), score == null ? null : Math.round(((Number) score).doubleValue() * 1000) / 1000.0);
    }

    public static String clip(String s, int max) { return s == null || s.length() <= max ? s : s.substring(0, max) + "…"; }

    /**
     * ponytail: feature-hashed bag-of-words embedding (unigrams + bigrams, signed, L2-normalised). It needs no
     * embedding model, so the demo works offline and with Claude only. Lexical, not semantic: swap this one method
     * for an embedding model behind LiteLLM (and re-run ingestion) when recall matters.
     */
    static String vector(String text) {
        double[] v = new double[DIM];
        List<String> tokens = Arrays.stream(text.toLowerCase().split("[^a-z0-9]+")).filter(t -> t.length() > 2)
                .map(t -> t.endsWith("s") && t.length() > 4 ? t.substring(0, t.length() - 1) : t).toList();
        for (int i = 0; i < tokens.size(); i++) {
            add(v, tokens.get(i), 1.0);
            if (i + 1 < tokens.size()) add(v, tokens.get(i) + "_" + tokens.get(i + 1), 0.5);
        }
        double norm = Math.sqrt(Arrays.stream(v).map(x -> x * x).sum());
        if (norm == 0) { v[0] = 1; norm = 1; }
        final double n = norm;
        return Arrays.stream(v).mapToObj(x -> String.format(Locale.ROOT, "%.5f", x / n)).collect(Collectors.joining(",", "[", "]"));
    }

    private static void add(double[] v, String token, double weight) {
        int h = token.hashCode();
        v[Math.floorMod(h, DIM)] += ((h >>> 16) & 1) == 0 ? weight : -weight;
    }
}
