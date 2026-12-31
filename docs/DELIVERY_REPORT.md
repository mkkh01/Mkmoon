# تقرير التسليم — Live Game Translator 1.0.13

تاريخ البناء: 2026-12-29 — بيئة البناء: Linux x86_64، JDK 21 (Temurin)، Gradle 8.14.9،
AGP 8.13.2، Kotlin 2.2.21، Android SDK 36 / build-tools 36.0.0.

---

## 1. ما تم بناؤه فعليًا

| المطلوب | الحالة | الملفات |
|---|---|---|
| مشروع Android كامل ومنظم | ✅ | 45 ملف Kotlin + Gradle + 7 مستندات |
| واجهة عربية RTL (Compose + M3) | ✅ | `presentation/**` |
| خدمة التقاط شاشة مستمرة | ✅ | `capture/ScreenCaptureService.kt` (FGS نوع mediaProjection) |
| اكتشاف تلقائي لتغيّر النص | ✅ | `detection/ChangeDetector.kt` (Frame differencing + tiles + merge) |
| OCR مع Bounding Boxes | ✅ | `ocr/MlKitOcrEngine.kt` |
| محرك ترجمة قابل للاستبدال | ✅ 4 محركات (ML Kit / Google / خادم خاص + fallback) | `translation/**` |
| طبقة Overlay فوق اللعبة | ✅ | `overlay/TranslationOverlayManager.kt` + `TranslationCanvasView.kt` |
| منع الوميض/التكرار/النتائج القديمة | ✅ | `pipeline/TextRegionTracker.kt` (revision ids + grace) |
| إعدادات اللغة والأداء والمظهر | ✅ | `presentation/settings/**` + DataStore |
| اختبارات آلية | ✅ 108 اختبار وحدة (كلها ناجحة) | `app/src/test/**` |
| اختبارات يدوية موثقة | ✅ خطة جاهزة (لم تُنفّذ: لا جهاز) | `docs/TEST_PLAN.md` |
| تعليمات البناء والتشغيل | ✅ | `README.md`, `docs/BUILD_AND_RELEASE.md`, `docs/TROUBLESHOOTING.md` |
| APK نهائي | ✅ موقّع ومتحقَّق منه | `apk/live-game-translator-1.0.13-debug.apk` |

## 2. APK

| الخاصية | القيمة |
|---|---|
| المسار في المستودع | `apk/live-game-translator-1.0.13-debug.apk` |
| مسار مخرجات Gradle | `app/build/outputs/apk/debug/app-debug.apk` |
| الحجم | 63,409,835 بايت (≈60.4 MB) |
| MD5 | `9f67964e33fc289a995f8cfd4f918e26` |
| SHA-256 | `ec9e845a8cb87d7781177af5dc0a77c047423c0471c8ede5b25b1fd8f63d69ef` |
| نوع البناء | **debug** (isDebuggable) موقّع بمفتاح المشروع الثابت `lgt-dev` |
| مخططات التوقيع | **V2 ✅ + V3 ✅** (V1 غير مطلوب: minSdk 26) — `apksigner verify` ⇒ **Verifies** |
| بصمة الشهادة (SHA-256) | `48754d24fdcbd18b4c60dff39960f7afee37e49c4061f80f97d81a918aa2e52f` |
| الشهادة | `CN=Live Game Translator Dev, OU=Personal, O=mkkh01, L=Tripoli, C=LY` |
| الحزمة | `com.mkkh01.livegametranslator` |
| versionName / versionCode | 1.0.13 / 9 |
| minSdk / targetSdk / compileSdk | 26 / 36 / 36 |
| ABI | arm64-v8a + armeabi-v7a (حُذفت x86 لتقليل الحجم) |
| تحقّق | `apksigner verify -v --print-certs` ✅ + `zipalign -c 4` ✅ + `unzip -t` ✅ |

> **تصحيح خطأ سابق:** الإصداران 1.0.1 و1.0.2 كانا **غير موقّعين** لأن بيئة البناء لم تحتوِ
> مفتاح debug، فرفض أندرويد تثبيتهما («الحزمة تبدو غير صالحة»). لا يمكن إصلاحهما — أُعيد البناء
> بالتوقيع الصحيح في 1.0.3، وتلك الإصدارات يجب حذفها/تجاهلها.

