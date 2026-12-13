
 // ======================================
 // J.A.R.V.I.S. - SISTEMA PRINCIPAL
 // ======================================

const response = document.getElementById("response");
const mainTitle = document.getElementById("mainTitle");

const SpeechRecognition =
  window.SpeechRecognition ||
  window.webkitSpeechRecognition;

let recognition = null;
let listening = false;
let speaking = false;
let recognitionActive = false;
let voices = [];
let restartTimer = null;

// ======================================
// CARGAR VOCES
// ======================================

function loadVoices() {
  voices = window.speechSynthesis.getVoices();
}

loadVoices();

window.speechSynthesis.onvoiceschanged = loadVoices;

// ======================================
// SELECCIONAR VOZ
// ======================================

function selectSpanishVoice() {
  loadVoices();

  const spanishVoices = voices.filter(voice =>
    voice.lang.toLowerCase().startsWith("es")
  );

  const preferredNames = [
    "alvaro",
    "álvaro",
    "jorge",
    "pablo",
    "diego",
    "raul",
    "raúl",
    "enrique",
    "miguel",
    "antonio"
  ];

  const maleVoice = spanishVoices.find(voice =>
    preferredNames.some(name =>
      voice.name.toLowerCase().includes(name)
    )
  );

  return maleVoice ||
    spanishVoices.find(voice =>
      voice.lang.toLowerCase() === "es-es"
    ) ||
    spanishVoices[0] ||
    null;
}

// ======================================
// INICIALIZAR RECONOCIMIENTO
// ======================================

if (SpeechRecognition) {

  recognition = new SpeechRecognition();

  recognition.lang = "es-ES";
  recognition.continuous = false;
  recognition.interimResults = false;
  recognition.maxAlternatives = 1;

  recognition.onstart = function() {
    recognitionActive = true;
    response.textContent = "TE ESCUCHO.";
  };

  recognition.onresult = function(event) {
    const text = event.results[0][0].transcript;

    response.textContent = "HAS DICHO: " + text;

    answerJarvis(text);
  };

  recognition.onerror = function(event) {
    console.error("Error de reconocimiento:", event.error);

    if (
      event.error === "not-allowed" ||
      event.error === "service-not-allowed"
    ) {
      listening = false;
      response.textContent =
        "Necesito permiso para utilizar el micrófono.";
    }
  };

  recognition.onend = function() {
    recognitionActive = false;

    if (listening && !speaking) {
      scheduleListening();
    }
  };

} else {
  response.textContent =
    "Este navegador no admite reconocimiento de voz.";
}

// ======================================
// ACTIVAR / DESACTIVAR
// ======================================

function toggleJarvis() {
  if (listening) {
    stopJarvis();
  } else {
    startJarvis();
  }
}

function startJarvis() {
  if (!recognition) return;

  listening = true;

  mainTitle.textContent = "J.A.R.V.I.S. ACTIVADO";
  response.textContent =
    "A su servicio. Le escucho.";

  startListening();
}

function stopJarvis() {
  listening = false;
  speaking = false;

  clearTimeout(restartTimer);

  if (recognition) {
    recognition.abort();
  }

  window.speechSynthesis.cancel();

  mainTitle.textContent = "¿En qué puedo ayudarte?";
  response.textContent = "JARVIS EN ESPERA.";
}

// ======================================
// ESCUCHAR
// ======================================

function startListening() {
  if (
    !listening ||
    speaking ||
    recognitionActive ||
    !recognition
  ) return;

  try {
    recognition.start();
  } catch (error) {
    console.log("Reconocimiento ocupado:", error);
  }
}

function scheduleListening() {
  clearTimeout(restartTimer);

  restartTimer = setTimeout(() => {
    startListening();
  }, 800);
}

// ======================================
// PROCESAR ÓRDENES
// ======================================

function answerJarvis(text) {
  const command = text.toLowerCase().trim();

  let answer;

  if (command.includes("hola")) {
    answer = "Buenos días. ¿En qué puedo ayudarle?";
  }

  else if (
    command.includes("cómo estás") ||
    command.includes("como estas")
  ) {
    answer =
      "Todos mis sistemas funcionan correctamente. Gracias por preguntar.";
  }

  else if (
    command.includes("quién eres") ||
    command.includes("quien eres")
  ) {
    answer =
      "Soy J.A.R.V.I.S., su asistente personal. Estoy a su servicio.";
  }

  else if (command.includes("gracias")) {
    answer =
      "Siempre a su servicio.";
  }

  else if (
    command.includes("qué puedes hacer") ||
    command.includes("que puedes hacer")
  ) {
    answer =
      "Puedo escuchar sus órdenes y responder a algunas preguntas. Mi conexión de inteligencia artificial todavía está pendiente.";
  }

  else if (
    command.includes("apágate") ||
    command.includes("apagarte") ||
    command.includes("desactívate") ||
    command.includes("desactivarte")
  ) {
    stopJarvis();
    return;
  }

  else {
    answer =
      "Interesante consulta. Todavía estoy esperando mi conexión de inteligencia artificial para responder con mayor precisión.";
  }

  response.textContent = answer;

  speak(answer);
}

// ======================================
// HABLAR
// ======================================

function speak(text) {
  speaking = true;

  if (recognition && recognitionActive) {
    recognition.abort();
  }

  window.speechSynthesis.cancel();

  const speech = new SpeechSynthesisUtterance(text);

  speech.lang = "es-ES";
  speech.rate = 0.92;
  speech.pitch = 0.90;
  speech.volume = 1;

  const selectedVoice = selectSpanishVoice();

  if (selectedVoice) {
    speech.voice = selectedVoice;
  }

  speech.onend = function() {
    speaking = false;

    if (listening) {
      scheduleListening();
    }
  };

  speech.onerror = function(event) {
    console.error("Error de voz:", event.error);

    speaking = false;

    if (listening) {
      scheduleListening();
    }
  };

  window.speechSynthesis.speak(speech);
}
