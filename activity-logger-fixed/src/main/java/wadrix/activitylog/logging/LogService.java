package wadrix.activitylog.logging;

public final class LogService {
    private static Thread thread;
    private static AsyncLogWorker worker;

    private LogService() {}

    public static synchronized void start() {
        stop();
        LogManager.resetSequence();
        worker = new AsyncLogWorker();
        thread = new Thread(worker, "activitylog-writer");
        thread.setDaemon(true);
        thread.start();
    }

    public static synchronized void stop() {
        if (worker != null) {
            worker.stop();
        }
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(3000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        LogEntry leftover;
        while ((leftover = LogQueue.QUEUE.poll()) != null) {
            AsyncLogWorker.write(leftover);
        }
        thread = null;
        worker = null;
    }
}
