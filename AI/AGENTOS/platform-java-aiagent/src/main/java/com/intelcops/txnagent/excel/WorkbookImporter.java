package com.intelcops.txnagent.excel;

import com.intelcops.txnagent.domain.Model.Txn;
import com.intelcops.txnagent.domain.Model.TxnEvent;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Imports the Oracle-simulator workbook. The file is untrusted input: formulas are never evaluated, sizes are
 * capped, and every row is validated before it reaches the database. Money is BigDecimal (scale 2) throughout.
 */
@Service
public class WorkbookImporter {
    public static final String TRANSACTIONS_SHEET = "Transactions", EVENTS_SHEET = "Events";
    public static final List<String> TRANSACTION_HEADERS = List.of("transaction_id", "original_transaction_id",
            "root_transaction_id", "correlation_id", "merchant_id", "merchant_name", "acquirer_id", "payment_rail", "amount",
            "currency", "transaction_status", "created_at", "source_system", "customer_reference_masked");
    public static final List<String> EVENT_HEADERS = List.of("event_id", "transaction_id", "event_type", "event_status",
            "event_timestamp", "ingestion_timestamp", "amount", "currency", "response_code", "source_system", "correlation_id",
            "description");

    static final int MAX_ROWS_PER_SHEET = 50_000, MAX_ERRORS = 200, BATCH = 500, MAX_TEXT = 200;
    private static final Set<String> TXN_STATUSES = Set.of("AUTHORIZED", "DECLINED", "CAPTURED", "CLEARED", "SETTLED",
            "REVERSED", "REFUNDED", "FAILED");
    private static final Set<String> EVENT_TYPES = Set.of("AUTHORIZATION", "CAPTURE", "CLEARING", "SETTLEMENT", "REVERSAL", "REFUND");
    private static final Set<String> AUTH_STATUSES = Set.of("APPROVED", "DECLINED"), OTHER_STATUSES = Set.of("SUCCESS", "FAILED", "PENDING");
    private static final BigDecimal ROUNDING_NOISE = new BigDecimal("0.000000001");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record RowError(String sheet, int row, String column, String message) {}

    public record ImportResult(UUID batchId, String fileName, String status, int transactionsInserted, int transactionsUpdated,
                               int eventsInserted, int eventsUpdated, int unchangedRows, int invalidRows, int orphanEvents,
                               List<RowError> errors, String importedBy, Instant createdAt, String message) {}

    /** rejection != null means the file as a whole is unusable. Row maps give the Excel row number of each valid id. */
    public record Parsed(String rejection, List<Txn> transactions, List<TxnEvent> events, List<RowError> errors, int invalidRows,
                         Map<String, Integer> transactionRows, Map<String, Integer> eventRows) {}

    private final JdbcClient jdbc;
    private final JdbcTemplate template;

    public WorkbookImporter(JdbcClient jdbc, JdbcTemplate template) {
        this.jdbc = jdbc;
        this.template = template;
    }

    // ---------------------------------------------------------------- import

