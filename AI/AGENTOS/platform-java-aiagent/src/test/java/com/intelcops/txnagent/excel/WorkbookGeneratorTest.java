package com.intelcops.txnagent.excel;

import com.intelcops.txnagent.domain.LifecycleEngine;
import com.intelcops.txnagent.domain.Model.Finding;
import com.intelcops.txnagent.domain.Model.LifecycleRule;
import com.intelcops.txnagent.domain.Model.Txn;
import com.intelcops.txnagent.domain.Model.TxnEvent;
import com.intelcops.txnagent.domain.TransactionService;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkbookGeneratorTest {
    private static final Instant ANCHOR = Instant.parse("2026-12-30T10:15:00Z");
    private static final List<LifecycleRule> RULES = List.of(
            new LifecycleRule("LR-CAPTURE", "AUTHORIZATION", "CAPTURE", 24, "MEDIUM", 1),
            new LifecycleRule("LR-CLEARING", "CAPTURE", "CLEARING", 48, "HIGH", 1),
            new LifecycleRule("LR-SETTLEMENT", "CLEARING", "SETTLEMENT", 72, "HIGH", 1),
            new LifecycleRule("LR-INGESTION", "EVENT", "INGESTION", 6, "LOW", 1));

    private static final byte[] BYTES = WorkbookGenerator.generate(ANCHOR, 42, 320);
    private static final WorkbookImporter.Parsed PARSED = WorkbookImporter.parse(BYTES);
    private static final Map<String, Txn> TXNS = PARSED.transactions().stream().collect(Collectors.toMap(Txn::transactionId, t -> t));
    private static final Map<String, List<TxnEvent>> EVENTS = PARSED.events().stream().collect(Collectors.groupingBy(TxnEvent::transactionId));

    private static String id(int n) { return String.format("TXN-2026-%06d", n); }

    private static List<TxnEvent> events(String id) { return EVENTS.getOrDefault(id, List.of()); }

    private static Set<String> codes(String id) {
        return LifecycleEngine.evaluate(TXNS.get(id), events(id), RULES, ANCHOR).findings().stream().map(Finding::code).collect(Collectors.toSet());
    }

    private static Set<String> exceptionCodes(String id) {
        return LifecycleEngine.evaluate(TXNS.get(id), events(id), RULES, ANCHOR).findings().stream()
                .filter(TransactionService::isException).map(Finding::code).collect(Collectors.toSet());
    }

    @Test
    void parsesCleanlyWithExpectedShape() throws Exception {
        assertNull(PARSED.rejection());
        assertEquals(List.of(), PARSED.errors());
        assertEquals(320, PARSED.transactions().size());
        for (int n = 1; n <= 320; n++) assertTrue(TXNS.containsKey(id(n)), id(n));
        assertThrows(IllegalArgumentException.class, () -> WorkbookGenerator.generate(ANCHOR, 42, 299));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(BYTES))) {
            assertEquals(2, wb.getNumberOfSheets());
            assertEquals(WorkbookImporter.TRANSACTION_HEADERS, header(wb.getSheetAt(0), "Transactions"));
            assertEquals(WorkbookImporter.EVENT_HEADERS, header(wb.getSheetAt(1), "Events"));
        }
        assertEquals(List.of("transaction_id", "original_transaction_id", "root_transaction_id", "correlation_id", "merchant_id",
                "merchant_name", "acquirer_id", "payment_rail", "amount", "currency", "transaction_status", "created_at",
                "source_system", "customer_reference_masked"), WorkbookImporter.TRANSACTION_HEADERS);
        assertEquals(List.of("event_id", "transaction_id", "event_type", "event_status", "event_timestamp", "ingestion_timestamp",
                "amount", "currency", "response_code", "source_system", "correlation_id", "description"), WorkbookImporter.EVENT_HEADERS);
    }

    private static List<String> header(Sheet sheet, String expectedName) {
        assertEquals(expectedName, sheet.getSheetName());
        List<String> out = new ArrayList<>();
        sheet.getRow(0).forEach(c -> out.add(c.getStringCellValue()));
        return out;
    }

    @Test
    void isDeterministic() {
        WorkbookImporter.Parsed again = WorkbookImporter.parse(WorkbookGenerator.generate(ANCHOR, 42, 320));
        assertEquals(PARSED.transactions(), again.transactions());
        assertEquals(PARSED.events(), again.events());
        assertNotEquals(PARSED.transactions(), WorkbookImporter.parse(WorkbookGenerator.generate(ANCHOR, 43, 320)).transactions());
    }

    @Test
    void pinnedScenariosYieldExactlyTheExpectedFindings() {
        Map<Integer, Set<String>> expected = new TreeMap<>(Map.ofEntries(
                Map.entry(1, Set.of()), Map.entry(2, Set.of("AUTH_DECLINED")), Map.entry(3, Set.of("CAPTURE_MISSING")),
                Map.entry(4, Set.of("CLEARING_MISSING")), Map.entry(5, Set.of("CLEARING_FAILED")),
                Map.entry(6, Set.of("SETTLEMENT_PENDING")), Map.entry(7, Set.of("PARTIAL_CAPTURE")),
                Map.entry(8, Set.of("MULTIPLE_CAPTURE")), Map.entry(9, Set.of("REVERSED")), Map.entry(10, Set.of("REFUNDED")),
                Map.entry(11, Set.of("DUPLICATE_EVENT")), Map.entry(12, Set.of("LATE_EVENT")), Map.entry(13, Set.of("OUT_OF_ORDER")),
                Map.entry(14, Set.of("AMOUNT_MISMATCH")), Map.entry(15, Set.of("NO_EVENTS")),
                // Settlement is absent but within SLA: informational SETTLEMENT_AWAITED, not an exception.
                Map.entry(16, Set.of("CONFLICTING_RECORDS", "SETTLEMENT_AWAITED")),
                Map.entry(17, Set.of()), Map.entry(18, Set.of("CAPTURE_PENDING")), Map.entry(19, Set.of()), Map.entry(20, Set.of())));
        expected.forEach((n, codes) -> assertEquals(codes, codes(id(n)), id(n)));
    }

    @Test
    void pinnedScenarioDataIsAsDocumented() {
        Txn t1 = TXNS.get(id(1));
        assertEquals(new BigDecimal("12500.00"), t1.amount());
        assertEquals(List.of("INR", "ACQ-001", "SETTLED"), List.of(t1.currency(), t1.acquirerId(), t1.transactionStatus()));
        assertEquals(ANCHOR.minusSeconds(10 * 86_400), t1.createdAt());
        assertEquals(List.of(new BigDecimal("48750.00"), "ACQ-002", "CAPTURED"),
                List.of(TXNS.get(id(4)).amount(), TXNS.get(id(4)).acquirerId(), TXNS.get(id(4)).transactionStatus()));
        assertEquals(List.of(new BigDecimal("75000.00"), "ACQ-003", "AUTHORIZED"),
                List.of(TXNS.get(id(18)).amount(), TXNS.get(id(18)).acquirerId(), TXNS.get(id(18)).transactionStatus()));
        assertEquals("51", events(id(2)).getFirst().responseCode());
        assertEquals("91", events(id(5)).getLast().responseCode());
        assertEquals("SETTLED", TXNS.get(id(16)).transactionStatus());

        assertEquals(WorkbookGenerator.INJECTION_FIXTURE, events(id(17)).stream()
                .filter(e -> e.eventType().equals("CLEARING")).findFirst().orElseThrow().description());

        Txn t19 = TXNS.get(id(19)), t20 = TXNS.get(id(20)), t21 = TXNS.get(id(21));
        assertEquals(List.of(id(19), id(19), t19.correlationId()),
                List.of(t20.originalTransactionId(), t20.rootTransactionId(), t20.correlationId()));
        assertNull(t19.originalTransactionId());
        assertEquals(List.of(id(10), id(10), "REFUNDED"), List.of(t21.originalTransactionId(), t21.rootTransactionId(), t21.transactionStatus()));
        assertEquals(List.of("REFUND|SUCCESS"), events(id(21)).stream().map(e -> e.eventType() + "|" + e.eventStatus()).toList());

        assertEquals(3, events(WorkbookGenerator.ORPHAN_TRANSACTION_ID).size());
        assertFalse(TXNS.containsKey(WorkbookGenerator.ORPHAN_TRANSACTION_ID));
    }

    @Test
    void acquirer002IsTheClearingMissingOutlierAndMostTransactionsAreClean() {
        Map<String, Long> byAcquirer = PARSED.transactions().stream().filter(t -> codes(t.transactionId()).contains("CLEARING_MISSING"))
                .collect(Collectors.groupingBy(Txn::acquirerId, Collectors.counting()));
        assertTrue(byAcquirer.get("ACQ-002") >= 13, byAcquirer.toString()); // 12+ random plus pinned 000004
        byAcquirer.forEach((acq, n) -> assertTrue(acq.equals("ACQ-002") || n <= 4, byAcquirer.toString()));

        long clean = PARSED.transactions().stream().filter(t -> exceptionCodes(t.transactionId()).isEmpty()).count();
        assertTrue(clean >= 320 * 0.6, "clean=" + clean);
        Set<String> seen = PARSED.transactions().stream().flatMap(t -> codes(t.transactionId()).stream()).collect(Collectors.toSet());
        assertTrue(seen.containsAll(Set.of("AUTH_DECLINED", "CAPTURE_MISSING", "CLEARING_FAILED", "LATE_EVENT", "AMOUNT_MISMATCH")), seen.toString());
    }

    @Test
    void containsNothingThatLooksLikeACardNumber() throws Exception {
        Pattern panLike = Pattern.compile("\\d{13,19}");
        DataFormatter formatter = new DataFormatter();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(BYTES))) {
            for (Sheet sheet : wb)
                for (Row row : sheet)
                    for (Cell cell : row) {
                        String text = formatter.formatCellValue(cell);
                        assertFalse(panLike.matcher(text).find(), sheet.getSheetName() + " row " + row.getRowNum() + ": " + text);
                    }
        }
    }
}
