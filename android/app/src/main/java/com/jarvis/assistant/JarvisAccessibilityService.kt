package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Servicio opcional. Solo ejecuta acciones explícitas solicitadas desde JARVIS.
 * No registra, transmite ni almacena el contenido de otras aplicaciones.
 */
class JarvisAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile private var instance: JarvisAccessibilityService? = null
        fun isRunning(): Boolean = instance != null
        fun clickVisibleText(label: String): Boolean = instance?.onMain { it.clickText(label) } ?: false
        fun selectBluetoothDevice(label: String): Int = instance?.onMainInt { it.selectBluetoothDeviceByName(label) } ?: 0
        fun selectWifiNetwork(label: String): Int = instance?.onMainInt { it.selectBluetoothDeviceByName(label) } ?: 0
        fun setFocusedField(text: String): Boolean = instance?.onMain { it.setText(text) } ?: false
        fun scroll(forward: Boolean): Boolean = instance?.onMain { it.scrollScreen(forward) } ?: false
        fun goBack(): Boolean = instance?.onMain { it.performGlobalAction(GLOBAL_ACTION_BACK) } ?: false
        fun openQuickSettings(): Boolean = instance?.onMain {
            if (android.os.Build.VERSION.SDK_INT >= 31) it.performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS) else false
        } ?: false
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private fun onMainInt(action: (JarvisAccessibilityService) -> Int): Int {
        if (Looper.myLooper() == Looper.getMainLooper()) return action(this)
        val latch = CountDownLatch(1)
        var result = 0
        mainHandler.post {
            result = action(this)
            latch.countDown()
        }
        return try {
            if (latch.await(1500, TimeUnit.MILLISECONDS)) result else 0
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            0
        }
    }

    private fun onMain(action: (JarvisAccessibilityService) -> Boolean): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return action(this)
        val latch = CountDownLatch(1)
        var result = false
        mainHandler.post {
            result = action(this)
            latch.countDown()
        }
        return try {
            latch.await(1500, TimeUnit.MILLISECONDS) && result
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun normalize(value: CharSequence?): String =
        value?.toString()?.trim()?.lowercase(Locale("es", "ES"))
            ?.replace(Regex("\\s+"), " ") ?: ""

    private fun clickText(label: String): Boolean {
        val wanted = normalize(label).take(100)
        if (wanted.isBlank()) return false
        // Operaciones de alto impacto requieren intervención manual.
        val blocked = listOf("enviar", "send", "pagar", "payment", "comprar", "buy",
            "eliminar", "borrar", "delete", "publicar", "post", "confirmar",
            "transferir", "transfer", "llamar", "call", "suscribir")
        if (blocked.any { wanted == it || wanted.contains(it) }) return false
        val root = rootInActiveWindow ?: return false
        val nodes = root.findAccessibilityNodeInfosByText(label)
        val target = nodes.firstOrNull { node ->
            val text = normalize(node.text)
            val description = normalize(node.contentDescription)
            val textMatches = text == wanted || text.startsWith("$wanted ") || text.contains(" $wanted ")
            val descriptionMatches = description == wanted || description.startsWith("$wanted ") || description.contains(" $wanted ")
            (textMatches || descriptionMatches) && node.isVisibleToUser && node.isEnabled
        }
        var clickable = target
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent
        val result = clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        nodes.forEach { it.recycle() }
        return result
    }

    /**
     * Selecciona solo la fila del dispositivo cuyo nombre coincide con el solicitado.
     * Devuelve 2 si ya aparece conectado, 1 si se ha pulsado y 0 si no se encuentra.
     */
    private fun selectBluetoothDeviceByName(label: String): Int {
        val wanted = normalize(label).take(80)
        if (wanted.isBlank()) return 0
        val root = rootInActiveWindow ?: return 0
        val nodes = root.findAccessibilityNodeInfosByText(label)
        val target = nodes.firstOrNull { node ->
            val text = normalize(node.text)
            val description = normalize(node.contentDescription)
            (text == wanted || description == wanted ||
                text.startsWith("$wanted ") || description.startsWith("$wanted ")) &&
                node.isVisibleToUser && node.isEnabled
        }
        if (target == null) {
            nodes.forEach { it.recycle() }
            return 0
        }

        var ancestor: AccessibilityNodeInfo? = target
        var context = ""
        repeat(3) {
            if (ancestor != null) {
                context += " " + normalize(ancestor?.text) + " " + normalize(ancestor?.contentDescription)
                val parent = ancestor?.parent
                if (ancestor !== target) ancestor?.recycle()
                ancestor = parent
            }
        }
        val alreadyConnected = context.contains("conectado") || context.contains("connected")
        if (alreadyConnected) {
            nodes.forEach { it.recycle() }
            return 2
        }

        var clickable: AccessibilityNodeInfo? = target
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent
        val clicked = clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        nodes.forEach { it.recycle() }
        return if (clicked) 1 else 0
    }

    private fun setText(text: String): Boolean {
        if (text.length > 2000) return false
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!focused.isEditable || !focused.isFocused || focused.isPassword) return false
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val result = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        focused.recycle()
        return result
    }

    private fun scrollScreen(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = ArrayList<AccessibilityNodeInfo>()
        fun collect(node: AccessibilityNodeInfo) {
            if (node.isScrollable) nodes.add(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let(::collect)
        }
        collect(root)
        val target = nodes.firstOrNull()
        val result = target?.performAction(
            if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        ) == true
        nodes.forEach { it.recycle() }
        return result
    }
}
