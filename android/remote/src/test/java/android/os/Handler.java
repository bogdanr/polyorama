package android.os;

import java.util.Map;
import java.util.concurrent.*;

/** Host tests only: every handler posts to one thread, as the app's main thread does. */
public class Handler {
    public static final ScheduledExecutorService MAIN = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "main"); t.setDaemon(true); return t;
    });
    private final Map<Runnable, Future<?>> waiting = new ConcurrentHashMap<>();
    public Handler(Looper l) {}
    public final boolean post(Runnable r) { return postDelayed(r, 0); }
    public final boolean postDelayed(Runnable r, long ms) { waiting.put(r, MAIN.schedule(r, ms, TimeUnit.MILLISECONDS)); return true; }
    public final void removeCallbacks(Runnable r) { Future<?> f = waiting.remove(r); if (f != null) f.cancel(false); }
}
