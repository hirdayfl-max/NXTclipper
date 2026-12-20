CLIP STUDIO - ANDROID PROJECT
APK BY HIRDAY 
This is an Android application project assembled from the supplied
ClipStudioActivity.java source.

Build requirements:
- Android SDK Platform 35
- JDK 17
- Android Gradle Plugin 8.7.3 / compatible Gradle 8.9
- Internet access during the first build to download Gradle dependencies

Build:
1. Open/import this folder as an Android Gradle project in Android Studio
   or a compatible Android IDE such as AndroidIDE.
2. Allow Gradle sync and dependency downloads to finish.
3. Build > Build Bundle(s) / APK(s) > Build APK(s).
4. Install app/build/outputs/apk/debug/app-debug.apk on your phone.

The Java source uses Android's document picker and Media3 Transformer.
It exports selected clip ranges as separate MP4 files to Movies/Clip Studio.

Important:
- This source only trims videos that the user selects from device storage.
- It does not download videos from websites or bypass protected streams.
- Keep the app open while the batch export runs.
- Test with a short video first.