    @Transactional
    public ImportResult importWorkbook(String tenantId, String userId, String fileName, byte[] content) {
        String name = clean(fileName == null ? "" : fileName);
        name = name.isEmpty() ? "unknown" : name.substring(0, Math.min(name.length(), 255));
        byte[] bytes = content == null ? new byte[0] : content;
        String sha = sha256(bytes);

        if (!name.toLowerCase(Locale.ROOT).endsWith(".xlsx"))
            return reject(tenantId, userId, name, sha, "Only .xlsx workbooks are accepted", List.of());
        if (bytes.length == 0) return reject(tenantId, userId, name, sha, "File is empty", List.of());

        var original = jdbc.sql("SELECT batch_id, created_at FROM import_batches WHERE tenant_id = :t AND file_sha256 = :sha "
                        + "AND status = 'COMPLETED' ORDER BY created_at LIMIT 1").param("t", tenantId).param("sha", sha)
                .query((rs, i) -> rs.getObject("batch_id", UUID.class) + " (imported " + rs.getTimestamp("created_at").toInstant() + ")")
                .optional();
        if (original.isPresent())
            return save(tenantId, sha, new ImportResult(UUID.randomUUID(), name, "DUPLICATE", 0, 0, 0, 0, 0, 0, 0, List.of(), userId,
                    now(), "Identical file already imported as batch " + original.get() + "; nothing was written"));

        Parsed parsed = parse(bytes);
        if (parsed.rejection() != null) return reject(tenantId, userId, name, sha, parsed.rejection(), parsed.errors());

        UUID batchId = UUID.randomUUID();
        Instant createdAt = now();
        // The batch row must exist first: transactions and events reference it.
        save(tenantId, sha, new ImportResult(batchId, name, "COMPLETED", 0, 0, 0, 0, 0, 0, 0, List.of(), userId, createdAt, null));

        List<RowError> errors = new ArrayList<>(parsed.errors());
        int invalid = parsed.invalidRows(), unchanged = 0;

        // --- transactions
        Map<String, Existing<Txn>> existingTxns = new HashMap<>();
        chunks(parsed.transactions().stream().map(Txn::transactionId).toList(), ids ->
                jdbc.sql("SELECT * FROM transactions WHERE transaction_id IN (:ids)").param("ids", ids)
                        .query((rs, i) -> new Existing<>(rs.getString("tenant_id"), txn(rs)))
                        .list().forEach(e -> existingTxns.put(e.row().transactionId(), e)));
        List<Txn> txnWrites = new ArrayList<>();
        List<String> ownedTxnIds = new ArrayList<>();
        int txnInserted = 0, txnUpdated = 0;
        for (Txn t : parsed.transactions()) {
            Existing<Txn> e = existingTxns.get(t.transactionId());
            if (e != null && !e.tenantId().equals(tenantId)) {
                invalid++;
                addError(errors, new RowError(TRANSACTIONS_SHEET, parsed.transactionRows().get(t.transactionId()), "transaction_id",
                        "id belongs to another tenant"));
                continue;
            }
            ownedTxnIds.add(t.transactionId());
            if (e == null) txnInserted++;
            else if (e.row().equals(t)) { unchanged++; continue; }
            else txnUpdated++;
            txnWrites.add(t);
        }
        template.batchUpdate("""
                INSERT INTO transactions (transaction_id, tenant_id, original_transaction_id, root_transaction_id, correlation_id,
                  merchant_id, merchant_name, acquirer_id, payment_rail, amount, currency, transaction_status, created_at,
                  source_system, customer_reference_masked, import_batch_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT (transaction_id) DO UPDATE SET
                  original_transaction_id = EXCLUDED.original_transaction_id, root_transaction_id = EXCLUDED.root_transaction_id,
                  correlation_id = EXCLUDED.correlation_id, merchant_id = EXCLUDED.merchant_id, merchant_name = EXCLUDED.merchant_name,
                  acquirer_id = EXCLUDED.acquirer_id, payment_rail = EXCLUDED.payment_rail, amount = EXCLUDED.amount,
                  currency = EXCLUDED.currency, transaction_status = EXCLUDED.transaction_status, created_at = EXCLUDED.created_at,
                  source_system = EXCLUDED.source_system, customer_reference_masked = EXCLUDED.customer_reference_masked,
                  import_batch_id = EXCLUDED.import_batch_id
                WHERE transactions.tenant_id = EXCLUDED.tenant_id
                """, txnWrites, BATCH, (ps, t) -> bind(ps, t.transactionId(), tenantId, t.originalTransactionId(),
                t.rootTransactionId(), t.correlationId(), t.merchantId(), t.merchantName(), t.acquirerId(), t.paymentRail(),
                t.amount(), t.currency(), t.transactionStatus(), Timestamp.from(t.createdAt()), t.sourceSystem(),
                t.customerReferenceMasked(), batchId));

        // --- events
        Map<String, Existing<TxnEvent>> existingEvents = new HashMap<>();
        chunks(parsed.events().stream().map(TxnEvent::eventId).toList(), ids ->
                jdbc.sql("SELECT * FROM transaction_events WHERE event_id IN (:ids)").param("ids", ids)
                        .query((rs, i) -> new Existing<>(rs.getString("tenant_id"), event(rs)))
                        .list().forEach(e -> existingEvents.put(e.row().eventId(), e)));
        List<TxnEvent> eventWrites = new ArrayList<>(), ownedEvents = new ArrayList<>();
        int evInserted = 0, evUpdated = 0;
        for (TxnEvent ev : parsed.events()) {
            Existing<TxnEvent> e = existingEvents.get(ev.eventId());
            if (e != null && !e.tenantId().equals(tenantId)) {
                invalid++;
                addError(errors, new RowError(EVENTS_SHEET, parsed.eventRows().get(ev.eventId()), "event_id", "id belongs to another tenant"));
                continue;
            }
            ownedEvents.add(ev);
            if (e == null) evInserted++;
            else if (e.row().equals(ev)) { unchanged++; continue; }
            else evUpdated++;
            eventWrites.add(ev);
        }
        template.batchUpdate("""
                INSERT INTO transaction_events (event_id, tenant_id, transaction_id, event_type, event_status, event_timestamp,
                  ingestion_timestamp, amount, currency, response_code, source_system, correlation_id, description, import_batch_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT (event_id) DO UPDATE SET
                  transaction_id = EXCLUDED.transaction_id, event_type = EXCLUDED.event_type, event_status = EXCLUDED.event_status,
                  event_timestamp = EXCLUDED.event_timestamp, ingestion_timestamp = EXCLUDED.ingestion_timestamp,
                  amount = EXCLUDED.amount, currency = EXCLUDED.currency, response_code = EXCLUDED.response_code,
                  source_system = EXCLUDED.source_system, correlation_id = EXCLUDED.correlation_id,
                  description = EXCLUDED.description, import_batch_id = EXCLUDED.import_batch_id
                WHERE transaction_events.tenant_id = EXCLUDED.tenant_id
                """, eventWrites, BATCH, (ps, ev) -> bind(ps, ev.eventId(), tenantId, ev.transactionId(), ev.eventType(),
                ev.eventStatus(), Timestamp.from(ev.eventTimestamp()), Timestamp.from(ev.ingestionTimestamp()), ev.amount(),
                ev.currency(), ev.responseCode(), ev.sourceSystem(), ev.correlationId(), ev.description(), batchId));

        rebuildRelations(tenantId, ownedTxnIds);

        Set<String> known = new HashSet<>();
        chunks(ownedEvents.stream().map(TxnEvent::transactionId).distinct().toList(), ids ->
                known.addAll(jdbc.sql("SELECT transaction_id FROM transactions WHERE tenant_id = :t AND transaction_id IN (:ids)")
                        .param("t", tenantId).param("ids", ids).query(String.class).list()));
        int orphans = (int) ownedEvents.stream().filter(ev -> !known.contains(ev.transactionId())).count();

        ImportResult result = new ImportResult(batchId, name, "COMPLETED", txnInserted, txnUpdated, evInserted, evUpdated, unchanged,
                invalid, orphans, List.copyOf(errors), userId, createdAt,
                "Imported " + (txnInserted + txnUpdated) + " transaction(s) and " + (evInserted + evUpdated) + " event(s); "
                        + unchanged + " unchanged, " + invalid + " invalid, " + orphans + " orphan event(s)");
        jdbc.sql("""
                UPDATE import_batches SET transactions_inserted = :ti, transactions_updated = :tu, events_inserted = :ei,
                  events_updated = :eu, unchanged_rows = :un, invalid_rows = :inv, orphan_events = :orph, errors = CAST(:errors AS jsonb)
                WHERE batch_id = :id
                """).param("ti", txnInserted).param("tu", txnUpdated).param("ei", evInserted).param("eu", evUpdated)
                .param("un", unchanged).param("inv", invalid).param("orph", orphans)
                .param("errors", JSON.writeValueAsString(result.errors())).param("id", batchId).update();
        return result;
    }

