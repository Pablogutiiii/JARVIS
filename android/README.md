# J.A.R.V.I.S. para Android

Este proyecto crea una aplicación Android que abre la interfaz web oficial de JARVIS dentro de una WebView y prepara un puente nativo limitado para funciones del teléfono.

## Requisitos de compilación

La compilación se realiza en GitHub Actions. No hace falta instalar Android Studio ni Linux en el Chromebook.

## Generar el APK

1. Abre la pestaña **Actions** del repositorio.
2. Selecciona **Build JARVIS Android APK**.
3. Pulsa **Run workflow** y confirma.
4. Cuando termine, abre la ejecución y descarga el artefacto **jarvis-android-debug**.
5. Descomprime el ZIP y encontrarás `app-debug.apk`.

También se inicia una compilación automáticamente al modificar archivos dentro de `android/`.

## Funciones nativas preparadas

- `JarvisAndroid.pickContact()`: abre el selector de contactos de Android. El usuario elige un contacto; la aplicación no solicita permiso para leer toda la agenda.
- `JarvisAndroid.launchApplication(packageName)`: intenta abrir una aplicación instalada a partir de su identificador de paquete.
- `JarvisAndroid.getLaunchableApplications()`: devuelve las aplicaciones que Android permite iniciar.
- El reconocimiento de voz usa la API web cuando está disponible y dispone de una alternativa nativa de Android para WebView. El modo voz vuelve a escuchar tras cada respuesta y se mantiene activo hasta desactivarlo.
- La app solicita permiso de micrófono cuando hace falta; la captura web solo se concede al dominio HTTPS de JARVIS.
- JARVIS declara un `VoiceInteractionService` y una `VoiceInteractionSessionService` para poder aparecer como asistente digital seleccionable en los dispositivos Android compatibles. Al invocarlo mediante el gesto/botón de asistente del sistema, abre la aplicación JARVIS.

## Límite importante: palabra de activación

Esta integración registra JARVIS como asistente del sistema, pero **no implementa todavía la detección permanente de la palabra «Jarvis»**. Android mantiene activo el servicio del asistente seleccionado, pero la detección de una frase personalizada necesita una implementación de hotword compatible con el dispositivo, el servicio de detección y, en algunos casos, hardware DSP o soporte del fabricante. No se deja el micrófono grabando continuamente como solución improvisada.

Por tanto, esta versión permite probar la selección de JARVIS como asistente y su invocación mediante el mecanismo del sistema. No garantiza que responda al decir «Jarvis» con la pantalla apagada.

## Configuración en el teléfono

Después de instalar el APK, abre Ajustes de Android y busca **Aplicaciones predeterminadas** → **Aplicación de asistente digital**. Si JARVIS aparece en la lista, selecciónalo. La ruta exacta puede variar según la versión de Android/HyperOS. Si no aparece, el fabricante puede limitar esta función.

## Seguridad

- La aplicación carga la web oficial mediante HTTPS.
- La navegación dentro de la WebView queda limitada al dominio de GitHub Pages de JARVIS.
- No se solicita acceso general a los contactos.
- La clave privada del proveedor de IA no se incluye en la aplicación.

## Estado actual

La primera versión compilable incluye el selector nativo de aplicaciones instaladas, la gestión del permiso de micrófono y el registro como asistente digital de Android. La compatibilidad real debe probarse en el teléfono. Las preferencias de voz, tema y otros ajustes guardados en `localStorage` siguen siendo locales a cada dispositivo.
