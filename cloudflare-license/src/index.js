const json = (data, status = 200) => new Response(JSON.stringify(data), {
  status,
  headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" }
});
const fail = (message, status = 400) => json({ ok: false, message }, status);
const nowIso = () => new Date().toISOString();
const DAY_MS = 86400000;
const TRIAL_MS = 3 * DAY_MS;
const validDevice = (value) => typeof value === "string" && /^[0-9a-f-]{36}$/i.test(value);

async function sha256(value) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return [...new Uint8Array(digest)].map((byte) => byte.toString(16).padStart(2, "0")).join("");
}
function isAdmin(request, env) {
  const supplied = request.headers.get("authorization") || "";
  return Boolean(env.ADMIN_API_KEY) && supplied === `Bearer ${env.ADMIN_API_KEY}`;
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
<html lang="ar" dir="rtl"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>إدارة تراخيص المهندس فون</title>
<style>
:root{color-scheme:dark}*{box-sizing:border-box}body{font-family:Tahoma,Arial;background:#101722;color:#f5f7fa;max-width:1100px;margin:24px auto;padding:16px}
header,section{background:#1c2838;padding:18px;border:1px solid #344256;border-radius:16px;margin:14px 0}
h1{font-size:23px;margin:0 0 8px}h2{font-size:17px;margin:0 0 14px}.muted{color:#b3bfce}
input,button{font:inherit;padding:12px;border-radius:9px;border:1px solid #526176;margin:5px;max-width:100%}
input{background:#101722;color:white}button{background:#f58220;color:#111;border:0;cursor:pointer;font-weight:bold}
button.danger{background:#a93636;color:white}.row{display:flex;flex-wrap:wrap;align-items:center;gap:8px}
.table-wrap{overflow:auto}table{width:100%;border-collapse:collapse;min-width:650px}td,th{padding:10px;border-bottom:1px solid #435064;text-align:right;font-size:13px}
#newcode{white-space:pre-wrap;overflow-wrap:anywhere;font-weight:bold;color:#ffb36b}
</style></head><body>
<header><h1>المهندس فون – إدارة التراخيص</h1><div class="muted">إدارة التجارب المجانية وأكواد اشتراك العملاء.</div></header>
<section><h2>دخول المسؤول</h2><div class="row"><input id="key" type="password" autocomplete="off" placeholder="مفتاح الإدارة" aria-label="مفتاح الإدارة"><button id="login">دخول / تحديث</button></div><div id="notice" class="muted" role="status"></div></section>
<section><h2>إصدار ترخيص جديد</h2><div class="row"><label>مدة الاشتراك بالأيام <input id="days" type="number" min="1" max="3650" value="30"></label><label>ملاحظة <input id="note" maxlength="120" placeholder="اسم العميل أو ملاحظة"></label><button id="create">إصدار رمز جديد</button></div><pre id="newcode"></pre></section>
<section><h2>التراخيص الصادرة</h2><div id="list" class="muted">سجل الدخول لعرض التراخيص.</div></section>
<section><h2>التجارب المجانية</h2><div id="trials" class="muted">سجل الدخول لعرض التجارب.</div></section>
<script>
const el=(id)=>document.getElementById(id);
const notice=(message)=>{el("notice").textContent=message};
const api=async(path,method="GET",body)=>{const response=await fetch(path,{method,headers:{"authorization":"Bearer "+el("key").value,"content-type":"application/json"},body:body?JSON.stringify(body):undefined,cache:"no-store"});const data=await response.json();if(!response.ok)throw Error(data.message||"حدث خطأ");return data};
function cell(row,value){const td=document.createElement("td");td.textContent=value==null||value===""?"—":String(value);row.appendChild(td);return td}
async function loadList(){try{const data=await api("/api/admin/licenses");const table=document.createElement("table");const head=document.createElement("tr");["#","المدة (يوم)","ملاحظة","الجهاز","تاريخ التفعيل","تاريخ الانتهاء","الحالة","إجراء"].forEach(v=>{const th=document.createElement("th");th.textContent=v;head.appendChild(th)});table.appendChild(head);
for(const item of data.licenses){const row=document.createElement("tr");cell(row,item.id);cell(row,item.duration_days);cell(row,item.note);cell(row,item.device_id?"مرتبط":"غير مستخدم");cell(row,item.activated_at);cell(row,item.expires_at);cell(row,item.revoked_at?"موقوف":(item.device_id?"مفعّل":"جاهز"));
const action=cell(row,"");if(!item.revoked_at){const button=document.createElement("button");button.className="danger";button.textContent="إيقاف";button.addEventListener("click",()=>revoke(item.id));action.appendChild(button)}table.appendChild(row)}
const wrap=document.createElement("div");wrap.className="table-wrap";wrap.appendChild(table);el("list").replaceChildren(wrap);
const trialData=await api("/api/admin/installations");const trialTable=document.createElement("table");const trialHead=document.createElement("tr");
["معرّف الجهاز","بداية التجربة","نهاية التجربة","الحالة"].forEach(v=>{const th=document.createElement("th");th.textContent=v;trialHead.appendChild(th)});trialTable.appendChild(trialHead);
for(const item of trialData.installations){const row=document.createElement("tr");cell(row,item.device_id);cell(row,item.trial_started_at);cell(row,item.expires_at);cell(row,item.status);trialTable.appendChild(row)}
const trialWrap=document.createElement("div");trialWrap.className="table-wrap";trialWrap.appendChild(trialTable);el("trials").replaceChildren(trialWrap);notice("تم تحميل التراخيص والتجارب.");}catch(error){notice(error.message)}}
async function createLicense(){try{const days=Number(el("days").value);const data=await api("/api/admin/licenses","POST",{durationDays:days,note:el("note").value});el("newcode").textContent="احفظ الرمز الآن؛ لن يظهر مرة أخرى:\\n"+data.code;await loadList()}catch(error){notice(error.message)}}
async function revoke(id){if(!confirm("إيقاف هذا الترخيص؟"))return;try{await api("/api/admin/licenses/"+id+"/revoke","POST",{});await loadList()}catch(error){notice(error.message)}}
el("login").addEventListener("click",loadList);el("create").addEventListener("click",createLicense);
</script></body></html>`;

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

      if (url.pathname.startsWith("/api/admin/")) {
        if (!isAdmin(request, env)) return fail("غير مصرح", 401);
        if (url.pathname === "/api/admin/licenses" && request.method === "GET") {
          const { results = [] } = await env.DB.prepare(`SELECT id,duration_days,device_id,activated_at,expires_at,revoked_at,note,created_at
            FROM licenses ORDER BY id DESC LIMIT 200`).all();
          return json({ ok: true, licenses: results });
        }
        if (url.pathname === "/api/admin/installations" && request.method === "GET") {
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
          const result = await env.DB.prepare("UPDATE licenses SET revoked_at=? WHERE id=? AND revoked_at IS NULL")
            .bind(nowIso(), Number(match[1])).run();
          return json({ ok: true, changed: result.meta?.changes || 0 });
        }
      }
      return fail("المسار غير موجود", 404);
    } catch (_error) {
      return fail("خطأ داخلي في الخدمة", 500);
    }
  }
};
