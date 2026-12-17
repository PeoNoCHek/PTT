package com.example.ptt;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.core.app.ActivityScenario;
import androidx.test.espresso.Espresso;
import androidx.test.espresso.action.ViewActions;
import androidx.test.espresso.assertion.ViewAssertions;
import androidx.test.espresso.matcher.ViewMatchers;

import com.example.ptt.cache.Document;
import com.example.ptt.cache.PageResult;
import com.example.ptt.cache.StorageManager;
import com.example.ptt.cache.OcrCacheManager;
import com.example.ptt.settings.SecureApiKeyStore;
import com.example.ptt.settings.SettingsActivity;
import com.example.ptt.export.EpubExportManager;
import com.example.ptt.export.PdfExportManager;
import com.example.ptt.export.TxtExportManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import com.example.ptt.history.RecentDocumentsActivity;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

/**
 * Instrumented test, which will execute on an Android device.
 *
 * @see <a href="http://d.android.com/tools/testing">Testing documentation</a>
 */
@RunWith(AndroidJUnit4.class)
public class ExampleInstrumentedTest {
    @Test
    public void useAppContext() {
        // Context of the app under test.
        Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.example.ptt", appContext.getPackageName());
    }

    @Test
    public void storageSavesReadsAndDeletesDocumentWithPages() {
        Context appContext = InstrumentationRegistry
                .getInstrumentation()
                .getTargetContext();
        StorageManager storage = new StorageManager(appContext);

        Document document = Document.create("Проверка SQLite");
        storage.saveDocument(document);

        PageResult firstPage = new PageResult(
                0,
                "content://test/page/1",
                "Первая строка",
                120,
                PageResult.Status.COMPLETED,
                ""
        );
        PageResult secondPage = new PageResult(
                1,
                "content://test/page/2",
                "",
                80,
                PageResult.Status.FAILED,
                "OCR error"
        );

        storage.savePageResult(document.getId(), firstPage);
        storage.savePageResult(document.getId(), secondPage);

        Document stored = storage.getDocument(document.getId());
        assertNotNull(stored);
        assertEquals("Проверка SQLite", stored.getTitle());
        assertEquals(2, stored.getPageCount());
        assertEquals("Первая строка", stored.getPages().get(0).getText());
        assertEquals(PageResult.Status.FAILED, stored.getPages().get(1).getStatus());

        List<Document> recent = storage.getRecentDocuments(10);
        boolean found = false;
        for (Document item : recent) {
            if (item.getId().equals(document.getId())) {
                found = true;
                break;
            }
        }
        assertTrue(found);

        storage.deleteDocument(document.getId());
        assertNull(storage.getDocument(document.getId()));
        storage.close();
    }

    @Test
    public void storageKeepsPageOrderAndReplacesPageResult() {
        Context appContext = InstrumentationRegistry
                .getInstrumentation()
                .getTargetContext();
        StorageManager storage = new StorageManager(appContext);
        Document document = Document.create("Порядок страниц");

        storage.saveDocument(document);
        storage.savePageResult(
                document.getId(),
                PageResult.pending(1, "content://test/page/2")
        );
        storage.savePageResult(
                document.getId(),
                PageResult.pending(0, "content://test/page/1")
        );
        storage.savePageResult(
                document.getId(),
                new PageResult(
                        0,
                        "content://test/page/1",
                        "Исправленный текст",
                        90,
                        PageResult.Status.COMPLETED,
                        ""
                )
        );

        Document stored = storage.getDocument(document.getId());
        assertNotNull(stored);
        assertEquals(2, stored.getPageCount());
        assertEquals("content://test/page/1", stored.getPages().get(0).getSourceUri());
        assertEquals("Исправленный текст", stored.getPages().get(0).getText());
        assertEquals("content://test/page/2", stored.getPages().get(1).getSourceUri());

        storage.deleteDocument(document.getId());
        storage.close();
    }

