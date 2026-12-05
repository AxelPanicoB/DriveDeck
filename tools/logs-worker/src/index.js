// DriveDeck "Enviar registros": takes the logs zip from the app and forwards it to the
// maintainer's Telegram chat with a short code the user can quote. Nothing is stored here.
const MAX_BYTES = 15 * 1024 * 1024;
const ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

function code() {
  const b = crypto.getRandomValues(new Uint8Array(4));
  return "DD-" + Array.from(b, (x) => ALPHABET[x % ALPHABET.length]).join("");
}

// Header values come from anyone: keep them short and plain.
function clean(v, n = 60) {
  return (v || "?").replace(/[^\p{L}\p{N} ._()+\-\/]/gu, "").slice(0, n) || "?";
}

function json(obj, status = 200) {
  return new Response(JSON.stringify(obj), { status, headers: { "content-type": "application/json" } });
}

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (req.method !== "POST" || url.pathname !== "/logs") return json({ error: "not found" }, 404);

    const ip = req.headers.get("cf-connecting-ip") || "?";
    const { success } = await env.LIMIT.limit({ key: ip });
    if (!success) return json({ error: "too many" }, 429);

    const len = Number(req.headers.get("content-length") || 0);
    if (!len || len > MAX_BYTES) return json({ error: "size" }, 413);
    const body = await req.arrayBuffer();
    if (body.byteLength > MAX_BYTES) return json({ error: "size" }, 413);
    // A zip starts with "PK".
    const head = new Uint8Array(body, 0, 2);
    if (head[0] !== 0x50 || head[1] !== 0x4b) return json({ error: "not a zip" }, 400);

    const c = code();
    const caption = [
      `📋 ${c}`,
      `📱 ${clean(req.headers.get("x-model"))} · Android ${clean(req.headers.get("x-android"), 10)}`,
      `🚗 DriveDeck ${clean(req.headers.get("x-version"), 30)}`,
      `🕐 ${new Date().toISOString().slice(0, 16).replace("T", " ")} UTC`,
    ].join("\n");

    const form = new FormData();
    form.append("chat_id", String(env.TG_CHAT).trim());
    form.append("caption", caption);
    form.append("document", new Blob([body], { type: "application/zip" }), `${c}.zip`);
    const tg = await fetch(`https://api.telegram.org/bot${String(env.TG_TOKEN).replace(/\s+/g, "")}/sendDocument`, { method: "POST", body: form });
    if (!tg.ok) {
      // Telegram's own reason ("chat not found", "Unauthorized"…) never contains the token.
      const why = await tg.json().catch(() => ({}));
      return json({ error: "relay", status: tg.status, why: String(why.description || "").slice(0, 120) }, 502);
    }
    return json({ code: c });
  },
};