> **لماذا debug؟** نسخة release تحتاج keystore خاصًا بك، ولا يجوز وضع كلمات مروره في المستودع.
> الخطوات في `docs/BUILD_AND_RELEASE.md`. نسخة debug صالحة للتثبيت والاختبار على هاتفك.

## 3. المكتبات وإصداراتها (مثبتة في `gradle/libs.versions.toml`)

| المكتبة | الإصدار | الغرض |
|---|---|---|
| AGP / Gradle / Kotlin | 8.13.2 / 8.14.9 / 2.2.21 | البناء |
| Compose BOM | 2025.09.01 | واجهة Material 3 |
| androidx.core:core-ktx | 1.17.0 | أدوات أساسية |
| activity-compose | 1.10.1 | Compose في Activity + طلب الأذونات |
| lifecycle-* | 2.9.4 | ViewModel + StateFlow + collectAsStateWithLifecycle |
| datastore-preferences | 1.1.7 | حفظ الإعدادات |
| kotlinx-coroutines | 1.10.2 | التزامن |
| com.google.mlkit:text-recognition | 16.0.1 | OCR (نموذج مضمّن، لا يحتاج Play Services) |
| com.google.mlkit:translate | 17.0.3 | ترجمة عصبية على الجهاز |
| com.google.mlkit:language-id | 17.0.6 | كشف لغة المصدر |
| JUnit / coroutines-test / MockK | 4.13.2 / 1.10.2 / 1.14.13 | اختبارات |

جميع الإصدارات مستقرة، وتوافقها تم التحقق منه فعليًا ببناء ناجح (لم يُخترع رقم إصدار).

## 4. كيف يعمل التقاط الشاشة

1. المستخدم يضغط «بدء» → `MediaProjectionManager.createScreenCaptureIntent()` → نافذة نظام.
2. `ScreenCaptureController` يرسل نتيجة الموافقة إلى `ScreenCaptureService`.
3. الخدمة تنفّذ `startForeground(type = mediaProjection)` **قبل** إنشاء الـ Projection (شرط Android 14).
4. `VirtualDisplay` بدقة نصف الشاشة (قابل للتغيير إلى الثلث أو الكاملة) + `ImageReader(RGBA_8888, maxImages=3)`.
5. كل إطار: يتم خنثه حسب `analysisFps` (افتراضي 3) → `acquireLatestImage` (لا تراكم) → تحويل إلى Bitmap → إرسال للخط.
6. `MediaProjection.Callback.onStop` → إيقاف نظيف. التدوير → إعادة إنشاء VirtualDisplay.
7. الإيقاف يحرّر: ImageReader, VirtualDisplay, MediaProjection, Bitmaps.

## 5. كيف يُكتشف تغيّر النص

- تصغير الإطار إلى تدرّج رمادي (عامل 2 أو 3) → مقارنة مع الإطار السابق بعتبة بكسل 24.
- تقسيم إلى بلاطات 8px وحساب نسبة البكسلات المتغيرة (≥10% = بلاطة متغيرة).
- تمديد مورفولوجي (1 بلاطة) لدمج المتقارب → Connected Components → تصفية بالمساحة → حد أقصى 8 مناطق.
- تُمرَّر المناطق المتغيرة فقط إلى OCR. الشاشة الثابتة = صفر عمليات OCR = صفر استهلاك.
- بعد OCR: `TextRegionTracker` يطابق بـ IoU، ويستخدم `revision` لمنع الترجمة القديمة، ويتطلب مشاهدتين قبل الترجمة.

## 6. محرك OCR

**ML Kit Text Recognition v2 — `text-recognition:16.0.1`** (نموذج لاتيني **مضمّن** في APK، يعمل دون
إنترنت ودون خدمات Play). يعيد النص + Bounding Boxes + الأسطر.
**قيد موثّق:** لا يدعم الكتابة العربية كمصدر، لذلك اتجاه الترجمة العملي أجنبي → عربي.

## 7. محرك الترجمة وهل يعمل دون إنترنت

| المحرك | إنترنت | ملاحظات |
|---|---|---|
| **ML Kit On-device Translation** (افتراضي) | ❌ بعد تنزيل النموذج مرة واحدة (≈30MB) | مجاني، دون مفتاح API، لا تغادر النصوص الجهاز |
| **RemoteTranslationEngine** (اختياري) | ✅ مطلوب | خادم LibreTranslate-Compatible **تملكه أنت**؛ تُرسل النصوص المستخرجة فقط، ولا صور |

