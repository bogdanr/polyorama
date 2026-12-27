package android.os;

/** Host tests only: there is one main thread, [Handler]'s. */
public final class Looper {
    private static final Looper MAIN = new Looper();
    public static Looper getMainLooper() { return MAIN; }
}
