(function () {
  const state = {
    viewAtual: "chatbot",
    subEstAtual: "PRODUTOS",
    subFinAtual: "CAIXA",
    filtroVinculo: "TODAS",
    notaSelecionadaVinculo: null,
    cadeiaNotas: [],
    produtos: [],
    lotes: [],
    unidades: [],
    pessoas: [],
    carrinho: [],
    pagamentosParciais: [],
    formaPagamento: "PIX",
    filtroEstoque: "TODOS",
    modoEstoque: "TABELA",
    ordemEstoque: "URGENCIA",
    iniPeriodo: "30d",
    filtroPessoa: "TODOS",
    temaModo: localStorage.getItem("saz_tema") || "light",
    chatbotOnly: localStorage.getItem("saz_chatbot_only") === "1",
    climaAtual: null
  };

  function icon(name, size) {
    return window.SazonaliseiIcons ? window.SazonaliseiIcons.svg(name, size || 15) : "";
  }

  function moeda(v) {
    return Number(v || 0).toLocaleString("pt-BR", { style: "currency", currency: "BRL" });
  }

  function toast(msg) {
    const cont = document.getElementById("toastContainer");
    const t = document.createElement("div");
    t.className = "toast";
    t.textContent = msg;
    cont.appendChild(t);
    setTimeout(() => t.remove(), 3500);
  }
  window.SazonaliseiToast = toast;

  async function api(url, opts) {
    const r = await fetch(url, opts);
    const data = await r.json();
    if (!r.ok && data.sucesso === false) {
      throw new Error(data.mensagem || "Erro na requisição");
    }
    return data;
  }

  // ==================== BUSCA INTELIGENTE POR SIGLA & PARCIAL ====================
  function normalizarBusca(txt) {
    return String(txt || "")
      .normalize("NFD")
      .replace(/[\u0300-\u036f]/g, "")
      .toLowerCase()
      .replace(/[^a-z0-9\s.*>]/g, " ")
      .replace(/\s+/g, " ")
      .trim();
  }

  function pontuarBuscaInteligente(nomeAlvo, termoBruto) {
    const buscaOrig = String(termoBruto || "").trim();
    if (!buscaOrig) return 1;
    const alvo = normalizarBusca(nomeAlvo);
    if (!alvo) return 0;

    const modoSiglaExata = buscaOrig.startsWith(">");
    const qLimpo = normalizarBusca(modoSiglaExata ? buscaOrig.slice(1) : buscaOrig);
    if (!qLimpo) return 1;

    const qSemSep = qLimpo.replace(/[\s.]+/g, "");
    const palavrasAlvo = alvo.split(/\s+/).filter(Boolean);
    const iniciais = palavrasAlvo.map((w) => w.charAt(0)).join("");

    if (!modoSiglaExata) {
      if (alvo === qLimpo) return 1200;
      if (alvo.startsWith(qLimpo)) return 950;
      if (alvo.includes(qLimpo)) return 750;
    }

    if (iniciais === qSemSep) return 880;
    if (iniciais.startsWith(qSemSep)) return 720;

    // Sequencia espacada ou pontuada: ex. "o.b.a" ou "o b a" ou ">oba"
    const tokens = qLimpo.includes(".") || qLimpo.includes(" ")
      ? qLimpo.split(/[\s.]+/).filter(Boolean)
      : (qSemSep.length <= 6 ? qSemSep.split("") : [qLimpo]);

    if (tokens.length >= 2) {
      let idx = 0;
      let casamentos = 0;
      for (const tok of tokens) {
        let achou = false;
        while (idx < palavrasAlvo.length) {
          if (palavrasAlvo[idx].startsWith(tok)) {
            casamentos++;
            idx++;
            achou = true;
            break;
          }
          idx++;
        }
        if (!achou && !modoSiglaExata) break;
      }
      if (casamentos === tokens.length) return 680;
    }

    // Subsequencia na string de iniciais (ex.: ">otba" em "Ovo Tipo Branco A")
    if (qSemSep.length >= 2) {
      let j = 0;
      for (let i = 0; i < iniciais.length && j < qSemSep.length; i++) {
        if (iniciais[i] === qSemSep[j]) j++;
      }
      if (j === qSemSep.length) return 540;
    }

    return 0;
  }

  function filtrarOrdenarBusca(lista, termo, extrator) {
    const q = String(termo || "").trim();
    if (!q) return lista.slice();
    return lista
      .map((item) => ({ item, score: pontuarBuscaInteligente(extrator(item), q) }))
      .filter((x) => x.score > 0)
      .sort((a, b) => b.score - a.score)
      .map((x) => x.item);
  }

  function parseEntradaPdv(raw) {
    const s = String(raw || "").trim();
    const m = s.match(/^(\d+(?:[.,]\d+)?)\s*\*\s*(.+)$/);
    if (m) {
      return {
        qtd: Math.max(1, Number(m[1].replace(",", ".")) || 1),
        termo: m[2].trim()
      };
    }
    return { qtd: 1, termo: s };
  }

  function navegar(view) {
    state.viewAtual = view;
    document.querySelectorAll(".nav-btn").forEach((b) => b.classList.toggle("active", b.dataset.view === view));
    document.querySelectorAll(".view").forEach((s) => s.classList.toggle("active", s.id === "view-" + view));
    recarregarViewAtiva();
    if (view === "inicio" || view === "analise") {
      setTimeout(() => {
        if (window.SazonaliseiCharts && window.SazonaliseiCharts.redesenharVisiveis) {
          window.SazonaliseiCharts.redesenharVisiveis();
        }
      }, 35);
    }
  }

  function aplicarModoSomenteChatBot(ativo) {
    state.chatbotOnly = !!ativo;
    document.body.classList.toggle("chatbot-only", state.chatbotOnly);
    localStorage.setItem("saz_chatbot_only", state.chatbotOnly ? "1" : "0");
    const btn = document.getElementById("btnSomenteChatBot");
    const lbl = document.getElementById("lblSomenteChat");
    if (btn) btn.classList.toggle("active-toggle", state.chatbotOnly);
    if (lbl) lbl.textContent = state.chatbotOnly ? "Painel Completo" : "Somente ChatBot";
    if (state.chatbotOnly && state.viewAtual !== "chatbot") {
      navegar("chatbot");
    }
  }

  async function recarregarViewAtiva() {
    if (state.viewAtual === "chatbot") {
      if (window.SazonaliseiChat && window.SazonaliseiChat.carregarResumoInicial) {
        await window.SazonaliseiChat.carregarResumoInicial(false);
      }
    } else if (state.viewAtual === "inicio") {
      await carregarInicio();
    } else if (state.viewAtual === "vender") {
      await carregarVender();
    } else if (state.viewAtual === "estoque") {
      await carregarEstoque();
    } else if (state.viewAtual === "pessoas") {
      await carregarPessoas();
    } else if (state.viewAtual === "financeiro") {
      await carregarFinanceiro();
    } else if (state.viewAtual === "analise") {
      if (window.SazonaliseiAnalise && window.SazonaliseiAnalise.carregar) {
        await window.SazonaliseiAnalise.carregar();
      }
    } else if (state.viewAtual === "ajustes") {
      await carregarAjustes();
    }
  }

  // ==================== 1. INICIO ====================
  function renderizarAtalhosSazonais(atalhos, ativoId) {
    const wrap = document.getElementById("atalhosSazonaisWrap");
    const bar = document.getElementById("atalhosSazonaisBar");
    if (!wrap || !bar) return;
    if (!Array.isArray(atalhos) || atalhos.length === 0) {
      wrap.classList.add("hidden");
      bar.innerHTML = "";
      return;
    }
    wrap.classList.remove("hidden");
    bar.innerHTML = "";
    atalhos.forEach((a) => {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = `seasonal-chip tom-${escapeHtml(a.tom || "pico")}${ativoId === a.id ? " active" : ""}`;
      btn.innerHTML = `${icon(a.icone || "chart", 14)}<span>${escapeHtml(a.label)} (${escapeHtml(a.periodoTexto)})</span>`;
      btn.onclick = () => {
        const iniEl = document.getElementById("iniDataIni");
        const fimEl = document.getElementById("iniDataFim");
        const clEl = document.getElementById("iniFiltroClima");
        const rioEl = document.getElementById("iniFiltroRio");
        if (iniEl) iniEl.value = a.inicio || "";
        if (fimEl) fimEl.value = a.fim || "";
        if (clEl) clEl.value = "TODOS";
        if (rioEl) rioEl.value = "TODOS";
        state.iniFoco = "";
        state.iniAtalhoAtivo = a.id || "";
        document.querySelectorAll("[data-ini-foco]").forEach((x) => x.classList.toggle("active", !!a.foco && x.dataset.iniFoco === a.foco));
        carregarInicio();
      };
      bar.appendChild(btn);
    });
  }

  async function carregarInicio() {
    const params = new URLSearchParams();
    params.set("periodo", state.iniPeriodo || "30d");
    const iniEl = document.getElementById("iniDataIni");
    const fimEl = document.getElementById("iniDataFim");
    const climaEl = document.getElementById("iniFiltroClima");
    const rioEl = document.getElementById("iniFiltroRio");
    if (iniEl && iniEl.value) params.set("inicio", iniEl.value);
    if (fimEl && fimEl.value) params.set("fim", fimEl.value);
    if (climaEl && climaEl.value) params.set("clima", climaEl.value);
    if (rioEl && rioEl.value) params.set("rio", rioEl.value);
    if (state.iniFoco) params.set("foco", state.iniFoco);

    const d = await api("/api/dashboard?" + params.toString());
    state.climaAtual = d.climaRio;
    aplicarTemaEfetivo();

    const meta = d.metaPeriodo || {};
    if (iniEl && (!iniEl.value || meta.pulouParaAtalho) && meta.inicioAplicado) iniEl.value = meta.inicioAplicado;
    if (fimEl && (!fimEl.value || meta.pulouParaAtalho) && meta.fimAplicado) fimEl.value = meta.fimAplicado;
    renderizarAtalhosSazonais(d.atalhosSazonais || [], meta.atalhoAtivo || state.iniAtalhoAtivo || "");
    const badgeMeta = document.getElementById("iniMetaPeriodoBadge");
    if (badgeMeta) {
      badgeMeta.textContent = meta.ultimaDataBr && meta.ultimaDataBr !== "-"
        ? `Último dia registrado: ${meta.ultimaDataBr} (${meta.inicioAplicadoBr || ""} → ${meta.fimAplicadoBr || ""})`
        : "Sem registros de venda ainda";
    }

    document.getElementById("kpiFatHoje").textContent = moeda(d.kpis.faturamentoHoje);
    document.getElementById("kpiFat30d").textContent = "Período filtrado: " + moeda(d.kpis.faturamento30d);
    document.getElementById("kpiLucro30d").textContent = moeda(d.kpis.lucro30d);
    document.getElementById("kpiPerdas30d").textContent = "Perdas: " + moeda(d.kpis.perdas30d);
    document.getElementById("kpiAlertasEstoque").textContent = String(d.kpis.alertasEstoque);
    document.getElementById("kpiTotalProdutos").textContent = `${d.kpis.totalProdutos} produtos cadastrados`;

    const c = d.climaRio || {};
    const loc = d.localizacaoAtual || c.localizacaoAtual || {};
    const cidadeUf = `${loc.cidade || c.cidade || "Manaus"}/${loc.uf || c.uf || "AM"}`;
    const icoClima = c.estadoClima === "CHUVOSO" ? "cloudRain" : "sun";
    document.getElementById("climaPillTexto").innerHTML = `${icon("mapPin", 14)} ${escapeHtml(cidadeUf)} • ${c.tempMedia}°C (${escapeHtml(c.statusRio)})`;
    document.getElementById("kpiClimaTitulo").innerHTML = `${icon(icoClima, 15)} ${escapeHtml(cidadeUf)} • ${c.tempMedia}°C`;
    document.getElementById("kpiClimaImpacto").textContent = c.impactoCurto || c.tituloClima || "";

    const gridAlertas = document.getElementById("listaAlertasInicio");
    gridAlertas.innerHTML = "";
    (d.alertas || []).forEach((al) => {
      const card = document.createElement("article");
      card.className = "alert-card " + (al.severidade || "info");
      card.innerHTML = `
        <strong>${escapeHtml(al.titulo)}</strong>
        <div>${escapeHtml(al.fato)}</div>
        <small>${escapeHtml(al.impacto)}</small>
      `;
      const rowBtn = document.createElement("div");
      rowBtn.className = "inline-actions";
      const btnAcao = document.createElement("button");
      btnAcao.type = "button";
      btnAcao.className = "btn-primary btn-sm";
      btnAcao.textContent = al.acaoLabel || "Ver";
      btnAcao.addEventListener("click", () => {
        if (al.acaoDestino === "chat") window.SazonaliseiChat.enviarMensagem(al.promptIA);
        else navegar(al.acaoDestino || "estoque");
      });
      const btnOuvir = document.createElement("button");
      btnOuvir.type = "button";
      btnOuvir.className = "btn-soft btn-sm";
      btnOuvir.innerHTML = `${icon("volume", 14)} <span>Ouvir</span>`;
      btnOuvir.addEventListener("click", () => {
        window.SazonaliseiChat.falarComAvatar(`${al.titulo}. ${al.fato} ${al.impacto}`);
      });
      rowBtn.appendChild(btnAcao);
      rowBtn.appendChild(btnOuvir);
      card.appendChild(rowBtn);
      gridAlertas.appendChild(card);
    });

    window.SazonaliseiCharts.desenharGraficoMovimento("graficoMovimento", d.serieDiaria, c, {
      hoverCardId: "inicioChartHoverCard",
      onExplicarDia: async (pt, respEl) => {
        if (!respEl) return;
        respEl.classList.remove("hidden");
        respEl.textContent = "Analisando o dia com IA...";
        try {
          const r = await api("/api/dashboard/explicar-dia", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(pt)
          });
          respEl.textContent = r.explicacao || r.resumoBase || "Sem explicação disponível.";
        } catch (e) {
          respEl.textContent = "Não foi possível gerar explicação agora.";
        }
      }
    });
    if (window.SazonaliseiCharts.redesenharVisiveis) {
      setTimeout(() => window.SazonaliseiCharts.redesenharVisiveis(), 30);
    }
  }

  // ==================== 2. VENDER (PDV LIMPO COM SIGLA & ATALHOS) ====================
  async function carregarVender() {
    const [resProd, resPes, resEst] = await Promise.all([
      api("/api/produtos"),
      api("/api/pessoas"),
      api("/api/estoque").catch(() => ({ lotes: [] }))
    ]);
    state.produtos = resProd.produtos || [];
    state.pessoas = resPes.pessoas || [];
    state.lotesPdv = resEst.lotes || [];

    const sel = document.getElementById("selectClientePdv");
    const valorAtual = sel.value;
    sel.innerHTML = '<option value="">Consumidor Final (Balcão)</option>';
    state.pessoas.filter((p) => p.cliente).forEach((p) => {
      const opt = document.createElement("option");
      opt.value = String(p.id);
      opt.textContent = p.nome;
      sel.appendChild(opt);
    });
    sel.value = valorAtual;

    renderizarProdutosPdv();
    renderizarCarrinho();
    renderizarPagamentosParciais();
  }

  function renderizarProdutosPdv() {
    const raw = document.getElementById("buscaProdutoPdv").value || "";
    const parsed = parseEntradaPdv(raw);
    const grade = document.getElementById("gradeProdutosPdv");
    grade.innerHTML = "";

    const filtrados = filtrarOrdenarBusca(state.produtos, parsed.termo, (p) => `${p.nome} ${p.descricao || ""}`);
    if (filtrados.length === 0) {
      grade.innerHTML = '<p class="subtitle">Nenhum produto encontrado para esta busca/sigla. Cadastre em Estoque ou use Venda Avulsa.</p>';
      return;
    }

    filtrados.forEach((p, idx) => {
      const tile = document.createElement("button");
      tile.type = "button";
      tile.className = "prod-tile prod-card" + (state.pdvGridIndex === idx ? " kbd-focus" : "");
      tile.dataset.prodIdx = String(idx);
      const saldoTot = Number(p.saldoTotal !== undefined ? p.saldoTotal : p.saldo || 0);
      const saldoVenc = Number(p.saldoVencido || 0);
      const saldoDisplay = p.conjunto && Number(p.saldoMontavelKit || 0) > 0 ? p.saldoMontavelKit : saldoTot;
      const vencHtml = saldoVenc > 0 ? ` <span class="status-pill status-atencao" style="font-size:0.72rem;padding:1px 6px;">${saldoVenc} venc.</span>` : "";
      const thumbHtml = p.imagemPrincipalUrl
        ? `<img class="prod-thumb" src="${escapeHtml(p.imagemPrincipalUrl)}" alt="${escapeHtml(p.nome)}" />`
        : `<div class="prod-thumb-placeholder">${icon("box", 20)}</div>`;
      tile.innerHTML = `
        <div class="prod-tile-top">
          ${thumbHtml}
          <div style="min-width:0;flex:1;">
            <strong>${escapeHtml(p.nome)}</strong>
            <div><small>${p.conjunto ? "Kit" : (p.digital ? "Digital" : "Físico")} • Estoque: ${saldoDisplay} ${escapeHtml(p.unidade)}${vencHtml}</small></div>
          </div>
        </div>
        <span class="prod-price">${moeda(p.precoVenda)}</span>
      `;
      tile.addEventListener("click", () => {
        state.pdvGridIndex = idx;
        adicionarAoCarrinho(p, parsed.qtd);
      });
      grade.appendChild(tile);
    });
  }

  function adicionarAoCarrinho(p, qtdAdicional) {
    const qtd = Number(qtdAdicional || 1);
    const existente = state.carrinho.find((i) => i.idProduto === p.id && !i.loteId);
    if (existente) existente.quantidade += qtd;
    else state.carrinho.push({ idProduto: p.id, nome: p.nome, preco: p.precoVenda, quantidade: qtd, loteId: "" });
    renderizarCarrinho();
  }

  function renderizarCarrinho() {
    const lista = document.getElementById("listaItensCarrinho");
    lista.innerHTML = "";
    let total = 0;
    let qtdTotal = 0;

    if (state.carrinho.length === 0) {
      lista.innerHTML = '<p class="empty-msg">Clique em um produto ao lado ou pesquise por sigla e tecle Enter.</p>';
    } else {
      state.carrinho.forEach((item, idx) => {
        const sub = item.preco * item.quantidade;
        total += sub;
        qtdTotal += item.quantidade;
        const row = document.createElement("div");
        row.className = "cart-item" + (state.pdvCupomFocado && state.pdvCupomIndex === idx ? " kbd-focus" : "");
        const lotesProd = (state.lotesPdv || []).filter((l) => Number(l.idProduto) === Number(item.idProduto) && Number(l.saldo || 0) > 0);
        const infoBox = document.createElement("div");
        infoBox.style.flex = "1";
        infoBox.innerHTML = `
          <strong>${escapeHtml(item.nome)}</strong>
          <div><small>${item.quantidade} × ${moeda(item.preco)} = ${moeda(sub)}</small></div>
        `;
        if (lotesProd.length > 0) {
          const selLote = document.createElement("select");
          selLote.className = "lote-select-inline";
          selLote.innerHTML = `<option value="">Lote: Automático (FIFO)</option>` + lotesProd.map((l) =>
            `<option value="${l.id}"${String(item.loteId || "") === String(l.id) ? " selected" : ""}>Lote #${l.id} (${l.saldo} un • Val: ${escapeHtml(l.validade || "-")}${l.vencido ? " [VENCIDO]" : ""})</option>`
          ).join("");
          selLote.onchange = (ev) => { item.loteId = ev.target.value; };
          infoBox.appendChild(selLote);
        }
        row.appendChild(infoBox);
        const ctrls = document.createElement("div");
        ctrls.className = "inline-actions";
        const btnMenos = document.createElement("button");
        btnMenos.type = "button";
        btnMenos.className = "btn-soft btn-sm";
        btnMenos.textContent = "−";
        btnMenos.onclick = () => {
          item.quantidade -= 1;
          if (item.quantidade <= 0) state.carrinho.splice(idx, 1);
          renderizarCarrinho();
        };
        const btnMais = document.createElement("button");
        btnMais.type = "button";
        btnMais.className = "btn-soft btn-sm";
        btnMais.textContent = "+";
        btnMais.onclick = () => {
          item.quantidade += 1;
          renderizarCarrinho();
        };
        ctrls.appendChild(btnMenos);
        ctrls.appendChild(btnMais);
        row.appendChild(ctrls);
        lista.appendChild(row);
      });
    }

    const badgeQtd = document.getElementById("qtdItensCupom");
    if (badgeQtd) badgeQtd.textContent = `${qtdTotal} ${qtdTotal === 1 ? "item" : "itens"}`;
    document.getElementById("totalCarrinhoPdv").textContent = moeda(total);
    atualizarTroco(total);
  }

  function renderizarPagamentosParciais() {
    const box = document.getElementById("listaPagamentosParciais");
    if (!box) return;
    box.innerHTML = "";
    state.pagamentosParciais.forEach((pp, idx) => {
      const row = document.createElement("div");
      row.className = "row-card";
      row.innerHTML = `<div><strong>${escapeHtml(pp.forma)}</strong></div><div><strong>${moeda(pp.valor)}</strong></div>`;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "btn-soft btn-sm";
      btn.innerHTML = icon("x", 13);
      btn.onclick = () => {
        state.pagamentosParciais.splice(idx, 1);
        renderizarPagamentosParciais();
      };
      row.appendChild(btn);
      box.appendChild(row);
    });
  }

  function atualizarTroco(total) {
    const rec = Number(document.getElementById("inputValorRecebido").value || 0);
    const troco = Math.max(0, rec - total);
    document.getElementById("valorTrocoPdv").textContent = moeda(troco);
  }

  async function finalizarVendaPdv() {
    if (state.carrinho.length === 0) {
      toast("Adicione pelo menos 1 produto antes de finalizar.");
      return;
    }
    const idCliente = document.getElementById("selectClientePdv").value;
    const total = state.carrinho.reduce((acc, i) => acc + i.preco * i.quantidade, 0);

    let pags = [];
    if (state.pagamentosParciais.length > 0) {
      pags = state.pagamentosParciais.map((p) => {
        const codigoForma = p.forma === "FIADO" ? "BOLETO" : p.forma;
        const obj = { codigoForma, valor: Number(p.valor).toFixed(2) };
        if (p.forma === "FIADO") obj.modalidade = "A_PRAZO";
        return obj;
      });
      if (state.pagamentosParciais.some((p) => p.forma === "FIADO") && !idCliente) {
        toast("Selecione um cliente para vender no Fiado.");
        return;
      }
    } else {
      if (state.formaPagamento === "FIADO" && !idCliente) {
        toast("Selecione um cliente para vender no Fiado.");
        return;
      }
      const codigoForma = state.formaPagamento === "FIADO" ? "BOLETO" : state.formaPagamento;
      const pag = { codigoForma, valor: total.toFixed(2) };
      if (state.formaPagamento === "FIADO") pag.modalidade = "A_PRAZO";
      pags = [pag];
    }

    try {
      const payload = {
        itens: state.carrinho.map((i) => {
          const it = { idProduto: i.idProduto, quantidade: i.quantidade };
          if (i.loteId) it.loteId = Number(i.loteId);
          return it;
        }),
        pagamentos: pags,
        descricao: "Venda Balcão Web"
      };
      if (idCliente) payload.idCliente = Number(idCliente);

      await api("/api/notas/venda", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload)
      });
      state.carrinho = [];
      state.pagamentosParciais = [];
      document.getElementById("inputValorRecebido").value = "";
      toast("Venda registrada com sucesso!");
      await carregarVender();
    } catch (e) {
      toast("Atenção: " + e.message);
    }
  }

  function abrirModalVendaRapida() {
    abrirModal("Venda Avulsa", `
      <label class="field-label">Descrição curta</label>
      <input id="vrDesc" class="input-md" value="Item Avulso Balcão" />
      <label class="field-label">Valor total (R$)</label>
      <input id="vrValor" class="input-lg" type="number" step="0.01" placeholder="Ex: 15.00" />
      <label class="field-label">Forma de pagamento</label>
      <select id="vrForma" class="input-md">
        <option value="PIX">Pix</option>
        <option value="DINHEIRO">Dinheiro</option>
        <option value="CARTAO">Cartão</option>
      </select>
      <div class="inline-actions save-bar">
        <button id="btnConfirmarVr" class="btn-success btn-lg full-width" type="button">Cobrar Agora</button>
      </div>
    `);
    document.getElementById("btnConfirmarVr").onclick = async () => {
      try {
        await api("/api/notas/venda", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            vendaRapida: true,
            descricaoAvulsa: document.getElementById("vrDesc").value,
            valorAvulso: document.getElementById("vrValor").value,
            formaPagamento: document.getElementById("vrForma").value
          })
        });
        fecharModal();
        toast("Venda registrada!");
        await recarregarViewAtiva();
      } catch (e) {
        toast(e.message);
      }
    };
  }

  // ==================== 3. ESTOQUE, CONFIGURACOES COMPLETAS, KITS, UNIDADES & GALERIA ====================
  function alternarSubViewEstoque(sub) {
    state.subEstAtual = sub;
    document.querySelectorAll("[data-subest]").forEach((b) => b.classList.toggle("active", b.dataset.subest === sub));
    document.getElementById("subest-produtos").classList.toggle("hidden", sub !== "PRODUTOS");
    document.getElementById("subest-lotes").classList.toggle("hidden", sub !== "LOTES");
    document.getElementById("subest-kits").classList.toggle("hidden", sub !== "KITS");
    document.getElementById("subest-unidades").classList.toggle("hidden", sub !== "UNIDADES");
    document.getElementById("subest-rastreio").classList.toggle("hidden", sub !== "RASTREIO");

    if (sub === "LOTES") renderizarLotesFifo();
    else if (sub === "KITS") renderizarKitsEstoque();
    else if (sub === "UNIDADES") carregarUnidadesEstoque();
    else if (sub === "RASTREIO") carregarRastreioEstoque();
  }

  async function carregarEstoque() {
    const [d, resUni] = await Promise.all([api("/api/estoque"), api("/api/unidades")]);
    state.produtos = d.produtos || [];
    state.lotes = d.lotes || [];
    state.unidades = resUni.unidades || [];
    renderizarEstoque(state.lotes);
    if (state.subEstAtual === "LOTES") renderizarLotesFifo();
    if (state.subEstAtual === "KITS") renderizarKitsEstoque();
    if (state.subEstAtual === "UNIDADES") renderizarListaUnidades();
  }

  function renderizarEstoque(lotes) {
    const termo = document.getElementById("buscaEstoque").value || "";
    const cont = document.getElementById("listaEstoqueCards");
    const kpiStrip = document.getElementById("estoqueKpiStrip");
    cont.innerHTML = "";

    const totalProds = state.produtos.length;
    let totalSaldo = 0;
    let totalValorVenda = 0;
    let qtdAtencao = 0;
    let qtdVencidos = 0;
    state.produtos.forEach((p) => {
      totalSaldo += Number(p.saldo || 0);
      totalValorVenda += Number(p.valorEstoqueVenda || (Number(p.saldo || 0) * Number(p.precoVenda || 0)));
      if (p.status === "ATENCAO" || p.status === "CRITICO") qtdAtencao++;
      if (Number(p.saldoVencido || 0) > 0) qtdVencidos++;
    });

    if (kpiStrip) {
      kpiStrip.innerHTML = `
        <div class="stock-kpi-item"><small>Produtos no Catálogo</small><strong>${totalProds}</strong></div>
        <div class="stock-kpi-item"><small>Unidades Disponíveis</small><strong>${totalSaldo.toLocaleString("pt-BR", { maximumFractionDigits: 1 })}</strong></div>
        <div class="stock-kpi-item"><small>Valor Potencial em Estoque</small><strong class="text-success">${moeda(totalValorVenda)}</strong></div>
        <div class="stock-kpi-item"><small>Em Atenção / Crítico</small><strong class="text-warn">${qtdAtencao}</strong></div>
        <div class="stock-kpi-item"><small>Produtos c/ Lote Vencido</small><strong class="text-danger">${qtdVencidos}</strong></div>
      `;
    }

    const filtradosPorBusca = filtrarOrdenarBusca(state.produtos, termo, (p) => `${p.nome} ${p.descricao || ""}`);
    const filtrados = filtradosPorBusca.filter((p) => state.filtroEstoque === "TODOS" || p.status === state.filtroEstoque);

    filtrados.sort((a, b) => {
      const ord = state.ordemEstoque || "URGENCIA";
      if (ord === "MENOR_SALDO") return Number(a.saldo || 0) - Number(b.saldo || 0);
      if (ord === "MAIOR_SALDO") return Number(b.saldo || 0) - Number(a.saldo || 0);
      if (ord === "MAIOR_VALOR") return Number(b.valorEstoqueVenda || 0) - Number(a.valorEstoqueVenda || 0);
      if (ord === "NOME_AZ") return String(a.nome || "").localeCompare(String(b.nome || ""), "pt-BR");
      const pesoStatus = (s) => (s === "CRITICO" ? 0 : (s === "ATENCAO" ? 1 : 2));
      const diffSt = pesoStatus(a.status) - pesoStatus(b.status);
      if (diffSt !== 0) return diffSt;
      const va = a.proximaValidadeIso || "9999-12-31";
      const vb = b.proximaValidadeIso || "9999-12-31";
      return va.localeCompare(vb);
    });

    if (filtrados.length === 0) {
      cont.innerHTML = '<p class="subtitle">Nenhum produto encontrado neste filtro.</p>';
      return;
    }

    if (state.modoEstoque === "TABELA") {
      const wrap = document.createElement("div");
      wrap.className = "table-scroll";
      const tbl = document.createElement("table");
      tbl.className = "stock-table";
      tbl.innerHTML = `
        <thead>
          <tr>
            <th>Produto</th>
            <th>Saldo</th>
            <th>Preço / Custo</th>
            <th>Durabilidade &amp; Validade</th>
            <th>Situação</th>
            <th>Ações</th>
          </tr>
        </thead>
        <tbody></tbody>
      `;
      const tbody = tbl.querySelector("tbody");
      filtrados.forEach((p) => {
        const loteProd = lotes.find((l) => l.idProduto === p.id);
        const statusCls = p.status === "CRITICO" ? "status-critico" : (p.status === "ATENCAO" ? "status-atencao" : "status-ok");
        const statusTxt = p.status === "CRITICO" ? "Crítico" : (p.status === "ATENCAO" ? "Atenção" : "Em dia");
        const barPct = Math.min(100, Math.round((Number(p.saldo || 0) / 30) * 100));
        const barCls = p.saldo <= 0 ? "low" : (p.saldo <= 5 ? "med" : "");
        const thumb = p.imagemPrincipalUrl
          ? `<img class="prod-thumb" src="${escapeHtml(p.imagemPrincipalUrl)}" alt="" style="width:36px;height:36px;" />`
          : `<div class="prod-thumb-placeholder" style="width:36px;height:36px;">${icon("box", 15)}</div>`;
        const durTxt = p.durabilidadeDias ? `${p.durabilidadeDias} dia(s)` : "Sem padrão";
        const valTxt = p.proximaValidade ? `Próx.: ${p.proximaValidade}` : "Sem validade";
        const custoTxt = p.custoMedio > 0 ? `Custo: ${moeda(p.custoMedio)}` : "Custo: --";

        const tr = document.createElement("tr");
        tr.innerHTML = `
          <td>
            <div class="row-card-left" style="gap:8px;">
              ${thumb}
              <div>
                <strong>${escapeHtml(p.nome)}</strong>
                <div><small>#${p.id} • ${p.conjunto ? "Kit" : (p.digital ? "Digital" : "Físico")} • ${p.qtdLotes || 0} lote(s)</small></div>
              </div>
            </div>
          </td>
          <td>
            <strong>${p.saldo} ${escapeHtml(p.unidade)}</strong>
            <div class="stock-level-bar"><div class="stock-level-fill ${barCls}" style="width:${barPct}%"></div></div>
            ${p.saldoVencido > 0 ? `<small class="text-danger">Vencido: ${p.saldoVencido}</small>` : ""}
          </td>
          <td>
            <strong>${moeda(p.precoVenda)}</strong>
            <div><small>${custoTxt}</small></div>
          </td>
          <td>
            <div><strong>${durTxt}</strong></div>
            <small>${valTxt}</small>
          </td>
          <td><span class="status-pill ${statusCls}">${statusTxt}</span></td>
          <td><div class="row-card-actions"></div></td>
        `;
        const acoes = tr.querySelector(".row-card-actions");

        const btnLotes = document.createElement("button");
        btnLotes.type = "button";
        btnLotes.className = "btn-soft btn-sm";
        btnLotes.textContent = "Lotes / Validade";
        btnLotes.onclick = () => abrirModalLotesProduto(p);
        acoes.appendChild(btnLotes);

        const btnEdit = document.createElement("button");
        btnEdit.type = "button";
        btnEdit.className = "btn-soft btn-sm";
        btnEdit.innerHTML = `${icon("edit", 13)} <span>Editar</span>`;
        btnEdit.onclick = () => abrirModalProdutoCompleto(p, "GERAL");
        acoes.appendChild(btnEdit);

        const btnImg = document.createElement("button");
        btnImg.type = "button";
        btnImg.className = "btn-soft btn-sm";
        btnImg.innerHTML = icon("image", 13);
        btnImg.title = "Galeria de Fotos";
        btnImg.onclick = () => abrirModalProdutoCompleto(p, "IMAGENS");
        acoes.appendChild(btnImg);

        if (loteProd) {
          const btnPerda = document.createElement("button");
          btnPerda.type = "button";
          btnPerda.className = "btn-danger-soft btn-sm";
          btnPerda.textContent = "Perda";
          btnPerda.onclick = () => abrirModalRegistrarPerda(p, loteProd);
          acoes.appendChild(btnPerda);
        }
        tbody.appendChild(tr);
      });
      wrap.appendChild(tbl);
      cont.appendChild(wrap);
      return;
    }

    filtrados.forEach((p) => {
      const loteProd = lotes.find((l) => l.idProduto === p.id);
      const statusCls = p.status === "CRITICO" ? "status-critico" : (p.status === "ATENCAO" ? "status-atencao" : "status-ok");
      const statusTxt = p.status === "CRITICO" ? "Crítico" : (p.status === "ATENCAO" ? "Atenção" : "Em dia");
      const thumb = p.imagemPrincipalUrl
        ? `<img class="prod-thumb" src="${escapeHtml(p.imagemPrincipalUrl)}" alt="${escapeHtml(p.nome)}" />`
        : `<div class="prod-thumb-placeholder">${icon("image", 18)}</div>`;
      const tipoTag = p.conjunto
        ? `<span class="status-pill status-ok">Kit (${(p.componentesKit || []).length} itens)</span>`
        : (p.digital ? '<span class="status-pill status-ok">Digital</span>' : '<span class="status-pill">Físico</span>');

      const dims = (!p.digital && (p.alturaCm || p.pesoLiquidoKg || p.volumeCm3))
        ? ` • ${p.pesoLiquidoKg || 0} kg • ${p.alturaCm || 0}×${p.larguraCm || 0}×${p.comprimentoCm || 0} cm`
        : "";
      const durInfo = p.durabilidadeDias ? ` • Durabilidade: ${p.durabilidadeDias}d` : "";

      const card = document.createElement("div");
      card.className = "row-card";
      card.innerHTML = `
        <div class="row-card-left">
          ${thumb}
          <div class="row-card-info">
            <strong>${escapeHtml(p.nome)} <span class="status-pill ${statusCls}">${statusTxt}</span> ${tipoTag}</strong>
            <div>Preço: <strong>${moeda(p.precoVenda)}</strong> • Estoque: <strong>${p.saldo} ${escapeHtml(p.unidade)}</strong>${dims}${durInfo}</div>
            <small>${p.proximaValidade ? "Validade mais próxima: " + p.proximaValidade : "Sem validade informada"}${p.totalImagens ? " • " + p.totalImagens + " foto(s)" : ""}</small>
          </div>
        </div>
      `;
      const acoes = document.createElement("div");
      acoes.className = "row-card-actions";

      const btnLotes = document.createElement("button");
      btnLotes.type = "button";
      btnLotes.className = "btn-soft btn-sm";
      btnLotes.textContent = "Lotes / Validade";
      btnLotes.onclick = () => abrirModalLotesProduto(p);
      acoes.appendChild(btnLotes);

      const btnEdit = document.createElement("button");
      btnEdit.type = "button";
      btnEdit.className = "btn-soft btn-sm";
      btnEdit.innerHTML = `${icon("edit", 14)} <span>Configurar</span>`;
      btnEdit.onclick = () => abrirModalProdutoCompleto(p, "GERAL");
      acoes.appendChild(btnEdit);

      const btnImg = document.createElement("button");
      btnImg.type = "button";
      btnImg.className = "btn-soft btn-sm";
      btnImg.innerHTML = `${icon("image", 14)} <span>Fotos</span>`;
      btnImg.onclick = () => abrirModalProdutoCompleto(p, "IMAGENS");
      acoes.appendChild(btnImg);

      const btnPreco = document.createElement("button");
      btnPreco.type = "button";
      btnPreco.className = "btn-soft btn-sm";
      btnPreco.textContent = "Preço";
      btnPreco.onclick = () => abrirModalEditarPreco(p);
      acoes.appendChild(btnPreco);

      if (loteProd) {
        const btnPerda = document.createElement("button");
        btnPerda.type = "button";
        btnPerda.className = "btn-danger-soft btn-sm";
        btnPerda.innerHTML = `${icon("alert", 14)} <span>Perda</span>`;
        btnPerda.onclick = () => abrirModalRegistrarPerda(p, loteProd);
        acoes.appendChild(btnPerda);
      }

      const btnIA = document.createElement("button");
      btnIA.type = "button";
      btnIA.className = "btn-soft btn-sm";
      btnIA.innerHTML = `${icon("chat", 14)} <span>Dica IA</span>`;
      btnIA.onclick = () => window.SazonaliseiChat.enviarMensagem(
        `Analise o produto "${p.nome}" (preço ${moeda(p.precoVenda)}, estoque ${p.saldo} ${p.unidade}) e me diga o que fazer hoje.`
      );
      acoes.appendChild(btnIA);

      card.appendChild(acoes);
      cont.appendChild(card);
    });
  }

  function abrirModalLotesProduto(p) {
    const lotes = p.lotesAtivos || [];
    abrirModal(`Lotes & Validade — ${p.nome}`, `
      <p class="subtitle">Durabilidade padrão atual: <strong>${p.durabilidadeDias ? p.durabilidadeDias + " dias" : "Não definida"}</strong> • Saldo válido: <strong>${p.saldo} ${escapeHtml(p.unidade)}</strong></p>
      <div class="two-col" style="margin-bottom:12px;align-items:end;">
        <div>
          <label class="field-label" for="mlDurabilidade">Durabilidade padrão do produto (dias)</label>
          <input id="mlDurabilidade" class="input-md" type="number" min="1" placeholder="Ex: 15" value="${p.durabilidadeDias || ""}" />
        </div>
        <button id="btnAplicarDurLotes" class="btn-primary btn-sm" type="button">Salvar Durabilidade &amp; Aplicar aos Lotes</button>
      </div>
      <div id="mlListaLotes" class="cards-list"></div>
    `, true);

    const listEl = document.getElementById("mlListaLotes");
    if (lotes.length === 0) {
      listEl.innerHTML = '<p class="subtitle">Este produto não possui lotes com saldo disponível no momento.</p>';
    } else {
      lotes.forEach((l) => {
        const row = document.createElement("div");
        row.className = "row-card";
        row.innerHTML = `
          <div class="row-card-info">
            <strong>Lote #${l.idLote} — ${l.saldo} ${escapeHtml(p.unidade)}</strong>
            <small>Custo: ${moeda(l.custoUnitario)}${l.idNotaCompra ? " • Compra #" + l.idNotaCompra : ""}</small>
          </div>
          <div class="inline-actions">
            <input type="date" class="input-md" style="width:auto;" value="${escapeHtml(l.validadeIso || "")}" />
            <button type="button" class="btn-success btn-sm">Salvar Validade</button>
            ${l.idNotaCompra ? '<button type="button" class="btn-soft btn-sm btn-nota-orig">Ver Compra</button>' : ""}
          </div>
        `;
        const inpData = row.querySelector("input[type='date']");
        const btnSalvar = row.querySelector(".btn-success");
        btnSalvar.onclick = async () => {
          try {
            await api(`/api/lotes/${l.idLote}/validade`, {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ dataValidade: inpData.value })
            });
            toast("Validade do lote #" + l.idLote + " atualizada!");
            await carregarEstoque();
          } catch (e) {
            toast(e.message);
          }
        };
        const btnOrig = row.querySelector(".btn-nota-orig");
        if (btnOrig) {
          btnOrig.onclick = () => abrirModalDetalhesNota(l.idNotaCompra, []);
        }
        listEl.appendChild(row);
      });
    }

    document.getElementById("btnAplicarDurLotes").onclick = async () => {
      const dur = Number(document.getElementById("mlDurabilidade").value || 0);
      if (dur <= 0) return toast("Informe uma durabilidade em dias maior que zero.");
      try {
        await api(`/api/produtos/${p.id}/editar`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ durabilidadeDias: dur, atualizarLotes: true })
        });
        toast("Durabilidade e validade dos lotes atualizadas!");
        fecharModal();
        await carregarEstoque();
      } catch (e) {
        toast(e.message);
      }
    };
  }

  function renderizarLotesFifo() {
    const box = document.getElementById("listaLotesFifo");
    if (!box) return;
    box.innerHTML = "";
    if (!state.lotes || state.lotes.length === 0) {
      box.innerHTML = '<p class="subtitle">Nenhum lote ativo no momento.</p>';
      return;
    }
    state.lotes.forEach((l) => {
      const prod = state.produtos.find((p) => p.id === l.idProduto);
      const card = document.createElement("div");
      card.className = "row-card";
      card.innerHTML = `
        <div class="row-card-info">
          <strong>Lote #${l.idLote} — ${escapeHtml(l.nomeProduto || (prod ? prod.nome : "Produto"))}</strong>
          <div>Disponível: <strong>${l.quantidadeDisponivel}</strong> • Custo: ${moeda(l.custoUnitario)} • Validade: ${escapeHtml(l.validade || "N/I")}</div>
          <small>${l.idNotaCompra ? "Origem: Compra #" + l.idNotaCompra : ""}</small>
        </div>
      `;
      const acoes = document.createElement("div");
      acoes.className = "row-card-actions";
      if (l.idNotaCompra) {
        const btnDet = document.createElement("button");
        btnDet.type = "button";
        btnDet.className = "btn-soft btn-sm";
        btnDet.innerHTML = `${icon("file", 14)} <span>Ver Nota #${l.idNotaCompra}</span>`;
        btnDet.onclick = () => abrirModalDetalhesNota(l.idNotaCompra, []);
        acoes.appendChild(btnDet);

        const btnRast = document.createElement("button");
        btnRast.type = "button";
        btnRast.className = "btn-soft btn-sm";
        btnRast.textContent = "Rastrear Compra #" + l.idNotaCompra;
        btnRast.onclick = () => {
          alternarSubViewEstoque("RASTREIO");
          carregarVinculosNota(l.idNotaCompra, "painelRastreioEst");
        };
        acoes.appendChild(btnRast);
      }
      if (prod) {
        const btnPerda = document.createElement("button");
        btnPerda.type = "button";
        btnPerda.className = "btn-danger-soft btn-sm";
        btnPerda.textContent = "Registrar Perda";
        btnPerda.onclick = () => abrirModalRegistrarPerda(prod, l);
        acoes.appendChild(btnPerda);
      }
      card.appendChild(acoes);
      box.appendChild(card);
    });
  }

  function renderizarKitsEstoque() {
    const box = document.getElementById("listaKitsEstoque");
    if (!box) return;
    box.innerHTML = "";
    const kits = state.produtos.filter((p) => p.conjunto);
    if (kits.length === 0) {
      box.innerHTML = '<p class="subtitle">Nenhum kit ou conjunto cadastrado ainda. Clique em "+ Novo Kit".</p>';
      return;
    }
    kits.forEach((k) => {
      const comps = (k.componentesKit || []).map((c) => `${c.quantidade}× ${escapeHtml(c.nome)} (${escapeHtml(c.unidade)})`).join(" + ");
      const card = document.createElement("div");
      card.className = "row-card";
      card.innerHTML = `
        <div class="row-card-info">
          <strong>${escapeHtml(k.nome)} — ${moeda(k.precoVenda)}</strong>
          <div><small>Componentes: ${comps || "Sem componentes"} • Montáveis: ${k.saldoMontavelKit || 0} ${escapeHtml(k.unidade || "UN")}</small></div>
        </div>
      `;
      const acoes = document.createElement("div");
      acoes.className = "inline-actions";
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "btn-soft btn-sm";
      btn.textContent = "Editar Kit";
      btn.onclick = () => abrirModalProdutoCompleto(k, "KIT");
      const btnDel = document.createElement("button");
      btnDel.type = "button";
      btnDel.className = "btn-soft btn-sm";
      btnDel.style.color = "var(--danger)";
      btnDel.textContent = "Excluir";
      btnDel.onclick = async () => {
        if (!confirm(`Excluir o kit '${k.nome}'?`)) return;
        try {
          await api(`/api/produtos/${k.id}`, { method: "DELETE" });
          toast("Kit excluído!");
          await carregarEstoque();
        } catch (e) { toast(e.message); }
      };
      acoes.appendChild(btn);
      acoes.appendChild(btnDel);
      card.appendChild(acoes);
      box.appendChild(card);
    });
  }

  async function carregarUnidadesEstoque() {
    const res = await api("/api/unidades");
    state.unidades = res.unidades || [];
    renderizarListaUnidades();
  }

  function renderizarListaUnidades() {
    const box = document.getElementById("listaUnidadesEstoque");
    if (!box) return;
    box.innerHTML = "";
    if (!state.unidades || state.unidades.length === 0) {
      box.innerHTML = '<p class="subtitle">Nenhuma unidade cadastrada.</p>';
      return;
    }
    state.unidades.forEach((u) => {
      const baseVal = u.base !== undefined && u.base !== null ? u.base : 1;
      const row = document.createElement("div");
      row.className = "row-card";
      row.innerHTML = `
        <div class="row-card-info">
          <strong>${escapeHtml(u.sigla)} — ${escapeHtml(u.nome)} <span class="status-pill status-ok" style="font-size:0.75rem;">Base: ${baseVal}</span></strong>
          <small>${escapeHtml(u.descricao || "Proporção: 1 " + u.sigla + " = base " + baseVal + " do preço cadastrado")}</small>
        </div>
      `;
      const acoes = document.createElement("div");
      acoes.className = "inline-actions";
      const btnEd = document.createElement("button");
      btnEd.type = "button";
      btnEd.className = "btn-soft btn-sm";
      btnEd.textContent = "Editar";
      btnEd.onclick = () => {
        state.unidadeEditando = u.sigla;
        document.getElementById("umSigla").value = u.sigla;
        document.getElementById("umSigla").disabled = true;
        document.getElementById("umNome").value = u.nome || "";
        document.getElementById("umBase").value = String(baseVal);
        document.getElementById("umDesc").value = u.descricao || "";
        const tit = document.getElementById("tituloFormUnidade");
        if (tit) tit.textContent = `Editar Unidade (${u.sigla})`;
        const btnCanc = document.getElementById("btnCancelarEdicaoUnidade");
        if (btnCanc) btnCanc.classList.remove("hidden");
      };
      const btnDel = document.createElement("button");
      btnDel.type = "button";
      btnDel.className = "btn-soft btn-sm";
      btnDel.style.color = "var(--danger)";
      btnDel.textContent = "Excluir";
      btnDel.onclick = async () => {
        if (!confirm(`Excluir unidade '${u.sigla}'?`)) return;
        try {
          await api(`/api/unidades/${encodeURIComponent(u.sigla)}`, { method: "DELETE" });
          toast("Unidade excluída!");
          await carregarUnidadesEstoque();
        } catch (e) { toast(e.message); }
      };
      acoes.appendChild(btnEd);
      acoes.appendChild(btnDel);
      row.appendChild(acoes);
      box.appendChild(row);
    });
  }

  async function carregarRastreioEstoque() {
    const res = await api("/api/notas");
    state.cadeiaNotas = (res.notas || []).map((n) => ({
      ...n,
      resumoVinculos: n.descricao || ""
    }));
    renderizarListaRastreioEst();
    if (state.cadeiaNotas.length > 0) {
      await carregarVinculosNota(state.cadeiaNotas[0].id, "painelRastreioEst");
    }
  }

  function renderizarListaRastreioEst() {
    const box = document.getElementById("listaNotasRastreioEst");
    if (!box) return;
    const termo = document.getElementById("buscaRastreioEst").value || "";
    const filtradas = filtrarOrdenarBusca(state.cadeiaNotas, termo, (n) => `#${n.id} ${n.tipo} ${n.pessoa} ${n.descricao || ""}`);
    box.innerHTML = "";
    if (filtradas.length === 0) {
      box.innerHTML = '<p class="subtitle">Nenhuma nota encontrada.</p>';
      return;
    }
    filtradas.slice(0, 30).forEach((n) => {
      const card = document.createElement("div");
      card.className = "row-card" + (state.notaSelecionadaVinculo === n.id ? " selected" : "");
      card.style.cursor = "pointer";
      card.innerHTML = `
        <div class="row-card-info">
          <strong>${escapeHtml(n.tipo)} #${n.id} — ${escapeHtml(n.pessoa)}</strong>
          <small>${escapeHtml(n.data)} • ${escapeHtml(n.descricao || "")}</small>
        </div>
        <strong>${moeda(n.valorTotal)}</strong>
      `;
      card.onclick = () => carregarVinculosNota(n.id, "painelRastreioEst");
      box.appendChild(card);
    });
  }

  async function abrirModalProdutoCompleto(produtoExistente, abaInicial) {
    const editando = !!produtoExistente;
    if (!state.unidades || state.unidades.length === 0) {
      try {
        const resUni = await api("/api/unidades");
        state.unidades = resUni.unidades || [];
      } catch (_) {}
    }

    const p = produtoExistente || {
      nome: "",
      precoVenda: "",
      unidade: "UN",
      descricao: "",
      digital: false,
      alturaCm: 0,
      larguraCm: 0,
      comprimentoCm: 0,
      pesoBrutoKg: 0,
      pesoLiquidoKg: 0,
      linksDigitais: [],
      componentesKit: []
    };

    const optsUm = (state.unidades.length
      ? state.unidades
      : [{ sigla: "UN", nome: "Unidade" }, { sigla: "KG", nome: "Quilo" }, { sigla: "L", nome: "Litro" }, { sigla: "CX", nome: "Caixa" }, { sigla: "PCT", nome: "Pacote" }]
    ).map((u) => `<option value="${escapeHtml(u.sigla)}"${u.sigla === p.unidade ? " selected" : ""}>${escapeHtml(u.nome)} (${escapeHtml(u.sigla)})</option>`).join("");

    const optsProdutosKit = state.produtos
      .filter((x) => !editando || x.id !== p.id)
      .map((x) => `<option value="${x.id}">${escapeHtml(x.nome)} (${escapeHtml(x.unidade)})</option>`)
      .join("");

    const linksIniciais = Array.isArray(p.linksDigitais) ? p.linksDigitais.map((l) => ({ ...l })) : [];
    const kitInicial = Array.isArray(p.componentesKit) ? p.componentesKit.map((c) => ({ ...c })) : [];
    const fotosPendentes = [];
    let abaAtiva = abaInicial || "GERAL";

    abrirModal(editando ? `Configurar Produto — ${p.nome}` : (abaAtiva === "KIT" ? "Novo Kit / Conjunto" : "Novo Produto Completo"), `
      <div class="modal-shared-header">
        <div class="two-col">
          <div>
            <label class="field-label" for="mpNome">Nome do produto / kit</label>
            <input id="mpNome" class="input-md" value="${escapeHtml(p.nome)}" placeholder="Ex: Caixa Ovo Branco C / Cartela" />
          </div>
          <div>
            <label class="field-label" for="mpPreco">Preço de venda (R$)</label>
            <input id="mpPreco" class="input-md" type="number" step="0.01" value="${p.precoVenda || ""}" placeholder="18.00" />
          </div>
        </div>
        <div class="two-col" style="margin-top:8px;">
          <div>
            <label class="field-label" for="mpUm">Unidade de Medida</label>
            <select id="mpUm" class="input-md">${optsUm}</select>
          </div>
          <div style="display:flex;align-items:flex-end;">
            <button id="btnQuickUm" class="btn-soft btn-sm" type="button">+ Criar Nova Unidade</button>
          </div>
        </div>
        <div id="quickUmBox" class="hidden" style="margin-top:8px;padding:10px;border:1px solid var(--border);border-radius:10px;">
          <div class="two-col">
            <input id="qUmSigla" class="input-md" placeholder="Sigla (ex.: FD)" maxlength="10" />
            <input id="qUmNome" class="input-md" placeholder="Nome (ex.: Fardo)" />
          </div>
          <button id="btnConfirmQuickUm" class="btn-primary btn-sm" type="button" style="margin-top:8px;">Adicionar Unidade</button>
        </div>
      </div>

      <div class="modal-tabs" id="modalProdTabs">
        <button type="button" class="modal-tab-btn" data-ptab="GERAL">Geral</button>
        <button type="button" class="modal-tab-btn" data-ptab="FISICO">Físico / Cubagem</button>
        <button type="button" class="modal-tab-btn" data-ptab="DIGITAL">Links Digitais</button>
        <button type="button" class="modal-tab-btn" data-ptab="KIT">Kit / Conjunto</button>
        <button type="button" class="modal-tab-btn" data-ptab="IMAGENS">Galeria de Fotos</button>
      </div>

      <div id="pane-GERAL" class="modal-tab-pane">
        <label class="field-label" for="mpTipo">Natureza</label>
        <select id="mpTipo" class="input-md"${editando ? " disabled" : ""}>
          <option value="FISICO"${!p.digital ? " selected" : ""}>Produto Físico (com dimensões/estoque)</option>
          <option value="DIGITAL"${p.digital ? " selected" : ""}>Produto Digital (com links)</option>
        </select>
        <label class="field-label" for="mpDesc">Descrição / Observações</label>
        <input id="mpDesc" class="input-md" value="${escapeHtml(p.descricao || "")}" placeholder="Detalhes úteis para busca e equipe" />
        <div class="two-col">
          <div>
            <label class="field-label" for="mpDurabilidade">Durabilidade padrão (dias)</label>
            <input id="mpDurabilidade" class="input-md" type="number" min="0" value="${p.durabilidadeDias || ""}" placeholder="Ex: 15 (0 = sem validade padrão)" />
          </div>
          <div style="display:flex;align-items:flex-end;padding-bottom:6px;">
            <label style="display:inline-flex;align-items:center;gap:8px;cursor:pointer;font-size:0.86rem;">
              <input id="mpAtualizarLotes" type="checkbox" checked />
              <span>Aplicar validade aos lotes ativos em estoque</span>
            </label>
          </div>
        </div>
      </div>

      <div id="pane-FISICO" class="modal-tab-pane hidden">
        <div class="two-col">
          <div>
            <label class="field-label" for="mpAlt">Altura (cm)</label>
            <input id="mpAlt" class="input-md" type="number" step="0.01" value="${p.alturaCm || 0}" />
          </div>
          <div>
            <label class="field-label" for="mpLarg">Largura (cm)</label>
            <input id="mpLarg" class="input-md" type="number" step="0.01" value="${p.larguraCm || 0}" />
          </div>
        </div>
        <div class="two-col">
          <div>
            <label class="field-label" for="mpComp">Comprimento (cm)</label>
            <input id="mpComp" class="input-md" type="number" step="0.01" value="${p.comprimentoCm || 0}" />
          </div>
          <div>
            <label class="field-label" for="mpPesoBruto">Peso bruto (kg)</label>
            <input id="mpPesoBruto" class="input-md" type="number" step="0.001" value="${p.pesoBrutoKg || 0}" />
          </div>
        </div>
        <label class="field-label" for="mpPesoLiq">Peso líquido (kg)</label>
        <input id="mpPesoLiq" class="input-md" type="number" step="0.001" value="${p.pesoLiquidoKg || 0}" />
        <div id="mpCubagemResumo" class="cubagem-box">Cubagem: 0,00 cm³ (0,000 L)</div>
      </div>

      <div id="pane-DIGITAL" class="modal-tab-pane hidden">
        <p class="subtitle">Adicione links de acesso, catálogo, ficha técnica ou download.</p>
        <div class="two-col">
          <input id="mpLinkTitulo" class="input-md" placeholder="Título do link (ex.: Catálogo PDF)" />
          <input id="mpLinkUrl" class="input-md" placeholder="https://..." />
        </div>
        <button id="btnAddLinkDigital" class="btn-soft btn-sm" type="button" style="margin-top:8px;">+ Adicionar Link</button>
        <div id="mpListaLinks" class="cards-list" style="margin-top:10px;"></div>
      </div>

      <div id="pane-KIT" class="modal-tab-pane hidden">
        <p class="subtitle">Defina se este produto é um conjunto composto por outros produtos do catálogo.</p>
        <div class="pdv-split-row">
          <select id="mpKitProdSelect" class="input-md">${optsProdutosKit || '<option value="">Cadastre outros produtos primeiro</option>'}</select>
          <input id="mpKitQtd" class="input-md" type="number" step="0.01" min="0.01" value="1" placeholder="Qtd" />
          <button id="btnAddCompKit" class="btn-soft btn-sm" type="button">+ Incluir</button>
        </div>
        <div id="mpListaKit" class="cards-list" style="margin-top:10px;"></div>
      </div>

      <div id="pane-IMAGENS" class="modal-tab-pane hidden">
        <p class="subtitle">Envie fotos do produto, defina a imagem principal ou remova imagens antigas.</p>
        <div class="inline-actions">
          <input id="mpInputFoto" type="file" accept="image/*" multiple />
        </div>
        <div id="mpGaleriaFotos" class="gallery-grid"></div>
      </div>

      <div class="inline-actions save-bar">
        <button id="btnSalvarProdutoCompleto" class="btn-success btn-lg full-width" type="button">
          ${editando ? "Salvar Alterações do Produto" : "Salvar Novo Produto"}
        </button>
      </div>
    `);

    function ativarAbaModal(tab) {
      abaAtiva = tab;
      document.querySelectorAll("#modalProdTabs .modal-tab-btn").forEach((b) => {
        b.classList.toggle("active", b.dataset.ptab === tab);
      });
      ["GERAL", "FISICO", "DIGITAL", "KIT", "IMAGENS"].forEach((t) => {
        document.getElementById("pane-" + t).classList.toggle("hidden", t !== tab);
      });
    }

    document.querySelectorAll("#modalProdTabs .modal-tab-btn").forEach((b) => {
      b.onclick = () => ativarAbaModal(b.dataset.ptab);
    });
    ativarAbaModal(abaAtiva);

    function atualizarCubagem() {
      const a = Number(document.getElementById("mpAlt").value || 0);
      const l = Number(document.getElementById("mpLarg").value || 0);
      const c = Number(document.getElementById("mpComp").value || 0);
      const vol = a * l * c;
      document.getElementById("mpCubagemResumo").textContent =
        `Cubagem calculada: ${vol.toLocaleString("pt-BR", { maximumFractionDigits: 2 })} cm³ (${(vol / 1000).toFixed(3)} L)`;
    }
    ["mpAlt", "mpLarg", "mpComp"].forEach((id) => {
      document.getElementById(id).oninput = atualizarCubagem;
    });
    atualizarCubagem();

    const btnQuickUm = document.getElementById("btnQuickUm");
    if (btnQuickUm && !editando) {
      btnQuickUm.onclick = () => document.getElementById("quickUmBox").classList.toggle("hidden");
      document.getElementById("btnConfirmQuickUm").onclick = async () => {
        try {
          const sigla = document.getElementById("qUmSigla").value.trim().toUpperCase();
          const nome = document.getElementById("qUmNome").value.trim();
          await api("/api/unidades", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ sigla, nome, base: true })
          });
          const opt = document.createElement("option");
          opt.value = sigla;
          opt.textContent = `${nome || sigla} (${sigla})`;
          const selUm = document.getElementById("mpUm");
          selUm.appendChild(opt);
          selUm.value = sigla;
          document.getElementById("quickUmBox").classList.add("hidden");
          toast("Unidade " + sigla + " criada!");
        } catch (e) {
          toast(e.message);
        }
      };
    }

    function renderLinks() {
      const box = document.getElementById("mpListaLinks");
      box.innerHTML = "";
      if (linksIniciais.length === 0) {
        box.innerHTML = '<p class="subtitle">Nenhum link adicionado.</p>';
        return;
      }
      linksIniciais.forEach((lk, idx) => {
        const row = document.createElement("div");
        row.className = "row-card";
        row.innerHTML = `<div><strong>${escapeHtml(lk.titulo || "Link")}</strong><div><small>${escapeHtml(lk.url)}</small></div></div>`;
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "btn-soft btn-sm";
        btn.innerHTML = icon("x", 13);
        btn.onclick = () => {
          linksIniciais.splice(idx, 1);
          renderLinks();
        };
        row.appendChild(btn);
        box.appendChild(row);
      });
    }
    document.getElementById("btnAddLinkDigital").onclick = () => {
      const url = document.getElementById("mpLinkUrl").value.trim();
      const titulo = document.getElementById("mpLinkTitulo").value.trim() || "Acesso";
      if (!url) return toast("Informe a URL do link digital.");
      linksIniciais.push({ titulo, url });
      document.getElementById("mpLinkUrl").value = "";
      document.getElementById("mpLinkTitulo").value = "";
      renderLinks();
    };
    renderLinks();

    function renderKit() {
      const box = document.getElementById("mpListaKit");
      box.innerHTML = "";
      if (kitInicial.length === 0) {
        box.innerHTML = '<p class="subtitle">Sem componentes neste produto.</p>';
        return;
      }
      kitInicial.forEach((ck, idx) => {
        const row = document.createElement("div");
        row.className = "row-card";
        row.innerHTML = `<div><strong>${escapeHtml(ck.nome)}</strong><div><small>Quantidade: ${ck.quantidade} ${escapeHtml(ck.unidade || "")}</small></div></div>`;
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "btn-soft btn-sm";
        btn.innerHTML = icon("trash", 14);
        btn.onclick = () => {
          kitInicial.splice(idx, 1);
          renderKit();
        };
        row.appendChild(btn);
        box.appendChild(row);
      });
    }
    document.getElementById("btnAddCompKit").onclick = () => {
      const sel = document.getElementById("mpKitProdSelect");
      const idComp = Number(sel.value);
      const qtd = Number(document.getElementById("mpKitQtd").value || 1);
      if (!idComp || qtd <= 0) return toast("Escolha um produto e quantidade válida.");
      const ref = state.produtos.find((x) => x.id === idComp);
      const existente = kitInicial.find((c) => Number(c.idProduto) === idComp);
      if (existente) existente.quantidade += qtd;
      else kitInicial.push({ idProduto: idComp, nome: ref ? ref.nome : "Item #" + idComp, unidade: ref ? ref.unidade : "UN", quantidade: qtd });
      renderKit();
    };
    renderKit();

    async function renderGaleria() {
      const box = document.getElementById("mpGaleriaFotos");
      box.innerHTML = "";
      if (editando) {
        try {
          const res = await api(`/api/produtos/${p.id}/imagens`);
          const imgs = res.imagens || [];
          if (imgs.length === 0) {
            box.innerHTML = '<p class="subtitle">Nenhuma imagem salva ainda para este produto.</p>';
            return;
          }
          imgs.forEach((im) => {
            const item = document.createElement("div");
            item.className = "gallery-item" + (im.principal ? " is-main" : "");
            item.innerHTML = `
              <img src="${escapeHtml(im.urlArquivo)}" alt="${escapeHtml(im.nomeOriginal || "Foto")}" />
              <small>${im.principal ? "Foto Principal" : escapeHtml(im.nomeOriginal || "Imagem #" + im.id)}</small>
            `;
            const btns = document.createElement("div");
            btns.className = "inline-actions";
            if (!im.principal) {
              const btnPrinc = document.createElement("button");
              btnPrinc.type = "button";
              btnPrinc.className = "btn-soft btn-sm";
              btnPrinc.textContent = "Principal";
              btnPrinc.onclick = async () => {
                await api(`/api/produtos/${p.id}/imagens/${im.id}/principal`, { method: "POST" });
                toast("Foto principal atualizada!");
                await renderGaleria();
                await carregarEstoque();
              };
              btns.appendChild(btnPrinc);
            }
            const btnDel = document.createElement("button");
            btnDel.type = "button";
            btnDel.className = "btn-danger-soft btn-sm";
            btnDel.innerHTML = icon("trash", 13);
            btnDel.onclick = async () => {
              await api(`/api/produtos/${p.id}/imagens/${im.id}`, { method: "DELETE" });
              toast("Foto removida.");
              await renderGaleria();
              await carregarEstoque();
            };
            btns.appendChild(btnDel);
            item.appendChild(btns);
            box.appendChild(item);
          });
        } catch (e) {
          box.innerHTML = `<p class="text-danger">${escapeHtml(e.message)}</p>`;
        }
      } else {
        if (fotosPendentes.length === 0) {
          box.innerHTML = '<p class="subtitle">As imagens selecionadas serão enviadas logo ao salvar o produto.</p>';
          return;
        }
        fotosPendentes.forEach((fp, idx) => {
          const item = document.createElement("div");
          item.className = "gallery-item" + (fp.isPrincipal ? " is-main" : "");
          item.innerHTML = `
            <img src="${fp.base64}" alt="${escapeHtml(fp.nomeOriginal)}" />
            <small>${fp.isPrincipal ? "Principal" : escapeHtml(fp.nomeOriginal)}</small>
          `;
          const btnRem = document.createElement("button");
          btnRem.type = "button";
          btnRem.className = "btn-danger-soft btn-sm";
          btnRem.textContent = "Remover";
          btnRem.onclick = () => {
            fotosPendentes.splice(idx, 1);
            renderGaleria();
          };
          item.appendChild(btnRem);
          box.appendChild(item);
        });
      }
    }

    document.getElementById("mpInputFoto").onchange = (e) => {
      const files = [...(e.target.files || [])];
      files.forEach((file) => {
        window.SazonaliseiMedia.lerArquivoImagemBase64(file, async (dataUrl) => {
          if (editando) {
            try {
              await api(`/api/produtos/${p.id}/imagens`, {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ nomeOriginal: file.name, base64: dataUrl, isPrincipal: false })
              });
              toast("Foto enviada!");
              await renderGaleria();
              await carregarEstoque();
            } catch (err) {
              toast(err.message);
            }
          } else {
            fotosPendentes.push({
              nomeOriginal: file.name,
              base64: dataUrl,
              isPrincipal: fotosPendentes.length === 0
            });
            renderGaleria();
          }
        });
      });
      e.target.value = "";
    };
    renderGaleria();

    document.getElementById("btnSalvarProdutoCompleto").onclick = async () => {
      try {
        const body = {
          nome: document.getElementById("mpNome").value,
          precoVenda: document.getElementById("mpPreco").value,
          siglaUm: document.getElementById("mpUm").value,
          descricao: document.getElementById("mpDesc").value,
          digital: document.getElementById("mpTipo").value === "DIGITAL",
          alturaCm: document.getElementById("mpAlt").value,
          larguraCm: document.getElementById("mpLarg").value,
          comprimentoCm: document.getElementById("mpComp").value,
          pesoBrutoKg: document.getElementById("mpPesoBruto").value,
          pesoLiquidoKg: document.getElementById("mpPesoLiq").value,
          durabilidadeDias: document.getElementById("mpDurabilidade").value ? Number(document.getElementById("mpDurabilidade").value) : null,
          atualizarLotes: !!document.getElementById("mpAtualizarLotes").checked,
          links: linksIniciais,
          componentesKit: kitInicial.map((c) => ({ idProduto: Number(c.idProduto), quantidade: Number(c.quantidade) }))
        };

        if (editando) {
          await api(`/api/produtos/${p.id}/editar`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(body)
          });
          toast("Produto atualizado!");
        } else {
          const created = await api("/api/produtos", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(body)
          });
          if (created.id && fotosPendentes.length > 0) {
            for (const fp of fotosPendentes) {
              await api(`/api/produtos/${created.id}/imagens`, {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify(fp)
              });
            }
          }
          toast("Produto cadastrado com sucesso!");
        }
        fecharModal();
        await carregarEstoque();
      } catch (e) {
        toast(e.message);
      }
    };
  }

  function abrirModalEditarPreco(p) {
    abrirModal("Atualizar Preço — " + p.nome, `
      <label class="field-label">Novo preço de venda (R$)</label>
      <input id="epValor" class="input-lg" type="number" step="0.01" value="${p.precoVenda}" />
      <div class="inline-actions save-bar">
        <button id="btnSalvarEp" class="btn-success btn-lg full-width" type="button">Atualizar Preço</button>
      </div>
    `);
    document.getElementById("btnSalvarEp").onclick = async () => {
      try {
        await api("/api/produtos/preco", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ idProduto: p.id, novoPreco: document.getElementById("epValor").value })
        });
        fecharModal();
        toast("Preço atualizado!");
        await carregarEstoque();
      } catch (e) {
        toast(e.message);
      }
    };
  }

  function abrirModalRegistrarPerda(p, lote) {
    abrirModal("Registrar Perda — " + p.nome, `
      <p class="subtitle">Lote disponível: ${lote.quantidadeDisponivel} ${escapeHtml(p.unidade)} (Validade: ${escapeHtml(lote.validade || "N/I")})</p>
      <label class="field-label">Quantidade perdida</label>
      <input id="perdaQtd" class="input-md" type="number" step="0.01" value="1" />
      <label class="field-label">Motivo</label>
      <input id="perdaMotivo" class="input-md" value="Avaria ou vencimento" />
      <div class="inline-actions save-bar">
        <button id="btnSalvarPerda" class="btn-danger-soft btn-lg full-width" type="button">Confirmar Baixa de Perda</button>
      </div>
    `);
    document.getElementById("btnSalvarPerda").onclick = async () => {
      try {
        await api("/api/notas/perda", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            idLote: lote.idLote,
            quantidade: document.getElementById("perdaQtd").value,
            motivo: document.getElementById("perdaMotivo").value
          })
        });
        fecharModal();
        toast("Perda registrada.");
        await carregarEstoque();
      } catch (e) {
        toast(e.message);
      }
    };
  }

  async function abrirModalNovaCompra() {
    const [resPes, resProd] = await Promise.all([api("/api/pessoas"), api("/api/produtos")]);
    const fornecedores = (resPes.pessoas || []).filter((p) => p.fornecedor);
    const produtos = resProd.produtos || [];
    if (fornecedores.length === 0 || produtos.length === 0) {
      toast("Cadastre ao menos 1 fornecedor e 1 produto (ou use o Chat/Foto da Nota).");
      return;
    }
    const optsForn = fornecedores.map((f) => `<option value="${f.id}">${escapeHtml(f.nome)}</option>`).join("");
    const optsProd = produtos.map((p) => `<option value="${p.id}">${escapeHtml(p.nome)} (${escapeHtml(p.unidade)})</option>`).join("");
    const itensCompra = [];

    abrirModal("Entrada de Mercadoria (Compra)", `
      <label class="field-label" for="ncForn">Fornecedor</label>
      <select id="ncForn" class="input-md">${optsForn}</select>

      <div style="margin-top:10px;padding:12px;border:1px solid var(--border);border-radius:12px;background:var(--surface-alt);">
        <label class="field-label" for="ncProd">Produto</label>
        <select id="ncProd" class="input-md">${optsProd}</select>
        <div class="two-col">
          <div>
            <label class="field-label" for="ncQtd">Quantidade</label>
            <input id="ncQtd" class="input-md" type="number" step="0.01" min="0.01" value="10" />
          </div>
          <div>
            <label class="field-label" for="ncCusto">Custo unitário (R$)</label>
            <input id="ncCusto" class="input-md" type="number" step="0.01" min="0" value="10.00" />
          </div>
        </div>
        <div class="two-col" style="align-items:end;">
          <div>
            <label class="field-label" for="ncValidade">Validade (opcional)</label>
            <input id="ncValidade" class="input-md" type="date" />
          </div>
          <div>
            <button id="btnAddItemNc" class="btn-soft btn-md full-width" type="button">${icon("plus", 14)} Adicionar Produto à Lista</button>
          </div>
        </div>
      </div>

      <div id="ncListaItensWrap" style="margin-top:10px;">
        <div class="section-title-row" style="margin-bottom:6px;">
          <strong style="font-size:0.88rem;">Itens da Nota de Entrada (<span id="ncQtdItens">0</span>)</strong>
          <strong style="font-size:0.88rem;" id="ncTotalGeral">Total: R$ 0,00</strong>
        </div>
        <div id="ncListaItens" class="cards-list"></div>
      </div>

      <div class="inline-actions save-bar">
        <button id="btnSalvarNc" class="btn-success btn-lg full-width" type="button">Registrar Entrada</button>
      </div>
    `);

    function lerItemAtualFormulario() {
      const idProd = Number(document.getElementById("ncProd").value);
      const prodObj = produtos.find((p) => Number(p.id) === idProd);
      const qtd = Number(String(document.getElementById("ncQtd").value || "0").replace(",", "."));
      const custo = Number(String(document.getElementById("ncCusto").value || "0").replace(",", "."));
      const val = document.getElementById("ncValidade").value;
      if (!idProd || !(qtd > 0) || custo < 0) {
        return null;
      }
      const item = {
        idProduto: idProd,
        nomeProduto: prodObj ? prodObj.nome : `Produto #${idProd}`,
        unidade: prodObj ? prodObj.unidade : "",
        quantidade: String(qtd),
        valor: custo.toFixed(2)
      };
      if (val) item.dataValidade = val;
      return item;
    }

    function renderListaCompra() {
      const lista = document.getElementById("ncListaItens");
      const qtdEl = document.getElementById("ncQtdItens");
      const totEl = document.getElementById("ncTotalGeral");
      if (!lista) return;
      lista.innerHTML = "";
      let total = 0;
      if (itensCompra.length === 0) {
        lista.innerHTML = '<div class="empty-msg">Nenhum item adicionado ainda. Clique em "Adicionar Produto à Lista" para incluir vários produtos, ou clique direto em "Registrar Entrada" para lançar o item acima.</div>';
      } else {
        itensCompra.forEach((it, idx) => {
          const sub = Number(it.quantidade) * Number(it.valor);
          total += sub;
          const row = document.createElement("div");
          row.className = "item-card";
          row.style.cssText = "display:flex;justify-content:space-between;align-items:center;gap:10px;padding:8px 10px;";
          row.innerHTML = `
            <div>
              <strong>${escapeHtml(it.nomeProduto)}</strong>
              <div class="status-text">${escapeHtml(it.quantidade)} ${escapeHtml(it.unidade)} × ${moeda(it.valor)} = <strong>${moeda(sub)}</strong>${it.dataValidade ? ` • Val: ${escapeHtml(it.dataValidade)}` : ""}</div>
            </div>
            <button type="button" class="btn-soft btn-sm" data-nc-del="${idx}" aria-label="Remover item">${icon("trash", 14)}</button>
          `;
          row.querySelector("[data-nc-del]").onclick = () => {
            itensCompra.splice(idx, 1);
            renderListaCompra();
          };
          lista.appendChild(row);
        });
      }
      if (qtdEl) qtdEl.textContent = String(itensCompra.length);
      if (totEl) totEl.textContent = "Total: " + moeda(total);
    }

    document.getElementById("btnAddItemNc").onclick = () => {
      const item = lerItemAtualFormulario();
      if (!item) {
        toast("Informe um produto, quantidade maior que zero e custo válido.");
        return;
      }
      itensCompra.push(item);
      document.getElementById("ncValidade").value = "";
      renderListaCompra();
    };
    renderListaCompra();

    document.getElementById("btnSalvarNc").onclick = async () => {
      try {
        let itensEnvio = itensCompra.map((it) => {
          const obj = { idProduto: it.idProduto, quantidade: it.quantidade, valor: it.valor };
          if (it.dataValidade) obj.dataValidade = it.dataValidade;
          return obj;
        });
        if (itensEnvio.length === 0) {
          const unico = lerItemAtualFormulario();
          if (!unico) {
            toast("Adicione ao menos um produto válido para registrar a entrada.");
            return;
          }
          const obj = { idProduto: unico.idProduto, quantidade: unico.quantidade, valor: unico.valor };
          if (unico.dataValidade) obj.dataValidade = unico.dataValidade;
          itensEnvio = [obj];
        }
        await api("/api/notas/compra", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            idFornecedor: Number(document.getElementById("ncForn").value),
            itens: itensEnvio
          })
        });
        fecharModal();
        toast(`Entrada de estoque registrada (${itensEnvio.length} ${itensEnvio.length === 1 ? "item" : "itens"})!`);
        await carregarEstoque();
      } catch (e) {
        toast(e.message);
      }
    };
  }

  // ==================== 4. PESSOAS ====================
  async function carregarPessoas() {
    const d = await api("/api/pessoas");
    state.pessoas = d.pessoas || [];
    renderizarPessoas();
  }

  function renderizarPessoas() {
    const termo = document.getElementById("buscaPessoa").value || "";
    const cont = document.getElementById("listaPessoasCards");
    cont.innerHTML = "";
    const porBusca = filtrarOrdenarBusca(state.pessoas, termo, (p) => `${p.nome} ${p.documento || ""}`);
    const filtrados = porBusca.filter((p) => {
      return state.filtroPessoa === "TODOS"
        || (state.filtroPessoa === "CLIENTE" && p.cliente)
        || (state.filtroPessoa === "FORNECEDOR" && p.fornecedor);
    });

    if (filtrados.length === 0) {
      cont.innerHTML = '<p class="subtitle">Nenhuma pessoa cadastrada neste filtro.</p>';
      return;
    }

    filtrados.forEach((p) => {
      const card = document.createElement("div");
      card.className = "row-card";
      card.innerHTML = `
        <div class="row-card-info">
          <strong>${escapeHtml(p.nome)} <span class="status-pill status-ok">${escapeHtml(p.papel)}</span></strong>
          <small>${p.documento ? "Documento: " + escapeHtml(p.documento) : "Cadastro simples"}${p.limite > 0 ? " • Limite fiado: " + moeda(p.limite) : ""}</small>
        </div>
      `;
      const btnHist = document.createElement("button");
      btnHist.type = "button";
      btnHist.className = "btn-soft btn-sm";
      btnHist.innerHTML = `${icon("fileText", 14)} <span>Ver Histórico</span>`;
      btnHist.onclick = () => verHistoricoPessoa(p);
      card.appendChild(btnHist);
      cont.appendChild(card);
    });
  }

  function abrirModalNovaPessoa() {
    abrirModal("+ Nova Pessoa", `
      <label class="field-label">Nome completo ou empresa</label>
      <input id="pesNome" class="input-md" placeholder="Ex: Dona Maria ou Distribuidora Norte" />
      <label class="field-label">Tipo</label>
      <select id="pesPapel" class="input-md">
        <option value="CLIENTE">Cliente</option>
        <option value="FORNECEDOR">Fornecedor</option>
        <option value="AMBOS">Cliente e Fornecedor</option>
      </select>
      <details style="margin-top:12px;">
        <summary style="cursor:pointer;font-weight:600;">Dados opcionais (CPF/CNPJ e limite de fiado)</summary>
        <label class="field-label">CPF ou CNPJ</label>
        <input id="pesDoc" class="input-md" />
        <label class="field-label">Limite para fiado (R$)</label>
        <input id="pesLim" class="input-md" type="number" step="0.01" value="0" />
      </details>
      <div class="inline-actions save-bar">
        <button id="btnSalvarPes" class="btn-success btn-lg full-width" type="button">Salvar Pessoa</button>
      </div>
    `);
    document.getElementById("btnSalvarPes").onclick = async () => {
      try {
        await api("/api/pessoas", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            nome: document.getElementById("pesNome").value,
            papel: document.getElementById("pesPapel").value,
            documento: document.getElementById("pesDoc").value,
            limite: document.getElementById("pesLim").value
          })
        });
        fecharModal();
        toast("Pessoa cadastrada!");
        await carregarPessoas();
      } catch (e) {
        toast(e.message);
      }
    };
  }

  async function verHistoricoPessoa(p) {
    try {
      const h = await api(`/api/pessoas/${p.id}/historico`);
      const notas = h.notas || [];
      abrirModal("Histórico — " + p.nome, '<div id="histPessoaModalLista" class="cards-list"></div>', true);
      const box = document.getElementById("histPessoaModalLista");
      if (notas.length === 0) {
        box.innerHTML = '<p class="subtitle">Nenhuma movimentação registrada ainda.</p>';
        return;
      }
      notas.forEach((n) => {
        const idN = n.id || n.idNota;
        const tipoN = n.tipo || n.tipoNota || "Nota";
        const dataN = n.data || n.dataGerada || "";
        const row = document.createElement("div");
        row.className = "row-card";
        row.innerHTML = `
          <div class="row-card-info">
            <strong>${escapeHtml(tipoN)} #${escapeHtml(String(idN || "-"))}</strong>
            <small>${escapeHtml(dataN)}${n.qtdItens != null ? " • " + n.qtdItens + " item(ns)" : ""}${n.descricao ? " • " + escapeHtml(n.descricao) : ""}</small>
          </div>
          <div class="row-card-actions">
            <strong>${moeda(n.valorTotal)}</strong>
          </div>
        `;
        if (idN) {
          const btnVer = document.createElement("button");
          btnVer.type = "button";
          btnVer.className = "btn-primary btn-sm";
          btnVer.textContent = "Ver Nota & Vínculos";
          btnVer.onclick = () => abrirModalDetalhesNota(idN, []);
          row.querySelector(".row-card-actions").appendChild(btnVer);
        }
        box.appendChild(row);
      });
    } catch (e) {
      toast(e.message);
    }
  }

  async function abrirModalDetalhesNota(idNota, pilhaAnterior) {
    const pilha = Array.isArray(pilhaAnterior) ? pilhaAnterior.slice() : [];
    abrirModal(`Detalhes da Nota #${idNota}`, '<p class="subtitle">Carregando dados e cadeia completa de vínculos...</p>', true);
    try {
      const d = await api(`/api/notas/${idNota}/vinculos`);
      const n = d.nota || {};
      const cad = d.cadeiaCompleta || {};
      const itens = d.itens || [];
      const pags = d.pagamentos || [];
      const corpo = document.getElementById("modalCorpo");
      document.getElementById("modalTitulo").textContent = `${n.tipo || "Nota"} #${n.id || idNota} — Detalhes & Vínculos`;
      corpo.innerHTML = "";

      if (pilha.length > 0) {
        const prevId = pilha[pilha.length - 1];
        const btnBack = document.createElement("button");
        btnBack.type = "button";
        btnBack.className = "btn-soft btn-sm";
        btnBack.style.marginBottom = "10px";
        btnBack.textContent = "← Voltar para Nota #" + prevId;
        btnBack.onclick = () => abrirModalDetalhesNota(prevId, pilha.slice(0, -1));
        corpo.appendChild(btnBack);
      }

      const grid = document.createElement("div");
      grid.className = "note-detail-grid";
      grid.innerHTML = `
        <div class="note-detail-box"><small>Tipo &amp; Número</small><strong>${escapeHtml(n.tipo)} #${n.id}</strong></div>
        <div class="note-detail-box"><small>Pessoa / Parceiro</small><strong>${escapeHtml(n.pessoa || "-")}</strong></div>
        <div class="note-detail-box"><small>Data &amp; Hora</small><strong>${escapeHtml(n.data || "-")}</strong></div>
        <div class="note-detail-box"><small>Valor Total</small><strong class="text-success">${moeda(n.valorTotal)}</strong></div>
        ${n.tipo === "Venda" ? `<div class="note-detail-box"><small>CMV / Lucro</small><strong>${moeda(n.cmv)} / ${moeda(n.lucroLiquido)} (${Number(n.margemPct || 0).toFixed(1)}%)</strong></div>` : ""}
      `;
      corpo.appendChild(grid);

      if (n.descricao) {
        const descP = document.createElement("p");
        descP.className = "subtitle";
        descP.textContent = "Descrição: " + n.descricao;
        corpo.appendChild(descP);
      }

      // Itens
      const secItens = document.createElement("div");
      secItens.className = "vinculo-stage";
      secItens.style.marginTop = "12px";
      secItens.innerHTML = "<h3>Itens desta Nota (" + itens.length + ")</h3>";
      if (itens.length === 0) {
        secItens.innerHTML += '<p class="subtitle">Sem itens registrados.</p>';
      } else {
        itens.forEach((it) => {
          const row = document.createElement("div");
          row.className = "vinculo-node";
          row.innerHTML = `
            <div>
              <strong>${escapeHtml(it.produto)}</strong>
              <div><small>${it.quantidade} × ${moeda(it.valor)} = <strong>${moeda(it.subtotal)}</strong>${it.idLoteOrigem ? " • Lote #" + it.idLoteOrigem : ""}</small></div>
            </div>
          `;
          if (it.idNotaCompraOrigem) {
            const btnOrig = document.createElement("button");
            btnOrig.type = "button";
            btnOrig.className = "btn-soft btn-sm";
            btnOrig.textContent = "Abrir Compra #" + it.idNotaCompraOrigem;
            btnOrig.onclick = () => abrirModalDetalhesNota(it.idNotaCompraOrigem, [...pilha, idNota]);
            row.appendChild(btnOrig);
          }
          secItens.appendChild(row);
        });
      }
      corpo.appendChild(secItens);

      // Pagamentos
      const secPag = document.createElement("div");
      secPag.className = "vinculo-stage";
      secPag.innerHTML = "<h3>Pagamentos (" + pags.length + ")</h3>";
      if (pags.length === 0) {
        secPag.innerHTML += '<p class="subtitle">Sem lançamentos de pagamento nesta nota.</p>';
      } else {
        pags.forEach((pg) => {
          const row = document.createElement("div");
          row.className = "vinculo-node";
          row.innerHTML = `
            <div>
              <strong>${escapeHtml(pg.forma)} (${escapeHtml(pg.modalidade)})</strong>
              <span class="status-pill ${pg.liquidado ? "status-ok" : "status-atencao"}">${pg.liquidado ? "Liquidado" : "Em aberto"}</span>
              ${pg.vencimento ? `<div><small>Vencimento: ${escapeHtml(pg.vencimento)}</small></div>` : ""}
            </div>
            <strong>${moeda(pg.valor)}</strong>
          `;
          secPag.appendChild(row);
        });
      }
      corpo.appendChild(secPag);

      // Notas Vinculadas (5 estagios clicaveis dentro do proprio modal)
      const grupos = [
        { titulo: "1. Notas de Origem (Compra)", lista: cad.notasOrigem || d.origens || [] },
        { titulo: "2. Notas de Venda Vinculadas", lista: cad.notasVenda || [] },
        { titulo: "3. Notas de Devolução", lista: cad.notasDevolucao || [] },
        { titulo: "4. Notas de Perda", lista: cad.notasPerda || [] },
        { titulo: "5. Notas de Ressarcimento", lista: cad.notasRessarcimento || [] }
      ];
      const secVinc = document.createElement("div");
      secVinc.className = "vinculo-stage";
      secVinc.innerHTML = "<h3>Todas as Notas Vinculadas a Esta Cadeia</h3>";
      let achouVinc = false;
      grupos.forEach((g) => {
        (g.lista || []).forEach((lnk) => {
          if (Number(lnk.id) === Number(idNota)) return;
          achouVinc = true;
          const row = document.createElement("div");
          row.className = "vinculo-node";
          row.innerHTML = `
            <div>
              <strong>${escapeHtml(g.titulo)} — ${escapeHtml(lnk.tipo)} #${lnk.id}</strong>
              <div><small>${escapeHtml(lnk.pessoa || "")} • ${escapeHtml(lnk.data || "")} • ${moeda(lnk.valorTotal)}</small></div>
            </div>
          `;
          const btnAbr = document.createElement("button");
          btnAbr.type = "button";
          btnAbr.className = "btn-soft btn-sm";
          btnAbr.textContent = "Abrir #" + lnk.id;
          btnAbr.onclick = () => abrirModalDetalhesNota(lnk.id, [...pilha, idNota]);
          row.appendChild(btnAbr);
          secVinc.appendChild(row);
        });
      });
      if (!achouVinc) {
        secVinc.innerHTML += '<p class="subtitle">Nenhuma outra nota vinculada encontrada para este documento.</p>';
      }
      corpo.appendChild(secVinc);
    } catch (e) {
      document.getElementById("modalCorpo").innerHTML = `<p class="text-danger">${escapeHtml(e.message)}</p>`;
    }
  }

  // ==================== 5. FINANCEIRO REAL, RASTREAMENTO EM 5 ETAPAS & EVENTOS ====================
  function alternarSubViewFinanceiro(sub) {
    state.subFinAtual = sub;
    document.querySelectorAll("[data-subfin]").forEach((x) => x.classList.toggle("active", x.dataset.subfin === sub));
    document.getElementById("subview-caixa").classList.toggle("hidden", sub !== "CAIXA");
    document.getElementById("subview-vinculos").classList.toggle("hidden", sub !== "VINCULOS");
    document.getElementById("subview-eventos").classList.toggle("hidden", sub !== "EVENTOS");
  }

  async function carregarFinanceiro() {
    const [fin, notasRes, saz] = await Promise.all([
      api("/api/financeiro"),
      api("/api/notas"),
      api("/api/sazonalidade")
    ]);

    document.getElementById("finReceitaBruta").textContent = moeda(fin.receitaBruta ?? fin.totalVendas);
    document.getElementById("finCmvTotal").textContent = "CMV (Custo): " + moeda(fin.cmvTotal);
    document.getElementById("finLucroLiquido").textContent = moeda(fin.lucroLiquido);
    document.getElementById("finMargemPct").textContent = "Margem: " + Number(fin.margemPercentual || 0).toFixed(1) + "%";
    document.getElementById("finSaldoCaixa").textContent = moeda(fin.saldoCaixaLiquido);
    document.getElementById("finEntradasSaidas").textContent =
      `Entradas: ${moeda(fin.totalEntradasCaixa)} • Saídas: ${moeda(fin.totalSaidasCaixa)}`;
    document.getElementById("finTotalReceber").textContent = moeda(fin.totalReceber);
    document.getElementById("finTotalPagar").textContent = "A pagar: " + moeda(fin.totalPagar);
    document.getElementById("finTotalCompras").textContent = moeda(fin.totalCompras);
    document.getElementById("finTaxasPag").textContent = "Taxas pagamento: " + moeda(fin.taxasPagamento);
    document.getElementById("finTotalPerdas").textContent = moeda(fin.totalPerdas);
    document.getElementById("finPerdasAbatimento").textContent =
      `Devoluções: ${moeda(fin.totalDevolucoes)} • Elegível abatimento: ${moeda(fin.perdasElegiveisAbatimento)}`;

    const formasBox = document.getElementById("listaPorFormaPagamento");
    formasBox.innerHTML = "";
    const formas = fin.porFormaPagamento || [];
    if (formas.length === 0) {
      formasBox.innerHTML = '<p class="subtitle">Nenhum recebimento liquidado registrado ainda.</p>';
    } else {
      formas.forEach((fp) => {
        const card = document.createElement("div");
        card.className = "row-card";
        card.innerHTML = `
          <div class="row-card-info">
            <strong>${escapeHtml(fp.forma)}</strong>
            <small>${fp.quantidade} lançamento(s) liquidado(s)</small>
          </div>
          <strong class="text-success">${moeda(fp.valor)}</strong>
        `;
        formasBox.appendChild(card);
      });
    }

    const titBox = document.getElementById("listaTitulosAberto");
    titBox.innerHTML = "";
    const titulos = fin.titulosEmAberto || [];
    if (titulos.length === 0) {
      titBox.innerHTML = '<p class="subtitle">Nenhuma conta ou parcela em aberto no momento.</p>';
    } else {
      titulos.forEach((t) => {
        const card = document.createElement("div");
        card.className = "row-card";
        const badgeVenc = t.vencido ? '<span class="status-pill status-critico">Vencido</span>' : "";
        card.innerHTML = `
          <div class="row-card-info">
            <strong>${escapeHtml(t.pessoa)} — ${moeda(t.valor)} ${badgeVenc}</strong>
            <small>Nota #${t.idNota} • ${escapeHtml(t.tipoNota)} • ${escapeHtml(t.forma)}${t.vencimento ? " • Vence em " + escapeHtml(t.vencimento) : ""}</small>
          </div>
        `;
        const acoes = document.createElement("div");
        acoes.className = "row-card-actions";

        const btnDetalhes = document.createElement("button");
        btnDetalhes.type = "button";
        btnDetalhes.className = "btn-soft btn-sm";
        btnDetalhes.innerHTML = `${icon("file", 14)} <span>Detalhes</span>`;
        btnDetalhes.onclick = () => abrirModalDetalhesNota(t.idNota, []);

        const btnRastrear = document.createElement("button");
        btnRastrear.type = "button";
        btnRastrear.className = "btn-soft btn-sm";
        btnRastrear.innerHTML = `${icon("link", 14)} <span>Vínculos</span>`;
        btnRastrear.onclick = () => {
          alternarSubViewFinanceiro("VINCULOS");
          carregarVinculosNota(t.idNota, "painelRastreioVinculos");
        };

        const btnQuitar = document.createElement("button");
        btnQuitar.type = "button";
        btnQuitar.className = "btn-success btn-sm";
        btnQuitar.innerHTML = `${icon("check", 14)} <span>Dar Baixa</span>`;
        btnQuitar.onclick = async () => {
          const payload = { idPagamento: t.idPagamento };
          if (t.parcelado && t.numeroParcela != null) payload.numeroParcela = t.numeroParcela;
          await api("/api/pagamentos/quitar", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(payload)
          });
          toast("Conta quitada!");
          await carregarFinanceiro();
        };

        acoes.appendChild(btnDetalhes);
        acoes.appendChild(btnRastrear);
        acoes.appendChild(btnQuitar);
        card.appendChild(acoes);
        titBox.appendChild(card);
      });
    }

    const notasBox = document.getElementById("listaUltimasNotas");
    notasBox.innerHTML = "";
    (notasRes.notas || []).slice(0, 15).forEach((n) => {
      const card = document.createElement("div");
      card.className = "row-card";
      card.innerHTML = `
        <div class="row-card-info">
          <strong>${escapeHtml(n.tipo)} #${n.id} — ${escapeHtml(n.pessoa)}</strong>
          <small>${escapeHtml(n.data)} • ${escapeHtml(n.descricao)}</small>
        </div>
        <div class="row-card-actions">
          <strong>${moeda(n.valorTotal)}</strong>
          <button type="button" class="btn-soft btn-sm btn-detalhes-nota">${icon("file", 14)} Detalhes</button>
          <button type="button" class="btn-soft btn-sm btn-rastrear-nota">${icon("link", 14)} Rastrear</button>
        </div>
      `;
      card.querySelector(".btn-detalhes-nota").onclick = () => abrirModalDetalhesNota(n.id, []);
      card.querySelector(".btn-rastrear-nota").onclick = () => {
        alternarSubViewFinanceiro("VINCULOS");
        carregarVinculosNota(n.id, "painelRastreioVinculos");
      };
      notasBox.appendChild(card);
    });

    state.cadeiaNotas = fin.cadeiaNotas || [];
    renderizarListaVinculosNotas();
    if (!state.notaSelecionadaVinculo && state.cadeiaNotas.length > 0) {
      await carregarVinculosNota(state.cadeiaNotas[0].id, "painelRastreioVinculos");
    }

    const c = saz.climaRio || {};
    const loc = saz.localizacaoAtual || c.localizacaoAtual || {};
    const locTexto = [loc.logradouro, loc.bairro, `${loc.cidade || c.cidade || "Manaus"}/${loc.uf || c.uf || "AM"}`]
      .filter(Boolean).join(" — ");
    const coords = (loc.latitude != null && loc.longitude != null)
      ? ` (Lat: ${Number(loc.latitude).toFixed(4)}, Lon: ${Number(loc.longitude).toFixed(4)})` : "";
    document.getElementById("evLocalizacaoAtual").textContent = "Localização monitorada: " + locTexto + coords;
    document.getElementById("resumoSazonalDetalhe").textContent =
      `${c.cidade}/${c.uf}: ${c.tempMedia}°C (${c.tituloClima}), ${c.rotuloRio}. ${c.impactoCurto}`;

    const prevBox = document.getElementById("listaPrevisaoDias");
    prevBox.innerHTML = "";
    (saz.previsaoDias || []).forEach((p) => {
      const d = document.createElement("div");
      d.className = "forecast-day";
      d.innerHTML = `
        <strong>${escapeHtml(p.diaSemana)} (${escapeHtml(p.data)})</strong>
        <div>${p.tempMin}° / ${p.tempMax}°C (média ${p.tempMedia}°C)</div>
        <small>${escapeHtml(p.condicao)} • ${p.chuvaMm ?? 0} mm</small>
      `;
      prevBox.appendChild(d);
    });

    const evBox = document.getElementById("listaEventosSazonais");
    evBox.innerHTML = "";
    (saz.eventos || []).forEach((ev) => {
      const card = document.createElement("div");
      card.className = "row-card";
      const dist = ev.distanciaKm != null ? ` • ${ev.distanciaKm} km da loja` : "";
      card.innerHTML = `
        <div class="row-card-info">
          <strong>${escapeHtml(ev.nome)} <span class="status-pill status-ok">${escapeHtml(ev.fonte)}</span></strong>
          <small>${icon("calendar", 13)} ${escapeHtml(ev.dataHorario)} • ${icon("mapPin", 13)} ${escapeHtml(ev.localNome)} — ${escapeHtml(ev.bairro)} (${escapeHtml(ev.cidadeUf || "")})${dist}</small>
        </div>
      `;
      const btnIA = document.createElement("button");
      btnIA.type = "button";
      btnIA.className = "btn-soft btn-sm";
      btnIA.innerHTML = `${icon("chat", 14)} <span>Preparar estoque</span>`;
      btnIA.onclick = () => window.SazonaliseiChat.enviarMensagem(
        `Como devo preparar meu estoque para o evento "${ev.nome}" em ${ev.localNome} (${ev.dataHorario})?`
      );
      card.appendChild(btnIA);
      evBox.appendChild(card);
    });
  }

  function renderizarListaVinculosNotas() {
    const box = document.getElementById("listaNotasVinculos");
    if (!box) return;
    const termo = document.getElementById("buscaVinculoNota").value || "";
    box.innerHTML = "";

    const porBusca = filtrarOrdenarBusca(state.cadeiaNotas || [], termo, (n) => `#${n.id} ${n.tipo} ${n.pessoa} ${n.resumoVinculos}`);
    const filtradas = porBusca.filter((n) => {
      const tipoNorm = String(n.tipo || "").toUpperCase();
      return state.filtroVinculo === "TODAS" || tipoNorm.includes(state.filtroVinculo);
    });

    if (filtradas.length === 0) {
      box.innerHTML = '<p class="subtitle">Nenhuma nota encontrada para este filtro.</p>';
      return;
    }

    filtradas.forEach((n) => {
      const card = document.createElement("div");
      card.className = "row-card" + (state.notaSelecionadaVinculo === n.id ? " selected" : "");
      card.style.cursor = "pointer";
      const pagCls = n.statusPagamento === "Quitada" ? "status-ok" : "status-atencao";
      card.innerHTML = `
        <div class="row-card-info">
          <strong>${escapeHtml(n.tipo)} #${n.id} — ${escapeHtml(n.pessoa)} <span class="status-pill ${pagCls}">${escapeHtml(n.statusPagamento)}</span></strong>
          <small>${escapeHtml(n.data)} • ${escapeHtml(n.resumoVinculos)}</small>
        </div>
        <strong>${moeda(n.valorTotal)}</strong>
      `;
      card.onclick = () => carregarVinculosNota(n.id, "painelRastreioVinculos");
      box.appendChild(card);
    });
  }

  function criarEstagioNotas(titulo, lista, vazioMsg, painelTargetId, extraCls) {
    const stage = document.createElement("div");
    stage.className = "cadeia-stage-card " + (extraCls || "");
    stage.innerHTML = `<h3>${titulo}</h3>`;
    if (!lista || lista.length === 0) {
      stage.innerHTML += `<p class="subtitle">${vazioMsg}</p>`;
      return stage;
    }
    lista.forEach((lnk) => {
      const row = document.createElement("div");
      row.className = "vinculo-node";
      row.innerHTML = `
        <div>
          <strong>${escapeHtml(lnk.tipo)} #${lnk.id} — ${escapeHtml(lnk.pessoa)}</strong>
          <div><small>${escapeHtml(lnk.relacao || "")} • ${escapeHtml(lnk.data || "")} • ${moeda(lnk.valorTotal)}</small></div>
        </div>
      `;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "btn-soft btn-sm";
      btn.textContent = "Abrir #" + lnk.id;
      btn.onclick = () => carregarVinculosNota(lnk.id, painelTargetId);
      row.appendChild(btn);
      stage.appendChild(row);
    });
    return stage;
  }

  async function carregarVinculosNota(idNota, targetId) {
    const painelTargetId = targetId || "painelRastreioVinculos";
    state.notaSelecionadaVinculo = idNota;
    renderizarListaVinculosNotas();
    renderizarListaRastreioEst();
    const painel = document.getElementById(painelTargetId);
    if (!painel) return;
    painel.innerHTML = '<p class="subtitle">Rastreando vínculos da nota #' + idNota + '...</p>';

    try {
      const d = await api(`/api/notas/${idNota}/vinculos`);
      const n = d.nota || {};
      const cad = d.cadeiaCompleta || {};
      painel.innerHTML = "";

      const head = document.createElement("div");
      head.className = "vinculo-stage";
      head.innerHTML = `
        <h3>Nota Selecionada</h3>
        <div class="vinculo-node">
          <div>
            <strong>${escapeHtml(n.tipo)} #${n.id} — ${escapeHtml(n.pessoa)}</strong>
            <div><small>${escapeHtml(n.data)}${n.descricao ? " • " + escapeHtml(n.descricao) : ""}</small></div>
          </div>
          <div style="text-align:right;">
            <strong>${moeda(n.valorTotal)}</strong>
            ${n.tipo === "Venda" ? `<div><small>CMV: ${moeda(n.cmv)} • Lucro: ${moeda(n.lucroLiquido)} (${Number(n.margemPct || 0).toFixed(1)}%)</small></div>` : ""}
          </div>
        </div>
      `;
      painel.appendChild(head);

      // Cadeia visual completa em 5 etapas
      const timeline = document.createElement("div");
      timeline.className = "cadeia-timeline";
      timeline.appendChild(criarEstagioNotas("1. Nota de Origem (Compra)", cad.notasOrigem || d.origens || [], "Nenhuma compra anterior vinculada.", painelTargetId, ""));
      timeline.appendChild(criarEstagioNotas("2. Nota de Venda", cad.notasVenda || [], "Nenhuma venda associada.", painelTargetId, ""));
      timeline.appendChild(criarEstagioNotas("3. Nota de Devolução", cad.notasDevolucao || [], "Nenhuma devolução associada.", painelTargetId, "stage-dev"));
      timeline.appendChild(criarEstagioNotas("4. Nota de Perda", cad.notasPerda || [], "Nenhuma perda associada.", painelTargetId, "stage-perda"));

      const ressStage = criarEstagioNotas("5. Ressarcimento & Itens de Ressarcimento", cad.notasRessarcimento || [], "Nenhuma nota de ressarcimento vinculada.", painelTargetId, "stage-ress");
      const itensRess = cad.itensRessarcimento || [];
      if (itensRess.length > 0) {
        itensRess.forEach((ir) => {
          const row = document.createElement("div");
          row.className = "vinculo-node";
          row.innerHTML = `
            <div>
              <strong>Item de Ressarcimento: ${escapeHtml(ir.produto || "Item #" + ir.idItem)}</strong>
              <div><small>Compra abatida #${ir.idNotaCompra} • Qtd: ${ir.quantidade} • Abatimento: ${moeda(ir.valorAbatido)}${ir.descricao ? " • " + escapeHtml(ir.descricao) : ""}</small></div>
            </div>
            <span class="ressarcimento-badge">Ressarcido</span>
          `;
          ressStage.appendChild(row);
        });
      }
      timeline.appendChild(ressStage);
      painel.appendChild(timeline);

      // Itens detalhados (FIFO + flag item de ressarcimento)
      const stageItens = document.createElement("div");
      stageItens.className = "vinculo-stage";
      stageItens.style.marginTop = "12px";
      stageItens.innerHTML = `<h3>${icon("box", 15)} Itens &amp; Rastreamento de Lote (FIFO)</h3>`;
      const itens = d.itens || [];
      if (itens.length === 0) {
        stageItens.innerHTML += '<p class="subtitle">Sem itens nesta nota.</p>';
      } else {
        itens.forEach((it) => {
          const row = document.createElement("div");
          row.className = "vinculo-node";
          const origemTxt = it.idNotaCompraOrigem
            ? `Veio do Lote #${it.idLoteOrigem} (Compra #${it.idNotaCompraOrigem}${it.fornecedorOrigem ? " - " + escapeHtml(it.fornecedorOrigem) : ""})`
            : "Lote próprio / direto";
          const badgeRess = it.itemRessarcimento ? ' <span class="ressarcimento-badge">Item de Ressarcimento</span>' : "";
          row.innerHTML = `
            <div>
              <strong>${escapeHtml(it.produto)}${badgeRess}</strong>
              <div><small>${it.quantidade} × ${moeda(it.valor)} = ${moeda(it.subtotal)} • ${origemTxt}</small></div>
            </div>
          `;
          if (it.idNotaCompraOrigem) {
            const btnOrig = document.createElement("button");
            btnOrig.type = "button";
            btnOrig.className = "btn-soft btn-sm";
            btnOrig.textContent = "Ir Compra #" + it.idNotaCompraOrigem;
            btnOrig.onclick = () => carregarVinculosNota(it.idNotaCompraOrigem, painelTargetId);
            row.appendChild(btnOrig);
          }
          stageItens.appendChild(row);
        });
      }
      painel.appendChild(stageItens);

      // Pagamentos
      const stagePag = document.createElement("div");
      stagePag.className = "vinculo-stage";
      stagePag.innerHTML = `<h3>${icon("creditCard", 15)} Pagamentos &amp; Quitação</h3>`;
      const pags = d.pagamentos || [];
      if (pags.length === 0) {
        stagePag.innerHTML += '<p class="subtitle">Sem pagamentos registrados nesta nota.</p>';
      } else {
        pags.forEach((p) => {
          const row = document.createElement("div");
          row.className = "vinculo-node";
          const stCls = p.liquidado ? "status-ok" : "status-atencao";
          row.innerHTML = `
            <div>
              <strong>${escapeHtml(p.forma)} (${escapeHtml(p.modalidade)})</strong>
              <span class="status-pill ${stCls}">${p.liquidado ? "Liquidado" : "Em aberto"}</span>
              ${p.vencimento ? `<div><small>Vencimento: ${escapeHtml(p.vencimento)}</small></div>` : ""}
            </div>
            <strong>${moeda(p.valor)}</strong>
          `;
          stagePag.appendChild(row);
        });
      }
      painel.appendChild(stagePag);

      if (d.fatorExterno) {
        const vf = d.fatorExterno;
        const stageExt = document.createElement("div");
        stageExt.className = "vinculo-stage";
        stageExt.innerHTML = `
          <h3>${icon("thermometer", 15)} Contexto Externo Gravado na Nota</h3>
          <div class="vinculo-node">
            <div>
              <strong>${escapeHtml(vf.cidadeUf)} • ${vf.tempMedia ?? "--"}°C (${vf.chuvaMm ?? 0} mm)</strong>
              <div><small>Vazão do Rio: ${vf.vazaoRio ?? "--"} m³/s • Eventos ativos: ${vf.eventosAtivos ?? 0}${vf.calendario ? " • " + escapeHtml(vf.calendario) : ""}</small></div>
            </div>
          </div>
        `;
        painel.appendChild(stageExt);
      }
    } catch (e) {
      painel.innerHTML = `<p class="text-danger">Não foi possível carregar os vínculos: ${escapeHtml(e.message)}</p>`;
    }
  }

  // ==================== 6. AJUSTES ====================
  async function carregarAjustes() {
    const cfg = await api("/api/config");
    document.getElementById("selectTemaConfig").value = state.temaModo;
    document.getElementById("chkLetraGrande").checked = document.body.classList.contains("font-large");
    document.getElementById("chkVozAuto").checked = window.SazonaliseiMedia.isVozAutomatica();
    document.getElementById("cfgCidade").value = cfg.cidade || "Manaus";
    document.getElementById("cfgUf").value = cfg.uf || "AM";
    document.getElementById("cfgProvedor").value = cfg.provedor || "gemini";
    document.getElementById("cfgFailover").value = cfg.failover || "gemini,japiim";
    document.getElementById("cfgGeminiModelo").value = cfg.geminiModelo || "gemini-3-flash-preview";
    document.getElementById("cfgJapiimUrl").value = cfg.japiimUrl || "https://japiim.com.br";

    if (cfg.geminiConfigurado) document.getElementById("statusGemini").textContent = "Chave salva (" + cfg.geminiChaveMascarada + ")";
    if (cfg.japiimConfigurado) document.getElementById("statusJapiim").textContent = "Chave salva (" + cfg.japiimChaveMascarada + ")";
    if (cfg.symplaConfigurado) document.getElementById("statusSympla").textContent = "Token salvo (" + cfg.symplaChaveMascarada + ")";

    if (cfg.japiimModelo) {
      const sel = document.getElementById("cfgJapiimModelo");
      if (![...sel.options].some((o) => o.value === cfg.japiimModelo)) {
        const opt = document.createElement("option");
        opt.value = cfg.japiimModelo;
        opt.textContent = cfg.japiimModelo;
        sel.appendChild(opt);
      }
      sel.value = cfg.japiimModelo;
    }

    await carregarStatusBanco();
  }

  async function carregarStatusBanco() {
    const el = document.getElementById("statusBancoResumo");
    if (!el) return;
    try {
      const b = await api("/api/banco/status");
      const cnt = b.contadores || {};
      document.getElementById("cfgBancoModo").value = b.modoConfigurado || "auto";
      if (b.urlConfigurada) document.getElementById("cfgBancoUrl").value = b.urlConfigurada;
      if (b.usuario && b.usuario !== "sa") document.getElementById("cfgBancoUser").value = b.usuario;
      const st = b.conectado ? "Conectado" : "Desconectado";
      el.textContent = `${st} • ${b.motorNome || b.modoAtivo} | Produtos: ${cnt.produtos || 0}, Pessoas: ${cnt.pessoas || 0}, Notas: ${cnt.notas || 0}${b.aviso ? " • " + b.aviso : ""}`;
    } catch (e) {
      el.textContent = "Erro ao consultar banco: " + e.message;
    }
  }

  async function salvarConfigBanco() {
    const payload = {
      modo: document.getElementById("cfgBancoModo").value,
      url: document.getElementById("cfgBancoUrl").value,
      usuario: document.getElementById("cfgBancoUser").value,
      senha: document.getElementById("cfgBancoSenha").value
    };
    const r = await api("/api/banco/config", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload)
    });
    toast(r.sucesso ? "Conexão com banco atualizada!" : "Falha na reconexão; verifique os dados.");
    await carregarStatusBanco();
  }

  async function salvarAjustes() {
    const payload = {
      provedor: document.getElementById("cfgProvedor").value,
      failover: document.getElementById("cfgFailover").value,
      geminiChave: document.getElementById("cfgGeminiChave").value,
      geminiModelo: document.getElementById("cfgGeminiModelo").value,
      japiimUrl: document.getElementById("cfgJapiimUrl").value,
      japiimChave: document.getElementById("cfgJapiimChave").value,
      japiimModelo: document.getElementById("cfgJapiimModelo").value,
      symplaToken: document.getElementById("cfgSymplaToken").value,
      cidade: document.getElementById("cfgCidade").value,
      uf: document.getElementById("cfgUf").value
    };
    await api("/api/config", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload)
    });
    toast("Configurações salvas e aplicadas!");
    await carregarAjustes();
    if (window.SazonaliseiChat && window.SazonaliseiChat.carregarResumoInicial) {
      await window.SazonaliseiChat.carregarResumoInicial(false);
    }
  }

  async function testarServico(servico, statusElId) {
    const el = document.getElementById(statusElId);
    el.textContent = "Testando...";
    try {
      const r = await api("/api/config/testar", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ servico })
      });
      el.innerHTML = `${icon(r.ok ? "check" : "x", 14)} ${escapeHtml(r.mensagem || "")}`;
    } catch (e) {
      el.innerHTML = `${icon("x", 14)} ${escapeHtml(e.message)}`;
    }
  }

  async function buscarModelosJapiim() {
    const status = document.getElementById("statusJapiim");
    status.textContent = "Buscando modelos...";
    try {
      const r = await api("/api/config/japiim/modelos");
      const sel = document.getElementById("cfgJapiimModelo");
      sel.innerHTML = '<option value="">Automático (escolher melhor disponível)</option>';
      (r.modelos || []).forEach((m) => {
        const opt = document.createElement("option");
        opt.value = m;
        opt.textContent = m;
        sel.appendChild(opt);
      });
      status.textContent = `${r.modelos.length} modelo(s) encontrados`;
    } catch (e) {
      status.textContent = e.message;
    }
  }

  // ==================== TEMA, ACESSIBILIDADE & MODAL ====================
  function aplicarTemaEfetivo() {
    document.body.classList.remove("theme-light", "theme-dark", "theme-clima-quente", "theme-clima-chuva", "theme-clima-ameno");
    if (state.temaModo === "dark") {
      document.body.classList.add("theme-dark");
    } else if (state.temaModo === "clima" && state.climaAtual) {
      const est = state.climaAtual.estadoClima;
      if (est === "QUENTE") document.body.classList.add("theme-clima-quente");
      else if (est === "CHUVOSO") document.body.classList.add("theme-clima-chuva");
      else document.body.classList.add("theme-clima-ameno");
    } else {
      document.body.classList.add("theme-light");
    }
    const icoTema = document.getElementById("icoTema");
    if (icoTema) {
      icoTema.innerHTML = icon(state.temaModo === "dark" ? "sun" : "moon", 16);
    }
  }

  function abrirModal(titulo, html, wide) {
    document.getElementById("modalTitulo").textContent = titulo;
    document.getElementById("modalCorpo").innerHTML = html;
    const card = document.querySelector("#modalBackdrop .modal-card");
    if (card) card.classList.toggle("modal-card-wide", !!wide);
    document.getElementById("modalBackdrop").classList.remove("hidden");
  }

  function fecharModal() {
    document.getElementById("modalBackdrop").classList.add("hidden");
  }

  function escapeHtml(str) {
    return String(str || "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  // ==================== INICIALIZACAO ====================
  document.addEventListener("DOMContentLoaded", () => {
    if (localStorage.getItem("saz_font_large") === "1") document.body.classList.add("font-large");
    if (localStorage.getItem("saz_voz_auto") === "1") window.SazonaliseiMedia.setVozAutomatica(true);
    aplicarTemaEfetivo();
    aplicarModoSomenteChatBot(state.chatbotOnly);

    document.querySelectorAll(".nav-btn").forEach((b) => {
      b.addEventListener("click", () => navegar(b.dataset.view));
    });

    document.getElementById("btnSomenteChatBot").onclick = () => {
      aplicarModoSomenteChatBot(!state.chatbotOnly);
    };

    document.getElementById("btnToggleFonte").onclick = () => {
      document.body.classList.toggle("font-large");
      localStorage.setItem("saz_font_large", document.body.classList.contains("font-large") ? "1" : "0");
    };
    document.getElementById("btnToggleVozAuto").onclick = () => {
      const novo = !window.SazonaliseiMedia.isVozAutomatica();
      window.SazonaliseiMedia.setVozAutomatica(novo);
      localStorage.setItem("saz_voz_auto", novo ? "1" : "0");
    };
    document.getElementById("btnToggleTema").onclick = () => {
      state.temaModo = state.temaModo === "dark" ? "light" : "dark";
      localStorage.setItem("saz_tema", state.temaModo);
      aplicarTemaEfetivo();
      if (state.viewAtual === "inicio" || state.viewAtual === "analise") {
        recarregarViewAtiva();
      }
    };

    document.getElementById("btnClimaPill").onclick = () => {
      window.SazonaliseiChat.enviarMensagem("Qual minha localização atual, temperatura, previsão dos próximos dias, eventos e alertas?");
    };
    document.getElementById("btnIrVender").onclick = () => navegar("vender");
    document.getElementById("btnFotoRapidaInicio").onclick = () => window.SazonaliseiChat.abrirParaFoto();
    document.getElementById("btnAtualizarInicio").onclick = carregarInicio;
    document.querySelectorAll("[data-ini-periodo]").forEach((b) => {
      b.onclick = () => {
        state.iniPeriodo = b.dataset.iniPeriodo;
        state.iniFoco = "";
        state.iniAtalhoAtivo = "";
        document.querySelectorAll("[data-ini-periodo]").forEach((x) => x.classList.toggle("active", x === b));
        document.querySelectorAll("[data-ini-foco]").forEach((x) => x.classList.remove("active"));
        const iniEl = document.getElementById("iniDataIni");
        const fimEl = document.getElementById("iniDataFim");
        if (iniEl) iniEl.value = "";
        if (fimEl) fimEl.value = "";
        carregarInicio();
      };
    });
    document.getElementById("btnAplicarFiltrosInicio").onclick = () => {
      state.iniFoco = "";
      state.iniAtalhoAtivo = "";
      document.querySelectorAll("[data-ini-foco]").forEach((x) => x.classList.remove("active"));
      carregarInicio();
    };
    document.getElementById("iniFiltroClima").onchange = () => {
      const clVal = document.getElementById("iniFiltroClima").value;
      const iniEl = document.getElementById("iniDataIni");
      const fimEl = document.getElementById("iniDataFim");
      if (clVal === "QUENTE" || clVal === "CHUVOSO") {
        if (iniEl) iniEl.value = "";
        if (fimEl) fimEl.value = "";
        state.iniFoco = clVal;
      } else {
        state.iniFoco = "";
      }
      state.iniAtalhoAtivo = "";
      carregarInicio();
    };
    document.getElementById("iniFiltroRio").onchange = () => {
      const rioVal = document.getElementById("iniFiltroRio").value;
      const iniEl = document.getElementById("iniDataIni");
      const fimEl = document.getElementById("iniDataFim");
      if (rioVal === "SECA" || rioVal === "CHEIA") {
        if (iniEl) iniEl.value = "";
        if (fimEl) fimEl.value = "";
        state.iniFoco = rioVal;
      } else {
        state.iniFoco = "";
      }
      state.iniAtalhoAtivo = "";
      carregarInicio();
    };
    document.getElementById("btnExplicarGraficoIA").onclick = () => {
      window.SazonaliseiChat.enviarMensagem("Explique de forma simples meu movimento do período e o que fazer agora.");
    };

    document.querySelectorAll("[data-ini-foco]").forEach((b) => {
      b.onclick = () => {
        const foco = b.dataset.iniFoco;
        state.iniFoco = foco;
        state.iniAtalhoAtivo = "";
        document.querySelectorAll("[data-ini-foco]").forEach((x) => x.classList.toggle("active", x === b));
        const iniEl = document.getElementById("iniDataIni");
        const fimEl = document.getElementById("iniDataFim");
        const clEl = document.getElementById("iniFiltroClima");
        const rioEl = document.getElementById("iniFiltroRio");
        if (iniEl) iniEl.value = "";
        if (fimEl) fimEl.value = "";
        if (foco === "QUENTE" || foco === "CHUVOSO") {
          if (clEl) clEl.value = foco;
          if (rioEl) rioEl.value = "TODOS";
        } else if (foco === "SECA") {
          if (rioEl) rioEl.value = "SECA";
          if (clEl) clEl.value = "TODOS";
        } else {
          if (clEl) clEl.value = "TODOS";
          if (rioEl) rioEl.value = "TODOS";
        }
        carregarInicio();
      };
    });

    // PDV
    const buscaPdv = document.getElementById("buscaProdutoPdv");
    buscaPdv.oninput = () => {
      state.pdvGridIndex = 0;
      renderizarProdutosPdv();
    };
    buscaPdv.addEventListener("keydown", (e) => {
      const parsed = parseEntradaPdv(buscaPdv.value);
      const matches = filtrarOrdenarBusca(state.produtos, parsed.termo, (p) => `${p.nome} ${p.descricao || ""}`);
      if (e.key === "ArrowDown" || e.key === "ArrowRight") {
        e.preventDefault();
        if (matches.length > 0) {
          state.pdvGridIndex = Math.min(matches.length - 1, (state.pdvGridIndex || 0) + 1);
          renderizarProdutosPdv();
        }
        return;
      }
      if (e.key === "ArrowUp" || e.key === "ArrowLeft") {
        e.preventDefault();
        if (matches.length > 0) {
          state.pdvGridIndex = Math.max(0, (state.pdvGridIndex || 0) - 1);
          renderizarProdutosPdv();
        }
        return;
      }
      if (e.key === "Enter") {
        e.preventDefault();
        const idx = Math.min(matches.length - 1, Math.max(0, state.pdvGridIndex || 0));
        if (matches.length > 0) {
          adicionarAoCarrinho(matches[idx], parsed.qtd);
          buscaPdv.value = "";
          state.pdvGridIndex = 0;
          renderizarProdutosPdv();
        } else {
          toast("Nenhum produto encontrado para adicionar.");
        }
      }
    });

    const inputCopilot = document.getElementById("inputPdvCopilot");
    const btnCopilot = document.getElementById("btnEnviarPdvCopilot");
    const statusCopilot = document.getElementById("pdvCopilotStatus");
    async function enviarCopilotoPdv() {
      const txt = (inputCopilot?.value || "").trim();
      if (!txt) return;
      if (statusCopilot) statusCopilot.textContent = "Interpretando itens para o carrinho...";
      try {
        const res = await api("/api/pdv/assistente-carrinho", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ texto: txt })
        });
        if (!res.sucesso) {
          if (statusCopilot) statusCopilot.textContent = res.mensagem || "Não entendi o pedido.";
          return;
        }
        const itens = res.itens || [];
        let addCount = 0;
        itens.forEach((it) => {
          const prod = state.produtos.find((p) => Number(p.id) === Number(it.idProduto));
          if (prod) {
            adicionarAoCarrinho(prod, Number(it.quantidade || 1));
            addCount++;
          }
        });
        if (res.formaPagamento) {
          const btnPay = document.querySelector(`.pay-btn[data-forma="${res.formaPagamento}"]`);
          if (btnPay) btnPay.click();
        }
        if (res.idCliente) {
          document.getElementById("selectClientePdv").value = String(res.idCliente);
        }
        if (res.valorRecebido) {
          document.getElementById("inputValorRecebido").value = String(res.valorRecebido);
          const tot = state.carrinho.reduce((a, i) => a + i.preco * i.quantidade, 0);
          atualizarTroco(tot);
        }
        inputCopilot.value = "";
        if (statusCopilot) statusCopilot.textContent = addCount > 0 ? `${addCount} item(ns) adicionado(s) ao cupom.` : (res.mensagem || "Atualizado.");
      } catch (err) {
        if (statusCopilot) statusCopilot.textContent = err.message || "Erro no copiloto.";
      }
    }
    if (btnCopilot) btnCopilot.onclick = enviarCopilotoPdv;
    if (inputCopilot) {
      inputCopilot.addEventListener("keydown", (e) => {
        if (e.key === "Enter") { e.preventDefault(); enviarCopilotoPdv(); }
      });
    }

    document.addEventListener("keydown", (e) => {
      if (e.key === "Escape") {
        if (!document.getElementById("modalBackdrop").classList.contains("hidden")) {
          fecharModal();
          return;
        }
        if (state.viewAtual === "vender") {
          state.pdvCupomFocado = false;
          buscaPdv.value = "";
          renderizarProdutosPdv();
          renderizarCarrinho();
          buscaPdv.focus();
        }
      }
      if (state.viewAtual === "vender") {
        const tag = (document.activeElement?.tagName || "").toUpperCase();
        const emInput = tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT";
        if (e.key === "F1" || (e.key === "/" && !emInput)) {
          e.preventDefault();
          state.pdvCupomFocado = false;
          renderizarCarrinho();
          buscaPdv.focus();
        } else if (e.key === "F2") {
          e.preventDefault();
          finalizarVendaPdv();
        } else if (e.key === "F3") {
          e.preventDefault();
          state.pdvCupomFocado = !state.pdvCupomFocado;
          if (state.pdvCupomFocado) {
            state.pdvCupomIndex = Math.min(Math.max(0, state.carrinho.length - 1), state.pdvCupomIndex || 0);
            if (document.activeElement) document.activeElement.blur();
          }
          renderizarCarrinho();
        } else if (e.key === "F4") {
          e.preventDefault();
          document.getElementById("selectClientePdv").focus();
        } else if (e.key === "F6") {
          e.preventDefault();
          document.querySelector('.pay-btn[data-forma="PIX"]')?.click();
        } else if (e.key === "F7") {
          e.preventDefault();
          document.querySelector('.pay-btn[data-forma="DINHEIRO"]')?.click();
          document.getElementById("inputValorRecebido")?.focus();
        } else if (e.key === "F8") {
          e.preventDefault();
          document.querySelector('.pay-btn[data-forma="CARTAO"]')?.click();
        } else if (e.key === "F9") {
          e.preventDefault();
          document.querySelector('.pay-btn[data-forma="FIADO"]')?.click();
        } else if (e.key === "F10") {
          e.preventDefault();
          inputCopilot?.focus();
        } else if (state.pdvCupomFocado && !emInput && state.carrinho.length > 0) {
          const idx = Math.min(state.carrinho.length - 1, Math.max(0, state.pdvCupomIndex || 0));
          if (e.key === "ArrowDown") {
            e.preventDefault();
            state.pdvCupomIndex = Math.min(state.carrinho.length - 1, idx + 1);
            renderizarCarrinho();
          } else if (e.key === "ArrowUp") {
            e.preventDefault();
            state.pdvCupomIndex = Math.max(0, idx - 1);
            renderizarCarrinho();
          } else if (e.key === "+" || e.key === "=") {
            e.preventDefault();
            state.carrinho[idx].quantidade += 1;
            renderizarCarrinho();
          } else if (e.key === "-") {
            e.preventDefault();
            state.carrinho[idx].quantidade -= 1;
            if (state.carrinho[idx].quantidade <= 0) state.carrinho.splice(idx, 1);
            renderizarCarrinho();
          } else if (e.key === "Delete") {
            e.preventDefault();
            state.carrinho.splice(idx, 1);
            renderizarCarrinho();
          }
        }
      }
    });

    document.querySelectorAll(".pay-btn").forEach((b) => {
      b.onclick = () => {
        state.formaPagamento = b.dataset.forma;
        document.querySelectorAll(".pay-btn").forEach((x) => x.classList.toggle("active", x === b));
        document.getElementById("boxTrocoDinheiro").classList.toggle("hidden", state.formaPagamento !== "DINHEIRO");
      };
    });
    document.getElementById("btnAdicionarPagParcial").onclick = () => {
      const forma = document.getElementById("splitFormaPdv").value;
      const val = Number(document.getElementById("splitValorPdv").value || 0);
      if (val <= 0) return toast("Informe um valor maior que zero.");
      state.pagamentosParciais.push({ forma, valor: val });
      document.getElementById("splitValorPdv").value = "";
      renderizarPagamentosParciais();
    };
    document.getElementById("inputValorRecebido").oninput = () => {
      const tot = state.carrinho.reduce((a, i) => a + i.preco * i.quantidade, 0);
      atualizarTroco(tot);
    };
    document.getElementById("btnFinalizarVenda").onclick = finalizarVendaPdv;
    document.getElementById("btnLimparCarrinho").onclick = () => {
      state.carrinho = [];
      state.pagamentosParciais = [];
      renderizarCarrinho();
      renderizarPagamentosParciais();
    };
    document.getElementById("btnVendaRapida").onclick = abrirModalVendaRapida;
    document.getElementById("btnFecharVozBanner").onclick = () => {
      document.getElementById("pdvVozStatus").classList.add("hidden");
    };
    document.getElementById("btnDitarVenda").onclick = () => {
      const btn = document.getElementById("btnDitarVenda");
      const banner = document.getElementById("pdvVozStatus");
      const bannerTxt = document.getElementById("pdvVozTexto");
      window.SazonaliseiMedia.iniciarCapturaVoz({
        aoEstado: (ativo, aviso) => {
          btn.classList.toggle("recording", ativo);
          btn.textContent = ativo ? "Parar Ditado" : "Ditar Venda";
          if (aviso) {
            bannerTxt.textContent = aviso;
            banner.classList.remove("hidden");
          }
        },
        aoTranscrever: async (textoFalado) => {
          try {
            const resp = await api("/api/pdv/interpretar-voz", {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ texto: textoFalado })
            });
            (resp.itens || []).forEach((it) => {
              adicionarAoCarrinho({ id: it.idProduto, nome: it.nome, precoVenda: it.preco }, it.quantidade);
            });
            if (resp.idCliente) {
              document.getElementById("selectClientePdv").value = String(resp.idCliente);
            }
            if (resp.formaPagamento) {
              state.formaPagamento = resp.formaPagamento;
              document.querySelectorAll(".pay-btn").forEach((x) => x.classList.toggle("active", x.dataset.forma === resp.formaPagamento));
              document.getElementById("boxTrocoDinheiro").classList.toggle("hidden", resp.formaPagamento !== "DINHEIRO");
            }
            if (resp.valorRecebido != null) {
              document.getElementById("inputValorRecebido").value = String(resp.valorRecebido);
              const tot = state.carrinho.reduce((a, i) => a + i.preco * i.quantidade, 0);
              atualizarTroco(tot);
            }
            bannerTxt.textContent = `Ouvi: "${textoFalado}". ${resp.mensagem || "Confira o cupom e pressione F2 para finalizar."}`;
            banner.classList.remove("hidden");
          } catch (e) {
            toast(e.message);
          }
        },
        aoAudioPronto: () => {
          toast("Use um navegador com reconhecimento de voz ou digite a sigla no PDV.");
        }
      });
    };

    // Estoque & Sub-tabs
    document.querySelectorAll("[data-subest]").forEach((b) => {
      b.onclick = () => alternarSubViewEstoque(b.dataset.subest);
    });
    document.getElementById("buscaEstoque").oninput = () => renderizarEstoque(state.lotes || []);
    document.getElementById("ordemEstoque").onchange = (e) => {
      state.ordemEstoque = e.target.value;
      renderizarEstoque(state.lotes || []);
    };
    document.querySelectorAll("[data-est-modo]").forEach((b) => {
      b.onclick = () => {
        state.modoEstoque = b.dataset.estModo;
        document.querySelectorAll("[data-est-modo]").forEach((x) => x.classList.toggle("active", x === b));
        renderizarEstoque(state.lotes || []);
      };
    });
    document.querySelectorAll("[data-filtro-est]").forEach((b) => {
      b.onclick = () => {
        state.filtroEstoque = b.dataset.filtroEst;
        document.querySelectorAll("[data-filtro-est]").forEach((x) => x.classList.toggle("active", x === b));
        renderizarEstoque(state.lotes || []);
      };
    });
    document.getElementById("btnNovoProdutoModal").onclick = () => abrirModalProdutoCompleto(null, "GERAL");
    document.getElementById("btnNovoKitModal").onclick = () => abrirModalProdutoCompleto(null, "KIT");
    document.getElementById("btnNovaCompraModal").onclick = abrirModalNovaCompra;
    document.getElementById("btnFotoNotaEstoque").onclick = () => window.SazonaliseiChat.abrirParaFoto();
    document.getElementById("buscaRastreioEst").oninput = renderizarListaRastreioEst;
    document.querySelectorAll("[data-um-preset]").forEach((b) => {
      b.onclick = () => {
        const el = document.getElementById("umBase");
        if (el) el.value = b.dataset.umPreset;
      };
    });
    const btnCancUm = document.getElementById("btnCancelarEdicaoUnidade");
    function resetarFormUnidade() {
      state.unidadeEditando = null;
      document.getElementById("umSigla").value = "";
      document.getElementById("umSigla").disabled = false;
      document.getElementById("umNome").value = "";
      document.getElementById("umBase").value = "1";
      document.getElementById("umDesc").value = "";
      const tit = document.getElementById("tituloFormUnidade");
      if (tit) tit.textContent = "Cadastrar Unidade de Medida";
      if (btnCancUm) btnCancUm.classList.add("hidden");
    }
    if (btnCancUm) btnCancUm.onclick = resetarFormUnidade;
    document.getElementById("btnSalvarUnidade").onclick = async () => {
      try {
        const sigla = document.getElementById("umSigla").value.trim().toUpperCase();
        const nome = document.getElementById("umNome").value.trim();
        const base = Number((document.getElementById("umBase").value || "1").replace(",", ".")) || 1;
        const descricao = document.getElementById("umDesc").value.trim();
        if (state.unidadeEditando) {
          await api(`/api/unidades/${encodeURIComponent(state.unidadeEditando)}`, {
            method: "PUT",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ nome, descricao, base })
          });
          toast("Unidade atualizada!");
        } else {
          await api("/api/unidades", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ sigla, nome, descricao, base })
          });
          toast("Unidade salva!");
        }
        resetarFormUnidade();
        await carregarUnidadesEstoque();
      } catch (e) {
        toast(e.message);
      }
    };

    // Pessoas
    document.getElementById("buscaPessoa").oninput = renderizarPessoas;
    document.querySelectorAll("[data-filtro-pes]").forEach((b) => {
      b.onclick = () => {
        state.filtroPessoa = b.dataset.filtroPes;
        document.querySelectorAll("[data-filtro-pes]").forEach((x) => x.classList.toggle("active", x === b));
        renderizarPessoas();
      };
    });
    document.getElementById("btnNovaPessoaModal").onclick = abrirModalNovaPessoa;

    // Financeiro & Vinculos
    document.querySelectorAll("[data-subfin]").forEach((b) => {
      b.onclick = () => alternarSubViewFinanceiro(b.dataset.subfin);
    });
    document.getElementById("buscaVinculoNota").oninput = renderizarListaVinculosNotas;
    document.querySelectorAll("[data-filtro-vinc]").forEach((b) => {
      b.onclick = () => {
        state.filtroVinculo = b.dataset.filtroVinc;
        document.querySelectorAll("[data-filtro-vinc]").forEach((x) => x.classList.toggle("active", x === b));
        renderizarListaVinculosNotas();
      };
    });
    document.getElementById("btnEstrategiaEventosIA").onclick = () => {
      window.SazonaliseiChat.enviarMensagem("Considerando minha localização, o clima, a previsão dos próximos dias e os eventos próximos, o que devo comprar agora?");
    };

    // Ajustes
    document.getElementById("selectTemaConfig").onchange = (e) => {
      state.temaModo = e.target.value;
      localStorage.setItem("saz_tema", state.temaModo);
      aplicarTemaEfetivo();
    };
    document.getElementById("chkLetraGrande").onchange = (e) => {
      document.body.classList.toggle("font-large", e.target.checked);
      localStorage.setItem("saz_font_large", e.target.checked ? "1" : "0");
    };
    document.getElementById("chkVozAuto").onchange = (e) => {
      window.SazonaliseiMedia.setVozAutomatica(e.target.checked);
      localStorage.setItem("saz_voz_auto", e.target.checked ? "1" : "0");
    };
    document.getElementById("btnSalvarAjustes").onclick = salvarAjustes;
    document.getElementById("btnTestarGemini").onclick = () => testarServico("gemini", "statusGemini");
    document.getElementById("btnTestarJapiim").onclick = () => testarServico("japiim", "statusJapiim");
    document.getElementById("btnTestarSympla").onclick = () => testarServico("sympla", "statusSympla");
    document.getElementById("btnBuscarModelosJapiim").onclick = buscarModelosJapiim;
    document.getElementById("btnSalvarBanco").onclick = salvarConfigBanco;
    document.getElementById("btnAtualizarStatusBanco").onclick = carregarStatusBanco;

    // Modal
    document.getElementById("btnFecharModal").onclick = fecharModal;
    document.getElementById("modalBackdrop").onclick = (e) => {
      if (e.target.id === "modalBackdrop") fecharModal();
    };

    window.SazonaliseiChat.initChat(
      () => recarregarViewAtiva(),
      () => navegar("chatbot")
    );
    navegar("chatbot");
  });
})();
