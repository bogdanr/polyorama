package android.graphics;

/** Host tests only: the design tokens name three faces; nothing is written with them here. */
public class Typeface {
    public static final int NORMAL = 0;
    public static final int BOLD = 1;
    public static Typeface create(String family, int style) { return new Typeface(); }
}
