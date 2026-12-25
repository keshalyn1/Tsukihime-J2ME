package tsukihimemobile;

/** Byte -> String decoding without relying on the phone's charset support (UTF-8 or cp1251, auto-detected). */
public final class Text {

    private static final String CP1251_HIGH = "\u0402\u0403\u201A\u0453\u201E\u2026\u2020\u2021\u20AC\u2030\u0409\u2039\u040A\u040C\u040B\u040F\u0452\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u003F\u2122\u0459\u203A\u045A\u045C\u045B\u045F\u00A0\u040E\u045E\u0408\u00A4\u0490\u00A6\u00A7\u0401\u00A9\u0404\u00AB\u00AC\u00AD\u00AE\u0407\u00B0\u00B1\u0406\u0456\u0491\u00B5\u00B6\u00B7\u0451\u2116\u0454\u00BB\u0458\u0405\u0455\u0457";

    private Text() {}

    public static String decode(byte[] b) {
        if (b == null) return "";
        int start = 0;
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            start = 3;
            return fromUtf8(b, start);
        }
        if (looksLikeUtf8(b)) return fromUtf8(b, start);
        return fromCp1251(b, start);
    }

    private static boolean looksLikeUtf8(byte[] b) {
        int i = 0, n = b.length;
        boolean multi = false;
        while (i < n) {
            int c = b[i] & 0xFF;
            if (c < 0x80) { i++; continue; }
            int need;
            if (c >= 0xC2 && c <= 0xDF) need = 1;
            else if (c >= 0xE0 && c <= 0xEF) need = 2;
            else return false;
            for (int k = 1; k <= need; k++) {
                if (i + k >= n) return false;
                int d = b[i + k] & 0xFF;
                if (d < 0x80 || d > 0xBF) return false;
            }
            multi = true;
            i += need + 1;
        }
        return multi;
    }

    private static String fromUtf8(byte[] b, int start) {
        StringBuffer sb = new StringBuffer(b.length);
        int i = start, n = b.length;
        while (i < n) {
            int c = b[i] & 0xFF;
            if (c < 0x80) { sb.append((char) c); i++; }
            else if (c >= 0xC0 && c <= 0xDF && i + 1 < n) {
                sb.append((char) (((c & 0x1F) << 6) | (b[i + 1] & 0x3F)));
                i += 2;
            } else if (c >= 0xE0 && c <= 0xEF && i + 2 < n) {
                sb.append((char) (((c & 0x0F) << 12) | ((b[i + 1] & 0x3F) << 6) | (b[i + 2] & 0x3F)));
                i += 3;
            } else { sb.append('?'); i++; }
        }
        return sb.toString();
    }

    private static String fromCp1251(byte[] b, int start) {
        StringBuffer sb = new StringBuffer(b.length);
        for (int i = start; i < b.length; i++) {
            int c = b[i] & 0xFF;
            if (c < 0x80) sb.append((char) c);
            else if (c < 0xC0) sb.append(CP1251_HIGH.charAt(c - 0x80));
            else sb.append((char) (0x0410 + (c - 0xC0)));
        }
        return sb.toString();
    }
}
