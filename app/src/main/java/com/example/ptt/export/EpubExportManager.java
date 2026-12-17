package com.example.ptt.export;

import android.content.Context;
import android.net.Uri;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Формирует EPUB 3 без внешних зависимостей: структура собирается вручную
 * и упаковывается в ZIP по спецификации OCF.
 *
 * <pre>
 * mimetype                    (первый файл, без сжатия)
 * META-INF/container.xml
 * OEBPS/content.opf
 * OEBPS/toc.xhtml, nav.xhtml, style.css
 * OEBPS/text/page-0001.xhtml ...
 * </pre>
 *
 * Заголовки распознаются эвристически: короткая строка без завершающей точки,
 * начинающаяся с номера раздела или заглавной буквы. Первый непустой абзац
 * страницы оформляется как h1.
 */
public final class EpubExportManager {

    private static final String MIMETYPE = "application/epub+zip";

    private static final int MAX_LINE_LENGTH_FOR_HEADING = 80;

    private static final String CONTAINER_XML =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<container version=\"1.0\" "
                    + "xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">\n"
                    + "  <rootfiles>\n"
                    + "    <rootfile full-path=\"OEBPS/content.opf\" "
                    + "media-type=\"application/oebps-package+xml\"/>\n"
                    + "  </rootfiles>\n"
                    + "</container>\n";

    private static final String STYLE_CSS =
            "body { font-family: serif; line-height: 1.5; margin: 1em; }\n"
                    + "h1 { font-size: 1.6em; margin: 0 0 0.8em 0; }\n"
                    + "h2 { font-size: 1.3em; margin: 1.2em 0 0.6em 0; }\n"
                    + "p { margin: 0 0 0.8em 0; text-align: justify; }\n"
                    + "p.title { font-size: 1.4em; font-weight: bold; text-align: left; }\n";

    /**
     * @param context     контекст приложения, используется для ContentResolver
     * @param destination Uri, полученный через SAF (CreateDocument)
     * @param title       название документа
     * @param text        текст документа; страницы разделяются двумя переносами строки
     * @throws IOException если запись в destination не удалась
     */
    public void export(
            Context context,
            Uri destination,
            String title,
            String text
    ) throws IOException {
        if (destination == null) {
            throw new IOException("Destination is not specified");
        }
        if (context == null) {
            throw new IOException("Context is not specified");
        }

        String safeTitle = normalizeTitle(title);
        List<String> pages = splitPages(text);
        String bookId = "urn:uuid:" + UUID.randomUUID();

        try (OutputStream output =
                     context.getContentResolver().openOutputStream(destination)) {
            if (output == null) {
                throw new IOException("Unable to open destination");
            }
            writeArchive(output, safeTitle, bookId, pages);
        }
    }

    private void writeArchive(
            OutputStream output,
            String title,
            String bookId,
            List<String> pages
    ) throws IOException {
        ZipOutputStream archive = new ZipOutputStream(output);

        // mimetype обязан идти первым и быть несжатым (OCF).
        byte[] mimetypeBytes = MIMETYPE.getBytes(StandardCharsets.US_ASCII);
        ZipEntry mimetypeEntry = new ZipEntry("mimetype");
        mimetypeEntry.setMethod(ZipEntry.STORED);
        mimetypeEntry.setSize(mimetypeBytes.length);
        mimetypeEntry.setCompressedSize(mimetypeBytes.length);
        CRC32 crc = new CRC32();
        crc.update(mimetypeBytes);
        mimetypeEntry.setCrc(crc.getValue());
        archive.putNextEntry(mimetypeEntry);
        archive.write(mimetypeBytes);
        archive.closeEntry();

        writeTextEntry(archive, "META-INF/container.xml", CONTAINER_XML);
        writeTextEntry(archive, "OEBPS/style.css", STYLE_CSS);
        writeTextEntry(archive, "OEBPS/content.opf", buildOpf(title, bookId, pages));
        writeTextEntry(archive, "OEBPS/toc.xhtml", buildNcx(title, pages));
        writeTextEntry(archive, "OEBPS/nav.xhtml", buildNav(title, pages));

        for (int i = 0; i < pages.size(); i++) {
            writeTextEntry(
                    archive,
                    pageEntryName(i),
                    buildPageXhtml(title, i, pages.get(i))
            );
        }

        archive.finish();
        archive.flush();
    }

