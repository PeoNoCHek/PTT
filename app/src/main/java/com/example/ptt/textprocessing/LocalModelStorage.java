package com.example.ptt.textprocessing;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Работа с локальными файлами моделей LiteRT-LM (*.litertlm). */
public final class LocalModelStorage {

    private static final String TAG = "LocalModelStorage";

    /** Минимальный разумный размер файла модели: всё, что меньше, считаем мусором. */
    public static final long MIN_MODEL_SIZE_BYTES = 100L * 1024 * 1024;

    private static final String MODELS_DIR_NAME = "models";
    private static final String MODEL_EXTENSION = ".litertlm";
    private static final int COPY_BUFFER_SIZE = 1024 * 1024;

    private final Context appContext;

    public LocalModelStorage(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public File getModelsDirectory() {
        File external = appContext.getExternalFilesDir(MODELS_DIR_NAME);
        if (external != null) {
            return external;
        }
        return new File(appContext.getFilesDir(), MODELS_DIR_NAME);
    }

    public String getModelsDirectoryPath() {
        return getModelsDirectory().getAbsolutePath();
    }

    public File getInternalModelsDirectory() {
        File directory = new File(appContext.getFilesDir(), MODELS_DIR_NAME);
        if (!directory.exists() && !directory.mkdirs()) {
            return directory;
        }
        return directory;
    }

    /** Каталог кэша LiteRT-LM для ускорения повторной загрузки модели. */
    public String getCacheDirectoryPath() {
        File directory = new File(appContext.getCacheDir(), "litertlm");
        if (!directory.exists() && !directory.mkdirs()) {
            Log.w(TAG, "Не удалось создать каталог кэша: " + directory);
        }
        return directory.getAbsolutePath();
    }

    /** Ищет первый подходящий файл модели: сначала во внешнем, затем во внутреннем. */
    public File findModel() {
        List<File> candidates = listModels();
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    /** Все подходящие файлы моделей из обоих каталогов. */
    public List<File> listModels() {
        List<File> result = new ArrayList<>();
        collectModels(getModelsDirectory(), result);
        collectModels(getInternalModelsDirectory(), result);

        result.sort(Comparator.comparingLong(File::lastModified).reversed());
        return result;
    }

    public String describeState() {
        List<File> models = listModels();
        if (!models.isEmpty()) {
            File model = models.get(0);
            return "Найдено моделей: " + models.size()
                    + ". Активная: "
                    + model.getName()
                    + " ("
                    + formatSize(model.length())
                    + ")";
        }

        File directory = getModelsDirectory();
        if (!directory.exists()) {
            return "Папка для моделей ещё не создана: " + directory.getAbsolutePath();
        }
        return "Модель не найдена. Скопируйте файл *"
                + MODEL_EXTENSION
                + " в "
                + directory.getAbsolutePath();
    }

    /**
     * @param sourceUri Uri, полученный через SAF (OpenDocument)
     * @param displayName имя файла, под которым нужно сохранить модель
     * @return файл во внутреннем каталоге
     * @throws IOException если открыть источник или записать файл не удалось
     */
    public File importFromUri(Uri sourceUri, String displayName) throws IOException {
        if (sourceUri == null) {
            throw new IOException("Не выбран файл модели");
        }

        File directory = getInternalModelsDirectory();
        File destination = new File(directory, sanitizeFileName(displayName));

        try (InputStream input = appContext.getContentResolver()
                .openInputStream(sourceUri)) {
            if (input == null) {
                throw new IOException("Не удалось открыть выбранный файл");
            }
            try (OutputStream output = new FileOutputStream(destination)) {
                byte[] buffer = new byte[COPY_BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }
                output.flush();
            }
        }

        if (destination.length() < MIN_MODEL_SIZE_BYTES) {
            long size = destination.length();
            //noinspection ResultOfMethodCallIgnored
            destination.delete();
            throw new IOException(
                    "Файл слишком мал для модели (" + formatSize(size) + ")"
            );
        }

        return destination;
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " Б";
        }
        double kilobytes = bytes / 1024.0;
        if (kilobytes < 1024) {
            return String.format(Locale.US, "%.1f КБ", kilobytes);
        }
        double megabytes = kilobytes / 1024.0;
        if (megabytes < 1024) {
            return String.format(Locale.US, "%.1f МБ", megabytes);
        }
        return String.format(Locale.US, "%.2f ГБ", megabytes / 1024.0);
    }

    public static boolean hasModelExtension(String fileName) {
        return fileName != null
                && fileName.toLowerCase(Locale.US).endsWith(MODEL_EXTENSION);
    }

    private static void collectModels(File directory, List<File> target) {
        File[] files = directory.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file.isFile()
                    && hasModelExtension(file.getName())
                    && file.length() >= MIN_MODEL_SIZE_BYTES) {
                target.add(file);
            }
        }
    }

    private static String sanitizeFileName(String displayName) {
        String candidate = displayName == null ? "" : displayName.trim();
        if (candidate.isEmpty()) {
            candidate = "model" + MODEL_EXTENSION;
        }
        candidate = candidate.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (!hasModelExtension(candidate)) {
            candidate += MODEL_EXTENSION;
        }
        return candidate;
    }
}
