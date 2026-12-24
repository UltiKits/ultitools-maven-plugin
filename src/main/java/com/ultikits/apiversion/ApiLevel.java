package com.ultikits.apiversion;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts between UltiTools versions and the integer levels modules declare as {@code api-version}.
 *
 * <p>Before 7.10.0 a level is the version without its dots (7.7.2 is 772). From 7.10.0 on it is
 * {@code major * 10000 + minor * 100 + patch} (7.10.0 is 71000).</p>
 */
public final class ApiLevel {
    private static final Pattern VERSION = Pattern.compile("([1-9])\\.(\\d{1,2})\\.(\\d{1,2})(?:-SNAPSHOT)?");

    private ApiLevel() {
    }

    /** Returns the level of a release or its snapshot, or -1 when the version has none. */
    public static int of(String version) {
        Matcher matcher = VERSION.matcher(version);
        if (!matcher.matches()) {
            return -1;
        }
        int major = Integer.parseInt(matcher.group(1));
        int minor = Integer.parseInt(matcher.group(2));
        int patch = Integer.parseInt(matcher.group(3));
        if (major > 7 || major == 7 && minor > 9) {
            return major * 10000 + minor * 100 + patch;
        }
        return minor > 9 || patch > 9 ? -1 : major * 100 + minor * 10 + patch;
    }

    /** Returns the release a level stands for, or {@code null} when no version can have that level. */
    public static String version(int level) {
        String version = level < 1000
                ? level / 100 + "." + level / 10 % 10 + "." + level % 10
                : level / 10000 + "." + level / 100 % 100 + "." + level % 100;
        return level > 0 && of(version) == level ? version : null;
    }
}