    @Transactional(readOnly = true)
    public List<ImportResult> history(String tenantId, int limit) {
        return jdbc.sql("SELECT *, errors::text AS errors_json FROM import_batches WHERE tenant_id = :t ORDER BY created_at DESC LIMIT :n")
                .param("t", tenantId).param("n", Math.max(1, Math.min(limit, 100)))
                .query((rs, i) -> new ImportResult(rs.getObject("batch_id", UUID.class), rs.getString("file_name"), rs.getString("status"),
                        rs.getInt("transactions_inserted"), rs.getInt("transactions_updated"), rs.getInt("events_inserted"),
                        rs.getInt("events_updated"), rs.getInt("unchanged_rows"), rs.getInt("invalid_rows"), rs.getInt("orphan_events"),
                        JSON.readValue(rs.getString("errors_json"), new TypeReference<List<RowError>>() {}),
                        rs.getString("imported_by"), rs.getTimestamp("created_at").toInstant(), null))
                .list();
    }

    private record Existing<T>(String tenantId, T row) {}

    private ImportResult reject(String tenantId, String userId, String name, String sha, String reason, List<RowError> errors) {
        return save(tenantId, sha, new ImportResult(UUID.randomUUID(), name, "REJECTED", 0, 0, 0, 0, 0, 0, 0,
                List.copyOf(errors), userId, now(), "Rejected: " + reason));
    }

