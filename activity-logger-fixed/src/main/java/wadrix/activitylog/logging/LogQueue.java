/*
 * Decompiled with CFR 0.152.
 */
package wadrix.activitylog.logging;

import java.util.concurrent.ConcurrentLinkedQueue;
import wadrix.activitylog.logging.LogEntry;

public class LogQueue {
    public static final ConcurrentLinkedQueue<LogEntry> QUEUE = new ConcurrentLinkedQueue();
}