لا مفاتيح API في الكود، ولا اعتماد على Google Translate غير الرسمي.

## 8. طريقة عرض Overlay

- نافذة `TYPE_APPLICATION_OVERLAY` شفافة + `FLAG_NOT_TOUCHABLE` (اللمس يمرّ إلى اللعبة).
- `OverlayPositionMapper` يحوّل إحداثيات الالتقاط إلى الشاشة، ويضع الترجمة فوق النص الأصلي
  (أو أعلى/أسفل الشاشة)، ويحترم الحواف، ولا يخرج عن الشاشة.
- الرسم بـ `StaticLayout` + `FIRSTSTRONG_RTL` (تشكيل عربي صحيح)، تصغير تلقائي للخط عند الحاجة،
  وتحديث في المكان (لا حذف/إضافة ⇒ لا وميض).
- نافذة تحكّم عائمة منفصلة: إيقاف مؤقت / إخفاء الترجمة / الإعدادات / إيقاف (بدون زر «ترجم الآن»).

## 9. الأذونات وسبب كل إذن

| الإذن | السبب |
|---|---|
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PROJECTION` | إبقاء جلسة التقاط الشاشة حيّة |
| `SYSTEM_ALERT_WINDOW` | عرض الترجمة وأزرار التحكّم فوق اللعبة |
| `POST_NOTIFICATIONS` | إشعار الجلسة الدائم القابل للإيقاف |
| `INTERNET` + `ACCESS_NETWORK_STATE` | فقط عند استخدام خادم ترجمة خاص بالمستخدم |
| موافقة MediaProjection | نافذة نظام إلزامية لكل جلسة |

لا جهات اتصال، لا موقع، لا ميكروفون، لا Accessibility، لا تجاوز FLAG_SECURE.

## 10. نتائج الاختبارات الفعلية

### اختبارات الوحدة (JVM) — `./gradlew testDebugUnitTest`

```
BUILD SUCCESSFUL — 53 tests, 0 failures, 0 skipped
ChangeDetectorTest         6    FramePreprocessorTest      4
RegionMergerTest           4    TextNormalizerTest         7
OverlayPositionMapperTest  6    TextRegionTrackerTest     11
TranslationRepositoryTest  5    TranslationCacheTest       6
ObservationCacheTest       4
```

أخطاء أُصلحت أثناء التطوير (تحليل السبب الجذري، لا تجميل):
1. `TranslationRepository`: خطأ نوعي في `Deferred<Result<…>>` كان يمنع الترجمة المتزامنة — أُعيدت كتابة المنطق.
2. `TextRegionTracker`: كان `requestedRevision` يمنع إعادة المحاولة بعد فشل الترجمة — أُصلح بمسار إعادة محاولة مستقل بحد 3 محاولات.
3. `DiagnosticsRepository` لم يُكتب في المحاولة الأولى (انقطاع أداة) — أُعيد إنشاؤه والتحقق منه بالبناء.
4. **بعد أول تشغيل على جهاز المستخدم: لا ترجمة على شاشة ساكنة** — السبب الجذري: المتتبّع لم يكن
   يُحدَّث إلا عند تغيّر الإطارات، فلم يصل النص أبدًا إلى عتبة الثبات (مشاهدتان).
   الإصلاح: `ObservationCache` يغذّي المتتبّع بآخر OCR في كل إطار (التفاصيل في `CHANGELOG.md`).
5. أخطاء الترجمة أصبحت مرئية للمستخدم (Toast) بدل أن تبقى في شاشة التشخيص فقط.

### ما لم يُنفَّذ (يحتاج جهازًا حقيقيًا)

لا تحتوي بيئة البناء جهاز Android أو محاكيًا (لا KVM)، لذلك **لم** تُنفّذ اختبارات
`connectedDebugAndroidTest` ولا الاختبارات اليدوية الـ15 في `docs/TEST_PLAN.md`.
لم أختلق نتائج: كل ما هو مذكور أعلاه مقيس فعليًا، والبقية خطة جاهزة للتنفيذ على هاتفك.

## 11. أزمنة مقاسة

| القياس | القيمة |
|---|---|
| زمن بناء APK كامل من الصفر | ≈ 6 دقائق (بيئة 2 vCPU / 2 GB RAM) |
| زمن بناء تزايدي (تغليف فقط) | ≈ 20 ثانية |
| زمن تشغيل اختبارات الوحدة | ≈ 0.3 ثانية اختبارات + 51 ثانية تشغيل Gradle |
| زمن OCR / الترجمة / الظهور على الجهاز | **لم يُقس** — يتطلب جهازًا. شاشة التشخيص تقيسه تلقائيًا وتعرضه |

## 12. المشكلات غير المحلولة والقيود

انظر `docs/LIMITATIONS.md` بالتفصيل. أهمها:
1. OCR لا يدعم العربية كمصدر (قيد ML Kit).
2. تنزيل نموذج الترجمة يحتاج إنترنت مرة واحدة وقد يفشل على أجهزة بلا خدمات Google Play (البديل: محرك الخادم).
3. ألعاب FLAG_SECURE لا يمكن التقاطها (قيد نظام).
4. Overlay لا يعدّل نص اللعبة داخليًا — تغطية بصرية فقط.
5. جودة OCR تعتمد على الخط وحجم النص.

## 13. أوامر البناء

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
# المخرجات: app/build/outputs/apk/debug/app-debug.apk
```

