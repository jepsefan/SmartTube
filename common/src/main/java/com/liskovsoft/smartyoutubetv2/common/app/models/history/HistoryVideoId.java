package com.liskovsoft.smartyoutubetv2.common.app.models.history;

/** Identical to [A-Za-z0-9_-]{11}, without regex allocation. */
public final class HistoryVideoId {
    private HistoryVideoId() {}
    public static boolean valid(String id) {
        if (id == null || id.length() != 11) return false;
        for (int i = 0; i < 11; i++) {
            char c = id.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
                    (c >= '0' && c <= '9') || c == '_' || c == '-')) return false;
        }
        return true;
    }
}
