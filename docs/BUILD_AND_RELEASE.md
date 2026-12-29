# البناء والإصدار

## المتطلبات
- JDK 17 أو 21
- Android SDK: `platforms;android-36` + `build-tools;36.0.0`
- Gradle Wrapper المضمّن (8.14.9) — لا حاجة لتثبيت Gradle

## أوامر
```bash
./gradlew --version
./gradlew tasks
./gradlew testDebugUnitTest
./gradlew lintDebug
./gradlew assembleDebug
./gradlew assembleRelease        # يحتاج signing config
```

مخرجات APK:
```
app/build/outputs/apk/debug/app-debug.apk
app/build/outputs/apk/release/app-release-unsigned.apk
```

## توقيع نسخة Release (خارج المستودع)
1. أنشئ keystore مرة واحدة:
```bash
keytool -genkeypair -v -keystore lgt-release.jks -alias lgt -keyalg RSA -keysize 2048 -validity 10000
```
2. ضع بياناته في `keystore.properties` (مستثنى من Git عبر `.gitignore`):
```properties
storeFile=../lgt-release.jks
storePassword=***
keyAlias=lgt
keyPassword=***
```
3. أضف `signingConfigs` في `app/build.gradle.kts` تقرأ من هذا الملف (لا تُكتب الأسرار في Git).
4. `./gradlew assembleRelease` ثم تحقّق:
```bash
$ANDROID_HOME/build-tools/36.0.0/apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

> **تحذير:** نسخة release المبنية الآن غير موقّعة (كما هو موضّح في `app/build.gradle.kts`)،
> ونسخة `app-debug.apk` موقّعة بمفتاح debug — صالحة للتثبيت والاختبار فقط، لا للنشر.
