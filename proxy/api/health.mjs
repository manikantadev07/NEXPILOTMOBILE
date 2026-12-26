/**
 * Vercel Serverless Function: GET /api/health (also rewritten from /health via vercel.json)
 */
export default function handler(_req, res) {
  return res.status(200).json({
    ok: true,
    service: "nexpilot-proxy",
    geminiConfigured: Boolean(process.env.GEMINI_API_KEY),
    openAiConfigured: Boolean(process.env.OPENAI_API_KEY),
  });
}
