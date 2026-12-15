-dontobfuscate

-keep class com.ilya.tvstream.shared.protocol.** { *; }
-keep class com.ilya.tvstream.shared.ota.** { *; }
-keepclassmembers class com.ilya.tvstream.shared.protocol.** {
    *** Companion;
}
-keepclassmembers class com.ilya.tvstream.shared.ota.** {
    *** Companion;
}
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keepclassmembers class *$$serializer { *; }
-keep class com.ilya.tvstream.sender.lyrics.LrclibRecordDto** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

-keep class androidx.core.content.FileProvider { *; }
-keep class com.ilya.tvstream.sender.ota.** { *; }
-keep class com.ilya.tvstream.sender.MainActivity { *; }
-keep class com.ilya.tvstream.sender.StartCaptureTrampolineActivity { *; }
-keep class com.ilya.tvstream.sender.service.SenderForegroundService { *; }
-keep class com.ilya.tvstream.sender.service.PerTvProfileConfig** { *; }
-keepclassmembers class com.ilya.tvstream.sender.service.PerTvProfileConfig {
    *** Companion;
}
-keep class com.ilya.tvstream.sender.service.WaveBridgeTileService { *; }
-keep class com.ilya.tvstream.sender.service.AutoDndController { *; }
-keep class com.ilya.tvstream.sender.metadata.WaveBridgeNotificationListener { *; }
-keep class com.ilya.tvstream.sender.media.PhoneRemoteVolumeSession { *; }
-keep class com.ilya.tvstream.sender.service.WaveBridgeVolumeAccessibilityService { *; }
-keep class com.ilya.tvstream.sender.widget.** { *; }

-keep class rikka.shizuku.** { *; }
-keep interface rikka.shizuku.** { *; }
-keep class org.lsposed.hiddenapibypass.** { *; }
-keep class com.ilya.tvstream.sender.shizuku.ShizukuAudioUserService { *; }
-keep class com.ilya.tvstream.sender.shizuku.ShizukuAudioUserService$** { *; }
-keep class com.ilya.tvstream.sender.shizuku.ShizukuPermissionGrantReport** { *; }
-keepclassmembers class com.ilya.tvstream.sender.shizuku.ShizukuPermissionGrantReport {
    *** Companion;
}
-keep class com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter** { *; }
-keep class com.ilya.tvstream.sender.shizuku.IShizukuAudioService** { *; }
-keep class android.media.AudioPlaybackCaptureConfiguration** { *; }
-keep class android.media.audiopolicy.** { *; }

-dontwarn android.media.audiopolicy.**
-dontwarn android.app.ActivityThread
-dontwarn android.media.IAudioService
