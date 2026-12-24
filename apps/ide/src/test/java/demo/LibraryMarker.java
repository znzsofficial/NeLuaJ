package demo;

/** The dependency reader must inspect bytes without initializing this class. */
public final class LibraryMarker {
    static { failIfLoaded(); }
    private static void failIfLoaded() { throw new AssertionError("A local library was executed"); }
}
