const json = (data, status = 200) => new Response(JSON.stringify(data), {
  status,
  headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" }
});
const fail = (message, status = 400) => json({ ok: false, message }, status);
const nowIso = () => new Date().toISOString();
const DAY_MS = 86400000;
const TRIAL_MS = 0;
const validDevice = (value) => typeof value === "string" && /^[0-9a-f-]{36}$/i.test(value);

async function sha256(value) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return [...new Uint8Array(digest)].map((byte) => byte.toString(16).padStart(2, "0")).join("");
}
async function isAdmin(request, env) {
  // Every administrative API call must belong to an authenticated owner or staff session.
  // Individual endpoints enforce their own granular permission after this check.
  return Boolean(await adminActor(request, env));
}
function makeCode() {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  const raw = [...bytes].map((byte) => byte.toString(16).padStart(2, "0")).join("").toUpperCase();
  return raw.match(/.{1,4}/g).join("-");
}
async function readActiveLicense(db, deviceId, now) {
  return db.prepare(`SELECT id, duration_days, activated_at, expires_at, revoked_at
    FROM licenses
    WHERE device_id = ? AND revoked_at IS NULL AND expires_at > ?
    ORDER BY expires_at DESC LIMIT 1`).bind(deviceId, now).first();
}
async function readInstallation(db, deviceId) {
  return db.prepare("SELECT device_id, trial_started_at FROM installations WHERE device_id = ?")
    .bind(deviceId).first();
}
function trialResponse(trialStartedAt, now) {
  if (TRIAL_MS <= 0) return json({ ok: true, status: "expired", expiresAt: now, remainingMs: 0 });
  if (!trialStartedAt) return json({ ok: true, status: "not_started", remainingMs: TRIAL_MS });
  const end = Date.parse(trialStartedAt) + TRIAL_MS;
  const remainingMs = end - Date.parse(now);
  if (remainingMs > 0) return json({
    ok: true, status: "trial", startedAt: trialStartedAt,
    expiresAt: new Date(end).toISOString(), remainingMs
  });
  return json({ ok: true, status: "expired", expiresAt: new Date(end).toISOString(), remainingMs: 0 });
}

// Read-only: checking status must never create an installation or start a trial.
async function checkLicense(request, env) {
  const body = await request.json().catch(() => null);
  if (!body || !validDevice(body.deviceId)) return fail("معرّف الجهاز غير صالح");
  const now = nowIso();
  const paid = await readActiveLicense(env.DB, body.deviceId, now);
  if (paid) return json({
    ok: true, status: "licensed", expiresAt: paid.expires_at,
    remainingMs: Math.max(0, Date.parse(paid.expires_at) - Date.parse(now))
  });
  const installation = await readInstallation(env.DB, body.deviceId);
  return trialResponse(installation?.trial_started_at || null, now);
}

// This endpoint is called only after the user explicitly turns forwarding on.
async function startTrial(request, env) {
  const body = await request.json().catch(() => null);
  if (!body || !validDevice(body.deviceId)) return fail("معرّف الجهاز غير صالح");
  const now = nowIso();
  const paid = await readActiveLicense(env.DB, body.deviceId, now);
  if (paid) return json({
    ok: true, status: "licensed", expiresAt: paid.expires_at,
    remainingMs: Math.max(0, Date.parse(paid.expires_at) - Date.parse(now))
  });

  // The first insert starts the trial; INSERT OR IGNORE makes repeated starts idempotent.
  await env.DB.prepare(`INSERT OR IGNORE INTO installations (device_id, trial_started_at, created_at)
    VALUES (?, ?, ?)`).bind(body.deviceId, now, now).run();

  const installation = await readInstallation(env.DB, body.deviceId);
  return trialResponse(installation?.trial_started_at || null, nowIso());
}

async function consumeActivationAttempt(request, env, now) {
  const ip = request.headers.get("CF-Connecting-IP") || "unknown";
  const ipHash = await sha256(ip);
  const row = await env.DB.prepare("SELECT window_started_at, attempts, blocked_until FROM activation_attempts WHERE ip_hash = ?")
    .bind(ipHash).first();
  if (row?.blocked_until && row.blocked_until > now) return false;

  const windowMs = 15 * 60 * 1000;
  if (!row || Date.parse(row.window_started_at) + windowMs <= Date.parse(now) ||
      (row.blocked_until && row.blocked_until <= now)) {
    await env.DB.prepare(`INSERT INTO activation_attempts (ip_hash, window_started_at, attempts, blocked_until)
      VALUES (?, ?, 1, NULL)
      ON CONFLICT(ip_hash) DO UPDATE SET window_started_at = excluded.window_started_at,
        attempts = 1, blocked_until = NULL`).bind(ipHash, now).run();
    return true;
  }

  const attempts = Number(row.attempts || 0) + 1;
  const blockedUntil = attempts > 8 ? new Date(Date.parse(now) + windowMs).toISOString() : null;
  await env.DB.prepare("UPDATE activation_attempts SET attempts = ?, blocked_until = COALESCE(?, blocked_until) WHERE ip_hash = ?")
    .bind(attempts, blockedUntil, ipHash).run();
  return attempts <= 8;
}

async function activateLicense(request, env) {
  const body = await request.json().catch(() => null);
  if (!body || !validDevice(body.deviceId) || typeof body.code !== "string") return fail("البيانات غير مكتملة");
  const now = nowIso();
  if (!(await consumeActivationAttempt(request, env, now))) {
    return fail("محاولات كثيرة. انتظر 15 دقيقة ثم حاول مجدداً.", 429);
  }
  const normalized = body.code.toUpperCase().replace(/[^A-F0-9]/g, "");
  if (!/^[A-F0-9]{32}$/.test(normalized)) return fail("رمز التفعيل غير صحيح", 400);
  const codeHash = await sha256(normalized);
  const license = await env.DB.prepare(`SELECT id, duration_days, device_id, activated_at, expires_at, revoked_at
    FROM licenses WHERE code_hash = ?`).bind(codeHash).first();
  if (!license || license.revoked_at) return fail("رمز التفعيل غير صالح أو موقوف", 403);
  // A code is single-use, including on the same device.
  if (license.device_id || license.activated_at) return fail("تم استخدام رمز التفعيل من قبل", 409);

  const current = await env.DB.prepare(`SELECT MAX(expires_at) AS latest_expiry
    FROM licenses WHERE device_id = ? AND revoked_at IS NULL AND expires_at > ?`)
    .bind(body.deviceId, now).first();
  const startMs = Math.max(Date.parse(now), current?.latest_expiry ? Date.parse(current.latest_expiry) : 0);
  const activatedAt = new Date(startMs).toISOString();
  const expiresAt = new Date(startMs + Number(license.duration_days) * DAY_MS).toISOString();
  const result = await env.DB.prepare(`UPDATE licenses SET device_id = ?, activated_at = ?, expires_at = ?
    WHERE id = ? AND device_id IS NULL AND activated_at IS NULL AND revoked_at IS NULL`)
    .bind(body.deviceId, activatedAt, expiresAt, license.id).run();
  if (!result.meta?.changes) return fail("تم استخدام الرمز أو تغيّرت حالته. حدّث الصفحة وحاول مجدداً.", 409);
  return json({ ok: true, status: "licensed", activatedAt, expiresAt });
}

