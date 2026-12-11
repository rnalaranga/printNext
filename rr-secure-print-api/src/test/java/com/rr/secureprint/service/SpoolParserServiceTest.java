package com.rr.secureprint.service;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class SpoolParserServiceTest {

    private final SpoolParserService parser = new SpoolParserService();

    @Test
    void shouldParsePjlAttributesAndPostScriptPages() {
        String psStream = """
                \u001B%-12345X@PJL JOB
                @PJL SET COPIES=3
                @PJL SET DUPLEX=OFF
                @PJL SET RENDERMODE=GRAYSCALE
                @PJL ENTER LANGUAGE=POSTSCRIPT
                %!PS-Adobe-3.0
                %%Pages: 7
                showpage
                """;
        SpoolParserService.SpoolMetadata meta = parser.parseSpoolStream(
                psStream.getBytes(StandardCharsets.ISO_8859_1), 1, 1, true, true);

        assertEquals(7, meta.pageCount());
        assertEquals(3, meta.copies());
        assertFalse(meta.duplex());
        assertFalse(meta.color());
    }

    @Test
    void shouldCountPdfPagesAccurately() {
        String pdf = "%PDF-1.4\n1 0 obj << /Type /Pages /Count 2 >>\n2 0 obj << /Type /Page >>\n3 0 obj << /Type /Page >>\n";
        SpoolParserService.SpoolMetadata meta = parser.parseSpoolStream(
                pdf.getBytes(StandardCharsets.ISO_8859_1), 1, 1, false, true);

        assertEquals(2, meta.pageCount());
    }

    @Test
    void shouldCountPclFormFeedsAfterPjlHeader() {
        String pcl = "@PJL ENTER LANGUAGE=PCL\nPage1\fPage2\fPage3\f";
        SpoolParserService.SpoolMetadata meta = parser.parseSpoolStream(
                pcl.getBytes(StandardCharsets.ISO_8859_1), 1, 1, false, true);

        assertEquals(3, meta.pageCount());
    }
}
