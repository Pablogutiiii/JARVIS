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

La clase `JarvisAndroid` expone a la página de JARVIS:

- `JarvisAndroid.pickContact()`: abre el selector de contactos de Android. El usuario elige un contacto; la aplicación no solicita permiso para leer toda la agenda.
- `JarvisAndroid.launchApplication(packageName)`: intenta abrir una aplicación instalada a partir de su identificador de paquete.

Al seleccionar un contacto, la página recibe el resultado mediante `window.onJarvisContactPicked({name, phone})`.

## Seguridad

- La aplicación carga la web oficial mediante HTTPS.
- La navegación dentro de la WebView queda limitada al dominio de GitHub Pages de JARVIS.
- No se solicita acceso general a los contactos.
- La clave privada del proveedor de IA no se incluye en la aplicación.

## Estado actual

Este es el primer esqueleto compilable. La interfaz web se muestra dentro de Android y el puente nativo está preparado, pero todavía falta añadir controles visibles en el chat para seleccionar contactos y solicitar la apertura de aplicaciones. La sincronización de ajustes locales de voz entre navegador y Android también queda pendiente.
