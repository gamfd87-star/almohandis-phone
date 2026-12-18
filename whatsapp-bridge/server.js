const http = require("http");
const { Client, LocalAuth } = require("whatsapp-web.js");

const PORT = Number(process.env.PORT || 3000);
const HOST = process.env.HOST || "0.0.0.0";
const API_KEY = process.env.API_KEY;

if (!API_KEY || API_KEY.length < 24 || API_KEY === "replace-with-a-long-random-secret") {
  console.error("Set API_KEY in whatsapp-bridge/.env to a private secret of at least 24 characters.");
  process.exit(1);
}

let isReady = false;

const client = new Client({
  authStrategy: new LocalAuth({ clientId: "almohandis-phone" }),
  puppeteer: {
    headless: true,
    args: ["--no-sandbox", "--disable-setuid-sandbox"]
  }
});

client.on("qr", (qr) => {
  console.log("\nScan this QR using the dedicated WhatsApp account: WhatsApp > Linked devices > Link a device.\n");
  try {
    const qrcode = require("qrcode-terminal");
    qrcode.generate(qr, { small: true });
  } catch {
    console.log("QR received. Install qrcode-terminal if you want it rendered in the console.");
  }
});

client.on("authenticated", () => console.log("WhatsApp session authenticated."));
client.on("ready", () => {
  isReady = true;
  console.log("WhatsApp bridge is ready.");
});
client.on("auth_failure", (message) => {
  isReady = false;
  console.error("WhatsApp authentication failed:", message);
});
client.on("disconnected", (reason) => {
  isReady = false;
  console.error("WhatsApp disconnected:", reason);
});

function sendJson(res, status, data) {
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8" });
  res.end(JSON.stringify(data));
}

const server = http.createServer(async (req, res) => {
  if (req.method === "GET" && req.url === "/health") {
    return sendJson(res, 200, { ok: true, whatsappReady: isReady });
  }

  if (req.method !== "POST" || req.url !== "/send") {
    return sendJson(res, 404, { ok: false, error: "Not found" });
  }

  if (req.headers.authorization !== `Bearer ${API_KEY}`) {
    return sendJson(res, 401, { ok: false, error: "Unauthorized" });
  }

  let raw = "";
  req.on("data", (chunk) => {
    raw += chunk;
    if (raw.length > 32 * 1024) {
      req.destroy();
    }
  });

  req.on("end", async () => {
    try {
      const body = JSON.parse(raw || "{}");
      const phone = String(body.phone || "").replace(/[^0-9]/g, "");
      const text = String(body.text || "").trim();

      if (!/^\d{8,15}$/.test(phone) || !text || text.length > 10000) {
        return sendJson(res, 400, { ok: false, error: "Provide a valid international phone number and message text." });
      }

      if (!isReady) {
        return sendJson(res, 503, { ok: false, error: "WhatsApp is not connected yet." });
      }

      const message = [
        "📩 رسالة SMS جديدة",
        body.sender ? `👤 المرسل: ${String(body.sender).slice(0, 40)}` : null,
        body.sim ? `📱 الشريحة: ${String(body.sim).slice(0, 20)}` : null,
        body.timestamp ? `🕒 الوقت: ${new Date(Number(body.timestamp)).toLocaleString("ar")}` : null,
        "",
        text
      ].filter((line) => line !== null).join("\n");

      await client.sendMessage(`${phone}@c.us`, message);
      return sendJson(res, 200, { ok: true, sent: true });
    } catch (error) {
      console.error("Send failed:", error);
      return sendJson(res, 500, { ok: false, error: "Message could not be sent." });
    }
  });
});

server.listen(PORT, HOST, () => {
  console.log(`Local bridge listening on http://${HOST}:${PORT}`);
  console.log("Keep this computer on and on the same trusted network as the Android phone.");
});

client.initialize();

process.on("SIGINT", async () => {
  console.log("\nShutting down...");
  server.close();
  await client.destroy().catch(() => {});
  process.exit(0);
});
