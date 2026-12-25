# RootHelper runs as root through "app_process ... com.pzaautomation.ld.RootHelper".
# No code calls its main() directly, so without this rule R8 would remove it.
-keep class com.pzaautomation.ld.RootHelper {
    public static void main(java.lang.String[]);
}
