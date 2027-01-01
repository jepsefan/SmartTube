package com.liskovsoft.smartyoutubetv2.common.app.presenters.settings;

import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowManager;
import com.liskovsoft.smartyoutubetv2.common.misc.MotherActivity;
import com.liskovsoft.smartyoutubetv2.common.misc.ScreensaverManager;

/** Shared modal gate for import, export and deletion. Called only on the UI thread. */
final class LocalHistoryModal {
    private static AlertDialog active;
    private LocalHistoryModal() {}
    static boolean isActive() { return active != null; }

    private static ScreensaverManager manager(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof MotherActivity) return ((MotherActivity) context).getScreensaverManager();
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == context) break;
            context = base;
        }
        return null;
    }

    static boolean show(AlertDialog dialog, Runnable cleanup) {
        if (active != null) return false;
        active = dialog;
        ScreensaverManager screensaver = manager(dialog.getContext());
        dialog.setOnDismissListener(ignored -> {
            try {
                if (screensaver != null) {
                    screensaver.detachModalWindow();
                    screensaver.enable();
                }
                if (cleanup != null) cleanup.run();
            } finally { if (active == dialog) active = null; }
        });
        try {
            Window window = dialog.getWindow();
            if (window != null) {
                window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                window.setDimAmount(0.65f);
            }
            dialog.show();
            if (screensaver != null && window != null) {
                screensaver.attachModalWindow(window);
                dialog.setOnKeyListener((ignored, code, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) screensaver.enable();
                    return false;
                });
                window.getDecorView().setOnTouchListener((view, event) -> {
                    if (event.getAction() == MotionEvent.ACTION_DOWN) screensaver.enable();
                    return false;
                });
                // Button taps can be consumed before the decor listener sees them.
                window.getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener(
                        (oldFocus, newFocus) -> { if (newFocus != null) screensaver.enable(); });
            }
            return true;
        } catch (RuntimeException error) {
            if (screensaver != null) screensaver.detachModalWindow();
            if (dialog.isShowing()) dialog.dismiss();
            else if (cleanup != null) cleanup.run();
            active = null;
            return false;
        }
    }
}