    private static String buildOpf(
            String title,
            String bookId,
            List<String> pages
    ) {
        StringBuilder manifest = new StringBuilder();
        manifest.append("    <item id=\"nav\" href=\"nav.xhtml\" ")
                .append("media-type=\"application/xhtml+xml\" ")
                .append("properties=\"nav\"/>\n");
        manifest.append("    <item id=\"ncx\" href=\"toc.xhtml\" ")
                .append("media-type=\"application/x-dtbncx+xml\"/>\n");
        manifest.append("    <item id=\"style\" href=\"style.css\" ")
                .append("media-type=\"text/css\"/>\n");

        StringBuilder spine = new StringBuilder();
        StringBuilder navigation = new StringBuilder();

        for (int i = 0; i < pages.size(); i++) {
            String id = "page-" + (i + 1);
            String href = "text/page-" + String.format(
                    Locale.US,
                    "%04d",
                    i + 1
            ) + ".xhtml";
            manifest.append("    <item id=\"").append(id).append("\" href=\"")
                    .append(href).append("\" media-type=\"application/xhtml+xml\"/>\n");
            spine.append("    <itemref idref=\"").append(id).append("\"/>\n");
            navigation.append("      <navPoint id=\"navpoint-").append(i + 1)
                    .append("\" playOrder=\"").append(i + 1).append("\">\n")
                    .append("        <navLabel><text>")
                    .append(XmlEscape.escape(pageTitle(i, pages.get(i))))
                    .append("</text></navLabel>\n")
                    .append("        <content src=\"").append(href).append("\"/>\n")
                    .append("      </navPoint>\n");
        }

        StringBuilder opf = new StringBuilder();
        opf.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<package xmlns=\"http://www.idpf.org/2007/opf\" ")
                .append("version=\"3.0\" unique-identifier=\"bookid\">\n")
                .append("  <metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
                .append("xmlns:opf=\"http://www.idpf.org/2007/opf\">\n")
                .append("    <dc:identifier id=\"bookid\">")
                .append(XmlEscape.escape(bookId)).append("</dc:identifier>\n")
                .append("    <dc:title>").append(XmlEscape.escape(title))
                .append("</dc:title>\n")
                .append("    <dc:language>ru</dc:language>\n")
                .append("    <dc:creator>PTT</dc:creator>\n")
                .append("    <meta property=\"dcterms:modified\">")
                .append(modifiedTimestamp()).append("</meta>\n")
                .append("    <meta name=\"cover\" content=\"\"/>\n")
                .append("  </metadata>\n")
                .append("  <manifest>\n")
                .append(manifest)
                .append("  </manifest>\n")
                .append("  <spine toc=\"ncx\">\n")
                .append(spine)
                .append("  </spine>\n")
                .append("</package>\n");
        return opf.toString();
    }

    private static String buildNcx(String title, List<String> pages) {
        StringBuilder navigation = new StringBuilder();
        int order = 1;

        navigation.append("    <navPoint id=\"navpoint-title\" playOrder=\"")
                .append(order++).append("\">\n")
                .append("      <navLabel><text>")
                .append(XmlEscape.escape(title))
                .append("</text></navLabel>\n")
                .append("      <content src=\"nav.xhtml\"/>\n")
                .append("    </navPoint>\n");

        for (int i = 0; i < pages.size(); i++) {
            navigation.append("    <navPoint id=\"navpoint-").append(order)
                    .append("\" playOrder=\"").append(order).append("\">\n")
                    .append("      <navLabel><text>")
                    .append(XmlEscape.escape(pageTitle(i, pages.get(i))))
                    .append("</text></navLabel>\n")
                    .append("      <content src=\"text/page-")
                    .append(String.format(Locale.US, "%04d", i + 1))
                    .append(".xhtml\"/>\n")
                    .append("    </navPoint>\n");
            order++;
        }

        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">\n"
                + "  <head>\n"
                + "    <meta name=\"dtb:uid\" content=\""
                + XmlEscape.escape(title) + "\"/>\n"
                + "    <meta name=\"dtb:depth\" content=\"1\"/>\n"
                + "    <meta name=\"dtb:totalPageCount\" content=\"0\"/>\n"
                + "    <meta name=\"dtb:maxPageNumber\" content=\"0\"/>\n"
                + "  </head>\n"
                + "  <docTitle><text>" + XmlEscape.escape(title)
                + "</text></docTitle>\n"
                + "  <navMap>\n"
                + navigation
                + "  </navMap>\n"
                + "</ncx>\n";
    }

