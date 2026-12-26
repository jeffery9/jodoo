package jodoo.core.bdd;

import jodoo.core.orm.CsvService;
import jodoo.core.orm.Env;
import jodoo.core.orm.XlsxService;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/xlsx_import_export.feature. */
public class XlsxImportExportBddTest {
    private static final String MODEL = "t.item";

    @Test("Given a runtime with records and an XLSX workbook serializer; when I export selected records to XLSX; then the archive is a valid OOXML zip whose first worksheet matches the CSV export; and XML special characters and control characters are escaped safely")
    public void exportAndReadRoundTrip() throws Exception {
        Fixtures.Runtime r = Fixtures.tiny();
        Env env = r.env();
        int first = env.create(MODEL, Map.of("name", "Alpha & <Beta> \"quote\"", "qty", 3, "unit", 2.5));
        int second = env.create(MODEL, Map.of("name", "Gamma\tline\nbreak", "qty", 7, "unit", 1.0));
        String base64 = XlsxService.exportXlsx(env, MODEL, List.of(first, second),
                List.of("name", "qty", "unit"));
        byte[] bytes = java.util.Base64.getDecoder().decode(base64);
        eq(bytes[0], (byte) 'P');
        eq(bytes[1], (byte) 'K');
        List<List<String>> rows = XlsxService.read(bytes);
        eq(rows, CsvService.exportRows(env, MODEL, List.of(first, second),
                List.of("name", "qty", "unit")));
        eq(rows.get(0).get(0), "id");
        eq(rows.get(1).get(1), "Alpha & <Beta> \"quote\"");
        eq(rows.get(2).get(1), "Gamma\tline\nbreak");
    }

    @Test("Given an XLSX workbook with new and updated rows; when I import it with dryRun enabled; then no records are created or updated; when I import it normally; then the rows are created and updated atomically; when a malformed or traversal-bearing archive is imported; then loading is rejected without crashing or mutating records")
    public void importDryRunAtomicAndHostileArchives() throws Exception {
        Fixtures.Runtime r = Fixtures.tiny();
        Env env = r.env();
        int existing = env.create(MODEL, Map.of("name", "Original", "qty", 1, "unit", 1.0));
        byte[] workbook = XlsxService.write(List.of(
                List.of("id", "name", "qty", "unit"),
                List.of(String.valueOf(existing), "Updated", "4", "2.0"),
                List.of("", "Created", "9", "3.0")));
        String base64 = java.util.Base64.getEncoder().encodeToString(workbook);

        CsvService.ImportResult dry = XlsxService.importXlsx(env, MODEL, base64, true);
        isTrue(dry.ok(), String.valueOf(dry.errors()));
        eq(dry.created(), 1);
        eq(dry.updated(), 1);
        eq(env.read(MODEL, existing, "name"), "Original");
        eq(env.search(MODEL, List.of(List.of("name", "=", "Created"))).size(), 0);

        CsvService.ImportResult done = XlsxService.importXlsx(env, MODEL, base64, false);
        isTrue(done.ok(), String.valueOf(done.errors()));
        eq(env.read(MODEL, existing, "name"), "Updated");
        eq(env.read(MODEL, existing, "qty"), 4);
        List<Integer> createdIds = env.search(MODEL, List.of(List.of("name", "=", "Created")));
        eq(createdIds.size(), 1);
        eq(env.read(MODEL, createdIds.get(0), "qty"), 9);

        throwsOf(IllegalArgumentException.class, () -> XlsxService.importXlsx(env, MODEL, "not-base64!", false));
        throwsOf(IllegalArgumentException.class, () -> XlsxService.read("not a zip".getBytes(StandardCharsets.UTF_8)));

        ByteArrayOutputStream evil = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(evil)) {
            zip.putNextEntry(new ZipEntry("xl/../../etc/passwd"));
            zip.write("bad".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        byte[] evilBytes = evil.toByteArray();
        throwsOf(IllegalArgumentException.class, () -> XlsxService.read(evilBytes));

        ByteArrayOutputStream xxe = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(xxe)) {
            zip.putNextEntry(new ZipEntry("xl/workbook.xml"));
            zip.write("<!DOCTYPE root [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><workbook>&x;</workbook>"
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        byte[] xxeBytes = xxe.toByteArray();
        throwsOf(java.io.IOException.class, () -> XlsxService.read(xxeBytes));
        eq(env.search(MODEL, List.of()).size(), 2);
    }

    @Test("Given a runtime with a workbook containing many entries and an oversized worksheet; when each hostile archive is read; then every archive is rejected with a bounded limit error and a valid workbook still imports its rows")
    public void boundedXlsxArchivesRejectHostileLimits() throws Exception {
        Fixtures.Runtime r = Fixtures.tiny();
        Env env = r.env();

        ByteArrayOutputStream many = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(many)) {
            for (int i = 0; i < 201; i++) {
                zip.putNextEntry(new ZipEntry("xl/junk" + i + ".xml"));
                zip.write("x".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        Throwable tooMany = throwsOf(IllegalArgumentException.class,
                () -> XlsxService.read(many.toByteArray()));
        isTrue(String.valueOf(tooMany.getMessage()).contains("too many entries"),
                String.valueOf(tooMany.getMessage()));

        ByteArrayOutputStream huge = new ByteArrayOutputStream();
        byte[] zeros = new byte[64 * 1024];
        try (ZipOutputStream zip = new ZipOutputStream(huge)) {
            zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
            for (int i = 0; i < 300; i++) zip.write(zeros);
            zip.closeEntry();
        }
        Throwable oversized = throwsOf(IllegalArgumentException.class,
                () -> XlsxService.read(huge.toByteArray()));
        isTrue(String.valueOf(oversized.getMessage()).contains("exceeds size limit"),
                String.valueOf(oversized.getMessage()));
        eq(env.search(MODEL, List.of()).size(), 0);

        byte[] valid = XlsxService.write(List.of(
                List.of("id", "name", "qty", "unit"),
                List.of("", "Bounded", "3", "1.0")));
        String base64 = java.util.Base64.getEncoder().encodeToString(valid);
        CsvService.ImportResult imported = XlsxService.importXlsx(env, MODEL, base64, false);
        isTrue(imported.ok(), String.valueOf(imported.errors()));
        eq(env.search(MODEL, List.of()).size(), 1);
    }
}
