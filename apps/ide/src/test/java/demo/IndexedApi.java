package demo;

/** The IDE may parse these bytes. It must never initialize the class. */
public final class IndexedApi {
    static { fail(); }
    private static void fail() { throw new AssertionError("Unexpected initialization"); }
    private static final int SECRET = 0;
    public static int VERSION;
    public static User current;
    public final User owner = null;

    public IndexedApi(String key, int count) {}
    public static User create(String key, int count) { return null; }
    public static User create(String... keys) { return null; }
    public static User lookup(int id) { return null; }
    public static IndexedApi lookup(String name) { return null; }

    public static class Person {
        public String inheritedName;
        public Person self() { return this; }
    }
    public static final class User extends Person {
        private String password;
        public int score;
        public void update(String label, int score) {}
        @Override public User self() { return this; }
    }
}
