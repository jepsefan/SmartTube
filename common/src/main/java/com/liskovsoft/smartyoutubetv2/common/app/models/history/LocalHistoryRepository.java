package com.liskovsoft.smartyoutubetv2.common.app.models.history;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Log;

import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.ContentService;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import java.util.concurrent.TimeUnit;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Local display-only history. SQLite and the bounded lookup cache live on one worker. */
public final class LocalHistoryRepository implements MediaServiceManager.AccountChangeListener {
    private static final String TAG = "LocalHistory";
    private static final String LAST_PROFILE = "last_profile";
    private static final String ENABLED = "enabled";
    private static final String GUEST = "guest";
    private static final float MIN_PROGRESS = 90f;
    private static LocalHistoryRepository sInstance;
    private final SharedPreferences prefs;
    private final LocalHistoryDatabase database;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LruCache<String, Boolean> cache = new LruCache<>(2000);
    private final List<Request> pending = new ArrayList<>();
    private boolean scheduled;
    private boolean startupSyncStarted;
    private volatile long syncGeneration;
    private volatile Scope scope;

    /** Identity is deliberately opaque; queued callbacks compare scope identity, not just its key. */
    public static final class Scope {
        private final String key;
        private final boolean signedIn;
        private Scope(String key, boolean signedIn) { this.key = key; this.signedIn = signedIn; }
    }

    public interface ProgressCallback { void onResult(float progress); }
    public interface WindowGuard { boolean active(); }
    public interface WindowCallback { void onResult(Scope scope, Map<String, Boolean> seen); }

    /** Snapshot immutable card metadata on the UI thread, not adapter objects on the worker. */
    private static final class WindowItem {
        final String id;
        final float progress;
        final boolean history;
        WindowItem(Video video) {
            id = video.videoId;
            progress = video.remoteHistoryProgress;
            history = video.belongsToHistory();
        }
    }

    /**
     * Process one active viewport: two rows or a bounded playlist block.
     * Merge capture and card-fallback IDs into one indexed lookup per SQLite batch.
     * Negative cache entries still cause a fresh membership check for capture candidates,
     * but not for display-only fallback (the existing cache policy).
     */
    public void observeWindow(Scope captured, List<Video> videos, WindowGuard guard, WindowCallback callback) {
        if (!isCurrent(captured) || !guard.active()) return;
        List<WindowItem> items = new ArrayList<>();
        for (Video video : videos) {
            if (video != null && !video.isLive && !video.isUpcoming && HistoryVideoId.valid(video.videoId) &&
                    (video.localHistoryScope == null || video.localHistoryScope == captured)) items.add(new WindowItem(video));
        }
        worker.execute(() -> {
            try {
                if (!isCurrent(captured) || !guard.active()) return;
                Set<String> query = new HashSet<>();
                Set<String> fallback = new HashSet<>();
                Set<String> candidates = new HashSet<>();
                Map<String, Boolean> seen = new HashMap<>();
                for (WindowItem item : items) {
                    Boolean cached = cache.get(cacheKey(captured, item.id));
                    if (item.progress < 0) {
                        fallback.add(item.id);
                        if (cached == null) query.add(item.id);
                        else seen.put(item.id, cached);
                    }
                    if (!captured.signedIn) continue;
                    if (item.history) {
                        if (!Boolean.TRUE.equals(cached)) query.add(item.id);
                    } else if (valid(item.id, item.progress) && !Boolean.TRUE.equals(cached)) {
                        candidates.add(item.id);
                        query.add(item.id);
                    }
                }
                if (!isCurrent(captured) || !guard.active()) return;
                Map<String, Boolean> existing = database.find(captured.key, query);
                if (!isCurrent(captured) || !guard.active()) return;
                for (String id : existing.keySet()) cache.put(cacheKey(captured, id), Boolean.TRUE);
                // Only the explicit history section checks membership before applying the threshold.
                if (captured.signedIn) for (WindowItem item : items) {
                    if (item.history && query.contains(item.id) && !existing.containsKey(item.id)
                            && valid(item.id, item.progress)) candidates.add(item.id);
                }
                candidates.removeAll(existing.keySet());
                synchronized (this) {
                    if (!isCurrent(captured) || !guard.active()) return;
                    database.record(captured.key, candidates);
                    for (String id : candidates) cache.put(cacheKey(captured, id), Boolean.TRUE);
                    for (String id : fallback) {
                        Boolean value = cache.get(cacheKey(captured, id));
                        if (value == null) {
                            value = Boolean.FALSE;
                            cache.put(cacheKey(captured, id), value);
                        }
                        seen.put(id, value);
                    }
                }
                main.post(() -> {
                    if (isCurrent(captured) && guard.active()) callback.onResult(captured, seen);
                });
            } catch (RuntimeException error) { Log.w(TAG, "Local history window failed"); }
        });
    }
    public interface CountCallback { void onResult(long count); }
    public interface ClearCallback { void onResult(int removed); }

