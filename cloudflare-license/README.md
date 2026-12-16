# نظام تراخيص المهندس فون – Cloudflare

## المكونات
- Cloudflare Worker: واجهة API والتحقق من التراخيص.
- Cloudflare D1: بيانات التجربة والتراخيص.
- صفحة الإدارة: `/admin` داخل Worker.

## إعداد Cloudflare
1. أنشئ D1 database باسم `almohands-licenses`.
2. انسخ Database ID إلى `wrangler.toml`.
3. نفّذ `wrangler d1 execute almohands-licenses --remote --file=./schema.sql`.
4. عيّن سر الإدارة: `wrangler secret put ADMIN_API_KEY` واستخدم كلمة طويلة عشوائية لا تشاركها.
5. انشر Worker من هذا المجلد باستخدام Wrangler.

## API
- `POST /api/v1/license/check` جسم الطلب: `{"deviceId":"<random-install-id>"}`. أول تحقق يبدأ تجربة 72 ساعة من الخادم.
- `POST /api/v1/license/activate` جسم الطلب: `{"deviceId":"...","code":"XXXX-..."}`.
- `GET /api/admin/licenses` (Bearer ADMIN_API_KEY).
- `POST /api/admin/licenses` جسم الطلب: `{"durationDays":30,"note":"..." }`.
- `POST /api/admin/licenses/:id/revoke`.

## ملاحظات أمنية مهمة
- لا تضع ADMIN_API_KEY داخل تطبيق Android أو المستودع.
- رمز التفعيل لا يُخزّن كنص صريح؛ يخزن تجزئة SHA-256 ويُعرض للمسؤول مرة واحدة عند إنشائه.
- مدة التجربة تُحسب من توقيت الخادم، وليس ساعة الهاتف.
- معرّف الجهاز يجب أن يكون UUID عشوائياً يُنشأ مرة واحدة ويُحفظ محلياً. هذا ربط عملي أولي وليس حماية مطلقة ضد إعادة تثبيت التطبيق أو العبث بجهاز معدل.
- يجب ربط Android بهذا الـ API وإضافة شاشة الترخيص قبل اعتماد النسخة النهائية.
- لا يوجد بعد نشر فعلي أو ربط بحساب Cloudflare؛ ذلك يتطلب دخول صاحب الحساب وتنفيذ خطوات الإنشاء والنشر.
- قبل النشر العام، أضف حماية إضافية لمحاولات تخمين الرموز ومراجعة سياسة الخصوصية ومتطلبات Google Play.
