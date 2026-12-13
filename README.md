# J.A.R.V.I.S.

Interfaz web de asistente personal con reconocimiento de voz del navegador y respuestas de Gemini.

## Publicación web

GitHub Pages sirve la interfaz desde la raíz del repositorio.

## Conectar la inteligencia artificial

La clave de Gemini no se incluye en el repositorio. El backend está en `worker/index.js` y debe desplegarse como Cloudflare Worker.

1. Crea un Worker en tu cuenta de Cloudflare y pega el contenido de `worker/index.js`.
2. En la configuración del Worker, añade una variable secreta llamada `GEMINI_API_KEY` con tu clave de Google AI Studio. No la publiques ni la pegues en GitHub.
3. Despliega el Worker y copia su dirección HTTPS.
4. En `script.js`, sustituye `PEGA_AQUI_LA_URL_DE_TU_WORKER` por esa dirección.
5. Guarda el cambio en GitHub. GitHub Pages actualizará la web.

El Worker solo acepta peticiones desde el dominio público de esta web. Revisa el uso y los límites de tu proveedor de IA para evitar consumos inesperados.

## Funciones

- Conversación por texto.
- Reconocimiento de voz del navegador cuando está disponible y autorizado.
- Respuestas habladas mediante la voz del dispositivo.
- Historial temporal de la conversación en la sesión actual.
