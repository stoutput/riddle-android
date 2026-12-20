package com.stoutput.riddleandroid;

/** Normalize typographic substitutions without guessing missing credential characters. */
final class ApiKey {
    private ApiKey() {}

    static final class Invalid extends IllegalArgumentException {
        Invalid(String reason) { super(reason); }
    }

    static String parse(String raw) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < raw.length();) {
            int ch = raw.codePointAt(i);
            i += Character.charCount(ch);
            if (Character.getType(ch) == Character.FORMAT || ch == 0xfe0f || ch == 0xfe0e) continue;
            if (Character.isWhitespace(ch) || Character.isSpaceChar(ch)) {
                text.append(' ');
                continue;
            }
            if (ch >= 0xff01 && ch <= 0xff5e) ch -= 0xfee0;
            if ((ch >= 0x2010 && ch <= 0x2015) || ch == 0x2212 || ch == 0xfe63) ch = '-';
            if (ch == 0x2022 || ch == 0x2026 || ch == 0x25cf || ch == 0x00b7) {
                throw new Invalid("This key looks masked or shortened. Paste the full original key.");
            }
            if (ch < 33 || ch > 126) {
                String kind = Character.isISOControl(ch) ? "control" : "non-ASCII";
                throw new Invalid("A " + kind + " character was found at position "
                        + raw.codePointCount(0, i) + ". Paste the original key as plain text.");
            }
            text.append((char) ch);
        }
        String value = text.toString().trim();
        if (value.regionMatches(true, 0, "Bearer ", 0, 7)) value = value.substring(7);
        value = value.replace(" ", "");
        if (value.isEmpty() || value.equalsIgnoreCase("Bearer")) {
            throw new Invalid("The API key is empty. Paste the full original key.");
        }
        return value;
    }
}
