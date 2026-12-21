# CinemaVoicePro — تطبيق كاميرا ومايك استوديو احترافي لأندرويد

مشروع أندرويد متكامل بلغة `Kotlin` جاهز للرفع المباشر على `GitHub` وبناء ملف الـ `APK` تلقائياً عبر `GitHub Actions` بدون الحاجة إلى `Android Studio`.

## أبرز المميزات

### 1. تصوير سينمائي وتحسين البشرة (`OpenGL ES 2.0`)
- **تحسين البشرة (`Skin Beautification`)**: فلتر `Bilateral` ذكي ينعّم البشرة ويوحّد لونها مع الحفاظ على حدة العينين والتفاصيل والشعر، مع شريط تحكم فوري من `0%` إلى `100%`.
- **7 فلاتر سينمائية نظيفة (`GLSL Shaders`)**:
  1. `أصلي` (`Original`) — ألوان طبيعية نظيفة.
  2. `تيل وأورنج` (`Teal & Orange`) — تدرج سينمائي هوليوودي.
  3. `كوداك 2383` (`Kodak Warm`) — دفء الأفلام الكلاسيكية.
  4. `مات فيلم` (`Matte Film`) — تباين هادئ وظلال مرفوعة ناعمة.
  5. `الساعة الذهبية` (`Golden Hour`) — إضاءة دافئة ومشرقة.
  6. `نوار أبيض وأسود` (`Noir B&W`) — تباين درامي كلاسيكي.
  7. `واضح وحاد` (`Crisp Punch`) — ألوان مشبعة ووضوح عالٍ للمحتوى.

### 2. وضع مايك برو / بودكاست (`Pro Mic & Auphonic-Style DSP`)
- **عزل الضوضاء**: يعمل بنظام `Adaptive Noise Gate + Expander` مع دعم `NoiseSuppressor` و `AcousticEchoCanceler` من الهاردوير لعزل صوت المروحة والتكييف والشارع والهواء.
- **معالجة صوت شبيهة بـ `Auphonic` في الوقت الفعلي (`48kHz`)**:
  - فلتر `High-Pass (80 Hz)` لقطع الترددات المنخفضة المزعجة.
  - معادل صوتي (`Voice EQ`) لإبراز الوضوح وإزالة الكتمان.
  - مزيل صفير السين (`De-Esser`) عند `6.2 kHz`.
  - ضاغط إذاعي (`Broadcast Compressor`) لتثبيت قوة الصوت.
  - موازن تلقائي (`Auto-Leveler`) يستهدف `-16 LUFS` مع `True-Peak Limiter` عند `-1.0 dBTP`.

### 3. وضع الإنشاد والقرآن (`Studio Freeverb Engine`)
- معالجة مستقلة تماماً عن وضع البودكاست باستخدام محرك **ريفيرب خوارزمي استوديو (`Freeverb`)** بـ `8 Comb Filters` و `4 Allpass Diffusers` مع `Pre-Delay` وتخميد (`Damping`) عالٍ لمنع أي صدى معدني مزعج.
- **4 إعدادات جاهزة (`Presets`)**:
  - **الحرم / مسجد** (`Grand Mosque`): عمق ورحابة طبيعية.
  - **استوديو دافئ** (`Warm Studio`): ريفيرب استوديو نقي ومضبوط.
  - **قاعة نقية** (`Clean Hall`): صدى متوازن للتلاوة والإنشاد.
  - **تلاوة صافية** (`Clear Recitation`): لمسة هواء خفيفة جداً مع وضوح فائق.
- تحكم كامل في نسبة المزج (`Mix`) وحجم الغرفة (`Decay / Room Size`) + دفء صوتي (`Warm Vocal EQ`).

### 4. تسجيل فيديو وصوت فقط
- **تسجيل فيديو** (`MP4 / H.264 + AAC 48kHz 192kbps`) يتم حفظه في `Movies/CinemaVoicePro/`.
- **تسجيل صوت استوديو فقط** (`M4A / AAC 48kHz 192kbps`) للبودكاست أو التلاوة، يتم حفظه في `Music/CinemaVoicePro/`.
- **مراقبة الصوت الحية (`Monitor`)** عبر سماعات الرأس + مؤشر مستوى صوت فوري (`VU Meter`).

## طريقة البناء على GitHub والحصول على ملف APK

1. أنشئ مستودعاً جديداً (`Repository`) على حسابك في `GitHub`.
2. ارفع جميع ملفات هذا المشروع إلى المستودع (تأكد من رفع مجلد `.github/workflows/build.yml`).
3. ادخل على تبويب **Actions** في المستودع.
4. سيبدأ بناء ملف الـ `APK` تلقائياً (أو اضغط `Run workflow` يدوياً).
5. بعد انتهاء البناء (حوالي دقيقتين إلى 4 دقائق)، حمّل `CinemaVoicePro-APK` من قسم **Artifacts** وثبّته على هاتفك.

## هيكلة المشروع

```text
CinemaVoicePro/
├── .github/workflows/build.yml
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── res/values/
        │   ├── strings.xml
        │   └── themes.xml
        └── java/com/cinemavoice/pro/
            ├── MainActivity.kt
            ├── audio/
            │   ├── AudioMode.kt
            │   ├── AudioEffectsDsp.kt
            │   └── ProAudioEngine.kt
            ├── camera/
            │   └── Camera2Controller.kt
            ├── gl/
            │   ├── GlFilters.kt
            │   └── CameraGlPipeline.kt
            └── media/
                └── VideoAudioRecorder.kt
```