    @Test
    public void historyShowsDocumentAndOpensViewer() throws InterruptedException {
        Context appContext = InstrumentationRegistry
                .getInstrumentation()
                .getTargetContext();
        StorageManager storage = new StorageManager(appContext);

        Document document = new Document(
                "history-test-document",
                "Instrumented history test",
                1000,
                System.currentTimeMillis(),
                Document.Status.COMPLETED,
                Collections.singletonList(
                        new PageResult(
                                0,
                                "content://test/history",
                                "Текст сохраненного документа",
                                120,
                                PageResult.Status.COMPLETED,
                                ""
                        )
                )
        );
        storage.saveDocument(document);

        try (ActivityScenario<RecentDocumentsActivity> scenario =
                     ActivityScenario.launch(RecentDocumentsActivity.class)) {
            Thread.sleep(500);
            Espresso.onView(
                    ViewMatchers.withText("Instrumented history test")
            ).check(ViewAssertions.matches(ViewMatchers.isDisplayed()));

            Espresso.onView(
                    ViewMatchers.withText("Instrumented history test")
            ).perform(ViewActions.click());

            Espresso.onView(
                    ViewMatchers.withId(
                            R.id.viewerTitle
                    )
            ).check(
                    ViewAssertions.matches(
                            ViewMatchers.withText("Instrumented history test")
                    )
            );
            Espresso.onView(
                    ViewMatchers.withId(
                            R.id.viewerText
                    )
            ).check(
                    ViewAssertions.matches(
                            ViewMatchers.withText("Текст сохраненного документа")
                    )
            );
        }

        storage.deleteDocument(document.getId());
        storage.close();
    }

    @Test
    public void ocrCacheReturnsSavedResultByImageHash() {
        Context appContext = InstrumentationRegistry
                .getInstrumentation()
                .getTargetContext();
        OcrCacheManager cache = new OcrCacheManager(appContext);
        String imageHash = "test_sha256_";

        for (int i = 0; i < 64; i++) {
            imageHash += Integer.toHexString(i % 16);
        }

        cache.saveCachedResult(
                imageHash,
                "content://test/cached-page",
                "Кэшированный OCR-текст",
                0.87f,
                3,
                450,
                0.61f,
                1
        );

        OcrCacheManager.CachedOcrResult result =
                cache.getCachedResult(imageHash);

        assertNotNull(result);
        assertEquals("Кэшированный OCR-текст", result.getText());
        assertEquals(0.87f, result.getAverageConfidence(), 0.001f);
        assertEquals(3, result.getRecognizedLineCount());
        assertEquals(450, result.getProcessingTimeMs());
        assertEquals(0.61f, result.getMinimumConfidence(), 0.001f);
        assertEquals(1, result.getLowConfidenceLineCount());

        cache.close();
    }

    @Test
    public void secureApiKeyStoreEncryptsLoadsAndClearsKey() throws Exception {
        Context appContext = InstrumentationRegistry
                .getInstrumentation()
                .getTargetContext();
        SecureApiKeyStore store = new SecureApiKeyStore(appContext);

        store.clear();
        assertEquals("", store.load());

        store.save("test-secret-api-key");
        assertEquals("test-secret-api-key", store.load());

        SharedPreferences preferences =
                appContext.getSharedPreferences(
                        SettingsActivity.PREFS_NAME,
                        Context.MODE_PRIVATE
                );
        assertFalse(
                preferences.contains(SettingsActivity.KEY_API_KEY)
        );
        assertTrue(
                preferences.contains("encrypted_api_key")
        );

        store.clear();
        assertEquals("", store.load());
    }

    @Test
    public void pdfExportCreatesNonEmptyPdfFile() throws Exception {
        Context appContext = InstrumentationRegistry
                .getInstrumentation()
                .getTargetContext();
        File file = new File(
                appContext.getCacheDir(),
                "pdf-export-test.pdf"
        );
        if (file.exists()) {
            assertTrue(file.delete());
        }

        Uri uri = Uri.fromFile(file);
        new PdfExportManager().export(
                appContext,
                uri,
                "Тестовый документ",
                "Первая строка\nВторая строка"
        );

        assertTrue(file.exists());
        assertTrue(file.length() > 100);

        try (FileInputStream stream = new FileInputStream(file)) {
            byte[] header = new byte[5];
            assertEquals(5, stream.read(header));
            assertEquals(
                    "%PDF-",
                    new String(header, StandardCharsets.US_ASCII)
            );
        }

        assertTrue(file.delete());
    }