    private static final class Request {
        final Scope scope;
        final String id;
        final ProgressCallback callback;
        Request(Scope scope, String id, ProgressCallback callback) {
            this.scope = scope; this.id = id; this.callback = callback;
        }
    }

    public static synchronized LocalHistoryRepository instance(Context context) {
        if (context == null || !"app.smarttube.fdroid".equals(context.getPackageName())) return null;
        if (sInstance == null) sInstance = new LocalHistoryRepository(context.getApplicationContext());
        return sInstance;
    }

    private LocalHistoryRepository(Context context) {
        prefs = context.getSharedPreferences("local_history_settings", Context.MODE_PRIVATE);
        database = new LocalHistoryDatabase(context);
        MediaServiceManager manager = MediaServiceManager.instance();
        manager.addAccountListener(this);
        onAccountChanged(manager.getSelectedAccount());
    }

    @Override
    public synchronized void onAccountChanged(Account account) {
        String key = account == null ? prefs.getString(LAST_PROFILE, GUEST) : accountKey(account);
        if (account != null && key != null) prefs.edit().putString(LAST_PROFILE, key).apply();
        boolean signedIn = account != null;
        if (scope == null || !java.util.Objects.equals(scope.key, key) || scope.signedIn != signedIn) {
            scope = new Scope(key, signedIn);
        }
    }

