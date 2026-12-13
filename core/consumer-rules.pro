# Keep shared RF & spatial engine models/codecs across R8 boundaries
-keep class com.etherscope.core.WearSyncCodec$* { *; }
-keep enum com.etherscope.core.** { *; }