    private ImportResult save(String tenantId, String sha, ImportResult r) {
        jdbc.sql("""
                INSERT INTO import_batches (batch_id, tenant_id, file_name, file_sha256, status, errors, imported_by, created_at)
                VALUES (:id, :t, :name, :sha, :status, CAST(:errors AS jsonb), :by, :at)
                """).param("id", r.batchId()).param("t", tenantId).param("name", r.fileName()).param("sha", sha)
                .param("status", r.status()).param("errors", JSON.writeValueAsString(r.errors())).param("by", r.importedBy())
                .param("at", Timestamp.from(r.createdAt())).update();
        return r;
    }

    /** ORIGINAL and ROOT point from a transaction to its ancestor; CORRELATION is stored once, smaller id first. */
    private void rebuildRelations(String tenantId, List<String> transactionIds) {
        chunks(transactionIds, ids -> jdbc.sql("DELETE FROM related_transactions WHERE transaction_id IN (:ids) "
                + "OR (relation_type = 'CORRELATION' AND related_transaction_id IN (:ids))").param("ids", ids).update());
        chunks(transactionIds, ids -> {
            for (String[] link : new String[][]{{"ORIGINAL", "t.original_transaction_id", ""},
                    {"ROOT", "t.root_transaction_id", " AND t.root_transaction_id IS DISTINCT FROM t.original_transaction_id"}})
                jdbc.sql("INSERT INTO related_transactions (transaction_id, related_transaction_id, relation_type) "
                                + "SELECT t.transaction_id, o.transaction_id, '" + link[0] + "' FROM transactions t "
                                + "JOIN transactions o ON o.transaction_id = " + link[1] + " AND o.tenant_id = t.tenant_id "
                                + "WHERE t.tenant_id = :t AND t.transaction_id <> o.transaction_id" + link[2]
                                + " AND (t.transaction_id IN (:ids) OR o.transaction_id IN (:ids)) ON CONFLICT DO NOTHING")
                        .param("t", tenantId).param("ids", ids).update();
            jdbc.sql("""
                    INSERT INTO related_transactions (transaction_id, related_transaction_id, relation_type)
                    SELECT DISTINCT LEAST(a.transaction_id, b.transaction_id), GREATEST(a.transaction_id, b.transaction_id), 'CORRELATION'
                    FROM transactions a JOIN transactions b ON b.correlation_id = a.correlation_id AND b.tenant_id = a.tenant_id
                      AND b.transaction_id <> a.transaction_id
                    WHERE a.tenant_id = :t AND a.correlation_id <> '' AND a.transaction_id IN (:ids)
                    ON CONFLICT DO NOTHING
                    """).param("t", tenantId).param("ids", ids).update();
        });
    }

