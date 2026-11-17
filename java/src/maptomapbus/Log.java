package maptomapbus;

/** One prefix for everything this mod prints to console.txt. */
public final class Log {
    private Log() {}

    public static void info(String msg) {
        System.out.println("[MapToMapBus] " + java.time.LocalTime.now().withNano(0) + " " + msg);
    }

    public static void error(String msg, Throwable t) {
        System.err.println("[MapToMapBus] ERROR " + msg + (t == null ? "" : ": " + t));
        if (t != null) t.printStackTrace();
    }
}
