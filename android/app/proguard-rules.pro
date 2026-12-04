# Lo que llama el código nativo por JNI no se puede renombrar ni quitar.
-keep class es.mterm.android.core.Native { *; }
-keep class es.mterm.android.core.MtermException { <init>(java.lang.String); }
