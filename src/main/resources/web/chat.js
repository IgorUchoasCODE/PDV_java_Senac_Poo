(function () {
  const SESSAO = "web-principal";
  let imagemPendente = null;
  let aoAtualizarDados = () => {};
  let aoAbrirChatView = () => {};
  let provedorAtualId = "";
  let provedorAtualNome = "Assistente";
  let saudacaoInicialExibida = false;

  const MOUTH_PATHS = {
    idle: "M41 64 Q50 69 59 64",
    happy: "M38 62 Q50 73 62 62",
    thinking: "M43 65 Q50 64 57 66",
    listening: "M42 64 Q50 67 58 64",
    speaking: "M42 63 Q50 72 58 63 Q50 60 42 63",
    alert: "M41 66 Q50 63 59 66",
    error: "M40 68 Q50 61 60 68"
  };

  function normalizarProvedorLabel(id, nome) {
    const low = String(id || nome || "").toLowerCase();
    if (low.includes("antigravity") || low.includes("agy")) return { cls: "prov-gemini", label: nome || "Antigravity CLI" };
    if (low.includes("gemini")) return { cls: "prov-gemini", label: nome || "Google Gemini" };
    if (low.includes("japiim") || low.includes("openai")) return { cls: "prov-japiim", label: nome || "Japiim Bemol" };
    return { cls: "", label: nome || "Assistente Local" };
  }

  function setAvatarState(estado, provedorId, provedorNome, textoStatus) {
    const est = MOUTH_PATHS[estado] ? estado : "idle";
    if (provedorId) provedorAtualId = provedorId;
    if (provedorNome) provedorAtualNome = provedorNome;

    const box = document.getElementById("iaAvatarBox");
    if (box) {
      box.classList.remove(
        "avatar-idle", "avatar-listening", "avatar-thinking",
        "avatar-speaking", "avatar-happy", "avatar-alert", "avatar-error"
      );
      box.classList.add("avatar-" + est);
    }

    const mouth = document.getElementById("avatarMouth");
    if (mouth) {
      mouth.setAttribute("d", MOUTH_PATHS[est] || MOUTH_PATHS.idle);
    }

    const badge = document.getElementById("avatarProvedorBadge");
    if (badge) {
      const info = normalizarProvedorLabel(provedorAtualId, provedorAtualNome);
      badge.className = "provider-pill" + (info.cls ? " " + info.cls : "");
      badge.textContent = info.label;
    }

    const statusEl = document.getElementById("avatarStatusTexto");
    if (statusEl && textoStatus) {
      statusEl.textContent = textoStatus;
    }
  }

  function falarComAvatar(texto) {
    if (!texto) return;
    window.SazonaliseiMedia.falarTexto(texto, {
      onSpeechStart: () => setAvatarState("speaking", null, null, "Lendo a resposta em voz alta..."),
      onSpeechEnd: () => setAvatarState("idle", null, null, "Pronto para ajudar no que precisar.")
    });
  }

  function moeda(v) {
    return Number(v || 0).toLocaleString("pt-BR", { style: "currency", currency: "BRL" });
  }

  function escapeHtml(str) {
    return String(str || "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function formatarLinhaChatHtml(linhaEscapada) {
    return linhaEscapada
      .replace(/^(#\d+)\b/, '<span class="chat-id-pill">$1</span>')
      .replace(/(R\$\s*-?\d+(?:[.,]\d{1,4})?)/g, '<strong class="chat-money">$1</strong>')
      .replace(/(\[(?:Alerta|Erro)\][^\n|]*)/g, '<span class="chat-warn-pill">$1</span>')
      .replace(/\((Sem estoque)\)/gi, '<span class="chat-muted-pill">$1</span>');
  }

  function renderizarTextoChat(el, texto) {
    const normalizado = String(texto || "")
      .replace(/\r\n/g, "\n")
      .replace(/⚠️|⚠/g, "[Alerta]")
      .replace(/❌/g, "[Erro]")
      .replace(/✅|✔/g, "-")
      .replace(/:\s+(?=#\d+\b|\d+[.)]\s+|•\s+|-\s+)/g, ":\n")
      .replace(/\s+(?=#\d+\s*-\s+)/g, "\n")
      .replace(/\s+(?=(?:Nota|Lote|Produto|Cliente|Fornecedor|Pessoa|Item)\s+#\d+\b)/g, "\n")
      .replace(/\s+•\s+/g, "\n• ");
    const linhas = normalizado.split("\n");
    const html = [];
    for (const raw of linhas) {
      const l = raw.trim();
      if (!l) {
        html.push('<div class="chat-spacer"></div>');
        continue;
      }
      const esc = escapeHtml(l);
      const ehItem = /^(?:#\d+\b|•\s+|-\s+|\*\s+|\d+[.)]\s+|(?:Nota|Lote|Produto|Cliente|Fornecedor|Pessoa|Item)\s+#\d+\b)/.test(l);
      if (ehItem) {
        const semMarcador = l.replace(/^(?:•|-|\*)\s+/, "");
        html.push(`<div class="chat-list-item">${formatarLinhaChatHtml(escapeHtml(semMarcador))}</div>`);
      } else if (l.endsWith(":") && l.length <= 90) {
        html.push(`<div class="chat-list-title">${esc}</div>`);
      } else {
        html.push(`<div class="chat-line">${formatarLinhaChatHtml(esc)}</div>`);
      }
    }
    el.innerHTML = html.join("");
  }

  function icon(name, size) {
    return window.SazonaliseiIcons ? window.SazonaliseiIcons.svg(name, size || 15) : "";
  }

  function atualizarIconsEstaticos() {
    const btnFoto = document.getElementById("btnFotoChat");
    if (btnFoto) btnFoto.innerHTML = `${icon("camera", 15)} <span>Foto</span>`;
    const btnVoz = document.getElementById("btnVozChat");
    if (btnVoz && !btnVoz.classList.contains("recording")) {
      btnVoz.innerHTML = `${icon("mic", 15)} <span>Falar</span>`;
    }
    const btnParar = document.getElementById("btnPararAudio");
    if (btnParar) btnParar.innerHTML = `${icon("stop", 15)} <span>Parar áudio</span>`;
  }

  function initChat(onDadosAtualizados, onAbrirChat) {
    aoAtualizarDados = onDadosAtualizados || (() => {});
    aoAbrirChatView = onAbrirChat || (() => {});
    atualizarIconsEstaticos();

    document.getElementById("btnAbrirChat").addEventListener("click", () => abrirChat(true));
    document.getElementById("btnEnviarChat").addEventListener("click", enviarDigitado);
    document.getElementById("chatInput").addEventListener("keydown", (e) => {
      if (e.key === "Enter" && !e.shiftKey) {
        e.preventDefault();
        enviarDigitado();
      }
    });

    document.querySelectorAll(".chip-btn[data-prompt]").forEach((btn) => {
      btn.addEventListener("click", () => enviarMensagem(btn.dataset.prompt));
    });

    document.getElementById("chipLerFotoNota").addEventListener("click", () => {
      document.getElementById("inputFotoChat").click();
    });

    document.getElementById("btnFotoChat").addEventListener("click", () => {
      document.getElementById("inputFotoChat").click();
    });

    const btnParar = document.getElementById("btnPararAudio");
    if (btnParar) {
      btnParar.addEventListener("click", () => {
        window.SazonaliseiMedia.pararFala();
        setAvatarState("idle", null, null, "Leitura em voz alta interrompida.");
      });
    }

    document.getElementById("btnToggleResumo").addEventListener("click", (e) => {
      if (e.target && e.target.id === "btnAtualizarResumoChat") return;
      const body = document.getElementById("resumoInicialConteudo");
      const lbl = document.getElementById("lblToggleResumo");
      const oculto = body.classList.toggle("hidden");
      lbl.textContent = oculto ? "Ver detalhes" : "Ocultar";
    });

    document.getElementById("btnAtualizarResumoChat").addEventListener("click", (e) => {
      e.stopPropagation();
      carregarResumoInicial(true);
    });

    document.getElementById("inputFotoChat").addEventListener("change", (e) => {
      const file = e.target.files?.[0];
      if (!file) return;
      window.SazonaliseiMedia.lerArquivoImagemBase64(file, (dataUrl, mime) => {
        imagemPendente = { base64: dataUrl, mimeType: mime };
        document.getElementById("imgPreviewThumb").src = dataUrl;
        document.getElementById("chatPreviewImagem").classList.remove("hidden");
        setAvatarState("happy", null, null, "Foto carregada. Escolha abaixo o que deseja extrair dela.");
        abrirChat(true);
      });
      e.target.value = "";
    });

    document.querySelectorAll(".image-mode-buttons [data-img-modo]").forEach((btn) => {
      btn.addEventListener("click", () => enviarImagemComModo(btn.dataset.imgModo));
    });
    document.getElementById("btnCancelarImagem").addEventListener("click", limparPreviewImagem);

    document.getElementById("btnVozChat").addEventListener("click", () => {
      const btn = document.getElementById("btnVozChat");
      window.SazonaliseiMedia.iniciarCapturaVoz({
        aoEstado: (ativo, aviso) => {
          btn.classList.toggle("recording", ativo);
          btn.innerHTML = ativo
            ? `${icon("stop", 15)} <span>Parar</span>`
            : `${icon("mic", 15)} <span>Falar</span>`;
          if (ativo) {
            setAvatarState("listening", null, null, aviso || "Estou ouvindo você...");
          } else {
            setAvatarState("idle", null, null, "Pronto para ajudar.");
            if (aviso) window.SazonaliseiToast(aviso);
          }
        },
        aoTranscrever: (texto) => enviarMensagem(texto),
        aoAudioPronto: (base64, mimeType) => enviarAudio(base64, mimeType)
      });
    });

    carregarBandeja();
    carregarResumoInicial(false);
    initBalaoConsulta();
  }

  function atualizarRostoClimatico(climaRio) {
    const wrap = document.getElementById("floatAvatarWrap");
    const svgEl = document.getElementById("floatAvatarSvg");
    const lbl = document.getElementById("floatClimaLabel");
    if (!wrap || !svgEl) return;
    const temp = Number(climaRio?.tempMedia ?? 27);
    const chuva = Number(climaRio?.chuvaMm ?? 0);
    wrap.classList.remove("clima-quente", "clima-frio", "clima-chuva");
    const gotas = svgEl.querySelectorAll(".suor-gota");
    const skin = svgEl.querySelector(".float-face-skin");
    const blush = svgEl.querySelectorAll(".float-face-blush");
    const mouth = svgEl.querySelector(".float-mouth");

    if (temp >= 29) {
      wrap.classList.add("clima-quente");
      gotas.forEach((g) => g.classList.remove("hidden"));
      if (skin) skin.setAttribute("fill", "#f5c2a8");
      blush.forEach((b) => { b.setAttribute("fill", "#e0533c"); b.setAttribute("opacity", "0.55"); });
      if (mouth) mouth.setAttribute("d", "M24 43 Q32 39 40 43");
      if (lbl) lbl.textContent = `${temp.toFixed(0)}°C • Calor forte`;
    } else if (temp < 24) {
      wrap.classList.add("clima-frio");
      gotas.forEach((g) => g.classList.add("hidden"));
      if (skin) skin.setAttribute("fill", "#e3edf7");
      blush.forEach((b) => { b.setAttribute("fill", "#6fa8dc"); b.setAttribute("opacity", "0.45"); });
      if (mouth) mouth.setAttribute("d", "M24 43 Q28 40 32 43 Q36 46 40 43");
      if (lbl) lbl.textContent = `${temp.toFixed(0)}°C • Friagem`;
    } else if (chuva >= 5) {
      wrap.classList.add("clima-chuva");
      gotas.forEach((g) => g.classList.remove("hidden"));
      if (skin) skin.setAttribute("fill", "#f2d8c2");
      blush.forEach((b) => { b.setAttribute("fill", "#e58c73"); b.setAttribute("opacity", "0.28"); });
      if (mouth) mouth.setAttribute("d", "M24 41 Q32 46 40 41");
      if (lbl) lbl.textContent = `${temp.toFixed(0)}°C • Chuva`;
    } else {
      gotas.forEach((g) => g.classList.add("hidden"));
      if (skin) skin.setAttribute("fill", "#f7d7b5");
      blush.forEach((b) => { b.setAttribute("fill", "#e58c73"); b.setAttribute("opacity", "0.35"); });
      if (mouth) mouth.setAttribute("d", "M24 41 Q32 47 40 41");
      if (lbl) lbl.textContent = `${temp.toFixed(0)}°C • Ameno`;
    }
  }

  function initBalaoConsulta() {
    const fab = document.getElementById("btnFloatChatFab");
    const panel = document.getElementById("floatChatPanel");
    const btnClose = document.getElementById("btnFecharFloatChat");
    const form = document.getElementById("floatChatForm");
    const input = document.getElementById("floatChatInput");
    const msgs = document.getElementById("floatChatMsgs");
    if (!fab || !panel || !form) return;

    fab.addEventListener("click", () => {
      panel.classList.toggle("hidden");
      if (!panel.classList.contains("hidden") && input) input.focus();
    });
    if (btnClose) btnClose.addEventListener("click", () => panel.classList.add("hidden"));

    form.addEventListener("submit", async (ev) => {
      ev.preventDefault();
      const texto = (input?.value || "").trim();
      if (!texto) return;
      input.value = "";
      const uDiv = document.createElement("div");
      uDiv.className = "float-msg float-msg-user";
      uDiv.textContent = texto;
      msgs.appendChild(uDiv);

      const loadDiv = document.createElement("div");
      loadDiv.className = "float-msg float-msg-ai";
      loadDiv.textContent = "Consultando dados...";
      msgs.appendChild(loadDiv);
      msgs.scrollTop = msgs.scrollHeight;

      try {
        const r = await fetch("/api/chat/texto", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ mensagem: texto, sessao: SESSAO, somenteConsulta: true })
        });
        const d = await r.json();
        renderizarTextoChat(loadDiv, d.resposta || d.mensagem || "Sem resposta no momento.");
      } catch (e) {
        loadDiv.textContent = "Não consegui consultar agora.";
      }
      msgs.scrollTop = msgs.scrollHeight;
    });
  }

  function abrirChat(abrir) {
    if (abrir) aoAbrirChatView();
  }

  function limparPreviewImagem() {
    imagemPendente = null;
    document.getElementById("chatPreviewImagem").classList.add("hidden");
    setAvatarState("idle", null, null, "Pronto para ajudar.");
  }

  async function carregarResumoInicial(forcarAviso) {
    try {
      const r = await fetch("/api/resumo-inicial");
      const d = await r.json();
      renderizarResumoInicial(d);
      if (forcarAviso) window.SazonaliseiToast("Resumo inicial atualizado.");
    } catch (_) {
      setAvatarState("alert", null, null, "Resumo offline no momento. Você ainda pode conversar normalmente.");
    }
  }

  function renderizarResumoInicial(d) {
    if (!d) return;
    atualizarRostoClimatico(d.climaRio);
    if (d.provedorId || d.provedorNome) {
      setAvatarState("idle", d.provedorId, d.provedorNome, "Pronto para atender. Pergunte, fale ou envie uma foto.");
    }

    const loc = d.localizacaoAtual || {};
    const c = d.climaRio || {};
    const k = d.kpis || {};

    const saudacaoEl = document.getElementById("resumoSaudacao");
    if (saudacaoEl) {
      saudacaoEl.textContent = `${d.saudacao || "Olá"}! Resumo de Hoje (${d.dataHoraAtual || ""})`;
    }

    const locTxt = [loc.logradouro, loc.bairro, `${loc.cidade || c.cidade || "Manaus"}/${loc.uf || c.uf || "AM"}`]
      .filter(Boolean).join(" — ");
    const coords = (loc.latitude != null && loc.longitude != null)
      ? ` (${Number(loc.latitude).toFixed(3)}, ${Number(loc.longitude).toFixed(3)})` : "";
    const locEl = document.getElementById("resumoLocalizacao");
    if (locEl) locEl.textContent = locTxt + coords;

    const climaIcon = c.estadoClima === "CHUVOSO" ? "cloudRain" : "sun";
    const climaEl = document.getElementById("resumoClimaAtual");
    if (climaEl) {
      climaEl.innerHTML = `${icon(climaIcon, 15)} ${escapeHtml(String(c.tempMedia ?? "--"))}°C (${escapeHtml(c.tituloClima || "Local")}) • ${escapeHtml(c.statusRio || "Rio normal")}`;
    }

    const pillEl = document.getElementById("climaPillTexto");
    if (pillEl) {
      pillEl.innerHTML = `${icon("mapPin", 14)} ${escapeHtml(loc.cidade || c.cidade || "Manaus")}/${escapeHtml(loc.uf || c.uf || "AM")} • ${escapeHtml(String(c.tempMedia ?? "--"))}°C`;
    }

    const compactaEl = document.getElementById("resumoLinhaCompacta");
    if (compactaEl) {
      compactaEl.textContent = `${loc.cidade || c.cidade || "Manaus"} (${c.tempMedia ?? "--"}°C) • Hoje: ${moeda(k.faturamentoHoje)} • ${k.alertasEstoque || 0} alerta(s)`;
    }

    const caixaEl = document.getElementById("resumoCaixaHoje");
    if (caixaEl) {
      caixaEl.textContent = `Hoje: ${moeda(k.faturamentoHoje)} • Lucro 30d: ${moeda(k.lucro30d)} • ${k.alertasEstoque || 0} alerta(s) estoque`;
    }

    // Previsao dos proximos dias
    const prevStrip = document.getElementById("resumoPrevisaoStrip");
    if (prevStrip) {
      prevStrip.innerHTML = "";
      const dias = d.previsaoDias || [];
      if (dias.length === 0) {
        prevStrip.innerHTML = '<small class="status-text">Previsão dos próximos dias indisponível agora.</small>';
      } else {
        dias.slice(0, 5).forEach((p) => {
          const item = document.createElement("div");
          item.className = "forecast-day";
          item.innerHTML = `
            <strong>${escapeHtml(p.diaSemana || p.data)}</strong>
            <div>${p.tempMin}° / ${p.tempMax}°C</div>
            <small>${escapeHtml(p.condicao || "")} (${p.chuvaMm ?? 0}mm)</small>
          `;
          prevStrip.appendChild(item);
        });
      }
    }

    // Eventos proximos
    const evBox = document.getElementById("resumoEventosMini");
    if (evBox) {
      evBox.innerHTML = "";
      const eventos = (d.eventosProximos || []).slice(0, 3);
      eventos.forEach((ev) => {
        const row = document.createElement("div");
        row.className = "event-mini-item";
        const dist = ev.distanciaKm != null ? ` (${ev.distanciaKm} km)` : "";
        row.innerHTML = `
          <span>${icon("calendar", 14)} <strong>${escapeHtml(ev.nome)}</strong> — ${escapeHtml(ev.dataHorario || "")} • ${icon("mapPin", 14)} ${escapeHtml(ev.localNome || ev.bairro || ev.cidadeUf || "")}${dist}</span>
        `;
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "btn-soft btn-sm";
        btn.textContent = "Sugerir estoque";
        btn.onclick = () => enviarMensagem(`Como preparar meu estoque para o evento "${ev.nome}" em ${ev.localNome || ev.cidadeUf}?`);
        row.appendChild(btn);
        evBox.appendChild(row);
      });
    }

    // Alertas resumidos
    const alBox = document.getElementById("resumoAlertasMini");
    if (alBox) {
      alBox.innerHTML = "";
      (d.alertas || []).slice(0, 2).forEach((al) => {
        const row = document.createElement("div");
        row.className = "event-mini-item";
        row.innerHTML = `<span>${icon("alert", 14)} <strong>${escapeHtml(al.titulo)}:</strong> ${escapeHtml(al.fato)}</span>`;
        alBox.appendChild(row);
      });
    }

    // Mensagem inicial limpa no historico apenas uma vez
    if (!saudacaoInicialExibida) {
      saudacaoInicialExibida = true;
      const boxMsg = document.getElementById("chatMensagens");
      if (boxMsg && boxMsg.children.length === 0) {
        const evTop = (d.eventosProximos || [])[0];
        const evTexto = evTop
          ? ` Próximo evento: ${evTop.nome} (${evTop.localNome || evTop.cidadeUf || ""}).`
          : "";
        adicionarBalao(
          "ai",
          `${d.saudacao || "Olá"}! Estou acompanhando ${loc.cidade || c.cidade || "Manaus"}/${loc.uf || c.uf || "AM"} (${c.tempMedia ?? "--"}°C, ${c.statusRio || "rio normal"}).` +
          ` Hoje você registrou ${moeda(k.faturamentoHoje)} em vendas (${k.alertasEstoque || 0} alertas no estoque).${evTexto}\n` +
          `Escreva, dite no microfone ou envie a foto de uma nota — as operações preparadas aparecem na Bandeja abaixo antes de salvar.`
        );
      }
    }
  }

  function adicionarBalao(tipo, texto, failoverInfo) {
    const box = document.getElementById("chatMensagens");
    if (!box) return;
    const div = document.createElement("div");
    div.className = "msg-bubble " + (tipo === "user" ? "msg-user" : "msg-ai");

    if (failoverInfo) {
      const tag = document.createElement("div");
      tag.className = "msg-failover-note";
      tag.innerHTML = `${icon("refresh", 13)} ${escapeHtml(failoverInfo)}`;
      div.appendChild(tag);
    }

    const bodyTxt = document.createElement("div");
    bodyTxt.className = "msg-body-rich";
    if (tipo === "ai") {
      renderizarTextoChat(bodyTxt, texto);
    } else {
      bodyTxt.textContent = texto;
    }
    div.appendChild(bodyTxt);

    if (tipo === "ai" && texto) {
      const actions = document.createElement("div");
      actions.className = "msg-actions";
      const btnOuvir = document.createElement("button");
      btnOuvir.type = "button";
      btnOuvir.className = "btn-soft btn-sm";
      btnOuvir.innerHTML = `${icon("volume", 14)} <span>Ouvir</span>`;
      btnOuvir.addEventListener("click", () => {
        if (window.SazonaliseiMedia.isFalando() && btnOuvir.dataset.falando === "1") {
          window.SazonaliseiMedia.pararFala();
          return;
        }
        document.querySelectorAll(".msg-actions button[data-falando='1']").forEach((b) => {
          b.dataset.falando = "0";
          b.innerHTML = `${icon("volume", 14)} <span>Ouvir</span>`;
        });
        btnOuvir.dataset.falando = "1";
        btnOuvir.innerHTML = `${icon("stop", 14)} <span>Parar áudio</span>`;
        window.SazonaliseiMedia.falarTexto(texto, {
          onSpeechStart: () => setAvatarState("speaking", null, null, "Lendo a resposta em voz alta..."),
          onSpeechEnd: () => {
            btnOuvir.dataset.falando = "0";
            btnOuvir.innerHTML = `${icon("volume", 14)} <span>Ouvir</span>`;
            setAvatarState("idle", null, null, "Pronto para ajudar no que precisar.");
          }
        });
      });
      actions.appendChild(btnOuvir);
      div.appendChild(actions);
    }
    box.appendChild(div);
    box.scrollTop = box.scrollHeight;
  }

  async function enviarDigitado() {
    const input = document.getElementById("chatInput");
    const txt = (input.value || "").trim();
    if (!txt) return;
    input.value = "";
    await enviarMensagem(txt);
  }

  async function enviarMensagem(texto) {
    abrirChat(true);
    adicionarBalao("user", texto);
    setAvatarState("thinking", null, null, "Pensando e consultando sua loja...");
    try {
      const resp = await fetch("/api/chat/texto", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ mensagem: texto, sessao: SESSAO })
      });
      const data = await resp.json();
      tratarRetornoChat(data);
    } catch (e) {
      setAvatarState("error", null, null, "Falha de comunicação com o servidor local.");
      adicionarBalao("ai", "Não consegui falar com o servidor agora.");
    }
  }

  async function enviarAudio(base64, mimeType) {
    abrirChat(true);
    adicionarBalao("user", "[Áudio enviado]");
    setAvatarState("thinking", null, null, "Ouvindo e transcrevendo seu áudio...");
    try {
      const resp = await fetch("/api/chat/audio", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ base64, mimeType, sessao: SESSAO })
      });
      const data = await resp.json();
      tratarRetornoChat(data);
    } catch (e) {
      setAvatarState("error", null, null, "Não consegui processar o áudio.");
      adicionarBalao("ai", "Não consegui processar o áudio.");
    }
  }

  async function enviarImagemComModo(modo) {
    if (!imagemPendente) return;
    const labels = {
      nota_compra: "[Foto] Ler nota de compra",
      cadastrar_produto: "[Foto] Cadastrar produto",
      anotacao_venda: "[Foto] Ler anotação de venda"
    };
    const payload = { ...imagemPendente, modo, sessao: SESSAO };
    limparPreviewImagem();
    adicionarBalao("user", labels[modo] || "[Foto] Imagem enviada");
    setAvatarState("thinking", null, null, "Analisando os itens e valores da imagem...");
    try {
      const resp = await fetch("/api/chat/imagem", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload)
      });
      const data = await resp.json();
      tratarRetornoChat(data);
    } catch (e) {
      setAvatarState("error", null, null, "Não foi possível ler a imagem agora.");
      adicionarBalao("ai", "Não consegui ler a imagem agora.");
    }
  }

  function tratarRetornoChat(data) {
    const provId = data.provedorId || provedorAtualId;
    const provNome = data.provedorNome || data.provedorAtivo || provedorAtualNome;
    const texto = data.resposta || data.mensagem || "Pronto.";
    adicionarBalao("ai", texto, data.failoverInfo || "");

    const bandeja = data.bandeja || [];
    renderizarBandeja(bandeja);

    let humor = data.humorAvatar || "happy";
    let statusMsg = data.temPendencias
      ? "Preparei os dados na Bandeja abaixo. Confira e clique em Confirmar."
      : "Resposta pronta!";

    if (data.sucesso === false || data.erro) {
      humor = "error";
      statusMsg = data.erro ? "Aviso da IA: " + data.erro : "Ocorreu um problema na IA.";
    } else if (bandeja.some((b) => b.alerta)) {
      humor = "alert";
      statusMsg = "Atenção: há um alerta nos itens da Bandeja.";
    } else if (data.failoverInfo) {
      statusMsg = data.failoverInfo;
    }

    setAvatarState(humor, provId, provNome, statusMsg);

    if (window.SazonaliseiMedia.isVozAutomatica()) {
      falarComAvatar(data.respostaFala || texto);
    }
    if (data.atualizouDados) {
      aoAtualizarDados();
      carregarResumoInicial(false);
    }
  }

  async function carregarBandeja() {
    try {
      const r = await fetch("/api/bandeja?sessao=" + encodeURIComponent(SESSAO));
      const d = await r.json();
      renderizarBandeja(d.bandeja || []);
    } catch (_) {}
  }

  function renderizarBandeja(itens) {
    const badgeTop = document.getElementById("badgeBandeja");
    const badgeSide = document.getElementById("badgeBandejaSidebar");
    const boxMsgs = document.getElementById("chatMensagens");

    const qtd = (itens && itens.length) ? itens.length : 0;
    [badgeTop, badgeSide].forEach((b) => {
      if (!b) return;
      b.textContent = String(qtd);
      b.classList.toggle("hidden", qtd === 0);
    });

    const existente = document.getElementById("chatTrayMessageBubble");
    if (existente) existente.remove();

    if (qtd === 0 || !boxMsgs) {
      return;
    }

    const bubble = document.createElement("div");
    bubble.id = "chatTrayMessageBubble";
    bubble.className = "msg-bubble msg-tray";

    const head = document.createElement("div");
    head.className = "msg-tray-head";
    head.innerHTML = `
      <strong>${icon("tray", 16)} Bandeja de Confirmação (${qtd} ${qtd === 1 ? "operação" : "operações"})</strong>
      <small class="status-text">Confira os cartões antes de gravar no banco</small>
    `;
    bubble.appendChild(head);

    const lista = document.createElement("div");
    lista.className = "msg-tray-items";
    itens.forEach((it) => {
      const card = document.createElement("div");
      card.className = "bandeja-card";

      const info = document.createElement("div");
      const tit = document.createElement("strong");
      tit.textContent = it.titulo || "Operação";
      const desc = document.createElement("div");
      desc.textContent = it.descricao || "";
      info.appendChild(tit);
      info.appendChild(desc);

      if (it.detalhes && it.detalhes.length) {
        const det = document.createElement("small");
        det.textContent = it.detalhes.join(" • ");
        info.appendChild(det);
      }
      if (it.alerta) {
        const al = document.createElement("div");
        al.className = "text-danger";
        al.innerHTML = `${icon("alert", 14)} ${escapeHtml(it.alerta)}`;
        info.appendChild(al);
      }

      const btnRem = document.createElement("button");
      btnRem.type = "button";
      btnRem.className = "btn-soft btn-sm";
      btnRem.innerHTML = icon("x", 14);
      btnRem.title = "Remover item da bandeja";
      btnRem.addEventListener("click", async () => {
        const r = await fetch("/api/bandeja/" + encodeURIComponent(it.idItem) + "?sessao=" + encodeURIComponent(SESSAO), {
          method: "DELETE"
        });
        const d = await r.json();
        renderizarBandeja(d.bandeja || []);
      });

      card.appendChild(info);
      card.appendChild(btnRem);
      lista.appendChild(card);
    });
    bubble.appendChild(lista);

    const actions = document.createElement("div");
    actions.className = "msg-tray-actions";

    const btnConf = document.createElement("button");
    btnConf.type = "button";
    btnConf.className = "btn-success btn-sm";
    btnConf.innerHTML = `${icon("check", 14)} <span>Confirmar e Salvar</span>`;
    btnConf.addEventListener("click", confirmarBandeja);

    const btnDisc = document.createElement("button");
    btnDisc.type = "button";
    btnDisc.className = "btn-danger-soft btn-sm";
    btnDisc.innerHTML = `${icon("x", 14)} <span>Descartar</span>`;
    btnDisc.addEventListener("click", limparBandeja);

    actions.appendChild(btnConf);
    actions.appendChild(btnDisc);
    bubble.appendChild(actions);

    boxMsgs.appendChild(bubble);
    boxMsgs.scrollTop = boxMsgs.scrollHeight;
  }

  async function confirmarBandeja() {
    setAvatarState("thinking", null, null, "Gravando as operações confirmadas no banco...");
    try {
      const r = await fetch("/api/bandeja/confirmar", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ sessao: SESSAO })
      });
      const d = await r.json();
      tratarRetornoChat(d);
      aoAtualizarDados();
      carregarResumoInicial(false);
    } catch (_) {
      setAvatarState("error", null, null, "Erro ao confirmar a bandeja.");
    }
  }

  async function limparBandeja() {
    const r = await fetch("/api/bandeja/limpar", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ sessao: SESSAO })
    });
    const d = await r.json();
    tratarRetornoChat(d);
  }

  window.SazonaliseiChat = {
    initChat,
    abrirChat,
    enviarMensagem,
    carregarResumoInicial,
    atualizarRostoClimatico,
    setAvatarState,
    falarComAvatar,
    abrirParaFoto: () => {
      abrirChat(true);
      document.getElementById("inputFotoChat").click();
    }
  };
})();