    private static String buildNav(String title, List<String> pages) {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < pages.size(); i++) {
            items.append("      <li><a href=\"text/page-")
                    .append(String.format(Locale.US, "%04d", i + 1))
                    .append(".xhtml\">")
                    .append(XmlEscape.escape(pageTitle(i, pages.get(i))))
                    .append("</a></li>\n");
        }

        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE html>\n"
                + "<html xmlns=\"http://www.w3.org/1999/xhtml\" "
                + "xmlns:epub=\"http://www.idpf.org/2007/ops\" "
                + "lang=\"ru\" xml:lang=\"ru\">\n"
                + "<head>\n"
                + "  <meta charset=\"utf-8\"/>\n"
                + "  <title>" + XmlEscape.escape(title) + "</title>\n"
                + "</head>\n"
                + "<body>\n"
                + "  <nav epub:type=\"toc\" id=\"toc\">\n"
                + "    <h1>" + XmlEscape.escape(title) + "</h1>\n"
                + "    <ol>\n"
                + items
                + "    </ol>\n"
                + "  </nav>\n"
                + "</body>\n"
                + "</html>\n";
    }

    private static String buildPageXhtml(
            String title,
            int pageIndex,
            String pageText
    ) {
        StringBuilder body = new StringBuilder();
        String normalized = normalizeLineEndings(pageText);

        String[] blocks = normalized.split("\n\\s*\n", -1);
        boolean headingWritten = false;

        for (String block : blocks) {
            String paragraph = collapseSpaces(block);
            if (paragraph.isEmpty()) {
                continue;
            }

            if (!headingWritten && isHeading(paragraph)) {
                body.append("    <h1>").append(XmlEscape.escape(paragraph))
                        .append("</h1>\n");
                headingWritten = true;
                continue;
            }
            body.append("    <p>").append(XmlEscape.escape(paragraph))
                    .append("</p>\n");
        }

        if (body.length() == 0) {
            body.append("    <p></p>\n");
        }

        String documentTitle = title == null || title.isEmpty()
                ? pageTitle(pageIndex, pageText)
                : title + " — " + pageTitle(pageIndex, pageText);

        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE html>\n"
                + "<html xmlns=\"http://www.w3.org/1999/xhtml\" "
                + "lang=\"ru\" xml:lang=\"ru\">\n"
                + "<head>\n"
                + "  <meta charset=\"utf-8\"/>\n"
                + "  <title>" + XmlEscape.escape(documentTitle) + "</title>\n"
                + "  <link rel=\"stylesheet\" type=\"text/css\" href=\"../style.css\"/>\n"
                + "</head>\n"
                + "<body>\n"
                + body
                + "</body>\n"
                + "</html>\n";
    }

    private static String pageTitle(int pageIndex, String pageText) {
        String[] lines = normalizeLineEndings(pageText).split("\n");
        for (String line : lines) {
            String candidate = collapseSpaces(line);
            if (!candidate.isEmpty()) {
                return candidate.length() > 80
                        ? candidate.substring(0, 80) + "..."
                        : candidate;
            }
        }
        return "Страница " + (pageIndex + 1);
    }

    private static boolean isHeading(String paragraph) {
        if (paragraph.length() > MAX_LINE_LENGTH_FOR_HEADING) {
            return false;
        }
        if (paragraph.contains(". ") || paragraph.endsWith(".")) {
            return false;
        }

        char first = paragraph.charAt(0);
        if (Character.isDigit(first)) {
            return looksLikeSectionNumber(paragraph);
        }
        return Character.isUpperCase(first)
                && paragraph.length() > 2
                && countLetters(paragraph) >= 3;
    }

    /**
     * Распознаёт нумерацию вида "1. Введение", "2.1 Метод", "Глава 3".
     */
    private static boolean looksLikeSectionNumber(String paragraph) {
        int digits = 0;
        while (digits < paragraph.length()
                && (Character.isDigit(paragraph.charAt(digits))
                || paragraph.charAt(digits) == '.')) {
            digits++;
        }
        if (digits == 0) {
            return false;
        }
        return digits < paragraph.length()
                && Character.isWhitespace(paragraph.charAt(digits));
    }

    private static int countLetters(String value) {
        int count = 0;
        for (int i = 0; i < value.length(); i++) {
            if (Character.isLetter(value.charAt(i))) {
                count++;
            }
        }
        return count;
    }

    private static List<String> splitPages(String text) {
        List<String> pages = new ArrayList<>();
        String normalized = normalizeLineEndings(text);
        if (normalized.trim().isEmpty()) {
            pages.add("");
            return pages;
        }

        String[] parts = normalized.split("\n\n");
        pages.addAll(Arrays.asList(parts));
        if (pages.isEmpty()) {
            pages.add(normalized);
        }
        return pages;
    }

    private static String normalizeLineEndings(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String collapseSpaces(String value) {
        if (value == null) {
            return "";
        }
        String collapsed = value.replaceAll("[ \t\u00A0]+", " ").trim();
        return XmlEscape.sanitize(collapsed);
    }

    private static String normalizeTitle(String title) {
        String sanitized = XmlEscape.sanitize(
                title == null ? "" : title.trim()
        );
        if (sanitized.isEmpty()) {
            return "Документ";
        }
        return sanitized.length() > 120
                ? sanitized.substring(0, 120)
                : sanitized;
    }

    private static String modifiedTimestamp() {
        return new SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                Locale.US
        ).format(new Date());
    }

    private static String pageEntryName(int pageIndex) {
        return "OEBPS/text/page-"
                + String.format(Locale.US, "%04d", pageIndex + 1)
                + ".xhtml";
    }

    private static void writeTextEntry(
            ZipOutputStream archive,
            String name,
            String content
    ) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        archive.putNextEntry(entry);
        archive.write(content.getBytes(StandardCharsets.UTF_8));
        archive.closeEntry();
    }
}
