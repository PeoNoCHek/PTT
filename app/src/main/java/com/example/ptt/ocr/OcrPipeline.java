package com.example.ptt.ocr;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Log;

import com.example.ptt.cache.OcrCacheManager;
import com.example.ptt.cache.PageResult;
import com.example.ptt.settings.SettingsActivity;
import com.example.ptt.textprocessing.PageJoinFilter;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/**
 * Конвейер распознавания страниц: кэш, декодирование, OCR, сохранение.
 * Превращает список {@link Uri} в список {@link PageResult}. Всё,
 * что относится к UI, вынесено в {@link Listener}.
 * Вызывающий код обязан предоставить рабочий поток: методы
 * {@code processPage} и {@code decodeBitmap} выполняются в фоне.
 */
public final class OcrPipeline {

    private static final String TAG = "OcrPipeline";

    /**
     * <b>Почему 2400 достаточно.</b> Детектор Surya сам приводит вход
     * к 1200x1200. Замерено на 8 страницах: кадр 1920x2560 — CER 4.36 %,
     * уменьшенный вдвое 960x1280 — 4.39 % (0.03 п.п. — шум), зато битмап
     * 5 МБ против 19.7 МБ. Цифры получены после исправления формы боксов:
     * пока детектор возвращал выровненные прямоугольники вместо наклонных
     * квадов, низкое разрешение давало ложные +2.5 п.п.
     */
    public static final int MAX_IMAGE_SIDE = 2400;

    /**
     * Изображения мельче увеличиваются вдвое перед распознаванием.
     * Замерено на обложке 430x600: Paddle на нативном размере сливает тире
     * со строкой («-У ТЕБЯ») и теряет запятую, после x2 читает «— У ТЕБЯ»
     * и «КНИГА, КОТОРАЯ». Surya не меняется (сам приводит вход к 1200).
     */
    public static final int MIN_IMAGE_SIDE = 1200;

    /**
     * Все методы вызываются на потоке, который передал вызывающий код;
     * переключение на главный — ответственность реализации слушателя.
     */
    public interface Listener {

        void onPageStarted(int pageIndex, int totalPages);

        void onPageFromCache(int pageIndex, int totalPages);

        void onPageRecognized(int pageIndex, int totalPages);

        void onPageFailed(int pageIndex, int totalPages, String error);

        void onCompleted(List<PageResult> pages);

        /**
         * Проверка актуальности текущего прогона. Если вернуть
         * {@code false}, конвейер прекращает работу.
         */
        boolean isActive();
    }

    /**
     * Куда сохранять промежуточные результаты.
     */
    public interface Storage {

        void savePage(PageResult page);

        void saveCache(
                String imageHash,
                String sourceUri,
                OcrPageResult source,
                String text
        );

        /**
         * Сообщает SHA-256 файла страницы: UI-слой может запомнить хеш
         * и не читать файл заново ради ключа LLM-кэша.
         */
        default void noteImageHash(String sourceUri, String imageHash) {
        }
    }

    private final ContentResolver contentResolver;
    private final OcrEngine ocrEngine;
    private final OcrCacheManager cacheManager;
    private final ExecutorService executor;
    private final Storage storage;
    private final OcrTextFilter textFilter;
    private final String detectorName;
    private final Context appContext;

    /** Ленивые синглтоны: словари ru и en грузятся один раз на процесс. */
    private static volatile DictionaryWordSplitter ruSplitter;
    private static volatile DictionaryWordSplitter enSplitter;

    private static String splitDictionaryGlues(Context context, String text) {
        DictionaryWordSplitter ru = ruSplitter;
        DictionaryWordSplitter en = enSplitter;
        if (ru == null || en == null) {
            synchronized (DictionaryWordSplitter.class) {
                if (ruSplitter == null) {
                    ruSplitter = loadSplitter(context, "ru", false);
                }
                if (enSplitter == null) {
                    enSplitter = loadSplitter(context, "en", true);
                }
                ru = ruSplitter;
                en = enSplitter;
            }
        }
        return en.split(ru.split(text));
    }