    private static void chunks(List<String> ids, Consumer<List<String>> action) {
        for (int i = 0; i < ids.size(); i += BATCH) action.accept(ids.subList(i, Math.min(ids.size(), i + BATCH)));
    }

    private static void bind(java.sql.PreparedStatement ps, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) ps.setObject(i + 1, values[i]);
    }

    private static Txn txn(ResultSet rs) throws SQLException {
        return new Txn(rs.getString("transaction_id"), rs.getString("original_transaction_id"), rs.getString("root_transaction_id"),
                rs.getString("correlation_id"), rs.getString("merchant_id"), rs.getString("merchant_name"), rs.getString("acquirer_id"),
                rs.getString("payment_rail"), rs.getBigDecimal("amount"), rs.getString("currency"), rs.getString("transaction_status"),
                rs.getTimestamp("created_at").toInstant(), rs.getString("source_system"), rs.getString("customer_reference_masked"));
    }

    private static TxnEvent event(ResultSet rs) throws SQLException {
        return new TxnEvent(rs.getString("event_id"), rs.getString("transaction_id"), rs.getString("event_type"),
                rs.getString("event_status"), rs.getTimestamp("event_timestamp").toInstant(),
                rs.getTimestamp("ingestion_timestamp").toInstant(), rs.getBigDecimal("amount"), rs.getString("currency"),
                rs.getString("response_code"), rs.getString("source_system"), rs.getString("correlation_id"), rs.getString("description"));
    }

    private static Instant now() { return Instant.now().truncatedTo(ChronoUnit.MICROS); }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- parsing (pure, no Spring, no DB)

    /** Validates and reads the workbook. Never evaluates formulas; a formula cell is read as its literal text. */
    public static Parsed parse(byte[] content) {
        if (content == null || content.length == 0) return rejected("File is empty", List.of());
        // ponytail: whole workbook is held in memory (bounded by the multipart size limit and POI's zip-bomb guard);
        // switch to the streaming SAX reader if files beyond the 50k-row cap ever need to be accepted.
        XSSFWorkbook wb;
        try {
            wb = new XSSFWorkbook(new ByteArrayInputStream(content));
        } catch (Exception e) {
            return rejected("Not a readable .xlsx workbook", List.of());
        }
        try (wb) {
            List<RowError> errors = new ArrayList<>();
            Sheet txnSheet = wb.getSheet(TRANSACTIONS_SHEET), eventSheet = wb.getSheet(EVENTS_SHEET);
            Map<String, Integer> txnCols = headers(txnSheet, TRANSACTIONS_SHEET, TRANSACTION_HEADERS, errors);
            Map<String, Integer> eventCols = headers(eventSheet, EVENTS_SHEET, EVENT_HEADERS, errors);
            if (!errors.isEmpty()) return rejected(errors.getFirst().message()
                    + (errors.size() > 1 ? " (and " + (errors.size() - 1) + " more structural problem(s))" : ""), errors);

            int[] invalid = {0};
            Map<String, Integer> txnRows = new LinkedHashMap<>(), eventRows = new LinkedHashMap<>();
            List<Txn> txns = new ArrayList<>();
            List<TxnEvent> events = new ArrayList<>();
            for (Row row : txnSheet) {
                R r = new R(TRANSACTIONS_SHEET, row, txnCols, errors);
                if (row.getRowNum() == 0 || r.blank()) continue;
                String original = r.text("original_transaction_id");
                Txn t = new Txn(r.required("transaction_id"), original, r.text("root_transaction_id"), r.text("correlation_id"),
                        r.required("merchant_id"), r.required("merchant_name"), r.required("acquirer_id"),
                        upper(r.required("payment_rail")), r.amount("amount", true), r.currency(true),
                        r.oneOf("transaction_status", TXN_STATUSES), r.instant("created_at"), r.required("source_system"),
                        r.text("customer_reference_masked"));
                if (r.ok && txnRows.putIfAbsent(t.transactionId(), r.number()) != null)
                    r.error("transaction_id", "Duplicate transaction_id '" + t.transactionId() + "' in file; first occurrence at row "
                            + txnRows.get(t.transactionId()) + " is kept");
                if (r.ok) txns.add(t);
                else invalid[0]++;
            }
            for (Row row : eventSheet) {
                R r = new R(EVENTS_SHEET, row, eventCols, errors);
                if (row.getRowNum() == 0 || r.blank()) continue;
                String type = r.oneOf("event_type", EVENT_TYPES);
                TxnEvent e = new TxnEvent(r.required("event_id"), r.required("transaction_id"), type,
                        r.oneOf("event_status", "AUTHORIZATION".equals(type) ? AUTH_STATUSES : OTHER_STATUSES),
                        r.instant("event_timestamp"), r.instant("ingestion_timestamp"), r.amount("amount", false), r.currency(false),
                        r.text("response_code"), r.required("source_system"), r.text("correlation_id"), r.description());
                if (r.ok && eventRows.putIfAbsent(e.eventId(), r.number()) != null)
                    r.error("event_id", "Duplicate event_id '" + e.eventId() + "' in file; first occurrence at row "
                            + eventRows.get(e.eventId()) + " is kept");
                if (r.ok) events.add(e);
                else invalid[0]++;
            }
            return new Parsed(null, txns, events, errors, invalid[0], txnRows, eventRows);
        } catch (java.io.IOException e) { // close() only
            return rejected("Not a readable .xlsx workbook", List.of());
        }
    }

    private static Parsed rejected(String reason, List<RowError> errors) {
        return new Parsed(reason, List.of(), List.of(), errors, 0, Map.of(), Map.of());
    }

    private static void addError(List<RowError> errors, RowError e) {
        if (errors.size() < MAX_ERRORS) errors.add(e);
    }

    /** Header name (lower case) -> column index. Adds structural errors for a missing sheet, header or oversize sheet. */
    private static Map<String, Integer> headers(Sheet sheet, String name, List<String> required, List<RowError> errors) {
        Map<String, Integer> cols = new HashMap<>();
        if (sheet == null) {
            errors.add(new RowError(name, 0, null, "Missing sheet '" + name + "'"));
            return cols;
        }
        if (sheet.getLastRowNum() > MAX_ROWS_PER_SHEET) {
            errors.add(new RowError(name, 0, null, "Sheet '" + name + "' exceeds the limit of " + MAX_ROWS_PER_SHEET + " rows"));
            return cols;
        }
        Row header = sheet.getRow(0);
        if (header != null) for (Cell c : header) cols.putIfAbsent(cellText(c).toLowerCase(Locale.ROOT), c.getColumnIndex());
        List<String> unexpected = cols.keySet().stream().filter(h -> !h.isEmpty() && !required.contains(h)).sorted().toList();
        for (String h : required)
            if (!cols.containsKey(h))
                errors.add(new RowError(name, 1, h, "Sheet '" + name + "' is missing header '" + h + "'"
                        + (unexpected.isEmpty() ? "" : " (unrecognised headers: " + String.join(", ", unexpected) + ")")));
        return cols;
    }

    private static String upper(String s) { return s == null ? null : s.toUpperCase(Locale.ROOT); }

    /** Strips control characters (tabs and line breaks survive: they are legitimate in free text). */
    private static String clean(String s) { return s.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").strip(); }

    private static String cellText(Cell c) {
        if (c == null) return "";
        String s = switch (c.getCellType()) {
            case STRING -> c.getStringCellValue();
            // The raw stored text, not the double: keeps amounts exact.
            case NUMERIC -> DateUtil.isCellDateFormatted(c) ? c.getLocalDateTimeCellValue().toInstant(ZoneOffset.UTC).toString()
                    : ((XSSFCell) c).getRawValue();
            case BOOLEAN -> String.valueOf(c.getBooleanCellValue());
            case FORMULA -> "=" + c.getCellFormula(); // literal text; the formula and its cached result are never used
            default -> "";
        };
        return s == null ? "" : clean(s);
    }

    /** One data row: reads cells as validated values and records what is wrong with them. */
    private static final class R {
        private final String sheet;
        private final Row row;
        private final Map<String, Integer> cols;
        private final List<RowError> errors;
        boolean ok = true;

        R(String sheet, Row row, Map<String, Integer> cols, List<RowError> errors) {
            this.sheet = sheet;
            this.row = row;
            this.cols = cols;
            this.errors = errors;
        }

        int number() { return row.getRowNum() + 1; }

        boolean blank() { return cols.values().stream().allMatch(i -> cellText(row.getCell(i)).isEmpty()); }

        void error(String column, String message) {
            ok = false;
            addError(errors, new RowError(sheet, number(), column, message));
        }

        private String raw(String column) { return cellText(row.getCell(cols.get(column))); }

        /** Optional text; blank becomes null. */
        String text(String column) {
            String s = raw(column);
            if (s.length() > MAX_TEXT) error(column, column + " is longer than " + MAX_TEXT + " characters");
            return s.isEmpty() ? null : s;
        }

        String required(String column) {
            String s = text(column);
            if (s == null) error(column, column + " is required");
            return s;
        }

        /** Untrusted free text, stored as-is (control characters aside). Downstream guardrails label it. */
        String description() {
            String s = raw("description");
            return s.isEmpty() ? null : s;
        }

        String oneOf(String column, Set<String> allowed) {
            String s = upper(required(column));
            if (s != null && !allowed.contains(s)) error(column, "Unknown " + column + " '" + s + "'; expected one of " + new java.util.TreeSet<>(allowed));
            return s;
        }

        String currency(boolean required) {
            String s = upper(required ? required("currency") : text("currency"));
            if (s != null && !s.matches("[A-Z]{3}")) error("currency", "currency must be a 3-letter code");
            return s;
        }

        BigDecimal amount(String column, boolean required) {
            String s = required ? required(column) : text(column);
            if (s == null) return null;
            BigDecimal exact;
            try {
                exact = new BigDecimal(s);
            } catch (NumberFormatException e) {
                error(column, column + " is not a number");
                return null;
            }
            BigDecimal value = exact.setScale(2, RoundingMode.HALF_UP);
            // Spreadsheets store binary floating point, so tolerate representation noise but not real sub-cent amounts.
            if (exact.subtract(value).abs().compareTo(ROUNDING_NOISE) > 0) error(column, column + " has more than 2 decimal places");
            else if (value.signum() < 0) error(column, column + " must not be negative");
            else if (value.precision() > 18) error(column, column + " is too large");
            return value;
        }

        Instant instant(String column) {
            String s = required(column);
            if (s == null) return null;
            try {
                return Instant.parse(s).truncatedTo(ChronoUnit.MICROS);
            } catch (java.time.DateTimeException e) {
                error(column, column + " is not an ISO-8601 timestamp (e.g. 2026-12-30T10:15:00Z)");
                return null;
            }
        }
    }
}
