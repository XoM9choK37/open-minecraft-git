/*
 * Decompiled with CFR 0.152.
 */
package wadrix.activitylog.logging;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

public class TimeUtil {
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    public static String now() {
        return LocalDateTime.now().format(FORMAT);
    }
}

