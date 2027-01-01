package com.liskovsoft.smartyoutubetv2.common.app.presenters.settings;

import android.content.Context;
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
            presenter.appendLongTextCategory(context.getString(R.string.local_history_count),
                    UiOptionItem.from(count < 0 ? context.getString(R.string.local_history_count_error) : String.valueOf(count)));
            presenter.appendSingleButton(UiOptionItem.from(context.getString(R.string.local_history_import),
                    option -> {
                        if (history.isEnabled()) LocalHistoryImportDialog.show(context, history);
                        else android.widget.Toast.makeText(context, R.string.local_history_import_enable_first, android.widget.Toast.LENGTH_LONG).show();
                    }));
            presenter.showDialog(context.getString(R.string.local_history_title));
        });
    }
}
