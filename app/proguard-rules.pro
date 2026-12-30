# Keep BroadcastReceiver & JobService instantiated by Android system callbacks
-keep class com.kongeskog.inkwell.InstallResultReceiver { *; }
-keep class com.kongeskog.inkwell.AutoUpdateJobService { *; }
-dontwarn com.caverock.androidsvg.**