    // Do not use the display name alone or persist any account credentials.
    // The upstream interface does not provide a guaranteed immutable channel ID.
    private static String accountKey(Account account) {
        String email = account.getEmail();
        String name = account.getName();
        String avatar = account.getAvatarImageUrl();
        if ((email == null || email.isEmpty()) && (avatar == null || avatar.isEmpty())) return null;
        String identity = String.valueOf(email) + "\n" + String.valueOf(name) + "\n" + String.valueOf(avatar);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder("account:");
            for (byte value : digest) {
                int n = value & 255;
                result.append(Character.forDigit(n >>> 4, 16)).append(Character.forDigit(n & 15, 16));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public boolean isEnabled() { return prefs.getBoolean(ENABLED, true); }
    public synchronized void setEnabled(boolean enabled) {
        prefs.edit().putBoolean(ENABLED, enabled).apply();
        Scope previous = scope;
        if (previous != null) scope = new Scope(previous.key, previous.signedIn);
    }
    public Scope currentScope() { return scope; }
    public boolean isProfileCurrent(Scope value) { return value != null && value == scope && value.key != null; }
    public boolean isCurrent(Scope value) {
        return value != null && value == scope && value.key != null && isEnabled();
    }

    public boolean isStartupSyncEnabled() { return prefs.getBoolean("startup_sync", false); }
    public synchronized void setStartupSyncEnabled(boolean enabled) {
        prefs.edit().putBoolean("startup_sync", enabled).apply();
        syncGeneration++;
    }
    public int getStartupSyncLimit() {
        int value = prefs.getInt("startup_sync_limit", 100);
        return value == 50 || value == 200 ? value : 100;
    }
    public synchronized void setStartupSyncLimit(int limit) {
        if (limit == 50 || limit == 100 || limit == 200) {
            prefs.edit().putInt("startup_sync_limit", limit).apply();
            syncGeneration++;
        }
    }

    private boolean syncAllowed(Scope captured, long generation) {
        return isCurrent(captured) && captured.signedIn && isStartupSyncEnabled() && syncGeneration == generation;
    }

    /** At most one bounded, read-only history scan per process, independent of browse UI. */
    public synchronized void startStartupSync(ContentService content) {
        Scope captured = scope;
        long generation = syncGeneration;
        if (startupSyncStarted || !syncAllowed(captured, generation)) return;
        startupSyncStarted = true;
        int limit = getStartupSyncLimit();
        new Thread(() -> {
            try {
                int remaining = limit;
                MediaGroup page = null;
                Set<String> visited = new HashSet<>();
                // A hard page cap protects against repeating or empty continuations.
                for (int n = 0; n < 20 && remaining > 0 && syncAllowed(captured, generation); n++) {
                    io.reactivex.Observable<MediaGroup> request = page == null
                            ? content.getHistoryObserve() : content.continueGroupObserve(page);
                    page = request.timeout(20, TimeUnit.SECONDS).blockingFirst();
                    if (!syncAllowed(captured, generation) || page == null || page.getMediaItems() == null) break;
                    List<MediaItem> items = page.getMediaItems();
                    int size = Math.min(remaining, items.size());
                    if (size == 0) break;
                    List<MediaItem> selected = new ArrayList<>();
                    for (int i = 0; i < size; i++) {
                        MediaItem item = items.get(i);
                        if (item != null && item.getVideoId() != null && visited.add(item.getVideoId())) selected.add(item);
                    }
                    if (selected.isEmpty()) break;
                    worker.submit(() -> {
                        if (syncAllowed(captured, generation)) captureMissing(captured, selected, generation);
                    }).get();
                    remaining -= size;
                }
            } catch (Exception error) {
                Log.w(TAG, "Startup history scan stopped");
            }
        }, "LocalHistoryStartupSync").start();
    }

    // For ordinary unmanaged surfaces (e.g. player recommendations), collect only attached cards.
    public void observePage(Scope captured, List<MediaItem> items) {
        if (!isCurrent(captured) || !captured.signedIn || items == null) return;
        List<MediaItem> snapshot = new ArrayList<>(items);
        worker.execute(() -> {
            try {
                Set<String> candidates = new HashSet<>();
                for (MediaItem item : snapshot) {
                    if (item != null && !item.isLive() && !item.isUpcoming() &&
                            valid(item.getVideoId(), item.getPercentWatched()) &&
                            !Boolean.TRUE.equals(cache.get(cacheKey(captured, item.getVideoId())))) candidates.add(item.getVideoId());
                }
                if (!isCurrent(captured) || candidates.isEmpty()) return;
                Map<String, Boolean> existing = database.find(captured.key, candidates);
                candidates.removeAll(existing.keySet());
                synchronized (this) {
                    if (!isCurrent(captured)) return;
                    database.record(captured.key, candidates);
                    for (String id : existing.keySet()) cache.put(cacheKey(captured, id), Boolean.TRUE);
                    for (String id : candidates) cache.put(cacheKey(captured, id), Boolean.TRUE);
                }
            }
            catch (RuntimeException error) { Log.w(TAG, "Local history capture failed"); }
        });
    }

    /** Check persistent membership before reading progress, including on manual history browsing. */
    private void captureMissing(Scope captured, List<MediaItem> items, long generation) {
        if (!isCurrent(captured) || (generation >= 0 && !syncAllowed(captured, generation))) return;
        Set<String> ids = new HashSet<>();
        for (MediaItem item : items) {
            if (item != null && !item.isLive() && !item.isUpcoming()) {
                String id = item.getVideoId();
                if (HistoryVideoId.valid(id)) {
                    Boolean cached = cache.get(cacheKey(captured, id));
                    if (!Boolean.TRUE.equals(cached)) ids.add(id);
                }
            }
        }
        if (ids.isEmpty()) return;
        Map<String, Boolean> existing = database.find(captured.key, ids);
        for (String id : existing.keySet()) cache.put(cacheKey(captured, id), Boolean.TRUE);
        ids.removeAll(existing.keySet());
        Set<String> updates = new HashSet<>();
        for (MediaItem item : items) {
            if (item == null || item.isLive() || item.isUpcoming()) continue;
            String id = item.getVideoId();
            if (ids.contains(id) && !updates.contains(id) && valid(id, item.getPercentWatched())) updates.add(id);
        }
        synchronized (this) {
            if (!isCurrent(captured) || (generation >= 0 && !syncAllowed(captured, generation)) || updates.isEmpty()) return;
            database.record(captured.key, updates);
            for (String id : updates) cache.put(cacheKey(captured, id), Boolean.TRUE);
        }
    }

    public void recordPlayback(Scope captured, String id, long positionMs, long durationMs) {
        if (!isCurrent(captured) || durationMs <= 0 || positionMs <= 0) return;
        float progress = Math.min(100f, positionMs * 100f / durationMs);
        if (valid(id, progress)) {
            Set<String> entries = new HashSet<>();
            entries.add(id);
            record(captured, entries);
        }
    }

    private static boolean valid(String id, float progress) {
        return HistoryVideoId.valid(id) && progress >= MIN_PROGRESS && progress <= 100f;
    }

    private String cacheKey(Scope captured, String id) { return captured.key + ":" + id; }

    private synchronized void record(Scope captured, Set<String> entries) {
        if (!isCurrent(captured) || entries.isEmpty()) return;
        worker.execute(() -> {
            try {
                Set<String> updates = new HashSet<>();
                for (String id : entries) {
                    Boolean old = cache.get(cacheKey(captured, id));
                    if (!Boolean.TRUE.equals(old)) updates.add(id);
                }
                if (updates.isEmpty()) return;
                database.record(captured.key, updates);
                for (String id : updates) cache.put(cacheKey(captured, id), Boolean.TRUE);
            } catch (RuntimeException error) {
                Log.w(TAG, "Local history write failed");
            }
        });
    }

    /** Coalesce card binds into indexed batch lookups; no SQL on the UI thread. */
    public void lookup(Scope captured, String id, ProgressCallback callback) {
        if (!isCurrent(captured) || !HistoryVideoId.valid(id)) return;
        main.post(() -> {
            if (!isCurrent(captured)) return;
            pending.add(new Request(captured, id, callback));
            if (!scheduled) {
                scheduled = true;
                main.postDelayed(this::flush, 40);
            }
        });
    }

    private void flush() {
        scheduled = false;
        List<Request> batch = new ArrayList<>(pending);
        pending.clear();
        worker.execute(() -> {
            Map<Scope, List<Request>> grouped = new LinkedHashMap<>();
            for (Request request : batch) {
                if (!isCurrent(request.scope)) continue;
                List<Request> group = grouped.get(request.scope);
                if (group == null) {
                    group = new ArrayList<>();
                    grouped.put(request.scope, group);
                }
                group.add(request);
            }
            for (Map.Entry<Scope, List<Request>> entry : grouped.entrySet()) {
                Scope captured = entry.getKey();
                try {
                    Map<String, Boolean> results = new HashMap<>();
                    Map<String, Boolean> missing = new HashMap<>();
                    for (Request request : entry.getValue()) {
                        Boolean value = cache.get(cacheKey(captured, request.id));
                        if (value == null) missing.put(request.id, Boolean.FALSE);
                        else results.put(request.id, value);
                    }
                    if (!missing.isEmpty()) {
                        Map<String, Boolean> found = database.find(captured.key, missing.keySet());
                        for (String id : missing.keySet()) {
                            Boolean value = found.get(id);
                            if (value == null) value = Boolean.FALSE;
                            cache.put(cacheKey(captured, id), value);
                            results.put(id, value);
                        }
                    }
                    for (Request request : entry.getValue()) {
                        final float value = Boolean.TRUE.equals(results.get(request.id)) ? 100f : -1f;
                        main.post(() -> { if (isCurrent(captured)) request.callback.onResult(value); });
                    }
                } catch (RuntimeException error) {
                    Log.w(TAG, "Local history lookup failed");
                }
            }
        });
    }

    public LocalHistoryDatabase.ImportResult importTakeout(Scope captured, java.io.InputStream input,
            String format, java.util.concurrent.atomic.AtomicBoolean cancelled) throws Exception {
        if (!isCurrent(captured)) throw new java.io.IOException("Profile unavailable");
        java.util.concurrent.Future<LocalHistoryDatabase.ImportResult> future = worker.submit(() -> {
            TakeoutReader.Check check = () -> {
                if (cancelled.get() || !isCurrent(captured) || Thread.currentThread().isInterrupted())
                    throw new java.io.IOException("Import cancelled");
            };
            check.check();
            LocalHistoryDatabase.ImportResult result = database.importTakeout(captured.key, input, format, check);
            cache.evictAll();
            return result;
        });
        try { return future.get(); }
        catch (InterruptedException interrupted) { cancelled.set(true); future.cancel(true); throw interrupted; }
    }

    /** Clear only the profile captured by the confirmation dialog, even if disabled.
     * Rotate its scope to invalidate queued card results and cancel an old import.
     */
    public synchronized void clear(Scope captured, ClearCallback callback) {
        if (captured == null || captured != scope || captured.key == null) {
            main.post(() -> callback.onResult(-1));
            return;
        }
        scope = new Scope(captured.key, captured.signedIn);
        worker.execute(() -> {
            int removed;
            try {
                removed = database.clearProfile(captured.key);
                cache.evictAll();
            } catch (RuntimeException error) {
                removed = -1;
                Log.w(TAG, "Local history clear failed");
            }
            final int result = removed;
            main.post(() -> callback.onResult(result));
        });
    }

    public long exportHistory(Scope captured, java.io.OutputStream output,
            java.util.concurrent.atomic.AtomicBoolean cancelled) throws Exception {
        if (!isProfileCurrent(captured)) throw new java.io.IOException("Profile unavailable");
        java.util.concurrent.Future<Long> future = worker.submit(() -> {
            TakeoutReader.Check check = () -> {
                if (cancelled.get() || !isProfileCurrent(captured) || Thread.currentThread().isInterrupted())
                    throw new java.io.IOException("Export cancelled");
            };
            check.check();
            return database.exportProfile(captured.key, output, check);
        });
        try { return future.get(); }
        catch (InterruptedException interrupted) { cancelled.set(true); future.cancel(true); throw interrupted; }
    }

    public void count(CountCallback callback) {
        Scope captured = scope;
        if (captured == null || captured.key == null) { main.post(() -> callback.onResult(0)); return; }
        worker.execute(() -> {
            long count;
            try { count = database.count(captured.key); }
            catch (RuntimeException error) { count = -1; Log.w(TAG, "Local history count failed"); }
            final long result = count;
            main.post(() -> { if (captured == scope) callback.onResult(result); });
        });
    }
}