const adminHtml = `<!doctype html>
<html lang="ar" dir="rtl">
<head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="theme-color" content="#101827"><title>مركز إدارة المهندس فون</title>
<style>
:root{font-family:Tahoma,Arial,sans-serif;color:#edf2f7;background:#0b1220;color-scheme:dark}
*{box-sizing:border-box}body{margin:0;min-height:100vh;background:radial-gradient(circle at 85% 0,#1c3150 0,transparent 32%),#0b1220}
button,input{font:inherit}button{cursor:pointer;border:0;border-radius:10px;padding:11px 15px;background:#f59e0b;color:#171717;font-weight:700}
button:disabled{opacity:.5;cursor:not-allowed}.danger{background:#7f1d1d;color:#fff}.secondary{background:#26364b;color:#e5edf7}
.shell{display:grid;grid-template-columns:245px minmax(0,1fr);min-height:100vh}
aside{background:#101b2b;border-left:1px solid #26364b;padding:22px 16px;display:flex;flex-direction:column;gap:22px}
.brand{display:flex;align-items:center;gap:12px;padding:8px}.logo{width:48px;height:48px;border-radius:14px;object-fit:cover;background:#fff;border:1px solid #38516e;box-shadow:0 5px 18px #0005}.brand-logo{width:48px;height:48px;display:block;flex:0 0 48px;border-radius:14px;background:#fff url("data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/4gHYSUNDX1BST0ZJTEUAAQEAAAHIAAAA") center/cover no-repeat;border:1px solid #38516e;box-shadow:0 5px 18px #0005}.brand strong{letter-spacing:.1px}.brand small{display:block;margin-top:4px}
.brand strong{display:block;font-size:15px}.brand small{color:#9fb0c5}
nav{display:grid;gap:7px}nav button{background:transparent;color:#b8c7d9;text-align:right;font-weight:500}nav button.active,nav button:hover{background:#20324a;color:#fff}
.aside-note{margin-top:auto;border:1px solid #30435d;background:#17263a;border-radius:13px;padding:13px;color:#aebdd0;font-size:12px;line-height:1.8}
main{padding:28px;max-width:1400px;width:100%;margin:auto}
.top{display:flex;justify-content:space-between;align-items:center;gap:16px;margin-bottom:24px}.top h1{font-size:25px;margin:0 0 7px}.muted{color:#9eafc4;font-size:13px}
.panel{background:linear-gradient(145deg,#14243a,#101c2d);border:1px solid #2b4562;border-radius:18px;padding:20px;margin-bottom:18px;box-shadow:0 12px 30px #02081730}
.login{max-width:560px;margin:8vh auto}.login h1{font-size:24px}.field{display:grid;gap:7px;margin:12px 0}.field input{width:100%;padding:12px;border-radius:10px;border:1px solid #405570;background:#0b1524;color:#fff}
.row{display:flex;align-items:center;gap:9px;flex-wrap:wrap}.stats{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:13px;margin:18px 0}
.stat{background:linear-gradient(145deg,#1a304a,#14243a);border:1px solid #34516f;border-radius:16px;padding:18px;position:relative;overflow:hidden}.stat:after{content:"";position:absolute;inset:auto -22px -34px auto;width:90px;height:90px;border-radius:50%;background:#22b8cf12}.stat small{color:#a7b7ca}.stat b{display:block;font-size:28px;margin-top:9px}
.grid{display:grid;grid-template-columns:1.1fr .9fr;gap:16px}.section-title{display:flex;justify-content:space-between;align-items:center;gap:10px;margin-bottom:14px}.section-title h2{font-size:17px;margin:0}
.table-wrap{overflow:auto}table{width:100%;border-collapse:collapse;min-width:620px}th,td{text-align:right;padding:12px 10px;border-bottom:1px solid #293c55;font-size:13px;white-space:nowrap}th{color:#9fb0c5;font-weight:600}
.pill{display:inline-block;padding:6px 10px;border-radius:30px;background:#243e59;color:#d9e7f7;font-size:11px;font-weight:700}.pill.good{background:#123b32;color:#8ce0be}.pill.bad{background:#4b2428;color:#ffb4b4}
.empty{padding:25px;text-align:center;color:#9eafc4}.notice{margin-top:10px;color:#fbbf24;font-size:13px;min-height:20px}
.flow-step{padding:13px 14px;margin:10px 0;border-right:3px solid #25b8d0;background:#172b42;border-radius:10px}.flow-step b{color:#e9f5ff}.flow-step p{margin:6px 0 0;line-height:1.8}.privacy-item{padding:13px 0;border-bottom:1px solid #293c55}.privacy-item:last-child{border-bottom:0}.privacy-item b{display:inline-block;margin-right:8px}.privacy-item p{margin:7px 0 0;line-height:1.8}.hidden{display:none!important}.code{font-size:18px;direction:ltr;text-align:left;overflow-wrap:anywhere;color:#fbbf24;background:#0b1524;border-radius:10px;padding:14px}
@media(max-width:900px){.shell{grid-template-columns:1fr}aside{border-left:0;border-bottom:1px solid #26364b;padding:12px 14px;gap:10px}.brand{padding:4px}nav{display:flex;overflow:auto}nav button{white-space:nowrap}.aside-note{display:none}main{padding:18px}.stats{grid-template-columns:repeat(2,minmax(0,1fr))}.grid{grid-template-columns:1fr}}
@media(max-width:480px){main{padding:13px}.top{align-items:flex-start}.top h1{font-size:21px}.stats{gap:8px}.stat{padding:13px}.stat b{font-size:23px}.panel{padding:14px}}
</style></head>
<body>
<div id="loginView" class="panel login">
 <div class="brand"><img class="brand-logo" src="data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/4gHYSUNDX1BST0ZJTEUAAQEAAAHIAAAA
AAQwAABtbnRyUkdCIFhZWiAH4AABAAEAAAAAAABhY3NwAAAAAAAAAAAAAAAA
AAAAAAAAAAAAAAAAAAAAAQAA9tYAAQAAAADTLQAAAAAAAAAAAAAAAAAAAAAA
AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAlkZXNjAAAA8AAA
ACRyWFlaAAABFAAAABRnWFlaAAABKAAAABRiWFlaAAABPAAAABR3dHB0AAAB
UAAAABRyVFJDAAABZAAAAChnVFJDAAABZAAAAChiVFJDAAABZAAAAChjcHJ0
AAABjAAAADxtbHVjAAAAAAAAAAEAAAAMZW5VUwAAAAgAAAAcAHMAUgBHAEJY
WVogAAAAAAAAb6IAADj1AAADkFhZWiAAAAAAAABimQAAt4UAABjaWFlaIAAA
AAAAACSgAAAPhAAAts9YWVogAAAAAAAA9tYAAQAAAADTLXBhcmEAAAAAAAQA
AAACZmYAAPKnAAANWQAAE9AAAApbAAAAAAAAAABtbHVjAAAAAAAAAAEAAAAM
ZW5VUwAAACAAAAAcAEcAbwBvAGcAbABlACAASQBuAGMALgAgADIAMAAxADb/
2wBDAAMCAgICAgMCAgIDAwMDBAYEBAQEBAgGBgUGCQgKCgkICQkKDA8MCgsO
CwkJDRENDg8QEBEQCgwSExIQEw8QEBD/2wBDAQMDAwQDBAgEBAgQCwkLEBAQ
EBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQ
EBD/wAARCAD3ANcDASIAAhEBAxEB/8QAHgAAAQQDAQEBAAAAAAAAAAAACAAG
BwkBAgUDBAr/xABkEAABAwMCBAIEBQsKEAsJAAABAgMEBQYRAAcIEiExE0EJ
IlFhFDJCcYEVFiNSYpGhsrTR0hgzcoKSk5SVsdMZJDc4Q1RWZWZ1doOForPB
FyUoNDZFRnN0hPBEU1Vjo7XE1OH/xAAcAQABBAMBAAAAAAAAAAAAAAAFAwQG
BwABAgj/xABAEQABAwIEAwYCCAQGAQUAAAABAgMRAAQFEiExBkFRBxMiMmFx
gZEUFSNCYqGx0TNSwfAWJENy0uGyNGOz4vH/2gAMAwEAAhEDEQA/ALOcga83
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
H3nGqweLmVQ9r+Juo3LRG0x5a3YF1xi2OXDh9V9PTycWw8Ve3xlaN+tXgqDA
IS/6qAeUZ8vLVV/GduEu8uIGXDjK51wabDpZA65cPO5j/wCvj59KstC3Oc7H
T8q4ecLgyjcVdxZFciVmhU+op5VF6MheffgadAWypOemoc2omtxbcgwEr6xo
7TZ6+YQB/u1ILdTyMBWhVxbw4Yp6254da6dSlQKfDfqU+WxGixm1PPvvLCG2
kJGVKUo9AAOpJ6ab1BvK0bxirnWnctKrUZtwtLep8tuQhKx15SpBIBwQce8a
Gr0i+5otXYhm22ZATIuirMRVo58KMZoF5wj2jnSyD+y0A/D9xKVrh93DauKn
KcmUaZyNVamlWEyWc/GT5BxOSUq+cdidabaVXSlCJq5115qIgvrUEpQOZRJw
APbobpd129V5tTuqzrjuaDTVTV+HctPr3w+Gla1dFOxVHHgc2R06YTjOoF4y
uOWiXLZ0DbnY6sOTnrviJXU5kcEORoznT4IAOoeWcpWPkp6defp3uDemmzoU
HaW9nW3n69GlomROfpGSpCnExSR/ZAC8V4+KVBPdJ1FeLWG1tW6VrCVqWEpn
ckggRpI8USQQQJIPWacEOutvXLiGytCGypUbAJIJn7p8OaAoKSTAKSJiYLUm
zLWu1msvxGac5LqaaDc8KN6sVclY5o05lPyUuDv0Hc/PqCvSjWyq3otmbyUX
lafZdetmorT1LrTqS+xzD2JUy79LmjMmW1aYDiU0NhZcMZS1OZUVKjjlZJJP
dI8/v50PvHvbSrz4Y7xjtsLkToPwOfDSkZIcbltcxA9vhlwfTopw3hd5g6FB
1QImQBy68huIJ/EVGhfFWM2mPOIcaQUqAyknmBEczsSUifuBI5VweFq0LZ4g
uDCkWbuJATMp1RNTa6ABxhQnyC28yTnkWgq9U+7BBBINY2++zVy7DbmVXbq5
kFa4a/Ehy0o5W5sVXVp9Hfoodxk8qgpJ6pOrOuFCrJsja+27JbcQU02IEOKS
ein1qLjp+YuLXrkekC2RY3e2bcv+jQwu5LJbXNbUhOVyKeer7R8zyfrg9mF/
balikrZMq51EDDggcqqb1nWNLStNorYE+3SOsaxrJrVZ0tY0tYTpWxX6FeGY
Y2IsL/Jynfk6NLWvDIvm2IsI/wCDlP8AydGloE75zRhHlFfBvknmsYEH+ztf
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
3pUCKWlpaWtVlf/Z" alt="شعار المهندس فون"><div><strong>المهندس فون</strong><small>مركز الإدارة والتحكم</small></div></div>
 <h1>تسجيل دخول المسؤول</h1><p class="muted">أدخل اسم المستخدم وكلمة المرور المخصصة لحسابك.</p>
 <div class="field"><label for="username">اسم المستخدم</label><input id="username" autocomplete="username" placeholder="اسم المستخدم"></div><div class="field"><label for="key">كلمة المرور</label><input id="key" type="password" autocomplete="current-password" placeholder="كلمة المرور"></div>
 <button id="loginBtn">دخول إلى لوحة الإدارة</button><div id="loginNotice" class="notice" role="status"></div>
</div>
<div id="appView" class="shell hidden">
 <aside>
  <div class="brand"><img class="brand-logo" src="data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/4gHYSUNDX1BST0ZJTEUAAQEAAAHIAAAA
AAQwAABtbnRyUkdCIFhZWiAH4AABAAEAAAAAAABhY3NwAAAAAAAAAAAAAAAA
AAAAAAAAAAAAAAAAAAAAAQAA9tYAAQAAAADTLQAAAAAAAAAAAAAAAAAAAAAA
AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAlkZXNjAAAA8AAA
ACRyWFlaAAABFAAAABRnWFlaAAABKAAAABRiWFlaAAABPAAAABR3dHB0AAAB
UAAAABRyVFJDAAABZAAAAChnVFJDAAABZAAAAChiVFJDAAABZAAAAChjcHJ0
AAABjAAAADxtbHVjAAAAAAAAAAEAAAAMZW5VUwAAAAgAAAAcAHMAUgBHAEJY
WVogAAAAAAAAb6IAADj1AAADkFhZWiAAAAAAAABimQAAt4UAABjaWFlaIAAA
AAAAACSgAAAPhAAAts9YWVogAAAAAAAA9tYAAQAAAADTLXBhcmEAAAAAAAQA
AAACZmYAAPKnAAANWQAAE9AAAApbAAAAAAAAAABtbHVjAAAAAAAAAAEAAAAM
ZW5VUwAAACAAAAAcAEcAbwBvAGcAbABlACAASQBuAGMALgAgADIAMAAxADb/
2wBDAAMCAgICAgMCAgIDAwMDBAYEBAQEBAgGBgUGCQgKCgkICQkKDA8MCgsO
CwkJDRENDg8QEBEQCgwSExIQEw8QEBD/2wBDAQMDAwQDBAgEBAgQCwkLEBAQ
EBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQ
EBD/wAARCAD3ANcDASIAAhEBAxEB/8QAHgAAAQQDAQEBAAAAAAAAAAAACAAG
BwkBAgUDBAr/xABkEAABAwMCBAIEBQsKEAsJAAABAgMEBQYRAAcIEiExE0EJ
IlFhFDJCcYEVFiNSYpGhsrTR0hgzcoKSk5SVsdMZJDc4Q1RWZWZ1doOForPB
FyUoNDZFRnN0hPBEU1Vjo7XE1OH/xAAcAQABBAMBAAAAAAAAAAAAAAAFAwQG
BwABAgj/xABAEQABAwIEAwYCCAQGAQUAAAABAgMRAAQFEiExBkFRBxMiMmFx
gZEUFSNCYqGx0TNSwfAWJENy0uGyNGOz4vH/2gAMAwEAAhEDEQA/ALOcga83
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
H3nGqweLmVQ9r+Juo3LRG0x5a3YF1xi2OXDh9V9PTycWw8Ve3xlaN+tXgqDA
IS/6qAeUZ8vLVV/GduEu8uIGXDjK51wabDpZA65cPO5j/wCvj59KstC3Oc7H
T8q4ecLgyjcVdxZFciVmhU+op5VF6MheffgadAWypOemoc2omtxbcgwEr6xo
7TZ6+YQB/u1ILdTyMBWhVxbw4Yp6254da6dSlQKfDfqU+WxGixm1PPvvLCG2
kJGVKUo9AAOpJ6ab1BvK0bxirnWnctKrUZtwtLep8tuQhKx15SpBIBwQce8a
Gr0i+5otXYhm22ZATIuirMRVo58KMZoF5wj2jnSyD+y0A/D9xKVrh93DauKn
KcmUaZyNVamlWEyWc/GT5BxOSUq+cdidabaVXSlCJq5115qIgvrUEpQOZRJw
APbobpd129V5tTuqzrjuaDTVTV+HctPr3w+Gla1dFOxVHHgc2R06YTjOoF4y
uOWiXLZ0DbnY6sOTnrviJXU5kcEORoznT4IAOoeWcpWPkp6defp3uDemmzoU
HaW9nW3n69GlomROfpGSpCnExSR/ZAC8V4+KVBPdJ1FeLWG1tW6VrCVqWEpn
ckggRpI8USQQQJIPWacEOutvXLiGytCGypUbAJIJn7p8OaAoKSTAKSJiYLUm
zLWu1msvxGac5LqaaDc8KN6sVclY5o05lPyUuDv0Hc/PqCvSjWyq3otmbyUX
lafZdetmorT1LrTqS+xzD2JUy79LmjMmW1aYDiU0NhZcMZS1OZUVKjjlZJJP
dI8/v50PvHvbSrz4Y7xjtsLkToPwOfDSkZIcbltcxA9vhlwfTopw3hd5g6FB
1QImQBy68huIJ/EVGhfFWM2mPOIcaQUqAyknmBEczsSUifuBI5VweFq0LZ4g
uDCkWbuJATMp1RNTa6ABxhQnyC28yTnkWgq9U+7BBBINY2++zVy7DbmVXbq5
kFa4a/Ehy0o5W5sVXVp9Hfoodxk8qgpJ6pOrOuFCrJsja+27JbcQU02IEOKS
ein1qLjp+YuLXrkekC2RY3e2bcv+jQwu5LJbXNbUhOVyKeer7R8zyfrg9mF/
balikrZMq51EDDggcqqb1nWNLStNorYE+3SOsaxrJrVZ0tY0tYTpWxX6FeGY
Y2IsL/Jynfk6NLWvDIvm2IsI/wCDlP8AydGloE75zRhHlFfBvknmsYEH+ztf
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
3pUCKWlpaWtVlf/Z" alt="شعار المهندس فون"><div><strong>المهندس فون</strong><small>لوحة الإدارة</small></div></div>
  <nav>
   <button class="active" data-page="dashboard">▦　الرئيسية</button>
   <button data-page="devices">▣　الأجهزة</button>
   <button data-page="licenses">◇　التراخيص</button>
   <button data-page="messages">✉　الرسائل والتقارير</button>
   <button data-page="staff" id="staffNav" class="hidden">♙　إدارة الموظفين</button>
  </nav>
  <div class="aside-note">حماية وخصوصية<br>لا يتم إرسال محتوى SMS أو رموز Telegram إلى لوحة الإدارة.</div>
  <button id="logoutBtn" class="secondary">تسجيل الخروج</button>
 </aside>
 <main>
  <div class="top"><div><h1 id="pageTitle">لوحة التحكم</h1><div class="muted">نظرة عامة على تطبيق المهندس فون – تحويل الرسائل</div></div><button id="refreshBtn" class="secondary">تحديث البيانات</button></div>
  <section id="dashboardPage">
   <div class="stats">
    <div class="stat"><small>إجمالي الأجهزة المسجلة</small><b id="deviceCount">—</b></div>
    <div class="stat"><small>التراخيص المفعّلة</small><b id="activeCount">—</b></div>
    <div class="stat"><small>الأكواد الجاهزة</small><b id="readyCount">—</b></div>
    <div class="stat"><small>التراخيص الموقوفة</small><b id="revokedCount">—</b></div>
   </div>
   <div class="grid">
    <section class="panel"><div class="section-title"><h2>أحدث التراخيص</h2><button class="secondary" data-goto="licenses">عرض الكل</button></div><div id="recentLicenses" class="table-wrap"></div></section>
    <section class="panel"><div class="section-title"><h2>آخر الأجهزة</h2><button class="secondary" data-goto="devices">عرض الأجهزة</button></div><div id="recentDevices"></div></section>
   </div>
  </section>
  <section id="devicesPage" class="hidden panel"><div class="section-title"><h2>الأجهزة المسجلة</h2><span class="muted">الأجهزة التي بدأت تجربة أو ارتبط بها ترخيص</span></div><div id="devicesTable" class="table-wrap"></div></section>
  <section id="licensesPage" class="hidden">
   <section class="panel"><div class="section-title"><h2>إصدار ترخيص جديد</h2><span class="muted">يظهر الرمز مرة واحدة فقط</span></div>
    <div class="row"><label>المدة بالأيام <input id="days" type="number" min="1" max="3650" value="30" style="width:115px;padding:10px;background:#0b1524;color:white;border:1px solid #405570;border-radius:9px"></label><label>ملاحظة <input id="note" maxlength="120" placeholder="اسم العميل أو ملاحظة" style="padding:10px;background:#0b1524;color:white;border:1px solid #405570;border-radius:9px"></label><button id="createBtn">إصدار الرمز</button></div>
    <div id="newCode" class="code hidden"></div><div id="licenseNotice" class="notice"></div>
   </section>
   <section class="panel"><div class="section-title"><h2>سجل التراخيص</h2></div><div id="licensesTable" class="table-wrap"></div></section>
  </section>
  <section id="messagesPage" class="hidden">
   <section class="panel">
    <div class="section-title"><div><h2>مركز الرسائل والتحويل</h2><div class="muted">مؤشرات تشغيلية وخصوصية التحويل بين الهاتف وTelegram</div></div><span class="pill good">الخصوصية مفعّلة</span></div>
    <div class="stats">
     <div class="stat"><small>قنوات التحويل</small><b>SMS ↔ Telegram</b><span class="muted">تحويل ورد عكسي</span></div>
     <div class="stat"><small>توجيه الرسائل</small><b>حسب المرسل</b><span class="muted">مجموعة الخدمة المناسبة</span></div>
     <div class="stat"><small>الشرائح</small><b>SIM 1 / SIM 2</b><span class="muted">مع الحفاظ على الشريحة الأصلية</span></div>
     <div class="stat"><small>محتوى الرسائل</small><b>محلي فقط</b><span class="muted">لا يرفع إلى لوحة الإدارة</span></div>
    </div>
   </section>
   <section class="grid">
    <div class="panel"><div class="section-title"><h2>مسار الرسالة</h2></div>
     <div class="flow-step"><b>01 · استقبال SMS</b><p class="muted">يستقبل التطبيق الرسالة على الهاتف ويحدد الشريحة والمرسل.</p></div>
     <div class="flow-step"><b>02 · تطبيق قواعد التوجيه</b><p class="muted">يفحص قواعد المرسل ويختار مجموعة الخدمة، مع المجموعة العامة كمسار احتياطي.</p></div>
     <div class="flow-step"><b>03 · الإرسال إلى Telegram</b><p class="muted">يُرسل النص إلى المجموعة المحددة بواسطة البوت المرتبط بها.</p></div>
     <div class="flow-step"><b>04 · الرد العكسي</b><p class="muted">يمكن الرد من Telegram ليعود SMS إلى المرسل الأصلي عبر الشريحة المستقبلة.</p></div>
    </div>
    <div class="panel"><div class="section-title"><h2>حماية البيانات</h2></div>
     <div class="privacy-item"><span class="pill good">على الهاتف</span><b>سجل الرسائل ومحتواها</b><p class="muted">يبقى محفوظاً محلياً داخل جهاز المستخدم ولا يظهر في هذه اللوحة.</p></div>
     <div class="privacy-item"><span class="pill good">على الهاتف</span><b>رموز بوتات Telegram</b><p class="muted">تُدار داخل التطبيق ولا تُرسل إلى خادم التراخيص.</p></div>
     <div class="privacy-item"><span class="pill">لوحة الإدارة</span><b>بيانات إدارية فقط</b><p class="muted">يمكن إضافة مؤشرات مجمّعة لاحقاً دون جمع نصوص الرسائل أو أرقام المرسلين.</p></div>
    </div>
   </section>
   <section class="panel"><div class="section-title"><h2>حالة التقارير</h2><span class="pill">لا توجد بيانات شخصية مرفوعة</span></div>
    <div class="empty">لا توجد تقارير إرسال مباشرة على الخادم حالياً. افتح سجل الرسائل داخل التطبيق لمراجعة تفاصيل النجاح أو الفشل والفلاتر على الجهاز نفسه.</div>
   </section>
  </section>
  <section id="staffPage" class="hidden">
   <section class="panel">
    <div class="section-title"><h2>إضافة موظف جديد</h2><span class="muted">متاح للمالك فقط</span></div>
    <div class="row">
     <label>الاسم الظاهر <input id="staffDisplay" maxlength="80" placeholder="اسم الموظف" style="padding:10px;background:#0b1524;color:white;border:1px solid #405570;border-radius:9px"></label>
     <label>اسم المستخدم <input id="staffUsername" maxlength="32" autocomplete="off" placeholder="username" style="padding:10px;background:#0b1524;color:white;border:1px solid #405570;border-radius:9px"></label>
     <label>كلمة المرور <input id="staffPassword" type="password" minlength="14" autocomplete="new-password" placeholder="14 حرفاً على الأقل" style="padding:10px;background:#0b1524;color:white;border:1px solid #405570;border-radius:9px"></label>
    </div>
    <p class="muted">الصلاحيات التي سيحصل عليها الموظف:</p>
    <div class="row" id="staffPermissions">
     <label><input type="checkbox" value="devices.read"> عرض الأجهزة</label>
     <label><input type="checkbox" value="licenses.read"> عرض التراخيص</label>
     <label><input type="checkbox" value="licenses.write"> إصدار وإيقاف التراخيص</label>
     <label><input type="checkbox" value="staff.read"> عرض الموظفين</label>
     <label><input type="checkbox" value="staff.write"> إدارة الموظفين</label>
     <label><input type="checkbox" value="audit.read"> عرض سجل العمليات</label>
     <label><input type="checkbox" value="settings.write"> تعديل الإعدادات</label>
    </div>
    <button id="createStaffBtn">إنشاء حساب الموظف</button><div id="staffNotice" class="notice" role="status"></div>
   </section>
   <section class="panel"><div class="section-title"><h2>حسابات الموظفين</h2><button id="refreshStaffBtn" class="secondary">تحديث</button></div><div id="staffTable" class="table-wrap"></div></section>
  </section>
  <div id="globalNotice" class="notice"></div>
 </main>
</div>
<script>
const el=id=>document.getElementById(id);let licenses=[],installations=[];
let adminToken=sessionStorage.getItem("almohands_admin_session")||"",currentAdminUser=null;const auth=()=>({authorization:"Bearer "+adminToken,"content-type":"application/json"});const can=p=>currentAdminUser?.role==="owner"||(currentAdminUser?.permissions||[]).includes(p);function applyPermissions(){el("staffNav").classList.toggle("hidden",currentAdminUser?.role!=="owner");document.querySelector('nav button[data-page="devices"]').classList.toggle("hidden",!can("devices.read"));document.querySelector('nav button[data-page="licenses"]').classList.toggle("hidden",!can("licenses.read"));el("createBtn").classList.toggle("hidden",!can("licenses.write"));}
async function api(path,method="GET",body){const prefix=location.pathname.startsWith("/license-api")?"/license-api":"";const r=await fetch(prefix+path,{method,headers:auth(),body:body?JSON.stringify(body):undefined,cache:"no-store"});const d=await r.json();if(!r.ok)throw Error(d.message||"تعذر تنفيذ الطلب");return d}
function cell(row,value){const td=document.createElement("td");td.textContent=value==null||value===""?"—":String(value);row.appendChild(td);return td}
function table(headers,rows){const t=document.createElement("table"),h=document.createElement("tr");headers.forEach(v=>{const th=document.createElement("th");th.textContent=v;h.appendChild(th)});t.appendChild(h);rows.forEach(values=>{const tr=document.createElement("tr");values.forEach(v=>{if(v instanceof Node){const td=document.createElement("td");td.appendChild(v);tr.appendChild(td)}else cell(tr,v)});t.appendChild(tr)});return t}
function badge(text,kind=""){const s=document.createElement("span");s.className="pill "+kind;s.textContent=text;return s}
function licenseRows(items){return items.map(x=>{const state=x.revoked_at?badge("موقوف","bad"):x.device_id?badge(x.expires_at&&Date.parse(x.expires_at)>Date.now()? "ساري":"منتهي",x.expires_at&&Date.parse(x.expires_at)>Date.now()?"good":"bad"):badge("جاهز");let action=document.createElement("span");if(!x.revoked_at){const b=document.createElement("button");b.className="danger";b.textContent="إيقاف";b.addEventListener("click",()=>revoke(x.id));action.appendChild(b)}return [x.id,x.duration_days,x.note||"—",x.device_id?"مرتبط بجهاز":"غير مستخدم",x.expires_at||"—",state,action]})}
function render(){const active=licenses.filter(x=>x.device_id&&!x.revoked_at&&x.expires_at&&Date.parse(x.expires_at)>Date.now()).length;const ready=licenses.filter(x=>!x.device_id&&!x.revoked_at).length;const revoked=licenses.filter(x=>x.revoked_at).length;const ids=new Set(installations.map(x=>x.device_id));licenses.forEach(x=>{if(x.device_id)ids.add(x.device_id)});
el("deviceCount").textContent=ids.size;el("activeCount").textContent=active;el("readyCount").textContent=ready;el("revokedCount").textContent=revoked;
el("recentLicenses").replaceChildren(table(["الرمز #","المدة","الحالة"],licenses.slice(0,5).map(x=>[x.id,x.duration_days,x.revoked_at?badge("موقوف","bad"):x.device_id?badge("مرتبط","good"):badge("جاهز")])));
const dev=Array.from(ids).slice(0,6);el("recentDevices").replaceChildren(dev.length?table(["معرّف الجهاز","المصدر"],dev.map(id=>[id,installations.some(x=>x.device_id===id)?"تجربة مسجلة":"ترخيص"])):Object.assign(document.createElement("div"),{className:"empty",textContent:"لا توجد أجهزة بعد"}));
el("licensesTable").replaceChildren(table(["#","المدة","الملاحظة","الجهاز","الانتهاء","الحالة","إجراء"],licenseRows(licenses)));
const devRows=Array.from(ids).map(id=>{const trial=installations.find(x=>x.device_id===id);const lic=licenses.find(x=>x.device_id===id&&!x.revoked_at);return [id,trial?.trial_started_at||"—",lic?.expires_at||"—",lic?badge("ترخيص مرتبط","good"):badge("تجربة/تسجيل","")]});
el("devicesTable").replaceChildren(devRows.length?table(["معرّف الجهاز","بداية التجربة","انتهاء الترخيص","الحالة"],devRows):Object.assign(document.createElement("div"),{className:"empty",textContent:"لا توجد أجهزة مسجلة"}));
}
async function load(){el("globalNotice").textContent="جارٍ تحديث البيانات…";const [l,i]=await Promise.all([can("licenses.read")?api("/api/admin/licenses"):Promise.resolve({licenses:[]}),can("devices.read")?api("/api/admin/installations"):Promise.resolve({installations:[]})]);licenses=l.licenses||[];installations=i.installations||[];render();el("globalNotice").textContent="تم تحديث البيانات."}
async function login(){el("loginNotice").textContent="جارٍ التحقق…";try{const prefix=location.pathname.startsWith("/license-api")?"/license-api":"";const r=await fetch(prefix+"/api/admin/auth/login",{method:"POST",headers:{"content-type":"application/json"},body:JSON.stringify({username:el("username").value,password:el("key").value}),cache:"no-store"});const d=await r.json();if(!r.ok)throw Error(d.message||"تعذر تسجيل الدخول");adminToken=d.token;sessionStorage.setItem("almohands_admin_session",adminToken);const me=await api("/api/admin/auth/me");currentAdminUser=me.user;applyPermissions();await load();el("loginView").classList.add("hidden");el("appView").classList.remove("hidden")}catch(e){adminToken="";sessionStorage.removeItem("almohands_admin_session");el("loginNotice").textContent=e.message}}
async function create(){el("licenseNotice").textContent="";el("newCode").classList.add("hidden");try{const days=Number(el("days").value);if(!Number.isInteger(days)||days<1||days>3650)throw Error("المدة يجب أن تكون بين 1 و3650 يوماً");const d=await api("/api/admin/licenses","POST",{durationDays:days,note:el("note").value});el("newCode").textContent="رمز التفعيل (احفظه الآن): "+d.code;el("newCode").classList.remove("hidden");await load()}catch(e){el("licenseNotice").textContent=e.message}}
async function revoke(id){if(!confirm("هل تريد إيقاف هذا الترخيص؟"))return;try{await api("/api/admin/licenses/"+id+"/revoke","POST",{});await load()}catch(e){el("globalNotice").textContent=e.message}}
function page(name){["dashboard","devices","licenses","messages","staff"].forEach(p=>el(p+"Page").classList.toggle("hidden",p!==name));document.querySelectorAll("nav button").forEach(b=>b.classList.toggle("active",b.dataset.page===name));el("pageTitle").textContent=({dashboard:"لوحة التحكم",devices:"إدارة الأجهزة",licenses:"إدارة التراخيص",messages:"الرسائل والتقارير",staff:"إدارة الموظفين"})[name];if(name==="staff")loadStaff().catch(e=>el("staffNotice").textContent=e.message)}
async function loadStaff(){const d=await api("/api/admin/staff");const rows=(d.staff||[]).map(u=>{const action=document.createElement("button");action.className=u.is_active?"danger":"secondary";action.textContent=u.is_active?"تعطيل":"تفعيل";action.addEventListener("click",async()=>{try{await api("/api/admin/staff/"+u.id,"PATCH",{isActive:!u.is_active});await loadStaff()}catch(e){el("staffNotice").textContent=e.message}});return [u.display_name,u.username,(u.permissions||[]).join("، ")||"بدون صلاحيات",u.is_active?badge("نشط","good"):badge("معطل","bad"),action]});el("staffTable").replaceChildren(rows.length?table(["الاسم","اسم المستخدم","الصلاحيات","الحالة","إجراء"],rows):Object.assign(document.createElement("div"),{className:"empty",textContent:"لا يوجد موظفون حتى الآن"}))}
async function createStaff(){const permissions=[...el("staffPermissions").querySelectorAll("input:checked")].map(x=>x.value);const body={displayName:el("staffDisplay").value.trim(),username:el("staffUsername").value.trim(),password:el("staffPassword").value,permissions};el("staffNotice").textContent="جارٍ إنشاء الحساب…";try{await api("/api/admin/staff","POST",body);el("staffDisplay").value="";el("staffUsername").value="";el("staffPassword").value="";el("staffPermissions").querySelectorAll("input").forEach(x=>x.checked=false);el("staffNotice").textContent="تم إنشاء حساب الموظف بنجاح.";await loadStaff()}catch(e){el("staffNotice").textContent=e.message}}
el("createStaffBtn").addEventListener("click",createStaff);el("refreshStaffBtn").addEventListener("click",()=>loadStaff().catch(e=>el("staffNotice").textContent=e.message));
el("loginBtn").addEventListener("click",login);el("key").addEventListener("keydown",e=>{if(e.key==="Enter")login()});el("refreshBtn").addEventListener("click",()=>load().catch(e=>el("globalNotice").textContent=e.message));el("createBtn").addEventListener("click",create);
el("logoutBtn").addEventListener("click",async()=>{try{await api("/api/admin/auth/logout","POST",{})}catch(_){}adminToken="";currentAdminUser=null;sessionStorage.removeItem("almohands_admin_session");el("key").value="";el("appView").classList.add("hidden");el("loginView").classList.remove("hidden")});
document.querySelectorAll("nav button").forEach(b=>b.addEventListener("click",()=>page(b.dataset.page)));document.querySelectorAll("[data-goto]").forEach(b=>b.addEventListener("click",()=>page(b.dataset.goto)));
</script></body></html>`;



