package vendor.api;

/** Accessed only through ClassLoader resource bytes by LibraryIndexTest. */
public class IndexFixture implements Runnable {
    static { if (fail()) throw new IllegalStateException("must not load dependency classes"); }
    private static boolean fail() { return true; }
    public static final String LABEL = "Lstrings/AreNotTypes;";
    public long id;
    private Hidden hidden;
    public IndexFixture() {}
    public IndexFixture(int id) { this.id = id; }
    public static int[][] read(String... text) { return null; }
    public Missing[] items(boolean filter, double rate) { return null; }
    private void invisible() {}
    @Override public void run() { Hidden.work(); }
    public static class Visible {}
    public static abstract class Abstract { public Abstract() {} public abstract String label(); }
    public interface Listener<T> {
        int OK = 1;
        void notifyResult(T value);
        default boolean enabled() { return true; }
        static void reset() {}
    }
    public interface StringListener extends Listener<String> {
        @Override void notifyResult(String value);
    }
    static class InternalBase extends Abstract {
        public int count;
        public InternalBase(int count) { this.count = count; }
        public String label() { return ""; }
        public int size() { return count; }
        public int size(boolean refresh) { return count; }
    }
    public static class Receiver extends InternalBase implements StringListener {
        public int size(int fallback) { return fallback; }
        public long count;
        public Receiver() { super(0); }
        @Override public int size() { return 1; }
        @Override public void notifyResult(String value) {}
    }
    private static class PrivateChild {}
}

class Hidden {
    static void work() {}
    public void onlyInternal() { External.invoke(null); }
}

class External { static void invoke(InSignatureOnly value) {} }
class InSignatureOnly {}
class Missing {}
