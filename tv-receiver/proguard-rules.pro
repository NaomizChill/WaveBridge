-dontobfuscate

-keep class com.ilya.tvstream.shared.protocol.** { *; }
-keepclassmembers class com.ilya.tvstream.shared.protocol.** {
    *** Companion;
}
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keepclassmembers class *$$serializer { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

-keep class com.ilya.tvstream.receiver.MainActivity { *; }
-keep class com.ilya.tvstream.receiver.service.HistoryEntry { *; }
-keepclassmembers class com.ilya.tvstream.receiver.service.HistoryEntry {
    *** Companion;
}
-keep class com.ilya.tvstream.receiver.service.ReceiverForegroundService { *; }
-keep class com.ilya.tvstream.receiver.transport.ReceiverStreamServer** { *; }
-keep class com.ilya.tvstream.receiver.transport.TcpDeviceTrustStore { *; }
-keep class com.ilya.tvstream.receiver.transport.SharedPreferencesTcpDeviceTrustStore { *; }
-keep class com.ilya.tvstream.receiver.network.LanAddressResolver { *; }
