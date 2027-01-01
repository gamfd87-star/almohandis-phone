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
.brand{display:flex;align-items:center;gap:12px;padding:8px}.logo{width:42px;height:42px;border-radius:13px;background:linear-gradient(135deg,#f59e0b,#f97316);display:grid;place-items:center;color:#111;font-size:22px;font-weight:900}
.brand strong{display:block;font-size:15px}.brand small{color:#9fb0c5}
nav{display:grid;gap:7px}nav button{background:transparent;color:#b8c7d9;text-align:right;font-weight:500}nav button.active,nav button:hover{background:#20324a;color:#fff}
.aside-note{margin-top:auto;border:1px solid #30435d;background:#17263a;border-radius:13px;padding:13px;color:#aebdd0;font-size:12px;line-height:1.8}
main{padding:28px;max-width:1400px;width:100%;margin:auto}
.top{display:flex;justify-content:space-between;align-items:center;gap:16px;margin-bottom:24px}.top h1{font-size:25px;margin:0 0 7px}.muted{color:#9eafc4;font-size:13px}
.panel{background:#121f31;border:1px solid #293c55;border-radius:16px;padding:19px;margin-bottom:18px}
.login{max-width:560px;margin:8vh auto}.login h1{font-size:24px}.field{display:grid;gap:7px;margin:12px 0}.field input{width:100%;padding:12px;border-radius:10px;border:1px solid #405570;background:#0b1524;color:#fff}
.row{display:flex;align-items:center;gap:9px;flex-wrap:wrap}.stats{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:13px;margin:18px 0}
.stat{background:#16263b;border:1px solid #2c405b;border-radius:15px;padding:17px}.stat small{color:#a7b7ca}.stat b{display:block;font-size:28px;margin-top:9px}
.grid{display:grid;grid-template-columns:1.1fr .9fr;gap:16px}.section-title{display:flex;justify-content:space-between;align-items:center;gap:10px;margin-bottom:14px}.section-title h2{font-size:17px;margin:0}
.table-wrap{overflow:auto}table{width:100%;border-collapse:collapse;min-width:620px}th,td{text-align:right;padding:12px 10px;border-bottom:1px solid #293c55;font-size:13px;white-space:nowrap}th{color:#9fb0c5;font-weight:600}
.pill{display:inline-block;padding:5px 9px;border-radius:30px;background:#24374f;color:#d9e7f7;font-size:11px}.pill.good{background:#123b32;color:#8ce0be}.pill.bad{background:#4b2428;color:#ffb4b4}
.empty{padding:25px;text-align:center;color:#9eafc4}.notice{margin-top:10px;color:#fbbf24;font-size:13px;min-height:20px}
.hidden{display:none!important}.code{font-size:18px;direction:ltr;text-align:left;overflow-wrap:anywhere;color:#fbbf24;background:#0b1524;border-radius:10px;padding:14px}
@media(max-width:900px){.shell{grid-template-columns:1fr}aside{border-left:0;border-bottom:1px solid #26364b;padding:12px 14px;gap:10px}.brand{padding:4px}nav{display:flex;overflow:auto}nav button{white-space:nowrap}.aside-note{display:none}main{padding:18px}.stats{grid-template-columns:repeat(2,minmax(0,1fr))}.grid{grid-template-columns:1fr}}
@media(max-width:480px){main{padding:13px}.top{align-items:flex-start}.top h1{font-size:21px}.stats{gap:8px}.stat{padding:13px}.stat b{font-size:23px}.panel{padding:14px}}
</style></head>
<body>
<div id="loginView" class="panel login">
 <div class="brand"><div class="logo">م</div><div><strong>المهندس فون</strong><small>مركز الإدارة والتحكم</small></div></div>
 <h1>تسجيل دخول المسؤول</h1><p class="muted">أدخل اسم المستخدم وكلمة المرور المخصصة لحسابك.</p>
 <div class="field"><label for="username">اسم المستخدم</label><input id="username" autocomplete="username" placeholder="اسم المستخدم"></div><div class="field"><label for="key">كلمة المرور</label><input id="key" type="password" autocomplete="current-password" placeholder="كلمة المرور"></div>
 <button id="loginBtn">دخول إلى لوحة الإدارة</button><div id="loginNotice" class="notice" role="status"></div>
</div>
<div id="appView" class="shell hidden">
 <aside>
  <div class="brand"><div class="logo">م</div><div><strong>المهندس فون</strong><small>لوحة الإدارة</small></div></div>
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
  <section id="messagesPage" class="hidden panel"><h2>الرسائل والتقارير</h2><p>هذا القسم سيعرض مستقبلاً إحصائيات الإرسال وأخطاء التحويل التي يختار التطبيق مشاركتها مع الخادم.</p><p class="muted">حالياً لا يرسل التطبيق سجلات SMS أو محتواها إلى الخادم، لذلك لن تظهر بيانات رسائل هنا.</p></section>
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
