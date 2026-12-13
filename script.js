// J.A.R.V.I.S. — interfaz, voz y conexión segura con la IA.
// La clave de Gemini NUNCA se guarda en este archivo.
// Cuando despliegues el Worker, pega aquí su URL pública.
const API_URL = "PEGA_AQUI_LA_URL_DE_TU_WORKER";

const responseBox = document.getElementById("response");
const mainTitle = document.getElementById("mainTitle");
const orbButton = document.getElementById("orbButton");
const systemStatus = document.getElementById("systemStatus");
const hint = document.getElementById("hint");
const conversationBox = document.getElementById("conversation");
const chatForm = document.getElementById("chatForm");
const messageInput = document.getElementById("messageInput");
const sendButton = document.getElementById("sendButton");

const SpeechRecognition = window.SpeechRecognition || window.webkitSpeechRecognition;
let recognition = null;
let listening = false;
let speaking = false;
let recognitionActive = false;
let restartTimer = null;
let voices = [];
let busy = false;
const history = [];

function setStatus(text) {
  systemStatus.textContent = text;
}

function loadVoices() {
  voices = window.speechSynthesis ? window.speechSynthesis.getVoices() : [];
}
if ("speechSynthesis" in window) {
  loadVoices();
  window.speechSynthesis.onvoiceschanged = loadVoices;
}

function selectSpanishVoice() {
  loadVoices();
  const spanish = voices.filter(v => v.lang && v.lang.toLowerCase().startsWith("es"));
  return spanish.find(v => /es-es/i.test(v.lang)) || spanish[0] || null;
}

function addMessage(role, text) {
  const welcome = conversationBox.querySelector(".welcome");
  if (welcome) welcome.remove();
  const item = document.createElement("div");
  item.className = "message " + (role === "user" ? "user" : "assistant");
  item.textContent = text;
  conversationBox.appendChild(item);
  conversationBox.scrollTop = conversationBox.scrollHeight;
}

function showAssistant(text) {
  responseBox.textContent = text;
  addMessage("assistant", text);
}

async function askJarvis(text) {
  const prompt = String(text || "").trim();
  if (!prompt || busy) return;
  if (API_URL === "PEGA_AQUI_LA_URL_DE_TU_WORKER") {
    const message = "La interfaz ya está lista, pero falta conectar el servidor seguro de inteligencia artificial.";
    responseBox.textContent = message;
    addMessage("assistant", message);
    return;
  }

  busy = true;
  sendButton.disabled = true;
  responseBox.textContent = "PROCESANDO CONSULTA...";
  setStatus("CONECTANDO CON LA IA");
  history.push({ role: "user", parts: [{ text: prompt }] });
  addMessage("user", prompt);

  try {
    const res = await fetch(API_URL, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ contents: history.slice(-12) })
    });
    const data = await res.json();
    if (!res.ok) throw new Error(data.error || "No se pudo obtener una respuesta.");
    const answer = String(data.reply || "").trim();
    if (!answer) throw new Error("La IA no ha devuelto texto.");
    history.push({ role: "model", parts: [{ text: answer }] });
    showAssistant(answer);
    if (listening) speak(answer);
  } catch (error) {
    history.pop();
    const message = "No he podido conectar con la IA. " + (error.message || "Comprueba la conexión.");
    responseBox.textContent = message;
    addMessage("assistant", message);
    setStatus("ERROR DE CONEXIÓN");
    if (listening) scheduleListening();
  } finally {
    busy = false;
    sendButton.disabled = false;
    if (!speaking) setStatus("SISTEMA PREPARADO");
  }
}

function speak(text) {
  if (!("speechSynthesis" in window)) return;
  speaking = true;
  if (recognition && recognitionActive) recognition.abort();
  window.speechSynthesis.cancel();
  const utterance = new SpeechSynthesisUtterance(text);
  utterance.lang = "es-ES";
  utterance.rate = 0.94;
  utterance.pitch = 0.92;
  utterance.volume = 1;
  const voice = selectSpanishVoice();
  if (voice) utterance.voice = voice;
  utterance.onend = () => {
    speaking = false;
    if (listening) scheduleListening();
    else setStatus("SISTEMA PREPARADO");
  };
  utterance.onerror = () => {
    speaking = false;
    if (listening) scheduleListening();
  };
  window.speechSynthesis.speak(utterance);
}

function startListening() {
  if (!recognition || !listening || speaking || busy || recognitionActive) return;
  try { recognition.start(); } catch (_) { /* El navegador puede seguir cerrando la sesión anterior. */ }
}

function scheduleListening() {
  clearTimeout(restartTimer);
  restartTimer = setTimeout(startListening, 900);
}

function startJarvis() {
  if (!recognition) {
    responseBox.textContent = "Este navegador no admite reconocimiento de voz. Puedes escribirme abajo.";
    return;
  }
  listening = true;
  orbButton.classList.add("active");
  orbButton.setAttribute("aria-label", "Desactivar el micrófono");
  mainTitle.textContent = "J.A.R.V.I.S. ACTIVADO";
  hint.textContent = "PULSA LA ESFERA PARA DETENER";
  setStatus("MICRÓFONO ACTIVO");
  responseBox.textContent = "A su servicio. Le escucho.";
  startListening();
}

function stopJarvis() {
  listening = false;
  clearTimeout(restartTimer);
  if (recognition) recognition.abort();
  if ("speechSynthesis" in window) window.speechSynthesis.cancel();
  speaking = false;
  orbButton.classList.remove("active");
  orbButton.setAttribute("aria-label", "Activar el micrófono");
  mainTitle.textContent = "¿En qué puedo ayudarte?";
  hint.textContent = "PULSA LA ESFERA PARA HABLAR";
  setStatus("SISTEMA PREPARADO");
  responseBox.textContent = "Micrófono desactivado. También puedes escribirme.";
}

if (SpeechRecognition) {
  recognition = new SpeechRecognition();
  recognition.lang = "es-ES";
  recognition.continuous = false;
  recognition.interimResults = false;
  recognition.maxAlternatives = 1;
  recognition.onstart = () => {
    recognitionActive = true;
    responseBox.textContent = "TE ESCUCHO...";
  };
  recognition.onresult = event => {
    const spokenText = event.results[0][0].transcript;
    askJarvis(spokenText);
  };
  recognition.onerror = event => {
    if (event.error === "not-allowed" || event.error === "service-not-allowed") {
      listening = false;
      orbButton.classList.remove("active");
      setStatus("MICRÓFONO SIN PERMISO");
      responseBox.textContent = "Necesito permiso para utilizar el micrófono. Puedes escribirme abajo.";
    }
  };
  recognition.onend = () => {
    recognitionActive = false;
    if (listening && !speaking && !busy) scheduleListening();
  };
} else {
  responseBox.textContent = "Reconocimiento de voz no disponible en este navegador. Puedes escribirme abajo.";
}

orbButton.addEventListener("click", () => listening ? stopJarvis() : startJarvis());
chatForm.addEventListener("submit", event => {
  event.preventDefault();
  const text = messageInput.value.trim();
  if (!text || busy) return;
  messageInput.value = "";
  askJarvis(text);
});

setStatus("SISTEMA PREPARADO");
