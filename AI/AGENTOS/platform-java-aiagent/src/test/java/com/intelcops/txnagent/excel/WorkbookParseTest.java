package com.intelcops.txnagent.excel;

import com.intelcops.txnagent.excel.WorkbookImporter.Parsed;
import com.intelcops.txnagent.excel.WorkbookImporter.RowError;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkbookParseTest {
    /** A cell whose content is a formula rather than a value. */
    private record Formula(String text) {}

    private static Object[] txn(String id, Object amount) {
        return new Object[]{id, null, null, "COR-1", "MER-001", "Nimbus Books", "ACQ-001", "CARD", amount, "INR", "SETTLED",
                "2026-12-30T10:15:00Z", "SWITCH-A", "CUST-****1234"};
    }

    private static Object[] event(String id, String type, String status) {
        return new Object[]{id, "TXN-1", type, status, "2026-12-30T10:15:00Z", "2026-12-30T10:17:00Z", 100.5, "INR", "00",
                "SWITCH-A", "COR-1", "note"};
    }

    private static byte[] workbook(List<String> txnHeaders, List<Object[]> txns, List<String> eventHeaders, List<Object[]> events) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheet(wb, "Transactions", txnHeaders, txns);
            if (eventHeaders != null) sheet(wb, "Events", eventHeaders, events);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void sheet(XSSFWorkbook wb, String name, List<String> headers, List<Object[]> rows) {
        Sheet sheet = wb.createSheet(name);
        List<Object[]> all = new ArrayList<>();
        all.add(headers.toArray());
        all.addAll(rows);
        for (int r = 0; r < all.size(); r++) {
            Row row = sheet.createRow(r);
            for (int c = 0; c < all.get(r).length; c++) {
                Object v = all.get(r)[c];
                if (v == null) continue;
                Cell cell = row.createCell(c);
                if (v instanceof Formula f) cell.setCellFormula(f.text());
                else if (v instanceof Number n) cell.setCellValue(n.doubleValue());
                else cell.setCellValue(v.toString());
            }
        }
    }

    private static List<Object[]> rows(Object[]... rows) { return List.of(rows); }

    private static Parsed parse(List<Object[]> txns, List<Object[]> events) {
        return WorkbookImporter.parse(workbook(WorkbookImporter.TRANSACTION_HEADERS, txns, WorkbookImporter.EVENT_HEADERS, events));
    }

    private static RowError onlyError(Parsed p) {
        assertEquals(1, p.errors().size(), p.errors().toString());
        return p.errors().getFirst();
    }

    @Test
    void readsValidRowsWithExactAmountsAndTolerantHeaders() {
        List<String> headers = new ArrayList<>(WorkbookImporter.TRANSACTION_HEADERS);
        headers.set(0, "  Transaction_ID ");
        Parsed p = WorkbookImporter.parse(workbook(headers, rows(txn("TXN-1", 1234.5), txn("TXN-2", "99.99")),
                WorkbookImporter.EVENT_HEADERS, rows(event("EVT-1", "AUTHORIZATION", "APPROVED"))));
        assertNull(p.rejection());
        assertEquals(List.of(), p.errors());
        assertEquals(new BigDecimal("1234.50"), p.transactions().get(0).amount());
        assertEquals(new BigDecimal("99.99"), p.transactions().get(1).amount());
        assertNull(p.transactions().get(0).originalTransactionId());
        assertEquals(new BigDecimal("100.50"), p.events().getFirst().amount());
        assertEquals(2, p.transactionRows().get("TXN-1"));
    }

    @Test
    void rejectsMissingSheet() {
        Parsed p = WorkbookImporter.parse(workbook(WorkbookImporter.TRANSACTION_HEADERS, rows(txn("TXN-1", 10)), null, null));
        assertTrue(p.rejection().contains("Missing sheet 'Events'"), p.rejection());
        assertTrue(p.transactions().isEmpty());
    }

    @Test
    void rejectsWrongHeaderAndNamesIt() {
        List<String> headers = new ArrayList<>(WorkbookImporter.TRANSACTION_HEADERS);
        headers.set(headers.indexOf("amount"), "amt");
        Parsed p = WorkbookImporter.parse(workbook(headers, rows(txn("TXN-1", 10)), WorkbookImporter.EVENT_HEADERS, List.of()));
        assertNotNull(p.rejection());
        RowError e = onlyError(p);
        assertEquals("amount", e.column());
        assertTrue(e.message().contains("missing header 'amount'") && e.message().contains("amt"), e.message());
    }

    @Test
    void badAmountsInvalidateOnlyTheirRow() {
        Parsed p = parse(rows(txn("TXN-1", "abc"), txn("TXN-2", -5), txn("TXN-3", "1.999"), txn("TXN-4", 10)), List.of());
        assertNull(p.rejection());
        assertEquals(List.of("TXN-4"), p.transactions().stream().map(t -> t.transactionId()).toList());
        assertEquals(3, p.invalidRows());
        assertEquals(List.of(2, 3, 4), p.errors().stream().map(RowError::row).toList());
        assertTrue(p.errors().stream().allMatch(e -> e.column().equals("amount") && e.sheet().equals("Transactions")));
    }

    @Test
    void rowLevelValidationReportsEachProblem() {
        Object[] badCurrency = txn("TXN-1", 10);
        badCurrency[9] = "RUPEE";
        Object[] badTimestamp = txn("TXN-2", 10);
        badTimestamp[11] = "30/12/2026";
        Object[] blankMerchant = txn("TXN-3", 10);
        blankMerchant[4] = " ";
        Parsed p = parse(rows(badCurrency, badTimestamp, blankMerchant),
                rows(event("EVT-1", "CHARGEBACK", "SUCCESS"), event("EVT-2", "CAPTURE", "APPROVED"), event("EVT-3", "CAPTURE", "SUCCESS")));
        assertEquals(List.of("currency", "created_at", "merchant_id", "event_type", "event_status"),
                p.errors().stream().map(RowError::column).toList());
        assertEquals(5, p.invalidRows());
        assertTrue(p.transactions().isEmpty());
        assertEquals(List.of("EVT-3"), p.events().stream().map(e -> e.eventId()).toList());
    }

    @Test
    void duplicateIdInFileKeepsTheFirst() {
        Parsed p = parse(rows(txn("TXN-1", 10), txn("TXN-1", 20)),
                rows(event("EVT-1", "CAPTURE", "SUCCESS"), event("EVT-1", "CLEARING", "SUCCESS")));
        assertEquals(1, p.transactions().size());
        assertEquals(new BigDecimal("10.00"), p.transactions().getFirst().amount());
        assertEquals("CAPTURE", p.events().getFirst().eventType());
        assertEquals(1, p.events().size());
        assertEquals(2, p.invalidRows());
        assertEquals(List.of("transaction_id", "event_id"), p.errors().stream().map(RowError::column).toList());
        assertEquals(3, p.errors().getFirst().row());
    }

    @Test
    void formulaCellsAreNeverEvaluated() {
        Object[] formulaText = txn("TXN-1", 10);
        formulaText[5] = new Formula("CONCATENATE(\"Nimbus\",\" Books\")");
        Parsed p = parse(rows(formulaText, txn("TXN-2", new Formula("1+1"))), List.of());
        assertEquals("=CONCATENATE(\"Nimbus\",\" Books\")", p.transactions().getFirst().merchantName());
        assertEquals(1, p.transactions().size());
        RowError e = onlyError(p);
        assertEquals(List.of(3, "amount"), List.of(e.row(), e.column()));
    }

    @Test
    void controlCharactersAreStripped() {
        Object[] row = txn("TXN-1", 10);
        row[5] = "Nim_x0007_bus_x001B_ Books"; // how OOXML encodes control characters; POI decodes them on read
        assertEquals("Nimbus Books", parse(rows(row), List.of()).transactions().getFirst().merchantName());
    }

    @Test
    void rejectsNonXlsxBytes() {
        assertTrue(WorkbookImporter.parse("transaction_id,amount\nTXN-1,10".getBytes(StandardCharsets.UTF_8)).rejection().contains("Not a readable"));
        assertTrue(WorkbookImporter.parse(new byte[]{'P', 'K', 3, 4, 0, 0}).rejection().contains("Not a readable"));
        assertNotNull(WorkbookImporter.parse(new byte[0]).rejection());
    }
}
