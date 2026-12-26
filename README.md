# SocialCam Pro 🎥🎙️

تطبيق تصوير أندرويد (Kotlin + Jetpack Compose + Camera2 + MediaCodec + Custom Audio DSP) مصمم لإنتاج فيديوهات بجودة ثابتة ومتوافقة مع خوارزميات ضغط السوشيال ميديا (Reels / TikTok / Facebook / YouTube) مع عزل ضوضاء قوي للشارع والبيت وتحسين صوت بأسلوب Auphonic.

## المميزات الأساسية
1. **ترميز فيديو صديق للسوشيال ميديا (مشابه لمعايير iOS)**
   - **H.264 (AVC)** هاردوير بـ High Profile
   - مساحة ألوان قياسية **`Rec. 709` (`BT.709`, SDR, Limited Range)** لمنع بهتان الألوان بعد الرفع
   - تثبيت معدل الفريمات **CFR** (`30fps` أو `60fps`)
   - بت ريت عالي ومتوازن (`18` / `20` / `24` / `28 Mbps`)
   - تقليل الحدة المبالغ فيها (`EDGE_MODE_FAST`) وتفعيل التثبيت البصري والإلكتروني (OIS/EIS)
2. **عزل صوت مزدوج للشارع والبيت (48kHz / AAC 192kbps)**
   - تفعيل **Hardware NoiseSuppressor** + **AcousticEchoCanceler**
   - فلتر `50Hz / 60Hz` مزدوج لإزالة طنين المراوح والتكييف والكهرباء
   - فلتر **High-Pass** (`85Hz` للبيت / `115Hz` للشارع) لإزالة دوي الهواء وحركة السيارات
   - بوابة/مخمد ضوضاء تكيّفي (Adaptive Soft-Knee Expander) مع مؤشر `NR dB` مباشر
3. **تحسين صوت بأسلوب Auphonic**
   - EQ لتنقية الصوت (`300Hz` cut, `3.2kHz` presence, `9.5kHz` air)
   - **De-Esser** ديناميكي لتنعيم حروف الصفير
   - **Speech Compressor** لموازنة الصوت العالي والمنخفض
   - موازن مستوى صوت أوتوماتيكي يستهدف **`-16 LUFS`** مع **True-Peak Limiter (`-1.0 dBTP`)**

## طريقة البناء وتحميل الـ APK من GitHub
1. اعمل Repository جديد على GitHub.
2. فك ضغط الملف وارفع جميع الملفات (بما فيها مجلد `.github/workflows/build.yml`).
3. ادخل على تبويب **Actions** في GitHub.
4. سيبدأ الـ Workflow باسم **Build SocialCam Pro APK** تلقائيًا (أو اضغط **Run workflow**).
5. بعد انتهاء البناء، حمّل ملف `SocialCam-Pro-debug-apk` من قسم **Artifacts**، فك الضغط وثبّت الـ APK على موبايلك.
