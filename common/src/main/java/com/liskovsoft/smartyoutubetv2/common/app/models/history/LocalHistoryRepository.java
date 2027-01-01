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
    private final LruCache<String, Float> cache = new LruCache<>(2000);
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

    public void observePage(Scope captured, List<MediaItem> items) {
        if (!isCurrent(captured) || !captured.signedIn || items == null) return;
        List<MediaItem> snapshot = new ArrayList<>(items);
        worker.execute(() -> {
            try { captureMissing(captured, snapshot, -1); }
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
                if (id != null && id.matches("[A-Za-z0-9_-]{11}")) {
                    Float cached = cache.get(cacheKey(captured, id));
                    if (cached == null || cached <= 0) ids.add(id);
                }
            }
        }
        if (ids.isEmpty()) return;
        Map<String, Float> existing = database.find(captured.key, ids);
        for (String id : existing.keySet()) cache.put(cacheKey(captured, id), 100f);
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
            for (String id : updates) cache.put(cacheKey(captured, id), 100f);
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
        return id != null && id.matches("[A-Za-z0-9_-]{11}") && progress >= MIN_PROGRESS && progress <= 100f;
    }

    private String cacheKey(Scope captured, String id) { return captured.key + ":" + id; }

    private synchronized void record(Scope captured, Set<String> entries) {
        if (!isCurrent(captured) || entries.isEmpty()) return;
        worker.execute(() -> {
            try {
                Set<String> updates = new HashSet<>();
                for (String id : entries) {
                    Float old = cache.get(cacheKey(captured, id));
                    if (old == null || old <= 0) updates.add(id);
                }
                if (updates.isEmpty()) return;
                database.record(captured.key, updates);
                for (String id : updates) cache.put(cacheKey(captured, id), 100f);
            } catch (RuntimeException error) {
                Log.w(TAG, "Local history write failed");
            }
        });
    }

    /** Coalesce card binds into indexed batch lookups; no SQL on the UI thread. */
    public void lookup(Scope captured, String id, ProgressCallback callback) {
        if (!isCurrent(captured) || id == null || !id.matches("[A-Za-z0-9_-]{11}")) return;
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
                    Map<String, Float> results = new HashMap<>();
                    Map<String, Float> missing = new HashMap<>();
                    for (Request request : entry.getValue()) {
                        Float value = cache.get(cacheKey(captured, request.id));
                        if (value == null) missing.put(request.id, -1f);
                        else results.put(request.id, value);
                    }
                    if (!missing.isEmpty()) {
                        Map<String, Float> found = database.find(captured.key, missing.keySet());
                        for (String id : missing.keySet()) {
                            Float value = found.get(id);
                            if (value == null) value = -1f;
                            cache.put(cacheKey(captured, id), value);
                            results.put(id, value);
                        }
                    }
                    for (Request request : entry.getValue()) {
                        final float value = results.get(request.id);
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
