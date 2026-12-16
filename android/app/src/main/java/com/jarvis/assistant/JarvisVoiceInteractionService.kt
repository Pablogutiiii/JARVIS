package com.jarvis.assistant

import android.service.voice.VoiceInteractionService

/**
 * Servicio ligero que registra JARVIS como asistente digital seleccionable.
 *
 * Android mantiene activo el VoiceInteractionService que el usuario elige.
 * La detección permanente de una frase personalizada requiere soporte de
 * hotword/detector compatible y no se inicia desde este servicio.
 */
class JarvisVoiceInteractionService : VoiceInteractionService()
