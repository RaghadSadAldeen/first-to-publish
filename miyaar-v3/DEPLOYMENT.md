# نشر مِعيار — الإصدار الرابع

تعليمات التحديث الكاملة وإنشاء حساب المطور موضحة في [UPDATE-ROLES-AR.txt](UPDATE-ROLES-AR.txt).

- الخدمة الحالية على Render، وقاعدة البيانات على Neon.
- حافظ على مجلد GitHub الحالي miyaar-v3 واضبط Root Directory عليه.
- Build Command: bash build.sh
- Start Command: python -m gunicorn hospital_eval.wsgi:application --bind 0.0.0.0:$PORT
- DJANGO_SETTINGS_MODULE: hospital_eval.settings_production
- DATABASE_URL: رابط PostgreSQL الخاص بقاعدة Neon مع sslmode=require، يحفظ في البيئة فقط.
- SECRET_KEY: قيمة عشوائية سرية بطول 50 حرفاً على الأقل، تحفَظ في البيئة فقط.
- يمكن إنشاء أول حساب مطور بمتغيرات البيئة المؤقتة الثلاثة المبينة في ملف التعليمات. لا حاجة إلى Shell مدفوعة.
- لا تشغل seed في أمر البناء؛ هو للتجربة المحلية ويعيد إنشاء الحسابين التجريبيين.
- لا ترفع db.sqlite3 أو ملفات .env إلى GitHub.
- حذف التجربة ليس تلقائياً مع النشر؛ ينفذه المطور بعد معاينة الأعداد وكتابة التأكيد.
- تم الحفاظ على اسم المجلد miyaar-v3 داخل حزمة الإصدار الرابع لتجنب تغيير إعدادات الخدمة الحالية.
