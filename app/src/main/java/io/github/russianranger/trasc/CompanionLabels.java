package io.github.russianranger.trasc;

import org.json.JSONArray;

/** Optional, local-only F-key captions from launcher preferences or a restored session. */
final class CompanionLabels {
    private CompanionLabels() {}
    static String[] read(JSONArray raw) {
        if (raw == null) return new String[0];
        String[] labels = new String[12];
        for (int i = 0; i < labels.length; i++) {
            Object value = raw.opt(i);
            String text = value instanceof String ? (String)value : "";
            StringBuilder label = new StringBuilder();
            for (int p = 0; p < text.length() && label.length() < 22; ) {
                int cp = text.codePointAt(p);
                p += Character.charCount(cp);
                if (Character.isISOControl(cp) || (cp >= 0x202a && cp <= 0x202e) ||
                        (cp >= 0x2066 && cp <= 0x2069) || cp == 0x2028 || cp == 0x2029 ||
                        Character.getType(cp) == Character.SURROGATE) continue;
                if (label.length() + Character.charCount(cp) > 22) break;
                label.appendCodePoint(cp);
            }
            labels[i] = label.toString().trim();
        }
        return labels;
    }
}