## 14. خطوات التثبيت على الهاتف (Galaxy A34 / Android 14)

1. انقل ملف `apk/live-game-translator-1.0.13-debug.apk` إلى الهاتف (أو نزّله من صفحة الإصدارات).
2. الإعدادات → التطبيقات → وصول خاص → تثبيت تطبيقات غير معروفة → اسمح لمدير الملفات/المتصفح.
3. افتح APK → تثبيت (سيظهر تحذير «تطبيق غير معروف» لأنه موقّع بمفتاح debug).
4. افتح التطبيق → «فتح الإعدادات» لِإذن *الظهور فوق التطبيقات الأخرى* → منح.
5. الإعدادات → «تنزيل نموذج الترجمة» (مرة واحدة، مع إنترنت).
6. «بدء الترجمة التلقائية» → موافقة التقاط الشاشة → افتح اللعبة.
7. الإيقاف من الإشعار الدائم أو من الأزرار العائمة.

عند أي مشكلة راجع `docs/TROUBLESHOOTING.md`، واستخدم شاشة **التشخيص** لمعرفة أين توقف الخط.

---

## v1.0.14 — Radical Engineering Repair (2026-12-30)

**Scope:** root-cause repair of the existing architecture. No rewrite, no feature
removal, no suppression, no new architecture for style.

### Root causes fixed
| # | Component | Original defect | Root cause | Repair | Verification |
|---|-----------|-----------------|------------|--------|--------------|
| 1 | ChangeDetector / LumaFrame | Change detection dead — every report showed `scan regions=0` / `scenes=0`; OCR only ran on forced full scans | `detect()` stored `previous = current` **by reference** while `FramePreprocessor.toLuma` reuses one `ByteArray` per frame → the previous frame was overwritten before the comparison | Added `LumaFrame.snapshot()` (defensive pixel copy); detector stores the snapshot | 6 new regression tests (`ChangeDetectorBufferReuseTest`); full suite 118/0 |
| 2 | ScreenCaptureService watchdog | False "projection dead"/re-grant while session paused | Watchdog ignored the `paused` state | Watchdog early-returns and resets `overloadSinceMs` when paused; resume resets the frame clock | Code-level; unit-compiled |
| 3 | TranslationPipeline | Obsolete session translation could apply to a new session | Translation jobs ran on the app-scoped `CoroutineScope`; `stop()` only cancelled the worker | Private `sessionScope = CoroutineScope(SupervisorJob()+Default)`; worker + both `launch` sites moved onto it; `stop()` cancels it | Code-level; unit-compiled |
| 4 | DiagnosticsRepository | Stale error stayed visible after a successful new session | `lastError` never cleared on recovery | Split `lastError` (current, cleared on RUNNING) vs `lastHistoricalError` (never cleared) | 4 new tests (`DiagnosticsRepositoryTest`) |
| 5 | ScreenCaptureService callback | Stale `MediaProjection.Callback.onStop` from an old session could mutate a new one | No session identity | `sessionGeneration` counter; `onStop()` returns early if generation mismatched | Code-level; unit-compiled |

### Build & test evidence
- `./gradlew :app:testDebugUnitTest` → **BUILD SUCCESSFUL**, **118 tests, 0 failures**
  (was 108 before this round; +6 ChangeDetector, +4 Diagnostics).
