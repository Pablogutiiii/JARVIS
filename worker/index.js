// ARCHIVO LEGACY: NO ES EL WORKER DE PRODUCCIÓN ACTUAL.
// Su formato de entrada Gemini no coincide con el contrato que usa index.html.
// No lo despliegues sobre jarvis-ai sin sincronizar primero el backend real de Cloudflare.
const ALLOWED_ORIGIN = "https://pablogutiiii.github.io";
const MODEL = "gemini-2.5-flash";

function json(data, status = 200, origin = ALLOWED_ORIGIN) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Access-Control-Allow-Origin": origin,
      "Access-Control-Allow-Methods": "POST, OPTIONS",
      "Access-Control-Allow-Headers": "Content-Type",
      "Vary": "Origin"
    }
  });
}

export default {
  async fetch(request, env) {
    const origin = request.headers.get("Origin") || "";
    if (origin !== ALLOWED_ORIGIN) return new Response("Forbidden", { status: 403 });

    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: {
          "Access-Control-Allow-Origin": ALLOWED_ORIGIN,
          "Access-Control-Allow-Methods": "POST, OPTIONS",
          "Access-Control-Allow-Headers": "Content-Type",
          "Access-Control-Max-Age": "86400",
          "Vary": "Origin"
        }
      });
    }

    if (request.method !== "POST") return json({ error: "Método no permitido." }, 405);
    if (!env.GEMINI_API_KEY) return json({ error: "Falta configurar la clave de Gemini en el servidor." }, 503);

    try {
      const body = await request.json();
      if (!Array.isArray(body.contents) || body.contents.length === 0 || body.contents.length > 12) {
        return json({ error: "Historial de conversación no válido." }, 400);
      }

      const contents = body.contents.map(item => {
        const role = item.role === "model" ? "model" : "user";
        const text = Array.isArray(item.parts)
          ? item.parts.map(part => typeof part.text === "string" ? part.text : "").join("\n").slice(0, 2000)
          : "";
        return { role, parts: [{ text }] };
      }).filter(item => item.parts[0].text.trim());

      if (!contents.length || contents[contents.length - 1].role !== "user") {
        return json({ error: "Escribe una pregunta antes de enviar." }, 400);
      }

      const endpoint = "https://generativelanguage.googleapis.com/v1beta/models/" +
        MODEL + ":generateContent?key=" + encodeURIComponent(env.GEMINI_API_KEY);

      const upstream = await fetch(endpoint, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          systemInstruction: {
            parts: [{
              text: "Eres J.A.R.V.I.S., un asistente personal útil, claro y educado. Responde siempre en español, de forma natural y concisa. No afirmes que puedes realizar acciones en el dispositivo si no tienes herramientas para ello. Si no sabes algo, dilo con claridad."
            }]
          },
          contents,
          generationConfig: { temperature: 0.7, maxOutputTokens: 700 }
        })
      });

      const result = await upstream.json();
      if (!upstream.ok) {
        return json({ error: "El servicio de IA ha rechazado la petición. Revisa la clave y su configuración." }, 502);
      }

      const reply = (result.candidates?.[0]?.content?.parts || [])
        .map(part => part.text || "")
        .join("\n")
        .trim();

      if (!reply) return json({ error: "La IA no ha generado una respuesta." }, 502);
      return json({ reply });
    } catch (error) {
      return json({ error: "No se ha podido procesar la petición." }, 400);
    }
  }
};
