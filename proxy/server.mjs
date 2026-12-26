/**
 * NexPilot Mobile Secure Backend Proxy (Zero-Dependency Node 20+)
 *
 * Keeps GEMINI_API_KEY and OPENAI_API_KEY strictly on the server via environment variables.
 * NEVER commit API keys to GitHub and NEVER bundle raw API keys inside the Android APK.
 *
 * Run locally or deploy to Cloud Run / Vercel / Render:
 *   GEMINI_API_KEY="your_key" node proxy/server.mjs
 *
 * Note: Before public launch, add real user auth verification (e.g. Firebase ID token check)
 * and per-user rate limiting in front of POST /v1/plan.
 */
import http from "node:http";

const PORT = Number(process.env.PORT || 8787);
const GEMINI_API_KEY = process.env.GEMINI_API_KEY || "";
const OPENAI_API_KEY = process.env.OPENAI_API_KEY || "";
const GEMINI_MODEL = process.env.GEMINI_MODEL || "gemini-helium";
const OPENAI_MODEL = process.env.OPENAI_MODEL || "gpt-4o-mini";

function sendJson(res, status, data) {
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8" });
  res.end(JSON.stringify(data));
}

async function callGemini(systemPrompt, userPrompt, imageBase64Jpeg) {
  if (!GEMINI_API_KEY) throw new Error("GEMINI_API_KEY not configured on server.");
  const input = [];
  if (imageBase64Jpeg) {
    input.push({ type: "image", mime_type: "image/jpeg", data: imageBase64Jpeg });
  }
  input.push({ type: "text", text: userPrompt });

  const resp = await fetch("https://generativelanguage.googleapis.com/v1/interactions", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "x-goog-api-key": GEMINI_API_KEY,
    },
    body: JSON.stringify({
      model: GEMINI_MODEL,
      system_instruction: systemPrompt,
      store: false,
      input,
    }),
  });
  const body = await resp.json();
  if (!resp.ok) throw new Error(`Gemini HTTP ${resp.status}: ${JSON.stringify(body).slice(0, 240)}`);
  const steps = Array.isArray(body.steps) ? body.steps : [];
  for (let i = steps.length - 1; i >= 0; i--) {
    const s = steps[i];
    if (s.type === "model_output" && Array.isArray(s.content)) {
      const txt = s.content.filter((c) => c.type === "text").map((c) => c.text).join("");
      if (txt) return txt;
    }
  }
  return body.output_text || "";
}

async function callOpenAI(systemPrompt, userPrompt, imageBase64Jpeg) {
  if (!OPENAI_API_KEY) throw new Error("OPENAI_API_KEY not configured on server.");
  const userContent = [{ type: "text", text: userPrompt }];
  if (imageBase64Jpeg) {
    userContent.push({
      type: "image_url",
      image_url: { url: `data:image/jpeg;base64,${imageBase64Jpeg}` },
    });
  }
  const resp = await fetch("https://api.openai.com/v1/chat/completions", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${OPENAI_API_KEY}`,
    },
    body: JSON.stringify({
      model: OPENAI_MODEL,
      temperature: 0.1,
      messages: [
        { role: "system", content: systemPrompt },
        { role: "user", content: userContent },
      ],
    }),
  });
  const body = await resp.json();
  if (!resp.ok) throw new Error(`OpenAI HTTP ${resp.status}: ${JSON.stringify(body).slice(0, 240)}`);
  return body.choices?.[0]?.message?.content || "";
}

const server = http.createServer(async (req, res) => {
  if (req.method === "GET" && req.url === "/health") {
    return sendJson(res, 200, { ok: true, geminiConfigured: Boolean(GEMINI_API_KEY), openAiConfigured: Boolean(OPENAI_API_KEY) });
  }
  if (req.method === "POST" && req.url === "/v1/plan") {
    try {
      let raw = "";
      for await (const chunk of req) {
        raw += chunk;
        if (raw.length > 6_000_000) return sendJson(res, 413, { error: "Payload too large" });
      }
      const { provider = "gemini", system_prompt = "", user_prompt = "", image_base64_jpeg = "" } = JSON.parse(raw || "{}");
      const actionJson =
        provider === "openai"
          ? await callOpenAI(system_prompt, user_prompt, image_base64_jpeg)
          : await callGemini(system_prompt, user_prompt, image_base64_jpeg);
      return sendJson(res, 200, { action_json: actionJson });
    } catch (err) {
      return sendJson(res, 500, { error: String(err?.message || err) });
    }
  }
  sendJson(res, 404, { error: "Not found" });
});

server.listen(PORT, () => {
  console.log(`NexPilot proxy listening on http://localhost:${PORT}`);
});
