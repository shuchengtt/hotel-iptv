package com.example.iptv.legacy.ui;

import java.text.ParseException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class IsoTimeParser {
    private IsoTimeParser() {
    }

    public static long parseMillis(String value) throws ParseException {
        if (value == null) {
            throw new ParseException("ISO 时间为空", 0);
        }
        String normalized = normalize(value.trim());
        SimpleDateFormat format = new SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US);
        format.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date parsed = format.parse(normalized, position);
        if (parsed == null || position.getIndex() != normalized.length()) {
            int offset = position.getErrorIndex() < 0 ? position.getIndex()
                    : position.getErrorIndex();
            throw new ParseException("ISO 时间格式无效", offset);
        }
        return parsed.getTime();
    }

    private static String normalize(String value) throws ParseException {
        if (value.endsWith("Z") || value.endsWith("z")) {
            value = value.substring(0, value.length() - 1) + "+0000";
        } else if (value.length() >= 6) {
            int offsetStart = value.length() - 6;
            char sign = value.charAt(offsetStart);
            if ((sign == '+' || sign == '-') && value.charAt(value.length() - 3) == ':') {
                value = value.substring(0, value.length() - 3)
                        + value.substring(value.length() - 2);
            }
        }
        if (value.length() < 5) {
            throw new ParseException("ISO 时间格式无效", 0);
        }
        int offsetStart = value.length() - 5;
        int dot = value.indexOf('.', 19);
        if (dot < 0) {
            return value.substring(0, offsetStart) + ".000" + value.substring(offsetStart);
        }
        String fraction = value.substring(dot + 1, offsetStart);
        if (fraction.length() == 0) {
            throw new ParseException("ISO 时间小数秒无效", dot);
        }
        for (int index = 0; index < fraction.length(); index++) {
            if (!Character.isDigit(fraction.charAt(index))) {
                throw new ParseException("ISO 时间小数秒无效", dot + index + 1);
            }
        }
        String millis = (fraction + "000").substring(0, 3);
        return value.substring(0, dot + 1) + millis + value.substring(offsetStart);
    }
}
