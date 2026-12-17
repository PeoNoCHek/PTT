package com.example.ptt.export;

/**
 * Экранирование текста для вставки в XML-документы EPUB (XHTML, OPF, NCX).
 */
final class XmlEscape {

    private XmlEscape() {
    }

    /**
     * Экранирует спецсимволы XML и удаляет запрещённые в XML 1.0 управляющие
     * символы. Перенос строки и табуляция сохраняются.
     */
    static String escape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }

        StringBuilder result = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char symbol = value.charAt(i);
            switch (symbol) {
                case '&':
                    result.append("&amp;");
                    break;
                case '<':
                    result.append("&lt;");
                    break;
                case '>':
                    result.append("&gt;");
                    break;
                case '"':
                    result.append("&quot;");
                    break;
                case '\'':
                    result.append("&apos;");
                    break;
                case '\n':
                case '\r':
                case '\t':
                    result.append(symbol);
                    break;
                default:
                    if (isAllowedXmlCharacter(symbol)) {
                        result.append(symbol);
                    }
                    break;
            }
        }
        return result.toString();
    }

    /**
     * Приводит текст к виду, допустимому в XML, не экранируя спецсимволы.
     * Используется для очистки заголовков и метаданных.
     */
    static String sanitize(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }

        StringBuilder result = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char symbol = value.charAt(i);
            if (isAllowedXmlCharacter(symbol)) {
                result.append(symbol);
            }
        }
        return result.toString();
    }

    private static boolean isAllowedXmlCharacter(char symbol) {
        return symbol == 0x9
                || symbol == 0xA
                || symbol == 0xD
                || (symbol >= 0x20 && symbol <= 0xD7FF)
                || (symbol >= 0xE000 && symbol <= 0xFFFD);
    }
}
