# R8 release build rules.
#
# kotlinx.serialization ships its own consumer R8/ProGuard rules
# (META-INF/com.android.tools/r8/kotlinx-serialization-*.pro) which keep the generated
# Companion fields, serializer() methods, $$serializer descriptors and @Serializable runtime
# annotations while still allowing shrinking/renaming of unused code. The previous broad
# `-keep class com.opentokenusage.android.domain.model.** { *; }` (and the storage/update
# equivalents) pinned every class and member of those packages; they are no longer needed
# and are intentionally removed so R8 can optimize the release build normally.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-dontwarn kotlinx.serialization.**
-dontwarn com.google.errorprone.annotations.**
