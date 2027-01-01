package com.liskovsoft.smartyoutubetv2.common.app.presenters.settings;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.history.HistoryImportServer;
import com.liskovsoft.smartyoutubetv2.common.app.models.history.LocalHistoryDatabase;
import com.liskovsoft.smartyoutubetv2.common.app.models.history.LocalHistoryRepository;

final class LocalHistoryImportDialog {
    private LocalHistoryImportDialog() {}

    static void show(Context context, LocalHistoryRepository repository, boolean export) {
        if (LocalHistoryModal.isActive()) return;
        Handler main = new Handler(Looper.getMainLooper());
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        int padding = (int)(16 * context.getResources().getDisplayMetrics().density);
        layout.setPadding(padding,padding,padding,padding);
        TextView message = new TextView(context);
        message.setGravity(Gravity.CENTER);
        message.setText(export ? R.string.local_history_export_starting : R.string.local_history_import_starting);
        ImageView qr = new ImageView(context);
        int size = (int)(200 * context.getResources().getDisplayMetrics().density);
        layout.addView(message);
        layout.addView(qr,new LinearLayout.LayoutParams(size,size));
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(export ? R.string.local_history_export : R.string.local_history_import)
                .setView(layout).setNegativeButton(android.R.string.cancel,null).create();
        HistoryImportServer server = new HistoryImportServer(repository,new HistoryImportServer.Listener() {
            @Override public void ready(String url) {
                main.post(() -> {
                    if (!dialog.isShowing()) return;
                    message.setText(context.getString(export ? R.string.local_history_export_ready : R.string.local_history_import_ready,url));
                    try {
                        BitMatrix matrix = new MultiFormatWriter().encode(url,BarcodeFormat.QR_CODE,320,320);
                        Bitmap image = Bitmap.createBitmap(320,320,Bitmap.Config.ARGB_8888);
                        int[] pixels = new int[320*320];
                        for(int y=0;y<320;y++) for(int x=0;x<320;x++) pixels[y*320+x]=matrix.get(x,y)?Color.BLACK:Color.WHITE;
                        image.setPixels(pixels,0,320,0,0,320,320);
                        qr.setImageBitmap(image);
                    } catch(Exception error) { qr.setVisibility(android.view.View.GONE); }
                });
            }
            @Override public void importing() { main.post(() -> { if(dialog.isShowing()) { qr.setVisibility(android.view.View.GONE); message.setText(export ? R.string.local_history_export_running : R.string.local_history_import_running); } }); }
            @Override public void finished(LocalHistoryDatabase.ImportResult result) {
                main.post(() -> { if(dialog.isShowing()) {
                    qr.setVisibility(android.view.View.GONE);
                    message.setText(context.getString(R.string.local_history_import_result,result.added,result.existing,result.invalid,result.total));
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(android.R.string.ok);
                } });
            }
            @Override public void exported(long count) {
                main.post(() -> { if(dialog.isShowing()) {
                    qr.setVisibility(android.view.View.GONE);
                    message.setText(context.getString(R.string.local_history_export_result,count));
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(android.R.string.ok);
                } });
            }
            @Override public void failed() { main.post(() -> { if(dialog.isShowing()) { qr.setVisibility(android.view.View.GONE); message.setText(export ? R.string.local_history_export_failed : R.string.local_history_import_failed); dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(android.R.string.ok); } }); }
        }, export);
        if (LocalHistoryModal.show(dialog, server::close)) server.start();
    }
}
