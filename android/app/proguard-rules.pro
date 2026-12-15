# gomobile locates these classes by name through JNI.
-keep class go.** { *; }
-keep class mobilecore.** { *; }
-keep class dev.serverloom.android.InboxWorker { *; }
-keep class dev.serverloom.android.PatrolWorker { *; }
# WorkManager opens its Room implementation by generated name and no-arg
# constructor at process startup. R8 full mode otherwise removes that ctor.
-keep class androidx.work.impl.WorkDatabase { *; }
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
