package com.intelcops.txnagent.api;

import com.intelcops.txnagent.config.SecurityConfig;
import com.intelcops.txnagent.config.UserContext;
import com.intelcops.txnagent.excel.WorkbookGenerator;
import com.intelcops.txnagent.excel.WorkbookImporter;
import com.intelcops.txnagent.excel.WorkbookImporter.ImportResult;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

/** Sample workbook download, workbook import and import history. */
@RestController
@Profile("api")
@RequestMapping("/api/v1")
public class ImportController {
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final WorkbookImporter importer;
    private final SecurityConfig.Users users;

    public ImportController(WorkbookImporter importer, SecurityConfig.Users users) {
        this.importer = importer;
        this.users = users;
    }

    @GetMapping("/workbook/sample")
    @PreAuthorize("hasAuthority('SCOPE_txn:read')")
    public ResponseEntity<byte[]> sample() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"transactions.xlsx\"")
                .contentType(MediaType.parseMediaType(XLSX))
                .body(WorkbookGenerator.generate(Instant.now(), 42, 320));
    }

    @PostMapping(value = "/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('SCOPE_import:write')")
    public ResponseEntity<ImportResult> upload(@RequestParam("file") MultipartFile file, Authentication auth) throws IOException {
        UserContext user = users.current(auth);
        ImportResult result = importer.importWorkbook(user.tenantId(), user.userId(), file.getOriginalFilename(), file.getBytes());
        return ResponseEntity.status("REJECTED".equals(result.status()) ? 422 : 200).body(result);
    }

    @GetMapping("/imports")
    @PreAuthorize("hasAuthority('SCOPE_txn:read')")
    public List<ImportResult> history(@RequestParam(defaultValue = "20") int limit, Authentication auth) {
        return importer.history(users.current(auth).tenantId(), limit);
    }
}
