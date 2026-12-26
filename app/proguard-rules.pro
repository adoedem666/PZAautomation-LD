# Shizuku starts KeyService by its name, in a process of its own. No code here creates it, so without this rule R8 would remove it.
-keep class com.pzaautomation.keyboard.KeyService {
    public <init>(...);
}
