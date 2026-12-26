/**
 * Vercel Serverless Function: POST /api/plan (also rewritten from /v1/plan via vercel.json)
 * Keeps GEMINI_API_KEY and OPENAI_API_KEY strictly in Vercel Environment Variables.
 */
export default async function handler(req, res) {
  if (req.method !== "POST") {
    return res.status(405).json({ error: "Method not allowed. Use POST." });
  }

  try {
    const body = typeof req.body === "string" ? JSON.parse(req.body || "{}") : (req.body || {});
    const {
      provider = "gemini",
      system_prompt = "",
      user_prompt = "",
      image_base64_jpeg = "",
    } = body;

    if (provider === "openai") {
      const key = process.env.OPENAI_API_KEY || "";
      if (!key) return res.status(503).json({ error: "OPENAI_API_KEY not configured on Vercel." });
      const model = process.env.OPENAI_MODEL || "gpt-4o-mini";
      const userContent = [{ type: "text", text: user_prompt }];
      if (image_base64_jpeg) {
        userContent.push({
          type: "image_url",
          image_url: { url: `data:image/jpeg;base64,${image_base64_jpeg}` },
        });
      }
      const resp = await fetch("https://api.openai.com/v1/chat/completions", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${key}`,
        },
        body: JSON.stringify({
          model,
          temperature: 0.1,
          messages: [
            { role: "system", content: system_prompt },
            { role: "user", content: userContent },
          ],
        }),
      });
      const data = await resp.json();
      if (!resp.ok) {
        return res.status(resp.status).json({ error: data?.error?.message || `OpenAI HTTP ${resp.status}` });
      }
      const actionJson = data.choices?.[0]?.message?.content || "";
      return res.status(200).json({ action_json: actionJson });
    }

    // Default: Gemini Interactions API (v1)
    const geminiKey = process.env.GEMINI_API_KEY || "";
    if (!geminiKey) return res.status(503).json({ error: "GEMINI_API_KEY not configured on Vercel." });
    const geminiModel = process.env.GEMINI_MODEL || "gemini-helium";
    const input = [];
    if (image_base64_jpeg) {
      input.push({ type: "image", mime_type: "image/jpeg", data: image_base64_jpeg });
    }
    input.push({ type: "text", text: user_prompt });

    const resp = await fetch("https://generativelanguage.googleapis.com/v1/interactions", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "x-goog-api-key": geminiKey,
      },
      body: JSON.stringify({
        model: geminiModel,
        system_instruction: system_prompt,
        store: false,
        input,
      }),
    });
    const data = await resp.json();
    if (!resp.ok) {
      return res.status(resp.status).json({ error: data?.error?.message || `Gemini HTTP ${resp.status}` });
    }

    let actionJson = "";
    const steps = Array.isArray(data.steps) ? data.steps : [];
    for (let i = steps.length - 1; i >= 0; i--) {
      const s = steps[i];
      if (s.type === "model_output" && Array.isArray(s.content)) {
        const txt = s.content.filter((c) => c.type === "text").map((c) => c.text).join("");
        if (txt) {
          actionJson = txt;
          break;
        }
      }
    }
    if (!actionJson) actionJson = data.output_text || "";
    return res.status(200).json({ action_json: actionJson });
  } catch (err) {
    return res.status(500).json({ error: String(err?.message || err) });
  }
}