const ADMIN_SESSION_MS = 12 * 60 * 60 * 1000;
const ADMIN_PERMISSIONS = ["devices.read","licenses.read","licenses.write","staff.read","staff.write","audit.read","settings.write"];
const randomHex = (n=32) => [...crypto.getRandomValues(new Uint8Array(n))].map(x=>x.toString(16).padStart(2,"0")).join("");
async function passwordHash(password, salt) {
  const material = await crypto.subtle.importKey("raw", new TextEncoder().encode(password), "PBKDF2", false, ["deriveBits"]);
  const bits = await crypto.subtle.deriveBits({name:"PBKDF2",salt:new TextEncoder().encode(salt),iterations:210000,hash:"SHA-256"},material,256);
  return [...new Uint8Array(bits)].map(x=>x.toString(16).padStart(2,"0")).join("");
}
async function adminActor(request, env) {
  const token=(request.headers.get("authorization")||"").replace(/^Bearer\s+/i,"");
  if(!token) return null;
  const tokenHash=await sha256(token), now=nowIso();
  const row=await env.DB.prepare(`SELECT u.id,u.username,u.display_name,u.role,u.permissions_json,s.token_hash
    FROM admin_sessions s JOIN admin_users u ON u.id=s.user_id
    WHERE s.token_hash=? AND s.expires_at>? AND u.is_active=1`).bind(tokenHash,now).first();
  if(row) await env.DB.prepare("UPDATE admin_sessions SET last_seen_at=? WHERE token_hash=?").bind(now,tokenHash).run();
  return row||null;
}
async function audit(env, actor, action, target=null, details={}) {
  await env.DB.prepare("INSERT INTO admin_audit_logs(actor_user_id,actor_username,action,target_user_id,details_json,created_at) VALUES(?,?,?,?,?,?)")
    .bind(actor?.id||null,actor?.username||"system",action,target,JSON.stringify(details),nowIso()).run();
}
const hasPermission=(actor,p)=>{if(actor?.role==="owner")return true;try{return Array.isArray(JSON.parse(actor?.permissions_json||"[]"))&&JSON.parse(actor?.permissions_json||"[]").includes(p)}catch(_){return false}};
async function adminAuthRoutes(request, env, url) {
  const path=url.pathname, method=request.method;
  if(path==="/api/admin/auth/setup" && method==="POST") {
    if(!env.OWNER_SETUP_SECRET) return fail("لم يتم ضبط سر الإعداد الأولي في إعدادات الخادم",503);
    const body=await request.json().catch(()=>null);
    if(!body || body.setupSecret!==env.OWNER_SETUP_SECRET || typeof body.username!=="string" || !/^[a-zA-Z0-9_.-]{4,32}$/.test(body.username) || typeof body.password!=="string" || body.password.length<14 || typeof body.displayName!=="string" || body.displayName.trim().length<2) return fail("بيانات الإعداد غير صحيحة أو كلمة المرور أقصر من 14 حرفاً");
    const existing=await env.DB.prepare("SELECT id FROM admin_users WHERE role='owner' LIMIT 1").first();
    if(existing) return fail("تم إنشاء حساب المالك مسبقاً؛ الإعداد الأولي مغلق",409);
    const id=crypto.randomUUID(), salt=randomHex(16), hash=await passwordHash(body.password,salt), now=nowIso();
    await env.DB.prepare("INSERT INTO admin_users(id,username,display_name,password_hash,password_salt,role,permissions_json,is_active,created_at,updated_at) VALUES(?,?,?,?,?,'owner','[]',1,?,?)")
      .bind(id,body.username,body.displayName.trim(),hash,salt,now,now).run();
    await audit(env,{id,username:body.username},"owner.initialized",id);
    return json({ok:true,message:"تم إنشاء حساب المالك. احذف سر الإعداد الأولي من إعدادات الخادم الآن."},201);
  }
  if(path==="/api/admin/auth/login" && method==="POST") {
    const body=await request.json().catch(()=>null);
    if(!body || typeof body.username!=="string" || typeof body.password!=="string") return fail("أدخل اسم المستخدم وكلمة المرور");
    const user=await env.DB.prepare("SELECT * FROM admin_users WHERE username=? COLLATE NOCASE").bind(body.username).first();
    if(!user || !user.is_active || await passwordHash(body.password,user.password_salt)!==user.password_hash) return fail("بيانات الدخول غير صحيحة",401);
    const token=randomHex(32), now=nowIso(), expires=new Date(Date.parse(now)+ADMIN_SESSION_MS).toISOString();
    await env.DB.prepare("INSERT INTO admin_sessions(token_hash,user_id,created_at,expires_at,last_seen_at) VALUES(?,?,?,?,?)").bind(await sha256(token),user.id,now,expires,now).run();
    await audit(env,{id:user.id,username:user.username},"auth.login",user.id);
    return json({ok:true,token,expiresAt:expires,user:{id:user.id,username:user.username,displayName:user.display_name,role:user.role,permissions:JSON.parse(user.permissions_json||"[]")}});
  }
  if(path==="/api/admin/auth/logout" && method==="POST") {
    const actor=await adminActor(request,env); if(actor){await env.DB.prepare("DELETE FROM admin_sessions WHERE token_hash=?").bind(actor.token_hash).run();await audit(env,actor,"auth.logout",actor.id);}
    return json({ok:true});
  }
  const actor=await adminActor(request,env);
  if(path==="/api/admin/auth/me" && method==="GET") {
    if(!actor) return fail("انتهت الجلسة أو يلزم تسجيل الدخول",401);
    return json({ok:true,user:{id:actor.id,username:actor.username,displayName:actor.display_name,role:actor.role,permissions:JSON.parse(actor.permissions_json||"[]")}});
  }
  if(path.startsWith("/api/admin/staff")) {
    if(!actor) return fail("يلزم تسجيل الدخول",401);
    if(actor.role!=="owner") return fail("هذه العملية متاحة للمالك فقط",403);
    if(path==="/api/admin/staff" && method==="GET") {
      const {results=[]}=await env.DB.prepare("SELECT id,username,display_name,role,permissions_json,is_active,created_at FROM admin_users WHERE role='staff' ORDER BY created_at DESC").all();
      return json({ok:true,staff:results.map(x=>({...x,permissions:JSON.parse(x.permissions_json||"[]")}))});
    }
    if(path==="/api/admin/staff" && method==="POST") {
      const b=await request.json().catch(()=>null);
      if(!b || typeof b.username!=="string" || !/^[a-zA-Z0-9_.-]{4,32}$/.test(b.username) || typeof b.password!=="string" || b.password.length<14 || typeof b.displayName!=="string") return fail("تحقق من الاسم وكلمة المرور (14 حرفاً على الأقل)");
      const permissions=Array.isArray(b.permissions)?[...new Set(b.permissions.filter(x=>ADMIN_PERMISSIONS.includes(x)))]:[];
      const id=crypto.randomUUID(),salt=randomHex(16),hash=await passwordHash(b.password,salt),now=nowIso();
      try {await env.DB.prepare("INSERT INTO admin_users(id,username,display_name,password_hash,password_salt,role,permissions_json,is_active,created_at,updated_at) VALUES(?,?,?,?,?,'staff',?,1,?,?)").bind(id,b.username,b.displayName.trim(),hash,salt,JSON.stringify(permissions),now,now).run();}
      catch(_){return fail("اسم المستخدم مستخدم بالفعل",409);}
      await audit(env,actor,"staff.created",id,{permissions});
      return json({ok:true,id},201);
    }
    const match=path.match(/^\/api\/admin\/staff\/([0-9a-f-]+)$/i);
    if(match && method==="PATCH") {
      const target=await env.DB.prepare("SELECT id,role FROM admin_users WHERE id=?").bind(match[1]).first();
      if(!target || target.role!=="staff") return fail("الموظف غير موجود",404);
      const b=await request.json().catch(()=>null); if(!b) return fail("بيانات غير صحيحة");
      if(b.isActive===false) await env.DB.prepare("DELETE FROM admin_sessions WHERE user_id=?").bind(target.id).run();
      const sets=[],vals=[];
      if(typeof b.isActive==="boolean"){sets.push("is_active=?");vals.push(b.isActive?1:0);}
      if(Array.isArray(b.permissions)){sets.push("permissions_json=?");vals.push(JSON.stringify([...new Set(b.permissions.filter(x=>ADMIN_PERMISSIONS.includes(x)))]));}
      if(typeof b.displayName==="string" && b.displayName.trim()){sets.push("display_name=?");vals.push(b.displayName.trim());}
      if(typeof b.password==="string" && b.password.length>=14){const salt=randomHex(16);sets.push("password_salt=?");vals.push(salt);sets.push("password_hash=?");vals.push(await passwordHash(b.password,salt));await env.DB.prepare("DELETE FROM admin_sessions WHERE user_id=?").bind(target.id).run();}
      if(!sets.length) return fail("لا توجد تغييرات صالحة");
      sets.push("updated_at=?");vals.push(nowIso());vals.push(target.id);
      await env.DB.prepare("UPDATE admin_users SET "+sets.join(",")+" WHERE id=? AND role='staff'").bind(...vals).run();
      await audit(env,actor,"staff.updated",target.id,{fields:Object.keys(b)});
      return json({ok:true});
    }
  }
  if(path==="/api/admin/audit" && method==="GET") {
    if(!actor || !hasPermission(actor,"audit.read")) return fail("غير مصرح",403);
    const {results=[]}=await env.DB.prepare("SELECT actor_username,action,target_user_id,details_json,created_at FROM admin_audit_logs ORDER BY id DESC LIMIT 200").all();
    return json({ok:true,logs:results});
  }
  return null;
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    try {
      if (url.pathname === "/health" && request.method === "GET") {
        return json({ ok: true, service: "almohands-license-api" });
      }
      if (url.pathname === "/admin" && request.method === "GET") {
        return new Response(adminHtml, { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" } });
      }
      if (url.pathname === "/api/v1/license/check" && request.method === "POST") return await checkLicense(request, env);
      if (url.pathname === "/api/v1/license/trial/start" && request.method === "POST") return await startTrial(request, env);
      if (url.pathname === "/api/v1/license/activate" && request.method === "POST") return await activateLicense(request, env);

      const authResponse = await adminAuthRoutes(request, env, url);
      if (authResponse) return authResponse;

      if (url.pathname.startsWith("/api/admin/")) {
        if (!(await isAdmin(request, env))) return fail("غير مصرح", 401);
        if (url.pathname === "/api/admin/licenses" && request.method === "GET") {
          const actor = await adminActor(request, env);
          if (actor && !hasPermission(actor, "licenses.read")) return fail("لا تملك صلاحية عرض التراخيص", 403);
          const { results = [] } = await env.DB.prepare(`SELECT id,duration_days,device_id,activated_at,expires_at,revoked_at,note,created_at
            FROM licenses ORDER BY id DESC LIMIT 200`).all();
          return json({ ok: true, licenses: results });
        }
        if (url.pathname === "/api/admin/installations" && request.method === "GET") {
          const actor = await adminActor(request, env);
          if (actor && !hasPermission(actor, "devices.read")) return fail("لا تملك صلاحية عرض الأجهزة", 403);
          const { results = [] } = await env.DB.prepare(`SELECT device_id,trial_started_at,created_at
            FROM installations ORDER BY created_at DESC LIMIT 200`).all();
          const now = nowIso();
          const installations = results.map((item) => {
            const expiresAt = new Date(Date.parse(item.trial_started_at) + TRIAL_MS).toISOString();
            return { ...item, expires_at: expiresAt, status: expiresAt > now ? "نشطة" : "منتهية" };
          });
          return json({ ok: true, installations });
        }
        if (url.pathname === "/api/admin/licenses" && request.method === "POST") {
          const actor = await adminActor(request, env);
          if (actor && !hasPermission(actor, "licenses.write")) return fail("لا تملك صلاحية إصدار التراخيص", 403);
          const body = await request.json().catch(() => null);
          const days = Number(body?.durationDays);
          if (!Number.isInteger(days) || days < 1 || days > 3650) return fail("المدة يجب أن تكون بين يوم و3650 يوماً");
          const code = makeCode();
          const hash = await sha256(code.replace(/-/g, ""));
          await env.DB.prepare("INSERT INTO licenses (code_hash,duration_days,note,created_at) VALUES (?,?,?,?)")
            .bind(hash, days, String(body.note || "").slice(0, 120), nowIso()).run();
          return json({ ok: true, code });
        }
        const match = url.pathname.match(/^\/api\/admin\/licenses\/(\d+)\/revoke$/);
        if (match && request.method === "POST") {
          const actor = await adminActor(request, env);
          if (actor && !hasPermission(actor, "licenses.write")) return fail("لا تملك صلاحية إيقاف التراخيص", 403);
          const result = await env.DB.prepare("UPDATE licenses SET revoked_at=? WHERE id=? AND revoked_at IS NULL")
            .bind(nowIso(), Number(match[1])).run();
          return json({ ok: true, changed: result.meta?.changes || 0 });
        }
      }
      return fail("المسار غير موجود", 404);
    } catch (_error) {
      // Log only the exception metadata; never log request bodies, passwords, or setup secrets.
      const errorId = crypto.randomUUID();
      console.error("worker_request_failed", {
        errorId,
        name: _error?.name || "Error",
        message: String(_error?.message || "unknown").slice(0, 500),
        path: url.pathname,
        method: request.method
      });
      return json({ ok: false, message: "خطأ داخلي في الخدمة", errorId }, 500);
    }
  }
};