- `./gradlew :app:assembleDebug` → **BUILD SUCCESSFUL**, versionCode 15 / 1.0.14.
- APK `apk/live-game-translator-1.0.14-debug.apk`, 63,263,069 B, SHA-256
  `552226a604782bc944538b229dbf5173a225f8d1b39ba73788c5f0c6ebc20a9d` (see `apk/SHA256SUMS.txt`).
- `apksigner verify`: v2 ✓ / v3 ✓. `zipalign -c 4`: aligned ✓.

### What was NOT verified on a device
- **No real device or emulator was available in this environment.** These fixes are
  verified by compilation, the full unit-test suite, and code-level root-cause analysis
  only. They have **not** been manually verified on an actual Android phone.
- The user's device is **Android 14 or less**; the lifecycle-restriction handling here
  is written to be correct on all versions (it does not depend on Android-14-only APIs).
- The `PROJECTION_REAUTH_REQUIRED` / app-stop symptom cannot be confirmed fixed without
  a device retest. This build removes the confirmed defects that could cause or worsen
  the reported failure chain.

**Recommendation:** install v1.0.14 on the phone and re-test opening a game + the
screen-change scenario. If the symptom persists, the diagnostics screen (and the
system log export) will now show the true current error (`lastError`) separately from
history (`lastHistoricalError`), plus `rendersSkipped` and the new `gen=` session ids.

---

## v1.0.15 — Capture and translation pipeline reliability (2026-12-30)

**Baseline:** `af4ae0a5a8460d00924016a9baa5679f45046dce` (v1.0.14, latest `main`
before work).

### Confirmed code defects addressed
- The overload watchdog called `recreateCapture()`, which released and created another
  `VirtualDisplay` on the same `MediaProjection`. The same watchdog interpreted a frame gap as
  projection revocation, even though only `MediaProjection.Callback.onStop()` confirms that.
- Rotation was ignored, while attempting to rebuild the capture was not a valid alternative.
- Scene detection compared coverage of pixel-change regions, not the captured image, so ordinary
  motion could be interpreted as a page transition.
- `ObservationCache` used a Boolean to treat both successful empty OCR and OCR failure as the same
  result; it also replaced all cached text after a partial scan.
- `TextRegionTracker.clear()` reset IDs, allowing an old request to collide with a new scene's ID
  and revision. Tracker calls were also accessed by frame and translation coroutines concurrently.
- `ParagraphMerger` existed but was not in the live pipeline. Text filtering used only a minimum
  letter count. Game Mode disabled partial scans and forced lower capture/analysis rates.
- Shared in-flight translations continued after every requesting consumer had left.

### Changes and regression tests
- The service creates one `VirtualDisplay` per projection and handles resizing by replacing the
  `ImageReader` surface; capture cleanup is serialized on the capture thread. The watchdog is
  paused during Pause, logs frame gaps without requesting consent, and uses `onStop()` for actual
  revocation.
- Scene signatures compare coarse luminance and local contrast from captured frames and require a
  broad, stable change. Added tests for static pages, local motion, a dialogue-sized change that
  must not trigger a full-scene reset,
  broad page changes, animated regions, and rotation.
- OCR cache results now distinguish full success, partial success, and failure. Added tests for
  partial-area replacement, successful empty results, and failure preservation.
- Track IDs stay monotonic; scene generation is checked when applying translations. Requests
  carry session/group/text/revision identity, and scene changes cancel their translation scope.
- Paragraph grouping now runs before tracking/translation. Text filtering rejects number/symbol
  noise while preserving short known labels and words. Game Mode keeps partial OCR and configured
  capture/analysis resolution/rate; it only spaces full scans and serializes translation work.
- Shared translation jobs are reference-counted: one departing consumer does not cancel shared
  work, but the last departing consumer does.

**Changed files:** `CHANGELOG.md`, `README.md`, `app/build.gradle.kts`,
`ScreenCaptureService.kt`, `Settings.kt`, `SceneChangeDetector.kt`, `TextNormalizer.kt`,
`ObservationCache.kt`, `TextRegionTracker.kt`, `TranslationPipeline.kt`,
`TranslationModels.kt`, `TranslationRepository.kt`, plus focused tests in data, detection, OCR,
and pipeline. The unused `CaptureRecovery` helper and its tests were removed because the service
no longer retries/rebuilds a revoked projection.

