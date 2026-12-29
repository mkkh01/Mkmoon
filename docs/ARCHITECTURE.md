# المعمارية — Live Game Translator

## 1. نظرة عامة

```
┌──────────────────────────── Presentation (Compose) ────────────────────────────┐
│ HomeScreen · SettingsScreen · DiagnosticsScreen · FloatingControlView          │
│ HomeViewModel · SettingsViewModel · DiagnosticsViewModel                       │
└───────────────▲───────────────────────────▲────────────────────────────────────┘
                │ StateFlow                 │ DataStore
┌───────────────┴───────────────────────────┴────────────────────────────────────┐
│ AppContainer (DI يدوي): الإعدادات، التشخيص، محرّك الترجمة، OCR، الـ Overlay      │
└───────────────▲────────────────────────────────────────────────────────────────┘
                │
┌───────────────┴───────────────── Capture Layer ────────────────────────────────┐
│ ScreenCaptureController → ScreenCaptureService (FGS: mediaProjection)           │
│ MediaProjection → VirtualDisplay(نصف الدقة) → ImageReader(RGBA_8888)            │
└───────────────▲────────────────────────────────────────────────────────────────┘
                │ FrameSnapshot (throttled, conflated channel)
┌───────────────┴────────────────── Pipeline ────────────────────────────────────┐
│ FramePreprocessor → ChangeDetector → RegionMerger → OcrEngine(ML Kit)           │
│ → TextNormalizer → TextRegionTracker(revision ids) → TranslationRepository      │
│ → OverlayPositionMapper → TranslationOverlayManager                             │
└────────────────────────────────────────────────────────────────────────────────┘
```

## 2. الطبقات والمسؤوليات

### Presentation
- Compose + Material 3، RTL مفروض عبر `LocalLayoutDirection = Rtl`.
- لا منطق معالجة في الـ UI: الشاشات تقرأ `StateFlow` وتستدعي أفعالًا على `AppContainer`.

### Capture
- `ScreenCaptureService`: خدمة أمامية بنوع `mediaProjection`.
- ترتيب Android 14: `startForeground(type=mediaProjection)` **قبل** `getMediaProjection()`.
- `VirtualDisplay` بدقة `screenScale` (افتراضي نصف الدقة) لتقليل الذاكرة وعمليات الـ OCR.
- `ImageReader` بـ `maxImages = 3`، ويُستخدم `acquireLatestImage()` دائمًا (تُسقط الإطارات القديمة).
- خنق الإطارات عبر `analysisIntervalMs = 1000 / analysisFps` (2–5 fps افتراضيًا).
- إعادة إنشاء `VirtualDisplay` عند التدوير/تغيّر الدقة، وتحرير كل الموارد عند الإيقاف.
- `MediaProjection.Callback.onStop` → إيقاف نظيف وإبلاغ UI برسالة النظام.

### Detection
- `FramePreprocessor`: ARGB → Grayscale مصغّر (عامل 2 أو 3) — O(n) وخفيف.
- `ChangeDetector`: قناع تغيّر على مستوى البلاطات (tile 8px) → تمديد مورفولوجي لدمج
  المتقارب → Connected Components → تصفية حسب المساحة → صناديق بإحداثيات الإطار الكامل.
- أول إطار (أو بعد تدوير/استئناف) يعالج الشاشة كاملة مرة واحدة لالتقاط الحوار الظاهر.

### OCR
- `OcrEngine` واجهة مستقلة، والتنفيذ الحالي `MlKitOcrEngine` (نموذج لاتيني مضمّن).
- يقتطع **المناطق المتغيرة فقط** من الإطار ويعيد صناديق بإحداثيات الإطار الكامل.
- يمكن استبداله بـ Tesseract/PaddleOCR دون لمس بقية النظام.

### Text tracking (أهم جزء)
`TextRegionTracker` مضبوط على:
- مطابقة صناديق OCR بالمناطق المتتبَّعة عبر **IoU** ≥ 0.2.
- `revision` يزيد فقط عند تغيّر نصي حقيقي (`TextNormalizer.isPracticallySame` يتحمّل ضوضاء OCR).
- `observations ≥ 2` قبل إرسال الترجمة (يمنع الترجمة من وميض إطار واحد).
- فترة سماح 700ms قبل حذف ترجمة اختفى نصها (منع الوميض).
- `applyTranslation(trackId, revision)` يرفض أي نتيجة لا تطابق الـ revision الحالي → لا ترجمة قديمة.

### Translation
- `TranslationEngine` واجهة: `prepare()` + `translate()`.
- `MlKitTranslationEngine`: ترجمة عصبية على الجهاز، مجانية، دون إنترنت بعد تنزيل النموذج.
- `RemoteTranslationEngine`: LibreTranslate-compatible (خادم المستخدم) — النصوص فقط، لا صور.
- `TranslationRepository`: كاش LRU + TTL (6 ساعات) + دمج الطلبات المتطابقة المتزامنة في طلب واحد.
- مفتاح الكاش: `sha256(engineId | source | target | normalizedText)`.

### Overlay
- نافذتان: `TranslationCanvasView` (TRANSLUCENT، NOT_TOUCHABLE → اللعب يمرّ عبرها)،
  و`FloatingControlView` (قابلة للسحب واللمس).
- `OverlayPositionMapper` (Kotlin خالص، مختبَر) يحوّل إحداثيات الالتقاط إلى الشاشة،
  ويطبّق أنماط الموضع (فوق النص / أعلى / أسفل)، ويحترم الحواف والـ insets.
- `StaticLayout` + `TextDirectionHeuristics.FIRSTSTRONG_RTL` لتشكيل عربي صحيح،
  مع تصغير تلقائي لحجم الخط عند عدم الاتساع، وتحديث في المكان (بلا حذف/إضافة → بلا وميض).

## 3. تدفّق البيانات وحالات الفشل

| الحالة | السلوك |
|---|---|
| رفض إذن الالتقاط | خدمة لا تبدأ، رسالة في الواجهة، لا انهيار |
| إيقاف MediaProjection من النظام | `onStop` → إيقاف الجلسة وتحرير الموارد |
| رفض إذن Overlay | زر البدء معطّل + رابط إعدادات النظام |
| فشل OCR | يُسجّل في التشخيص، ويستمر الإطار التالي |
| فشل الترجمة/الإنترنت | Retry بعد 2.5s بحد 3 محاولات، ولا تُعرض ترجمة وهمية |
| نص جديد قبل انتهاء ترجمة قديم | النتيجة القديمة تُهمل (revision mismatch) |
| تدوير الشاشة | إعادة إنشاء VirtualDisplay وتصفير المتتبّع |
| شاشة محمية FLAG_SECURE | إطارات سوداء → لا كشف نص (قيد نظام، موثّق) |

## 4. الخيوط والذاكرة

- المعالجة على `Dispatchers.Default`، والترجمة على `Dispatchers.IO` (بحد تزامن 2).
- `Channel(capacity = 1, DROP_OLDEST)` يمنع تراكم الإطارات.
- Bitmaps تُعاد تدويرها فورًا بعد المعالجة، ولم يُحفظ أي إطار على القرص.
- نصف دقة الالتقاط يقلّل مساحة الإطار من ~10MB إلى ~2.5MB على شاشة 1080p.
