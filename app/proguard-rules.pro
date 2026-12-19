# RootHelper dijalankan dengan root lewat "app_process ... com.pzaautomation.ld.RootHelper".
# Tidak ada kode yang memanggil main() secara langsung, jadi tanpa aturan ini R8 akan membuangnya.
-keep class com.pzaautomation.ld.RootHelper {
    public static void main(java.lang.String[]);
}
