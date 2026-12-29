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

## مفتاح التوقيع (إلزامي — بدونه الحزمة غير صالحة)

أندرويد يرفض تثبيت أي APK غير موقّع («الحزمة تبدو غير صالحة»). لذلك المشروع يستخدم مفتاحًا
ثابتًا للتطوير اسمه `lgt-dev`:

```
keystore/lgt-dev.jks     ← المفتاح (مستثنى من Git)
keystore.properties      ← كلمة المرور والاسم المستعار (مستثنى من Git)
app/build.gradle.kts     ← signingConfigs { create("dev") } تقرأ الملف أعلاه
```

إنشاء المفتاح من الصفر (مرة واحدة؛ المفتاح الحالي منشأ بهذه الطريقة):

```bash
mkdir -p keystore
keytool -genkeypair -v -keystore keystore/lgt-dev.jks -alias lgt-dev \
  -keyalg RSA -keysize 2048 -validity 10000 -storepass lgt-dev-pass -keypass lgt-dev-pass \
  -dname "CN=Live Game Translator Dev, OU=Personal, O=mkkh01, L=Tripoli, C=LY"

cat > keystore.properties <<'EOF'
storeFile=../keystore/lgt-dev.jks
storePassword=lgt-dev-pass
keyAlias=lgt-dev
keyPassword=lgt-dev-pass
EOF
```

> في بيئة CI (`.github/workflows/android-build.yml`) لا يوجد المفتاح، فيرجع البناء تلقائيًا إلى
> توقيع debug الافتراضي حتى لا يفشل — لكن **لا تنشر ذلك الملف**؛ انشر فقط ما بُني محليًا بمفتاح `lgt-dev`.

## تحقّق إلزامي قبل أي تسليم
```bash
BT=$ANDROID_HOME/build-tools/36.0.0
$BT/apksigner verify -v --print-certs app/build/outputs/apk/debug/app-debug.apk   # يجب: Verifies
$BT/zipalign -c 4 app/build/outputs/apk/debug/app-debug.apk && echo aligned        # يجب: aligned
unzip -t app/build/outputs/apk/debug/app-debug.apk >/dev/null && echo zip-ok       # يجب: zip-ok
md5sum  app/build/outputs/apk/debug/app-debug.apk
sha256sum app/build/outputs/apk/debug/app-debug.apk
```
البصمة المتوقعة للشهادة (SHA-256):
`48754d24fdcbd18b4c60dff39960f7afee37e49c4061f80f97d81a918aa2e52f`

## توقيع نسخة Release
نسخة `debug` الموقّعة أعلاه صالحة للتثبيت والاختبار الفعلي على هاتفك. للنشر على Google Play
أنشئ مفتاحًا خاصًا (لا ترفعه إلى Git) واستخدمه في `assembleRelease`:

```bash
./gradlew assembleRelease   # بعد ضبط signingConfig الخاص بالـ release
$BT/apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

> **تحذير مهم:** إذا أنشأت مفتاحًا جديدًا أو غيّرته، فلن يستطيع أندرويد تحديث التطبيق فوق النسخة
> المثبّتة — يجب إزالة التطبيق القديم أولًا. هذا ما حدث في 1.0.3 (مفتاح جديد بعد 1.0.0).
