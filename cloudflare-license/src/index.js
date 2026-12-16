const json = (data, status = 200) => new Response(JSON.stringify(data), {
  status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" }
});
const fail = (message, status = 400) => json({ ok: false, message }, status);
const nowIso = () => new Date().toISOString();
const validDevice = (v) => typeof v === "string" && /^[A-Za-z0-9._:-]{16,128}$/.test(v);
async function sha256(value) {
  const bytes = new TextEncoder().encode(value);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return [...new Uint8Array(digest)].map(x => x.toString(16).padStart(2, "0")).join("");
}
function admin(request, env) {
  const supplied = request.headers.get("authorization") || "";
  return !!env.ADMIN_API_KEY && supplied === `Bearer ${env.ADMIN_API_KEY}`;
}
function makeCode() {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  const raw = [...bytes].map(x => x.toString(16).padStart(2, "0")).join("").toUpperCase();
  return raw.match(/.{1,4}/g).join("-");
}
async function licenseForDevice(db, deviceId, now) {
  return db.prepare(`SELECT id, duration_days, activated_at, expires_at, revoked_at
    FROM licenses WHERE device_id = ? ORDER BY activated_at DESC LIMIT 1`).bind(deviceId).first();
}
async function checkLicense(request, env) {
  const body = await request.json().catch(() => null);
  if (!body || !validDevice(body.deviceId)) return fail("معرّف الجهاز غير صالح");
  const deviceId = body.deviceId;
  const now = nowIso();
  await env.DB.prepare("INSERT OR IGNORE INTO installations (device_id, trial_started_at, created_at) VALUES (?, ?, ?)")
    .bind(deviceId, now, now).run();
  const license = await licenseForDevice(env.DB, deviceId, now);
  if (license && !license.revoked_at && license.expires_at && license.expires_at > now) {
    return json({ ok: true, status: "licensed", expiresAt: license.expires_at, remainingMs: Date.parse(license.expires_at) - Date.parse(now) });
  }
  const installation = await env.DB.prepare("SELECT trial_started_at FROM installations WHERE device_id = ?")
    .bind(deviceId).first();
  const trialEnd = Date.parse(installation.trial_started_at) + 72 * 60 * 60 * 1000;
  const remainingMs = trialEnd - Date.parse(now);
  if (remainingMs > 0) return json({ ok: true, status: "trial", expiresAt: new Date(trialEnd).toISOString(), remainingMs });
  return json({ ok: true, status: "expired", remainingMs: 0 });
}
async function activateLicense(request, env) {
  const body = await request.json().catch(() => null);
  if (!body || !validDevice(body.deviceId) || typeof body.code !== "string") return fail("البيانات غير مكتملة");
  const code = body.code.toUpperCase().replace(/[^A-F0-9]/g, "");
  if (!/^[A-F0-9]{32}$/.test(code)) return fail("رمز التفعيل غير صحيح", 400);
  const hash = await sha256(code);
  const license = await env.DB.prepare("SELECT id, duration_days, device_id, activated_at, expires_at, revoked_at FROM licenses WHERE code_hash = ?")
    .bind(hash).first();
  if (!license || license.revoked_at) return fail("رمز التفعيل غير صالح أو موقوف", 403);
  if (license.device_id && license.device_id !== body.deviceId) return fail("هذا الرمز مرتبط بجهاز آخر", 403);
  if (license.expires_at && license.expires_at <= nowIso()) return fail("انتهت صلاحية هذا الترخيص", 403);
  if (!license.device_id) {
    const started = nowIso();
    const expires = new Date(Date.parse(started) + license.duration_days * 86400000).toISOString();
    const result = await env.DB.prepare(`UPDATE licenses SET device_id = ?, activated_at = ?, expires_at = ?
      WHERE id = ? AND device_id IS NULL AND revoked_at IS NULL`)
      .bind(body.deviceId, started, expires, license.id).run();
    if (!result.meta.changes) return fail("تعذر تفعيل الرمز؛ حاول مرة أخرى", 409);
    return json({ ok: true, status: "licensed", expiresAt: expires });
  }
  return json({ ok: true, status: "licensed", expiresAt: license.expires_at });
}
const adminHtml = `<!doctype html><html lang="ar" dir="rtl"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>إدارة تراخيص المهندس فون</title><style>
body{font-family:Tahoma,Arial;background:#101722;color:#f5f7fa;max-width:900px;margin:30px auto;padding:16px}section{background:#1c2838;padding:18px;border-radius:14px;margin:14px 0}input,button{font:inherit;padding:12px;border-radius:8px;border:1px solid #526176;margin:5px;max-width:100%}input{background:#101722;color:white}button{background:#f58220;color:#111;border:0;cursor:pointer}pre{white-space:pre-wrap;overflow-wrap:anywhere}table{width:100%;border-collapse:collapse}td,th{padding:8px;border-bottom:1px solid #435064;text-align:right;font-size:13px}.muted{color:#b3bfce}
</style><h2>المهندس فون – إدارة التراخيص</h2><p class="muted">لوحة أولية. أدخل مفتاح الإدارة الذي ستخزنه كـ Cloudflare Secret.</p><section><label>مفتاح الإدارة <input id="key" type="password" autocomplete="off"></label><button onclick="loadList()">دخول / تحديث</button></section><section><h3>إصدار ترخيص</h3><label>المدة بالأيام <input id="days" type="number" min="1" max="3650" value="30"></label><label>ملاحظة <input id="note" maxlength="120" placeholder="اسم العميل أو ملاحظة"></label><button onclick="createLicense()">إصدار رمز جديد</button><pre id="newcode"></pre></section><section><h3>التراخيص الصادرة</h3><div id="list" class="muted">سجل الدخول لعرض التراخيص.</div></section><script>
const api=async(path,method="GET",body)=>{const r=await fetch(path,{method,headers:{"authorization":"Bearer "+document.querySelector("#key").value,"content-type":"application/json"},body:body?JSON.stringify(body):undefined});const d=await r.json();if(!r.ok)throw Error(d.message||"حدث خطأ");return d};
async function loadList(){try{const d=await api("/api/admin/licenses");const rows=d.licenses.map(x=>"<tr><td>"+x.id+"</td><td>"+x.duration_days+"</td><td>"+(x.device_id?"مفعّل":"غير مستخدم")+"</td><td>"+(x.expires_at||"—")+"</td><td>"+(x.revoked_at?"موقوف":"سليم")+"</td><td><button onclick='revoke("+x.id+")'>إيقاف</button></td></tr>").join("");document.querySelector("#list").innerHTML="<table><tr><th>#</th><th>المدة</th><th>الجهاز</th><th>الانتهاء</th><th>الحالة</th><th>إجراء</th></tr>"+rows+"</table>"}catch(e){alert(e.message)}}
async function createLicense(){try{const d=await api("/api/admin/licenses","POST",{durationDays:Number(document.querySelector("#days").value),note:document.querySelector("#note").value});document.querySelector("#newcode").textContent="احفظ الرمز الآن؛ لن يظهر مرة أخرى:\\n"+d.code;loadList()}catch(e){alert(e.message)}}
async function revoke(id){if(!confirm("إيقاف هذا الترخيص؟"))return;try{await api("/api/admin/licenses/"+id+"/revoke","POST",{});loadList()}catch(e){alert(e.message)}}
</script></html>`;
export default {
 async fetch(request, env) {
  const url = new URL(request.url);
  try {
   if (url.pathname === "/health") return json({ ok: true, service: "almohands-license-api" });
   if (url.pathname === "/admin" && request.method === "GET") return new Response(adminHtml,{headers:{"content-type":"text/html; charset=utf-8","cache-control":"no-store"}});
   if (url.pathname === "/api/v1/license/check" && request.method === "POST") return await checkLicense(request,env);
   if (url.pathname === "/api/v1/license/activate" && request.method === "POST") return await activateLicense(request,env);
   if (url.pathname.startsWith("/api/admin/")) {
    if (!admin(request,env)) return fail("غير مصرح",401);
    if (url.pathname === "/api/admin/licenses" && request.method === "GET") {
     const {results=[]}=await env.DB.prepare("SELECT id,duration_days,device_id,activated_at,expires_at,revoked_at,note,created_at FROM licenses ORDER BY id DESC LIMIT 200").all();
     return json({ok:true,licenses:results});
    }
    if (url.pathname === "/api/admin/licenses" && request.method === "POST") {
     const body=await request.json().catch(()=>null); const days=Number(body?.durationDays);
     if (!Number.isInteger(days)||days<1||days>3650) return fail("المدة يجب أن تكون بين يوم و3650 يوماً");
     const code=makeCode(); const hash=await sha256(code.replace(/-/g,""));
     await env.DB.prepare("INSERT INTO licenses (code_hash,duration_days,note,created_at) VALUES (?,?,?,?)")
       .bind(hash,days,String(body.note||"").slice(0,120),nowIso()).run();
     return json({ok:true,code});
    }
    const match=url.pathname.match(/^\/api\/admin\/licenses\/(\d+)\/revoke$/);
    if(match && request.method==="POST"){
     const result=await env.DB.prepare("UPDATE licenses SET revoked_at=? WHERE id=? AND revoked_at IS NULL").bind(nowIso(),Number(match[1])).run();
     return json({ok:true,changed:result.meta.changes});
    }
   }
   return fail("المسار غير موجود",404);
  } catch(e) { return fail("خطأ داخلي في الخدمة",500); }
 }
};
