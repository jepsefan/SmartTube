package com.liskovsoft.smartyoutubetv2.common.app.models.history;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parse only explicit, supported timestamps. Never infer a timezone from the TV. */
final class TakeoutTimestamp {
    private static final Pattern ISO = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})(?:\\.(\\d{1,9}))?(Z|[+-]\\d{2}:?\\d{2})");
    private static final Pattern HTML_ZONE = Pattern.compile(
            "(?i)\\s+(UTC|GMT|CET|CEST|PST|PDT|MST|MDT|CST|CDT|EST|EDT|(?:UTC|GMT)?[+-]\\d{1,2}(?::?\\d{2})?)$");

    private TakeoutTimestamp() {}

    static long parseIso(String value) {
        if (value == null) return 0;
        Matcher match = ISO.matcher(value.trim());
        if (!match.matches()) return 0;
        String fraction = match.group(2);
        String millis = fraction == null ? "000" : (fraction + "000").substring(0, 3);
        String zone = match.group(3);
        if ("Z".equals(zone)) zone = "+0000";
        else zone = zone.replace(":", "");
        return parse(match.group(1) + "." + millis + zone, "yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US);
    }

    static long parseHtml(String value) {
        // All supported HTML and ISO formats include a time colon and a digit.
        // Reject ordinary title/channel fragments before allocating parsers or normalized strings.
        if (value == null || value.indexOf(':') < 0) return 0;
        boolean digit = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= '0' && c <= '9') { digit = true; break; }
        }
        if (!digit) return 0;
        value = value.replace("&nbsp;", " ").replace("&#160;", " ")
                .replace('\u00a0', ' ').replace('\u202f', ' ').trim().replaceAll("\\s+", " ");
        long iso = parseIso(value);
        if (iso > 0) return iso;
        Matcher match = HTML_ZONE.matcher(value);
        if (!match.find()) return 0;
        String offset = offset(match.group(1).toUpperCase(Locale.ROOT));
        if (offset == null) return 0;
        String date = value.substring(0, match.start()).trim() + " " + offset;
        String[] english = {"MMM d, yyyy, h:mm:ss a Z", "MMM d, yyyy, h:mm a Z",
                "MMM d, yyyy, HH:mm:ss Z", "MMM d, yyyy, HH:mm Z",
                "d MMM yyyy, HH:mm:ss Z", "d MMM yyyy, HH:mm Z",
                "d MMM yyyy HH:mm:ss Z", "yyyy-MM-dd HH:mm:ss Z"};
        String[] swedish = {"d MMM yyyy HH:mm:ss Z", "d MMM yyyy HH:mm Z",
                "d MMM yyyy, HH:mm:ss Z", "d MMM yyyy, HH:mm Z",
                "d MMM yyyy 'kl.' HH:mm:ss Z", "d MMM yyyy 'kl.' HH:mm Z",
                "yyyy-MM-dd HH:mm:ss Z", "yyyy-MM-dd HH:mm Z"};
        for (String pattern : english) {
            long time = parse(date, pattern, Locale.US);
            if (time > 0) return time;
        }
        for (String pattern : swedish) {
            long time = parse(date, pattern, new Locale("sv", "SE"));
            if (time > 0) return time;
        }
        return 0;
    }

    private static String offset(String zone) {
        switch (zone) {
            case "UTC": case "GMT": return "+0000";
            case "CET": return "+0100";
            case "CEST": return "+0200";
            case "PST": return "-0800";
            case "PDT": case "MST": return "-0700";
            case "MDT": case "CST": return "-0600";
            case "CDT": case "EST": return "-0500";
            case "EDT": return "-0400";
            default:
                String numeric = zone.replace("UTC", "").replace("GMT", "").replace(":", "");
                if (!numeric.matches("[+-]\\d{1,4}")) return null;
                String digits = numeric.substring(1);
                if (digits.length() <= 2) digits += "00";
                if (digits.length() == 3) digits = "0" + digits;
                int hours = Integer.parseInt(digits.substring(0,2));
                int minutes = Integer.parseInt(digits.substring(2));
                return hours <= 23 && minutes <= 59 ? numeric.substring(0,1) + digits : null;
        }
    }

    private static long parse(String value, String pattern, Locale locale) {
        SimpleDateFormat format = new SimpleDateFormat(pattern, locale);
        format.setLenient(false);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        ParsePosition position = new ParsePosition(0);
        Date date = format.parse(value, position);
        return date != null && position.getIndex() == value.length() && date.getTime() > 0 ? date.getTime() : 0;
    }
}
