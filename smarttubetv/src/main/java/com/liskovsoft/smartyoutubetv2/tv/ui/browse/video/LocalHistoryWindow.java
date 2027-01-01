package com.liskovsoft.smartyoutubetv2.tv.ui.browse.video;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewTreeObserver;
import androidx.fragment.app.Fragment;
import androidx.leanback.widget.ListRow;
import androidx.leanback.widget.ObjectAdapter;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.history.LocalHistoryRepository;
import com.liskovsoft.smartyoutubetv2.tv.adapter.VideoGroupObjectAdapter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.VideoCardPresenter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One cancellable history viewport per fragment. Never delays YouTube loading or card binding. */
public final class LocalHistoryWindow {
    public interface Source { List<Video> videos(); }
    private final Fragment fragment;
    private final Source source;
    private final VideoCardPresenter[] presenters;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable task = this::run;
    private volatile long generation;
    private View root;
    private boolean resumed;
    private String lastSignature;
    private LocalHistoryRepository.Scope lastScope;
    private final ViewTreeObserver.OnGlobalFocusChangeListener focus = (oldView, newView) -> {
        if (root != null) {
            boolean before = inside(oldView), after = inside(newView);
            if (before != after) schedule();
        }
    };

    public LocalHistoryWindow(Fragment fragment, Source source, VideoCardPresenter... presenters) {
        this.fragment = fragment;
        this.source = source;
        this.presenters = presenters;
        for (VideoCardPresenter presenter : presenters) presenter.setManagedHistory(true);
    }

    private boolean inside(View view) {
        while (view != null) {
            if (view == root) return true;
            android.view.ViewParent parent = view.getParent();
            view = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    public void attach(View view) {
        detach();
        root = view;
        if (root == null) return;
        root.getViewTreeObserver().addOnGlobalFocusChangeListener(focus);
        schedule();
    }

    public void resume() {
        resumed = true;
        lastSignature = null;
        schedule();
    }

    public void pause() {
        resumed = false;
        cancel();
    }

    public void detach() {
        cancel();
        if (root != null && root.getViewTreeObserver().isAlive())
            root.getViewTreeObserver().removeOnGlobalFocusChangeListener(focus);
        root = null;
    }

    public void reset() {
        cancel();
        lastSignature = null;
        lastScope = null;
        for (VideoCardPresenter presenter : presenters)
            presenter.setHistoryWindow(null, Collections.emptyMap());
    }

    private void cancel() {
        generation++;
        main.removeCallbacks(task);
    }

    public void schedule() {
        cancel();
        if (!resumed || root == null) return;
        // Sidebar navigation: only the section that remains selected for 1000 ms is processed.
        // Entering the content or moving between its rows is immediate.
        main.postDelayed(task, root.hasFocus() ? 0 : 1000);
    }

    private void run() {
        if (!resumed || root == null || !root.isShown() || !fragment.isResumed() || !fragment.isAdded() || fragment.getView() != root) return;
        LocalHistoryRepository repository = LocalHistoryRepository.instance(fragment.getContext());
        if (repository == null || !repository.isEnabled()) { reset(); return; }
        LocalHistoryRepository.Scope scope = repository.currentScope();
        List<Video> videos;
        try {
            videos = source.videos();
        } catch (RuntimeException error) {
            android.util.Log.w("LocalHistory", "Viewport changed during selection", error);
            return;
        }
        if (videos.isEmpty()) return;
        StringBuilder signature = new StringBuilder();
        for (Video v : videos) if (v != null) signature.append(v.videoId).append(':')
                .append(v.remoteHistoryProgress).append(':').append(v.isLive).append(':').append(v.isUpcoming).append(';');
        String key = signature.toString();
        if (scope == lastScope && key.equals(lastSignature)) return;
        long token = generation;
        repository.observeWindow(scope, videos, () -> generation == token, (captured, seen) -> {
            if (generation != token) return;
            lastScope = captured;
            lastSignature = key;
            for (VideoCardPresenter presenter : presenters) presenter.setHistoryWindow(captured, seen);
        });
    }

    public static List<Video> rows(ObjectAdapter rows, int selected, Video selectedVideo) {
        List<Video> result = new ArrayList<>();
        if (rows == null) return result;
        int count = 0;
        for (int i = Math.max(0, selected); i < rows.size() && count < 2; i++) {
            Object value = rows.get(i);
            if (!(value instanceof ListRow)) continue;
            ObjectAdapter adapter = ((ListRow) value).getAdapter();
            if (!(adapter instanceof VideoGroupObjectAdapter)) continue;
            count++;
            int position = selectedVideo == null ? 0 : ((VideoGroupObjectAdapter) adapter).indexOf(selectedVideo);
            // Bound long horizontal playlists as well; ordinary rows are processed as one group.
            boolean playlist = adapter.size() > 0 && adapter.get(0) instanceof Video &&
                    (((Video) adapter.get(0)).belongsToUserPlaylists() || ((Video) adapter.get(0)).belongsToSamePlaylistGroup());
            int start = playlist ? Math.max(0, position) / 100 * 100 : 0;
            append(result, adapter, start, playlist ? 100 : adapter.size());
        }
        return result;
    }

    public static List<Video> grid(ObjectAdapter adapter, int selected, int columns, boolean playlist) {
        List<Video> result = new ArrayList<>();
        int width = playlist ? 100 : Math.max(1, columns);
        int start = Math.max(0, selected) / width * width;
        append(result, adapter, start, playlist ? 100 : width * 2);
        return result;
    }

    private static void append(List<Video> result, ObjectAdapter adapter, int start, int count) {
        if (adapter == null) return;
        for (int i = start; i < adapter.size() && i - start < count; i++) {
            Object item = adapter.get(i);
            if (item instanceof Video) result.add((Video) item);
        }
    }
}
