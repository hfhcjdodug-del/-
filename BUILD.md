# ستوديو كات (Studio Cat)

محرر فيديو لأندرويد يعمل بدون إنترنت. Kotlin + Jetpack Compose + AndroidX Media3.

## البناء
المتطلبات: JDK 17 و Android SDK 35.

    ./gradlew assembleDebug            # APK: app/build/outputs/apk/debug/app-debug.apk
    ./gradlew testDebugUnitTest        # اختبارات المنطق
    ./gradlew connectedDebugAndroidTest  # اختبار التصدير على جهاز أو محاكي

أو من تبويب Actions في GitHub: نزّل `StudioCat-apk`.
