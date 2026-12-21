package android.content;

// JVM substitute for the SDK stub. Only used in the extension test source set.
public abstract class Context {
    public Context getApplicationContext() { return this; }
    public abstract SharedPreferences getSharedPreferences(String name, int mode);
}
