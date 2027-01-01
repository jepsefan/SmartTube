package com.liskovsoft.smartyoutubetv2.common.app.presenters.settings;

import android.app.AlertDialog;
import android.view.Window;
import android.view.WindowManager;

/** Shared modal gate for import, export and deletion. Called only on the UI thread. */
final class LocalHistoryModal {
    private static AlertDialog active;
    private LocalHistoryModal() {}
    static boolean isActive() { return active != null; }
    static boolean show(AlertDialog dialog, Runnable cleanup) {
        if (active != null) return false;
        active = dialog;
        dialog.setOnDismissListener(ignored -> {
            try { if (cleanup != null) cleanup.run(); }
            finally { if (active == dialog) active = null; }
        });
        try {
            Window window = dialog.getWindow();
            if (window != null) {
                window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                window.setDimAmount(0.65f);
            }
            dialog.show();
            return true;
        } catch (RuntimeException error) {
            active = null;
            if (cleanup != null) cleanup.run();
            return false;
        }
    }
}