    @Test
    public void storageKeepsRawAndProcessedDocumentText() {
        Context appContext = InstrumentationRegistry
                .getInstrumentation()
                .getTargetContext();
        StorageManager storage = new StorageManager(appContext);

        Document document = new Document(
                "raw-processed-document",
                "Раздельный текст",
                1000,
                2000,
                Document.Status.COMPLETED,
                Collections.emptyList(),
                "Исходный текст OCR",
                "Обработанный текст",
                Document.TextProcessingStatus.COMPLETED,
                "api:test-model",
                ""
        );
        storage.saveDocument(document);

        Document stored = storage.getDocument(document.getId());
        assertNotNull(stored);
        assertEquals("Исходный текст OCR", stored.getRawText());
        assertEquals("Обработанный текст", stored.getProcessedText());
        assertEquals(
                Document.TextProcessingStatus.COMPLETED,
                stored.getTextProcessingStatus()
        );
        assertEquals("api:test-model", stored.getTextProcessingProvider());

        storage.deleteDocument(document.getId());
        storage.close();
    }

    @Test
    public void epubExportCreatesValidArchiveStructure() throws Exception {
        Context appContext = InstrumentationRegistry
                .getInstrumentation()
                .getTargetContext();
        File file = new File(appContext.getCacheDir(), "epub-export-test.epub");
        if (file.exists()) {
            assertTrue(file.delete());
        }

        Uri uri = Uri.fromFile(file);
        new EpubExportManager().export(
                appContext,
                uri,
                "Тестовый документ",
                "1. Введение\n\nПервая страница & <текст>.\n\n2. Метод"
        );

        assertTrue(file.exists());
        assertTrue(file.length() > 200);

        Set<String> entries = new HashSet<>();
        boolean mimetypeFirst = false;
        String mimetypeContent = null;

        try (ZipInputStream archive =
                     new ZipInputStream(
                             new FileInputStream(file)
                     )) {
            ZipEntry entry;
            int index = 0;
            while ((entry = archive.getNextEntry()) != null) {
                entries.add(entry.getName());
                if (index == 0) {
                    mimetypeFirst = "mimetype".equals(entry.getName());
                    mimetypeContent = readEntry(archive);
                }
                index++;
            }
        }

        assertTrue("mimetype должен идти первым", mimetypeFirst);
        assertEquals("application/epub+zip", mimetypeContent);
        assertTrue(entries.contains("META-INF/container.xml"));
        assertTrue(entries.contains("OEBPS/content.opf"));
        assertTrue(entries.contains("OEBPS/nav.xhtml"));
        assertTrue(entries.contains("OEBPS/toc.xhtml"));
        assertTrue(entries.contains("OEBPS/style.css"));
        assertTrue(entries.contains("OEBPS/text/page-0001.xhtml"));
        assertTrue(entries.contains("OEBPS/text/page-0002.xhtml"));

        String opf = readZipEntry(file, "OEBPS/content.opf");
        assertTrue(opf.contains("Тестовый документ"));
        assertTrue(opf.contains("page-0001"));

        String firstPage = readZipEntry(file, "OEBPS/text/page-0001.xhtml");
        assertTrue(firstPage.contains("&amp;"));
        assertTrue(firstPage.contains("&lt;"));
        assertFalse(firstPage.contains("& <"));

        assertTrue(file.delete());
    }

    @Test
    public void txtExportWritesUtf8Content() throws Exception {
        Context appContext = InstrumentationRegistry
                .getInstrumentation()
                .getTargetContext();
        File file = new File(appContext.getCacheDir(), "txt-export-test.txt");
        if (file.exists()) {
            assertTrue(file.delete());
        }

        Uri uri = Uri.fromFile(file);
        new TxtExportManager().export(
                appContext,
                uri,
                "Заголовок",
                "Тело документа"
        );

        assertTrue(file.exists());
        byte[] content;
        try (FileInputStream stream = new FileInputStream(file)) {
            content = new byte[(int) file.length()];
            assertEquals(content.length, stream.read(content));
        }

        String text = new String(
                content,
                StandardCharsets.UTF_8
        );
        assertTrue(text.contains("Заголовок"));
        assertTrue(text.contains("Тело документа"));

        assertTrue(file.delete());
    }

    private static String readEntry(ZipInputStream archive)
            throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int read;
        while ((read = archive.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
        }
        return new String(
                buffer.toByteArray(),
                StandardCharsets.UTF_8
        );
    }

    private static String readZipEntry(File file, String name) throws Exception {
        try (ZipInputStream archive =
                     new ZipInputStream(
                             new FileInputStream(file)
                     )) {
            ZipEntry entry;
            while ((entry = archive.getNextEntry()) != null) {
                if (name.equals(entry.getName())) {
                    return readEntry(archive);
                }
            }
        }
        return "";
    }
}