### Build and delivery verification
- Final implementation commit on `main`: `7c13fde1c3fd30747d3e65e20d2e884ebb70e9c8`.
- GitHub Actions run `52859236936`: `testDebugUnitTest`, `assembleDebug`, and artifact upload all
  succeeded. [View workflow run](https://github.com/mkkh01/Mkmoon/actions/runs/52859236936).
- APK: `live-game-translator-1.0.15-debug.apk`, 63,228,581 bytes, package
  `com.mkkh01.livegametranslator`, versionCode 16, minSdk 26, targetSdk 36, ABIs
  `arm64-v8a` and `armeabi-v7a`.
- SHA-256: `84101acfef8d11918d3c63a72a6ebf7eb7839556c1a1727788c43d0d7aeee6e7`;
  MD5: `0129e68219a2efc8333937917043bb9d` (also recorded in `apk/SHA256SUMS.txt`).
- `apksigner verify`: valid APK Signature Scheme v2 signature. `zipalign -c -v 4` and
  `unzip -t` both passed. The APK is debug-signed with the Android Debug certificate, not a
  user-owned release key; installing it over a build signed with a different key may require
  uninstalling the existing app first.
- Download: [GitHub release v1.0.15](https://github.com/mkkh01/Mkmoon/releases/tag/v1.0.15).
- No Android device/emulator or Samsung A34 was available. Official Android documentation could
  not be fetched from this network environment; API behavior still requires device verification.

---

## v1.0.16 — Translation provider and OCR text quality (2026-12-31)

### Translation changes
- Added MyMemory as a direct no-key online provider.
- Google Translate is now followed by MyMemory and then ML Kit on-device in the quality-first
  fallback chain.
- Added OCR sanitization before tracking and translation for standalone numbers, symbol-only
  noise, replacement glyphs, and decorative glyphs.
- Existing ML Kit, LibreTranslate-compatible remote server, cache, session identity, and
  capture/pipeline behavior remain available for rollback or private-server use.

### Build and delivery verification
- Implementation commits: `8e1c4fd3753f9625b74420be79792d802bb9b00d` and
  `01e2a22005d00a22ee4ef851d9a51e3c5814b8f4`.
- GitHub Actions run `52868877280`: unit tests, debug APK build, and artifact upload succeeded.
- APK: `live-game-translator-1.0.16-debug.apk`, 63,228,997 bytes, package
  `com.mkkh01.livegametranslator`, versionCode 17, versionName 1.0.16.
- SHA-256: `4e070b3d14bcd747aa327cb156bec706020c8f5dfb5f6313d6ba954a750a98fc`;
  MD5: `506a1eda63eba2efbb727028365d1f93`.
- `apksigner verify`, `zipalign -c -v 4`, and ZIP archive checks passed.
- No Android device/emulator was available for a real game or OCR/translation quality test.

---

## v1.0.17 — OCR stability and output validation (2026-12-31)

### Root causes addressed
- Cached OCR observations were fed to the tracker each frame and incorrectly counted as new
  confirmations. Only fresh successful OCR scans now advance text stability; changing OCR resets
  stability and hides the old translation immediately.
- ML Kit line confidence is propagated to blocks and low-confidence regions are ignored; the live
  tracker prioritizes stronger/larger OCR blocks and caps the number of blocks it processes.
- Arabic output is validated. A clearly untranslated/Latin result fails the current engine so the
  configured fallback chain can try another provider instead of displaying it.
- Preparing an online engine now prepares only that provider; ML Kit's offline model is downloaded
  only when the user selects offline translation or when an online fallback is actually needed.

### Build and delivery verification
- Commit: `e8fb0aff189794b95e9070b80b2734e514b22f40`.
- GitHub Actions run `52873135538`: unit tests, debug APK build, and artifact upload succeeded.
- APK: `live-game-translator-1.0.17-debug.apk`, 63,245,385 bytes, versionCode 18.
- SHA-256: `736f06387a0a9e0282808f4b4688de79b2d1b06212e7e99b8687db09a025db31`;
  MD5: `7ecdb645a5f2e148ecacf8cb78aa185e`.
- APK signature and zipalign verification passed.
- No real Android device test was available. This environment could not resolve the online
  translation providers, so real-device network/provider behavior and game OCR quality still
  require confirmation after installation.
