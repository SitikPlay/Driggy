package android.content;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import java.io.File;

// JVM substitute for the SDK stub. Only used in the extension test source set.
public abstract class Context {
    public static final String CONNECTIVITY_SERVICE = "connectivity";

    public Context getApplicationContext() { return this; }
    public abstract SharedPreferences getSharedPreferences(String name, int mode);
    public File getFilesDir() { return null; }
    public String getPackageName() { return "com.zhiliaoapp.musically"; }
    public PackageManager getPackageManager() { return null; }
    public Object getSystemService(String name) { return null; }
}
