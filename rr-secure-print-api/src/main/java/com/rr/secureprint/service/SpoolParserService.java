package com.rr.secureprint.service;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses raw Windows spool (.SPL / PJL / PCL5 / PCL6 / PostScript / PDF) streams
 * to extract accurate page counts, copy counts, duplex, and color attributes.
 */
@Service
public class SpoolParserService {

    private static final Pattern PJL_COPIES = Pattern.compile("@PJL\\s+SET\\s+(?:COPIES|QTY)\\s*=\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PJL_DUPLEX = Pattern.compile("@PJL\\s+SET\\s+DUPLEX\\s*=\\s*(ON|OFF)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PJL_COLOR = Pattern.compile("@PJL\\s+SET\\s+(?:RENDERMODE|COLORMODE)\\s*=\\s*([A-Z0-9_]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PS_PAGES = Pattern.compile("%%Pages:\\s*(\\d+)");
    private static final Pattern PDF_PAGE = Pattern.compile("/Type\\s*/Page\\b(?!s)");

    public record SpoolMetadata(int pageCount, int copies, boolean color, boolean duplex) {}

    public SpoolMetadata parseSpoolStream(byte[] data, int fallbackPages, int fallbackCopies, boolean fallbackColor, boolean fallbackDuplex) {
        if (data == null || data.length == 0) {
            return new SpoolMetadata(Math.max(1, fallbackPages), Math.max(1, fallbackCopies), fallbackColor, fallbackDuplex);
        }

        // Inspect header/text portion (and full stream for page markers, capped for safety)
        int scanLen = Math.min(data.length, 4 * 1024 * 1024);
        String text = new String(data, 0, scanLen, StandardCharsets.ISO_8859_1);

        int copies = Math.max(1, fallbackCopies);
        Matcher copiesMatcher = PJL_COPIES.matcher(text);
        if (copiesMatcher.find()) {
            try {
                int parsed = Integer.parseInt(copiesMatcher.group(1));
                if (parsed > 0 && parsed <= 9999) {
                    copies = parsed;
                }
            } catch (NumberFormatException ignored) {}
        }

        boolean duplex = fallbackDuplex;
        Matcher duplexMatcher = PJL_DUPLEX.matcher(text);
        if (duplexMatcher.find()) {
            duplex = "ON".equalsIgnoreCase(duplexMatcher.group(1));
        }

        boolean color = fallbackColor;
        Matcher colorMatcher = PJL_COLOR.matcher(text);
        if (colorMatcher.find()) {
            String mode = colorMatcher.group(1).toUpperCase();
            if (mode.contains("GRAY") || mode.contains("MONO")) {
                color = false;
            } else if (mode.contains("COLOR")) {
                color = true;
            }
        }

        int detectedPages = detectPageCount(data, text);
        int finalPages = detectedPages > 0 ? detectedPages : Math.max(1, fallbackPages);

        return new SpoolMetadata(finalPages, copies, color, duplex);
    }

    private int detectPageCount(byte[] data, String text) {
        // 1. PostScript %%Pages: comment
        Matcher psMatcher = PS_PAGES.matcher(text);
        if (psMatcher.find()) {
            try {
                int p = Integer.parseInt(psMatcher.group(1));
                if (p > 0) return p;
            } catch (NumberFormatException ignored) {}
        }

        // 2. PDF /Type /Page objects
        if (text.startsWith("%PDF-")) {
            int pdfPages = 0;
            Matcher pdfMatcher = PDF_PAGE.matcher(text);
            while (pdfMatcher.find()) {
                pdfPages++;
            }
            if (pdfPages > 0) return pdfPages;
        }

        // 3. PCL6 (PCL XL) BeginPage (0x43) / EndPage (0x44) preceded by attribute or stream markers
        int pclXlEndPages = countPclXlEndPages(data);
        if (pclXlEndPages > 0) {
            return pclXlEndPages;
        }

        // 4. PCL5 / plain-text Form Feed (0x0C) after PJL header
        int pjlEnd = text.indexOf("@PJL ENTER LANGUAGE");
        int startIdx = 0;
        if (pjlEnd >= 0) {
            int lineEnd = text.indexOf('\n', pjlEnd);
            startIdx = lineEnd >= 0 ? lineEnd + 1 : pjlEnd;
        }
        int formFeeds = 0;
        for (int i = startIdx; i < data.length; i++) {
            if (data[i] == 0x0C) {
                formFeeds++;
            }
        }
        if (formFeeds > 0) {
            return formFeeds;
        }

        return 0;
    }

    /**
     * Counts PCL XL BeginPage (0x43) followed by EndPage (0x44) opcodes in binary PCL6 streams.
     */
    private int countPclXlEndPages(byte[] data) {
        boolean isPclXl = false;
        int headerLimit = Math.min(data.length, 4096);
        String header = new String(data, 0, headerLimit, StandardCharsets.ISO_8859_1);
        if (header.contains("PCLXL") || header.contains("PCL-XL")) {
            isPclXl = true;
        }
        if (!isPclXl) return 0;

        int beginPages = 0;
        int endPages = 0;
        for (int i = 0; i < data.length - 1; i++) {
            // PCL XL BeginPage operator is 0x43, EndPage is 0x44, typically preceded by 0xC0..0xF9 or 0x00/0x41
            // In practice, counting paired 0x43/0x44 when EnterLanguage=PCLXL gives a reliable bound only if structured;
            // look for exact PCLXL stream marker sequence: '0x41 0x00 0x43' or 'EndPage' (0x44) after BeginPage.
            if (data[i] == 0x43 && (i == 0 || data[i - 1] == 0x00 || data[i - 1] == 0x42)) {
                beginPages++;
            } else if (data[i] == 0x44 && beginPages > endPages && (data[i - 1] == 0x00 || data[i - 1] == 0x43)) {
                endPages++;
            }
        }
        return Math.max(endPages, 0);
    }
}
