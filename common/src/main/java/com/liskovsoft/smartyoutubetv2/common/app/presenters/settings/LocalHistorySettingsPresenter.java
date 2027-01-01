package com.liskovsoft.smartyoutubetv2.common.app.presenters.settings;

import android.content.Context;
import android.app.AlertDialog;
import android.widget.Toast;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.history.LocalHistoryRepository;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;

public final class LocalHistorySettingsPresenter {
    private LocalHistorySettingsPresenter() {}

    public static void show(Context context) {
        LocalHistoryRepository history = LocalHistoryRepository.instance(context);
        if (history == null) return;
        history.count(count -> {
            AppDialogPresenter presenter = AppDialogPresenter.instance(context);
            presenter.appendSingleSwitch(UiOptionItem.from(context.getString(R.string.local_history_enable),
                    context.getString(R.string.local_history_description),
                    option -> history.setEnabled(option.isSelected()), history.isEnabled()));
            presenter.appendSingleSwitch(UiOptionItem.from(context.getString(R.string.local_history_sync),
                    context.getString(R.string.local_history_sync_description),
                    option -> history.setStartupSyncEnabled(option.isSelected()), history.isStartupSyncEnabled()));
            java.util.List<com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem> limits = new java.util.ArrayList<>();
            for (int limit : new int[]{50, 100, 200}) {
                limits.add(UiOptionItem.from(String.valueOf(limit),
                        option -> { if (option.isSelected()) history.setStartupSyncLimit(limit); },
                        history.getStartupSyncLimit() == limit));
            }
            presenter.appendRadioCategory(context.getString(R.string.local_history_sync_limit), limits);
            presenter.appendLongTextCategory(context.getString(R.string.local_history_count),
                    UiOptionItem.from(count < 0 ? context.getString(R.string.local_history_count_error) : String.valueOf(count)));
            presenter.appendSingleButton(UiOptionItem.from(context.getString(R.string.local_history_import),
                    option -> {
                        if (history.isEnabled()) LocalHistoryImportDialog.show(presenter.getContext(), history, false);
                        else android.widget.Toast.makeText(context, R.string.local_history_import_enable_first, android.widget.Toast.LENGTH_LONG).show();
                    }));
            presenter.appendSingleButton(UiOptionItem.from(context.getString(R.string.local_history_export),
                    option -> LocalHistoryImportDialog.show(presenter.getContext(), history, true)));
            presenter.appendSingleButton(UiOptionItem.from(context.getString(R.string.local_history_clear),
                    option -> confirmClear(presenter.getContext(), history, presenter)));
            presenter.showDialog(context.getString(R.string.local_history_title));
        });
    }

    private static void confirmClear(Context context, LocalHistoryRepository history, AppDialogPresenter presenter) {
        if (LocalHistoryModal.isActive()) return;
        LocalHistoryRepository.Scope captured = history.currentScope();
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(R.string.local_history_clear)
                .setMessage(R.string.local_history_clear_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.local_history_delete, (ignored, which) ->
                        history.clear(captured, removed -> {
                            if (removed < 0) {
                                Toast.makeText(context, R.string.local_history_clear_failed, Toast.LENGTH_LONG).show();
                                return;
                            }
                            Toast.makeText(context, context.getString(R.string.local_history_clear_done, removed),
                                    Toast.LENGTH_LONG).show();
                            // Reopen the settings to show a fresh count.
                            presenter.closeDialog();
                            show(context);
                        }))
                .create();
        if (!LocalHistoryModal.show(dialog, null)) return;
        // D-pad defaults to Cancel, not the destructive action.
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }
}
