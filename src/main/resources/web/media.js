(function () {
  let vozAutomatica = false;
  let falandoAgora = false;
  let utterAtual = null;
  let callbackFimAtual = null;
  let gravando = false;
  let recognition = null;
  let mediaRecorder = null;
  let audioChunks = [];

  function limparTextoParaFala(texto) {
    return String(texto || "")
      .replace(/[\u{1F300}-\u{1FAFF}]/gu, " ")
      .replace(/[*_`#>|]/g, " ")
      .replace(/\s+/g, " ")
      .trim();
  }

  function atualizarBotoesPararAudio(ativo) {
    const btnGlobal = document.getElementById("btnPararAudio");
    if (btnGlobal) btnGlobal.classList.toggle("hidden", !ativo);
  }

  function pararFala() {
    falandoAgora = false;
    utterAtual = null;
    try {
      if ("speechSynthesis" in window) {
        window.speechSynthesis.cancel();
      }
    } catch (_) {
      // ignora erro de sintese no navegador
    }
    atualizarBotoesPararAudio(false);
    if (typeof callbackFimAtual === "function") {
      const cb = callbackFimAtual;
      callbackFimAtual = null;
      cb();
    }
  }

  function setVozAutomatica(ativo) {
    vozAutomatica = !!ativo;
    if (!vozAutomatica) {
      pararFala();
    }
    const ico = document.getElementById("icoVozAuto");
    if (ico) {
      if (window.SazonaliseiIcons) {
        ico.innerHTML = window.SazonaliseiIcons.svg(vozAutomatica ? "volume" : "volumeOff", 16);
      } else {
        ico.textContent = vozAutomatica ? "Som" : "Mudo";
      }
    }
    const btn = document.getElementById("btnToggleVozAuto");
    if (btn) {
      btn.setAttribute("aria-pressed", String(vozAutomatica));
      btn.title = vozAutomatica ? "Leitura automática ligada (clique para desligar)" : "Leitura automática desligada";
    }
  }

  function isVozAutomatica() {
    return vozAutomatica;
  }

  function isFalando() {
    return falandoAgora || ("speechSynthesis" in window && window.speechSynthesis.speaking);
  }

  function falarTexto(texto, callbacks) {
    const limpo = limparTextoParaFala(texto);
    if (!limpo || !("speechSynthesis" in window)) {
      if (callbacks && typeof callbacks.onSpeechEnd === "function") callbacks.onSpeechEnd();
      return;
    }
    try {
      pararFala();
      const utt = new SpeechSynthesisUtterance(limpo);
      utterAtual = utt;
      callbackFimAtual = callbacks && typeof callbacks.onSpeechEnd === "function" ? callbacks.onSpeechEnd : null;
      utt.lang = "pt-BR";
      utt.rate = 0.98;
      const vozes = window.speechSynthesis.getVoices();
      const ptBr = vozes.find((v) => v.lang && v.lang.toLowerCase().startsWith("pt-br"));
      if (ptBr) utt.voice = ptBr;

      utt.onstart = () => {
        falandoAgora = true;
        atualizarBotoesPararAudio(true);
        if (callbacks && typeof callbacks.onSpeechStart === "function") callbacks.onSpeechStart();
      };
      const finalizar = () => {
        if (utterAtual && utterAtual !== utt) return;
        falandoAgora = false;
        utterAtual = null;
        atualizarBotoesPararAudio(false);
        const cb = callbackFimAtual;
        callbackFimAtual = null;
        if (cb) cb();
      };
      utt.onend = finalizar;
      utt.onerror = finalizar;
      window.speechSynthesis.speak(utt);
    } catch (_) {
      falandoAgora = false;
      utterAtual = null;
      atualizarBotoesPararAudio(false);
      if (callbacks && typeof callbacks.onSpeechEnd === "function") callbacks.onSpeechEnd();
    }
  }

  function iniciarCapturaVoz({ aoTranscrever, aoAudioPronto, aoEstado }) {
    const SpeechRec = window.SpeechRecognition || window.webkitSpeechRecognition;
    if (SpeechRec) {
      if (gravando && recognition) {
        recognition.stop();
        return;
      }
      recognition = new SpeechRec();
      recognition.lang = "pt-BR";
      recognition.interimResults = false;
      recognition.maxAlternatives = 1;

      gravando = true;
      aoEstado(true, "Ouvindo você falar...");

      recognition.onresult = (event) => {
        const texto = event.results?.[0]?.[0]?.transcript || "";
        if (texto.trim()) aoTranscrever(texto.trim());
      };
      recognition.onerror = () => {
        aoEstado(false, "Não consegui ouvir. Tente novamente ou digite.");
      };
      recognition.onend = () => {
        gravando = false;
        aoEstado(false, null);
      };
      recognition.start();
      return;
    }

    // Fallback via MediaRecorder -> /api/chat/audio
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      const inseguro = location.protocol === "http:" && location.hostname !== "localhost" && location.hostname !== "127.0.0.1";
      aoEstado(false, inseguro
        ? "No celular, o navegador bloqueia o microfone em HTTP (" + location.host + "). Use HTTPS ou acesse via localhost no PC."
        : "Microfone não suportado neste navegador.");
      return;
    }

    if (gravando && mediaRecorder) {
      mediaRecorder.stop();
      return;
    }

    navigator.mediaDevices.getUserMedia({ audio: true }).then((stream) => {
      audioChunks = [];
      mediaRecorder = new MediaRecorder(stream);
      gravando = true;
      aoEstado(true, "Gravando áudio... toque novamente para parar.");

      mediaRecorder.ondataavailable = (e) => {
        if (e.data && e.data.size > 0) audioChunks.push(e.data);
      };
      mediaRecorder.onstop = () => {
        gravando = false;
        stream.getTracks().forEach((t) => t.stop());
        const blob = new Blob(audioChunks, { type: mediaRecorder.mimeType || "audio/webm" });
        const reader = new FileReader();
        reader.onloadend = () => aoAudioPronto(reader.result, blob.type || "audio/webm");
        reader.readAsDataURL(blob);
        aoEstado(false, null);
      };
      mediaRecorder.start();
    }).catch(() => {
      gravando = false;
      aoEstado(false, "Permissão de microfone negada.");
    });
  }

  function lerArquivoImagemBase64(file, callback) {
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => callback(reader.result, file.type || "image/jpeg");
    reader.readAsDataURL(file);
  }

  window.SazonaliseiMedia = {
    setVozAutomatica,
    isVozAutomatica,
    isFalando,
    falarTexto,
    pararFala,
    iniciarCapturaVoz,
    lerArquivoImagemBase64
  };
})();
