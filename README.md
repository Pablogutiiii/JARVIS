# J.A.R.V.I.S.

Asistente personal con interfaz web, cuentas de usuario, historial en la nube y aplicación Android.

## Arquitectura actual

- `index.html` es la interfaz web activa. Contiene el chat, el reconocimiento y la síntesis de voz, los ajustes, el inicio de sesión y la conexión con Supabase.
- GitHub Pages publica la interfaz en `https://pablogutiiii.github.io/JARVIS/`.
- Supabase gestiona autenticación, proyectos, conversaciones, mensajes y memoria interna por usuario.
- La interfaz llama al Cloudflare Worker de producción configurado en `index.html`. La clave privada del proveedor de IA debe permanecer en los secretos del Worker, nunca en el repositorio ni en la aplicación.
- `android/` contiene la aplicación Android. La APK se construye en GitHub Actions, sin Android Studio ni Linux en el Chromebook.

## Importante: archivos antiguos

`script.js` y `style.css` pertenecen a un prototipo anterior y no se cargan desde la página actual.

`worker/index.js` y `worker/wrangler.toml` son una plantilla antigua de Gemini. No representan el Worker de producción actual y **no deben desplegarse encima de `jarvis-ai`**. El Worker activo se administra por separado en Cloudflare. Antes de cambiar el backend hay que sincronizar su código real con este repositorio.

## Desarrollo y comprobaciones

1. Edita `index.html` para los cambios de la interfaz web.
2. Los cambios se publican mediante GitHub Pages.
3. Los cambios de `android/` activan la compilación Android.
4. La compilación comprueba la sintaxis del JavaScript integrado y genera `app-debug.apk` como artefacto descargable.

## Estado de sincronización

Las conversaciones y los proyectos se guardan en Supabase y se comparten al iniciar sesión con la misma cuenta. Las preferencias locales de voz, velocidad, tono y tema todavía se guardan por dispositivo; la sincronización de esos ajustes entre web y Android queda pendiente.

La memoria se usa internamente para aportar contexto, pero no se muestra en la interfaz.

## Seguridad

- La clave de Supabase que aparece en el cliente es una clave publicable, no una clave `service_role`.
- Las tablas privadas deben mantener RLS y políticas vinculadas a `auth.uid()`.
- El micrófono de Android solo se concede al origen HTTPS de JARVIS.
- El selector de contactos abre la agenda del sistema y solo devuelve el contacto que el usuario elige.