    private static DictionaryWordSplitter loadSplitter(
            Context context,
            String lang,
            boolean latin
    ) {
        List<String> words = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                        context.getAssets().open("dict/" + lang + "_words.txt"),
                        StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isEmpty()) {
                    words.add(line);
                }
            }
        } catch (Exception error) {
            Log.w(TAG, "Словарь склеек " + lang + " не загружен", error);
            words.clear();
        }
        WordBloom knownWords = null;
        try (InputStream bloomStream =
                     context.getAssets().open("dict/" + lang + "_words.bloom")) {
            knownWords = new WordBloom(readAll(bloomStream));
        } catch (Exception error) {
            Log.w(TAG, "Фильтр словоформ " + lang + " не загружен", error);
        }
        return new DictionaryWordSplitter(words, knownWords, latin);
    }

    public OcrPipeline(
            Context context,
            OcrEngine ocrEngine,
            OcrCacheManager cacheManager,
            ExecutorService executor,
            Storage storage
    ) {
        this(
                context,
                ocrEngine,
                cacheManager,
                executor,
                storage,
                new HeuristicTextFilter()
        );
    }

    public OcrPipeline(
            Context context,
            OcrEngine ocrEngine,
            OcrCacheManager cacheManager,
            ExecutorService executor,
            Storage storage,
            OcrTextFilter textFilter
    ) {
        this.contentResolver = context.getApplicationContext()
                .getContentResolver();
        this.appContext = context.getApplicationContext();
        this.ocrEngine = ocrEngine;
        this.cacheManager = cacheManager;
        this.executor = executor;
        this.storage = storage;
        this.textFilter = textFilter == null
                ? OcrTextFilter.NONE
                : textFilter;
        // Режим детектора — часть ключа OCR-кэша: текст, распознанный
        // другим детектором, не должен возвращаться при переключении.
        this.detectorName = SettingsActivity.readDetector(
                context.getApplicationContext()
        );
    }

    /**
     * Запускает обработку списка изображений.
     *
     * @param uris     выбранные изображения в нужном порядке
     * @param listener приёмник событий и проверка актуальности
     */
    public void start(List<Uri> uris, List<PageResult> pages, Listener listener) {
        if (uris == null || uris.isEmpty() || listener == null) {
            return;
        }
        processPage(uris, 0, pages, listener);
    }

    private void processPage(
            List<Uri> uris,
            int index,
            List<PageResult> pages,
            Listener listener
    ) {
        if (!listener.isActive()) {
            return;
        }
        if (index >= uris.size()) {
            listener.onCompleted(pages);
            return;
        }

        final int total = uris.size();
        listener.onPageStarted(index, total);

        Uri uri = uris.get(index);
        executor.execute(() -> {
            if (!listener.isActive()) {
                return;
            }

            String imageHash = calculateImageHash(uri);
            if (imageHash != null) {
                storage.noteImageHash(uri.toString(), imageHash);
                OcrCacheManager.CachedOcrResult cached =
                        cacheManager.getCachedResult(imageHash, detectorName);
                if (cached != null) {
                    PageResult page = fromCache(index, uri, cached);
                    pages.set(index, page);
                    storage.savePage(page);
                    listener.onPageFromCache(index, total);
                    processPage(uris, index + 1, pages, listener);
                    return;
                }
            }

            Bitmap bitmap = decodeBitmap(uri);
            if (bitmap == null) {
                Log.e(TAG, "Не удалось декодировать изображение: " + uri);
                PageResult failed = failed(
                        index,
                        uri,
                        "Unable to decode image"
                );
                pages.set(index, failed);
                storage.savePage(failed);
                listener.onPageFailed(index, total, "Unable to decode image");
                processPage(uris, index + 1, pages, listener);
                return;
            }

            // Предобработка: оттенки серого и автоконтраст.
            // Улучшает распознавание фотографий с неравномерным освещением.
            Bitmap prepared = ImagePreprocessor.prepareAndRecycleSource(bitmap);

            recognize(prepared, uri, imageHash, index, pages, uris, listener);
        });
    }

    private void recognize(
            Bitmap bitmap,
            Uri uri,
            String imageHash,
            int index,
            List<PageResult> pages,
            List<Uri> uris,
            Listener listener
    ) {
        final int total = uris.size();

        ocrEngine.recognize(bitmap, new OcrEngine.ResultCallback() {
            @Override
            public void onSuccess(OcrPageResult result) {
                try {
                    if (!listener.isActive()) {
                        return;
                    }
                    // Шаг 1: геометрическая фильтрация. Строки из врезок
                    // и колонтитулов выбиваются из общего потока по ширине.
                    OcrLayoutFilter.Result layout =
                            OcrLayoutFilter.filter(result.getLines());
                    if (layout.hasRemovals()) {
                        Log.i(TAG, "Страница " + (index + 1)
                                + ": " + layout.describe());
                    }

                    // Шаг 2: отсев обрывков соседней страницы на краях кадра.
                    // Работает по X-полям, а не по длине строки, поэтому
                    // не страдают заголовки и концы абзацев.
                    List<OcrLine> keptLines = OcrLayoutFilter.filterByPageMargins(
                            layout.getKept()
                    );
                    if (keptLines.size() != layout.getKept().size()) {
                        Log.i(TAG, "Страница " + (index + 1)
                                + ": отсеяно обрывков полей "
                                + (layout.getKept().size() - keptLines.size()));
                    }

                    // Шаг 3: текстовый фильтр мусорных строк.
                    // Применяется к тексту, собранному из отобранных строк.
                    String rawText = joinLines(keptLines);
                    String pageText = textFilter.filter(rawText);
                    if (!pageText.equals(rawText)) {
                        Log.i(TAG, "Страница " + (index + 1)
                                + ": фильтр убрал "
                                + (rawText.length() - pageText.length())
                                + " символов");
                    }

                    // Шаг 4: латинские буквы внутри русских слов.
                    // Распознаватель путает визуально одинаковые буквы
                    // двух алфавитов («рhилиа», «мудроstиему»). Правило
                    // работает только со словами, где уже есть кириллица,
                    // поэтому PDF, URL и прочая настоящая латиница цела.
                    String fixedText = LatinCyrillicFixer.fix(pageText);
                    if (!fixedText.equals(pageText)) {
                        Log.i(TAG, "Страница " + (index + 1)
                                + ": исправлено латинских вставок");
                        pageText = fixedText;
                    }

                    // Шаг 5: разбить склеенные слова по смене регистра.
                    // «ДревнейИндии» → «Древней Индии». Без словаря
                    // надёжен только признак регистра: правило «слово
                    // делится на два слова» портит «древности»,
                    // «человека», «самопознания».
                    String splitText = GluedWordSplitter.split(pageText);
                    if (!splitText.equals(pageText)) {
                        Log.i(TAG, "Страница " + (index + 1)
                                + ": разделено склеенных слов");
                        pageText = splitText;
                    }

                    // Шаг 6: словарный разделитель склеек строчных слов
                    // («историческиетипы» → «исторические типы»).
                    String dictText = splitDictionaryGlues(appContext, pageText);
                    if (!dictText.equals(pageText)) {
                        Log.i(TAG, "Страница " + (index + 1)
                                + ": разделено склеек по словарю");
                        pageText = dictText;
                    }

                    // Шаг 7: нормализация пробелов и пунктуации.
                    // Структура строк сохраняется: по ней OcrQualityAssessor
                    // считает статистику, а модель видит структуру страницы.
                    pageText = PageJoinFilter.normalizeSpaces(pageText);

                    PageResult page = new PageResult(
                            index,
                            uri.toString(),
                            pageText,
                            result.getProcessingTimeMs(),
                            PageResult.Status.COMPLETED,
                            "",
                            result.getAverageConfidence(),
                            result.getRecognizedLineCount(),
                            result.getMinimumConfidence(),
                            result.getLowConfidenceLineCount(),
                            false
                    );
                    pages.set(index, page);
                    storage.savePage(page);

                    if (imageHash != null) {
                        storage.saveCache(imageHash, uri.toString(), result, pageText);
                    }

                    listener.onPageRecognized(index, total);
                    processPage(uris, index + 1, pages, listener);
                } finally {
                    if (!bitmap.isRecycled()) {
                        bitmap.recycle();
                    }
                }
            }

            @Override
            public void onError(Throwable error) {
                try {
                    if (!listener.isActive()) {
                        return;
                    }
                    String message = error.getMessage() == null
                            ? error.getClass().getSimpleName()
                            : error.getMessage();
                    Log.e(TAG, "OCR не удался для страницы "
                            + (index + 1), error);

                    PageResult failed = failed(index, uri, message);
                    pages.set(index, failed);
                    storage.savePage(failed);
                    listener.onPageFailed(index, total, message);
                    processPage(uris, index + 1, pages, listener);
                } finally {
                    if (!bitmap.isRecycled()) {
                        bitmap.recycle();
                    }
                }
            }
        });
    }

    /**
     * Фрагменты одной визуальной строки соединяются пробелом,
     * разные строки — переводом строки.
     */
    private static String joinLines(List<OcrLine> lines) {
        return OcrLineJoiner.join(lines);
    }

    private static PageResult fromCache(
            int index,
            Uri uri,
            OcrCacheManager.CachedOcrResult cached
    ) {
        return new PageResult(
                index,
                uri.toString(),
                cached.getText(),
                0,
                PageResult.Status.COMPLETED,
                "",
                cached.getAverageConfidence(),
                cached.getRecognizedLineCount(),
                cached.getMinimumConfidence(),
                cached.getLowConfidenceLineCount(),
                true
        );
    }

    private static PageResult failed(int index, Uri uri, String message) {
        return new PageResult(
                index,
                uri.toString(),
                "",
                0,
                PageResult.Status.FAILED,
                message
        );
    }

    /**
     * Декодирует изображение с ограничением длинной стороны. Сначала читает
     * только границы ({@code inJustDecodeBounds}), затем подбирает
     * {@code inSampleSize}, чтобы не держать в памяти полноразмерный Bitmap.
     *
     * @return уменьшенный Bitmap либо {@code null} при ошибке
     */
    /**
     * {@code inSampleSize} умеет только уменьшать в целое число раз. Для кадра
     * 4000x3000 после двукратного уменьшения 2000x1500 в норме, но снимки
     * 6000 пикселей после шага оставляют 3000 — их дорезаем точно.
     */
    private static byte[] readAll(InputStream stream) throws Exception {
        ByteArrayOutputStream buffer =
                new ByteArrayOutputStream();
        byte[] chunk = new byte[1 << 16];
        int read;
        while ((read = stream.read(chunk)) > 0) {
            buffer.write(chunk, 0, read);
        }
        return buffer.toByteArray();
    }

    /**
     * На маленьких картинках детектору не хватает пикселей на строку.
     * Потолок — {@link #MAX_IMAGE_SIDE}.
     */
    private static Bitmap scaleUpSmall(Bitmap source) {
        if (source == null) {
            return null;
        }
        int width = source.getWidth();
        int height = source.getHeight();
        int longest = Math.max(width, height);
        if (longest <= 0 || longest >= MIN_IMAGE_SIDE) {
            return source;
        }

        float scale = Math.min(2f, (float) MAX_IMAGE_SIDE / longest);
        if (scale <= 1f) {
            return source;
        }
        Bitmap scaled = Bitmap.createScaledBitmap(
                source,
                Math.max(1, Math.round(width * scale)),
                Math.max(1, Math.round(height * scale)),
                true);
        if (scaled != source) {
            source.recycle();
        }
        return scaled;
    }

    private static Bitmap scaleDownToLimit(Bitmap source) {
        if (source == null) {
            return null;
        }
        int width = source.getWidth();
        int height = source.getHeight();
        int longest = Math.max(width, height);
        if (longest <= MAX_IMAGE_SIDE) {
            return source;
        }

        float scale = (float) MAX_IMAGE_SIDE / longest;
        int targetWidth = Math.max(1, Math.round(width * scale));
        int targetHeight = Math.max(1, Math.round(height * scale));
        Bitmap scaled = Bitmap.createScaledBitmap(
                source, targetWidth, targetHeight, true);
        if (scaled != source) {
            source.recycle();
        }
        return scaled;
    }

    public Bitmap decodeBitmap(Uri uri) {
        try (InputStream boundsStream = contentResolver.openInputStream(uri)) {
            if (boundsStream == null) {
                return null;
            }

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(boundsStream, null, bounds);

            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }

            int longestSide = Math.max(bounds.outWidth, bounds.outHeight);
            int sampleSize = 1;
            while (longestSide / sampleSize > MAX_IMAGE_SIDE) {
                sampleSize *= 2;
            }

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sampleSize;
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;

            try (InputStream imageStream = contentResolver.openInputStream(uri)) {
                if (imageStream == null) {
                    return null;
                }
                Bitmap decoded = BitmapFactory.decodeStream(
                        imageStream, null, options);
                return scaleUpSmall(scaleDownToLimit(decoded));
            }
        } catch (Exception error) {
            Log.e(TAG, "Не удалось прочитать изображение: " + uri, error);
            return null;
        }
    }

    /**
     * Вычисляет SHA-256 отпечаток содержимого файла.
     * Используется как ключ OCR-кэша.
     */
    public String calculateImageHash(Uri uri) {
        try (InputStream stream = contentResolver.openInputStream(uri)) {
            if (stream == null) {
                return null;
            }

            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = stream.read(buffer)) != -1) {
                digest.update(buffer, 0, bytesRead);
            }

            byte[] hash = digest.digest();
            StringBuilder result = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                result.append(String.format(Locale.US, "%02x", value & 0xff));
            }
            return result.toString();
        } catch (Exception error) {
            Log.e(TAG, "Не удалось вычислить хеш изображения", error);
            return null;
        }
    }
}
