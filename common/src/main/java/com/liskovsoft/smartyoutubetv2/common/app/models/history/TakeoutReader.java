package com.liskovsoft.smartyoutubetv2.common.app.models.history;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.*;
import java.net.URI;
import java.net.URLDecoder;
import java.util.Locale;
import java.util.regex.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Streaming parser; ZIP entries are never extracted to the filesystem. */
final class TakeoutReader {
    private static final long MAX_EXPANDED = 256L * 1024 * 1024;
    private static final int MAX_TAG = 65536;
    private static final Pattern HREF = Pattern.compile("(?i)\\bhref\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");
    interface Sink { void entry(String id, Double progress, long recordedAt) throws IOException; }
    interface Check { void check() throws IOException; }

    static void read(InputStream source, String format, Sink sink, Check check) throws IOException {
        if ("zip".equals(format)) {
            boolean found = false;
            try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(source))) {
                LimitedInput limited = new LimitedInput(zip, MAX_EXPANDED, check);
                ZipEntry entry;
                int entries = 0;
                while ((entry = zip.getNextEntry()) != null) {
                    check.check();
                    if (++entries > 10000) throw new IOException("Too many archive entries");
                    String name = entry.getName().replace('\\', '/').toLowerCase(Locale.ROOT);
                    if (!entry.isDirectory() && (name.endsWith("/watch-history.json") || name.equals("watch-history.json") ||
                            name.endsWith("/watch-history.html") || name.equals("watch-history.html"))) {
                        found = true;
                        parse(limited, name.endsWith(".json") ? "json" : "html", sink, check);
                    }
                    // Drain through the shared expansion limit, even for ignored entries.
                    byte[] buffer = new byte[8192];
                    while (limited.read(buffer) != -1) { check.check(); }
                    zip.closeEntry();
                }
            }
            if (!found) throw new IOException("No watch-history file in archive");
        } else {
            parse(new LimitedInput(source, MAX_EXPANDED, check), format, sink, check);
        }
    }

    private static void parse(InputStream input, String format, Sink sink, Check check) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, "UTF-8"));
        reader.mark(1);
        if (reader.read() != 0xfeff) reader.reset();
        if ("json".equals(format)) {
            JsonReader json = new JsonReader(reader);
            json.beginArray();
            while (json.hasNext()) {
                check.check();
                if (json.peek() != JsonToken.BEGIN_OBJECT) { json.skipValue(); sink.entry(null, null, 0); continue; }
                String url = null;
                boolean backup = false;
                Double progress = null;
                long recordedAt = 0;
                long takeoutTime = 0;
                json.beginObject();
                while (json.hasNext()) {
                    String key = json.nextName();
                    if ("titleUrl".equals(key) && json.peek() == JsonToken.STRING) url = json.nextString();
                    else if (("STHV".equals(key) || "STH".equals(key) || "smartTubeHistoryVersion".equals(key)) && json.peek() == JsonToken.NUMBER) backup = json.nextInt() == 1;
                    else if ("progress".equals(key) && json.peek() == JsonToken.NUMBER) progress = json.nextDouble();
                    else if ("recordedAt".equals(key) && json.peek() == JsonToken.NUMBER) recordedAt = json.nextLong();
                    else if ("time".equals(key) && json.peek() == JsonToken.STRING) takeoutTime = TakeoutTimestamp.parseIso(json.nextString());
                    else json.skipValue();
                }
                json.endObject();
                if (progress != null && !(progress >= 90 && progress <= 100)) progress = null;
                sink.entry(videoId(url), backup ? progress : null, backup ? recordedAt : takeoutTime);
            }
            json.endArray();
            if (json.peek() != JsonToken.END_DOCUMENT) throw new IOException("Trailing JSON");
        } else if ("html".equals(format)) {
            // Takeout HTML uses an outer-cell per activity. Only the first video link
            // in that cell is accepted, not channel links or later descriptive links.
            boolean cell = false, recognized = false;
            String idInCell = null;
            long dateInCell = 0;
            StringBuilder tag = new StringBuilder();
            StringBuilder text = new StringBuilder();
            int ch;
            while ((ch = reader.read()) != -1) {
                if (ch != '<') {
                    if (cell && text.length() < MAX_TAG) text.append((char)ch);
                    continue;
                }
                if (cell && text.length() > 0) {
                    if (idInCell != null && dateInCell == 0) dateInCell = TakeoutTimestamp.parseHtml(text.toString());
                    text.setLength(0);
                }
                tag.setLength(0);
                int quote = 0;
                while ((ch = reader.read()) != -1) {
                    if (quote == 0 && ch == '>') break;
                    if (ch == '"' || ch == '\'') { if (quote == ch) quote = 0; else if (quote == 0) quote = ch; }
                    if (tag.length() >= MAX_TAG) throw new IOException("HTML tag too long");
                    tag.append((char)ch);
                }
                String value = tag.toString();
                String lower = value.toLowerCase(Locale.ROOT);
                if (lower.startsWith("div ") && lower.contains("outer-cell")) {
                    if (cell) sink.entry(idInCell, null, dateInCell);
                    cell = true; idInCell = null; dateInCell = 0; recognized = true;
                } else if (cell && idInCell == null && (lower.startsWith("a ") || lower.startsWith("a\t"))) {
                    Matcher matcher = HREF.matcher(value);
                    if (matcher.find()) {
                        String href = matcher.group(1) != null ? matcher.group(1) : matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
                        String id = videoId(href.replace("&amp;", "&").replace("&#38;", "&").replace("&#x26;", "&"));
                        if (id != null) idInCell = id;
                    }
                }
                check.check();
            }
            if (cell) {
                if (idInCell != null && dateInCell == 0) dateInCell = TakeoutTimestamp.parseHtml(text.toString());
                sink.entry(idInCell, null, dateInCell);
            }
            if (!recognized) throw new IOException("Not a supported Takeout history HTML file");
        } else throw new IOException("Unsupported format");
    }

    static String videoId(String url) {
        if (url == null || url.length() > 8192) return null;
        try {
            URI uri = new URI(url);
            String host = uri.getHost(), path = uri.getPath();
            if (host == null || path == null || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) return null;
            host = host.toLowerCase(Locale.ROOT);
            String id = null;
            if ("youtu.be".equals(host)) id = path.substring(1);
            else if ("youtube.com".equals(host) || "www.youtube.com".equals(host) || "m.youtube.com".equals(host) || "music.youtube.com".equals(host)) {
                if ("/watch".equals(path) && uri.getRawQuery() != null) {
                    for (String part : uri.getRawQuery().split("&")) {
                        if (part.startsWith("v=")) { id = URLDecoder.decode(part.substring(2), "UTF-8"); break; }
                    }
                } else if (path.startsWith("/shorts/")) id = path.substring(8);
                else if (path.startsWith("/live/")) id = path.substring(6);
            }
            return id != null && id.matches("[A-Za-z0-9_-]{11}") ? id : null;
        } catch (Exception ignored) { return null; }
    }

    private static final class LimitedInput extends FilterInputStream {
        private long remaining;
        private final Check check;
        LimitedInput(InputStream input, long limit, Check check) { super(input); remaining = limit; this.check = check; }
        private void account(int n) throws IOException {
            check.check();
            if (n > 0 && (remaining -= n) < 0) throw new IOException("Archive exceeds size limit");
        }
        @Override public int read() throws IOException { int n = in.read(); account(n < 0 ? 0 : 1); return n; }
        @Override public int read(byte[] b, int off, int len) throws IOException { int n = in.read(b, off, len); account(n); return n; }
    }
}
