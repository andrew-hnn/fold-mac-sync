# Release builds only strip debug information (line numbers, local variable tables, source file names).
# Every class and member is kept with its name: Shizuku UserServices are started by class name in a shell
# process, AIDL stubs and hidden framework APIs are reached by reflection, so removing or renaming is unsafe.
# (-dontobfuscate is not used: with it R8 keeps the debug information.)
-keep class ** { *; }
-dontoptimize

# BouncyCastle's LDAP certificate store refers to javax.naming, which Android lacks; that path is never used.
-dontwarn javax.naming.**
