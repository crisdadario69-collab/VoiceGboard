# Keep JNI native bridge methods intact
-keep class com.voicegboard.tinyasr.asr.TinyAsrNative { *; }

# Keep Android entry points declared in AndroidManifest.xml
-keep class com.voicegboard.tinyasr.VoiceGboardApp { *; }
-keep class com.voicegboard.tinyasr.ui.MainActivity { *; }
-keep class com.voicegboard.tinyasr.service.VoiceAccessibilityService { *; }
-keep class com.voicegboard.tinyasr.service.DictationForegroundService { *; }
