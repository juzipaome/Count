# Keep source file and line numbers for readable release stack traces.
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# App entry points & system components
-keep class dev.count.ledger.LedgerApplication { *; }
-keep class dev.count.ledger.MainActivity { *; }
-keep class dev.count.ledger.RecurringWorker { *; }
-keep class dev.count.ledger.automation.WeChatAccessibilityService { *; }
-keep class dev.count.ledger.automation.AutomationAlertActionReceiver { *; }

# Room entities, views, DAOs and generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep class dev.count.ledger.data.LedgerDatabase_Impl { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.DatabaseView class * { *; }
-keep @androidx.room.Dao class * { *; }
-keep class dev.count.ledger.data.** { *; }

# Kotlinx Serialization (miuix-nav CountRoute keys)
-keepattributes *Annotation*,InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class dev.count.ledger.ui.CountRoute** { *; }
-keepclassmembers class dev.count.ledger.ui.CountRoute** { *** Companion; }
-keep,includedescriptorclasses class dev.count.ledger.ui.AiStatsScope** { *; }
-keepclassmembers class dev.count.ledger.ui.AiStatsScope** { *** Companion; }

# Miuix UI / Glass / Blur / Nav
# Symbol getters are statically referenced. Drop unused vectors only, keeping
# the original names and protection for referenced symbols and the UI runtime.
-keep class !top.yukonga.miuix.kmp.icon.symbol.*Kt,top.yukonga.miuix.** { *; }
-keep,allowshrinking class top.yukonga.miuix.kmp.icon.symbol.*Kt { *; }
-dontwarn top.yukonga.miuix.**
-dontwarn org.jetbrains.annotations.**
