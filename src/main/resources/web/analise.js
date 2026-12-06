(function () {
  const anaState = {
    subAtual: "CONSUMO",
    periodoConsumo: "tudo",
    fonteEvento: "TODOS",
    dadosConsumo: null,
    dadosFornecimento: null,
    dadosFatores: null,
    dadosEventos: null,
    clienteIdSelecionado: null,
    eventoChaveSelecionada: null,
    inicializado: false
  };

  function moeda(v) {
    return Number(v || 0).toLocaleString("pt-BR", { style: "currency", currency: "BRL" });
  }

  function esc(str) {
    return String(str || "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function icon(name, size) {
    return window.SazonaliseiIcons ? window.SazonaliseiIcons.svg(name, size || 14) : "";
  }

  async function api(url, opts) {
    const r = await fetch(url, opts);
    const data = await r.json();
    if (!r.ok && data.sucesso === false) {
      throw new Error(data.mensagem || "Erro ao consultar análise");
    }
    return data;
  }

  function badgePadrao(padrao) {
    const p = String(padrao || "MEDIA").toUpperCase();
    const cls = p === "ALTA" ? "badge-alta" : (p === "BAIXA" ? "badge-baixa" : "badge-media");
    return `<span class="pattern-badge ${cls}">${esc(p)}</span>`;
  }

  function alternarSubAba(sub) {
    anaState.subAtual = sub;
    document.querySelectorAll("[data-subana]").forEach((b) => b.classList.toggle("active", b.dataset.subana === sub));
    document.getElementById("subana-consumo").classList.toggle("hidden", sub !== "CONSUMO");
    document.getElementById("subana-fornecedores").classList.toggle("hidden", sub !== "FORNECEDORES");
    document.getElementById("subana-fatores").classList.toggle("hidden", sub !== "FATORES");
    document.getElementById("subana-eventos").classList.toggle("hidden", sub !== "EVENTOS");
    carregarSubAbaAtiva();
  }

  async function carregar() {
    vincularEventosDom();
    await carregarSubAbaAtiva();
  }

  async function carregarSubAbaAtiva() {
    if (anaState.subAtual === "CONSUMO") await carregarConsumo();
    else if (anaState.subAtual === "FORNECEDORES") await carregarFornecimento();
    else if (anaState.subAtual === "FATORES") await carregarFatores();
    else if (anaState.subAtual === "EVENTOS") await carregarEventos();
    if (window.SazonaliseiCharts && window.SazonaliseiCharts.redesenharVisiveis) {
      setTimeout(() => window.SazonaliseiCharts.redesenharVisiveis(), 30);
    }
  }

  function aplicarPresetDatas(preset, idIni, idFim, refFimStr) {
    const iniEl = document.getElementById(idIni);
    const fimEl = document.getElementById(idFim);
    if (!iniEl || !fimEl) return;
    if (preset === "tudo") {
      iniEl.value = "";
      fimEl.value = "";
      return;
    }
    const baseFim = refFimStr ? new Date(refFimStr + "T12:00:00") : new Date();
    const dias = preset === "7d" ? 6 : (preset === "30d" ? 29 : 89);
    const baseIni = new Date(baseFim.getTime());
    baseIni.setDate(baseIni.getDate() - dias);
    iniEl.value = baseIni.toISOString().slice(0, 10);
    fimEl.value = baseFim.toISOString().slice(0, 10);
  }

  // ==================== SUB-ABA 1: CONSUMO & CLIENTES ====================
  async function carregarConsumo() {
    const iniEl = document.getElementById("anaDataIni");
    const fimEl = document.getElementById("anaDataFim");
    const climaEl = document.getElementById("anaClimaFiltro");
    const rioEl = document.getElementById("anaRioFiltro");
    const params = new URLSearchParams();
    if (anaState.clienteIdSelecionado) params.set("idCliente", String(anaState.clienteIdSelecionado));
    if (iniEl && iniEl.value) params.set("inicio", iniEl.value);
    if (fimEl && fimEl.value) params.set("fim", fimEl.value);
    if (climaEl && climaEl.value) params.set("clima", climaEl.value);
    if (rioEl && rioEl.value) params.set("rio", rioEl.value);

    const qs = params.toString() ? "?" + params.toString() : "";
    const d = await api("/api/analise/consumo" + qs);
    anaState.dadosConsumo = d;

    const meta = d.metaPeriodo || {};
    if (iniEl && !iniEl.value && meta.inicioAplicado) iniEl.value = meta.inicioAplicado;
    if (fimEl && !fimEl.value && meta.fimAplicado) fimEl.value = meta.fimAplicado;
    const badge = document.getElementById("anaConsMetaBadge");
    if (badge) {
      badge.textContent = meta.ultimaDataBr && meta.ultimaDataBr !== "-"
        ? `Último dia registrado: ${meta.ultimaDataBr}`
        : "Sem registros de venda";
    }

    const vg = d.visaoGeral || {};
    const dist = vg.distribuicaoClientes || {};
    const distP = vg.distribuicaoProdutos || {};
    document.getElementById("anaConsFat").textContent = moeda(vg.faturamentoTotal);
    document.getElementById("anaConsVendas").textContent = `${vg.totalVendas || 0} vendas • Ticket: ${moeda(vg.ticketMedioGeral)}`;
    document.getElementById("anaConsDistCli").textContent = `${dist.alta || 0}A / ${dist.media || 0}M / ${dist.baixa || 0}B`;
    document.getElementById("anaConsCriterio").textContent = `${dist.pctAlta || 0}% Alta • ${dist.pctMedia || 0}% Média • ${dist.pctBaixa || 0}% Baixa`;
    document.getElementById("anaConsMediaDia").textContent = moeda(vg.mediaDiaria);
    document.getElementById("anaConsMelhorDia").textContent = `Melhor dia: ${vg.melhorDiaSemana || "-"}`;
    document.getElementById("anaConsProdsAlta").textContent = String(distP.alta || 0);
    document.getElementById("anaConsItensTotal").textContent = `${vg.totalItensVendidos || 0} itens vendidos`;

    const sel = document.getElementById("anaSelectCliente");
    const atualVal = sel.value;
    sel.innerHTML = '<option value="">Todos os clientes (Visão Geral)</option>';
    (d.clientes || []).forEach((c) => {
      const opt = document.createElement("option");
      opt.value = String(c.idCliente);
      opt.textContent = `${c.nome} (${c.padraoEfetivo})`;
      sel.appendChild(opt);
    });
    if (atualVal) sel.value = atualVal;

    window.SazonaliseiCharts.desenharGraficoBarrasComparativo("graficoConsumoSemanal", vg.porDiaSemana || [], {
      labelKey: "dia",
      valKey: "faturamento"
    });

    const serieBruta = d.serieDiaria || [];
    const { serieAgrupada, rotuloEscala, mediaEst, mediaAlt, mediaBx } = agruparSeriePorHorizonte(serieBruta);
    const titEvol = document.getElementById("tituloEvolucaoConsumo");
    if (titEvol) titEvol.textContent = `Evolução no Período (${rotuloEscala})`;
    const provaBox = document.getElementById("anaConsProvaBox");
    if (provaBox) {
      provaBox.innerHTML = `
        <strong>Como calculamos este período:</strong>
        <div class="metric-chips">
          <span class="metric-chip">Agrupamento: <strong>${rotuloEscala}</strong> (${serieBruta.length} dias)</span>
          <span class="metric-chip">Média Estável: <strong>${moeda(mediaEst)}</strong></span>
          <span class="metric-chip down">Média de Alta (Pico): <strong>${moeda(mediaAlt)}</strong></span>
          <span class="metric-chip up">Média de Baixa: <strong>${moeda(mediaBx)}</strong></span>
        </div>
        <small class="status-text" style="display:block;margin-top:6px;">${esc(vg.criterioClassificacao || "Classificação baseada na comparação direta com a média do período.")}</small>
      `;
    }
    window.SazonaliseiCharts.desenharGraficoBarrasComparativo("graficoConsumoDiario", serieAgrupada, {
      labelKey: "data",
      valKey: "faturamento",
      linhasGuia: [
        { valor: mediaAlt, cor: "#1f6f54", label: "Média Alta" },
        { valor: mediaEst, cor: "#2b5b84", label: "Média Estável" },
        { valor: mediaBx, cor: "#c2592c", label: "Média Baixa" }
      ]
    });

    window.SazonaliseiCharts.desenharGraficoRosca("graficoConsumoFaixas", [
      { label: "Fiéis / Compram Muito", valor: dist.alta || 0 },
      { label: "Regulares / Na Média", valor: dist.media || 0 },
      { label: "Ocasionais / Baixo Giro", valor: dist.baixa || 0 }
    ], (dist.total || 0) + " clientes");

    renderizarListaClientesConsumo();
    renderizarClienteIsolado(d.clienteSelecionado);
    renderizarProdutosPorPadrao(d.produtosPorPadrao || [], vg);
  }

  function agruparSeriePorHorizonte(serie) {
    const lista = Array.isArray(serie) ? serie : [];
    const n = lista.length;
    let bucketSize = 1;
    let rotuloEscala = "Diário";
    if (n > 365) { bucketSize = 90; rotuloEscala = "Trimestral"; }
    else if (n > 120) { bucketSize = 30; rotuloEscala = "Mensal"; }
    else if (n > 31) { bucketSize = 7; rotuloEscala = "Semanal"; }

    const agrupada = [];
    for (let i = 0; i < n; i += bucketSize) {
      const slice = lista.slice(i, i + bucketSize);
      const soma = slice.reduce((acc, p) => acc + Number(p.faturamento || 0), 0);
      const prim = slice[0] || {};
      const ult = slice[slice.length - 1] || prim;
      const lbl = bucketSize === 1
        ? String(prim.data || "").slice(0, 5)
        : `${String(prim.data || "").slice(0, 5)}–${String(ult.data || "").slice(0, 5)}`;
      agrupada.push({ data: lbl, faturamento: soma, padrao: "MEDIA" });
    }
    const positivos = agrupada.map((x) => x.faturamento).filter((v) => v > 0).sort((a, b) => a - b);
    const mediaEst = positivos.length ? positivos.reduce((a, b) => a + b, 0) / positivos.length : 0;
    const q = Math.max(1, Math.floor(positivos.length / 3));
    const mediaBx = positivos.length ? positivos.slice(0, q).reduce((a, b) => a + b, 0) / q : 0;
    const mediaAlt = positivos.length ? positivos.slice(-q).reduce((a, b) => a + b, 0) / q : 0;
    agrupada.forEach((x) => {
      if (mediaEst > 0 && x.faturamento >= mediaEst * 1.18) x.padrao = "ALTA";
      else if (mediaEst > 0 && x.faturamento <= mediaEst * 0.78) x.padrao = "BAIXA";
    });
    return { serieAgrupada: agrupada, rotuloEscala, mediaEst, mediaAlt, mediaBx };
  }

  function renderizarListaClientesConsumo() {
    const d = anaState.dadosConsumo;
    if (!d) return;
    const filtro = document.getElementById("anaFiltroPadraoCli").value;
    const box = document.getElementById("anaListaClientes");
    box.innerHTML = "";
    const lista = (d.clientes || []).filter((c) => filtro === "TODOS" || c.padraoEfetivo === filtro);

    if (lista.length === 0) {
      box.innerHTML = '<p class="subtitle">Nenhum cliente nesta faixa de consumo.</p>';
      return;
    }

    lista.forEach((c) => {
      const card = document.createElement("div");
      card.className = "row-card" + (anaState.clienteIdSelecionado === c.idCliente ? " selected" : "");
      card.innerHTML = `
        <div class="row-card-info">
          <strong>${esc(c.nome)} ${badgePadrao(c.padraoEfetivo)}</strong>
          <small>${c.totalCompras} compra(s) • Total ${moeda(c.totalGasto)} • Ticket ${moeda(c.ticketMedio)} • Melhor dia: ${esc(c.melhorDiaSemana)}</small>
          <div><small>Público: ${esc(c.publicoAlvo)} • Última compra: ${esc(c.ultimaCompra)}</small></div>
        </div>
      `;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "btn-soft btn-sm";
      btn.textContent = "Inspecionar";
      btn.onclick = () => {
        anaState.clienteIdSelecionado = c.idCliente;
        document.getElementById("anaSelectCliente").value = String(c.idCliente);
        renderizarListaClientesConsumo();
        renderizarClienteIsolado(c);
      };
      card.appendChild(btn);
      box.appendChild(card);
    });
  }

  function renderizarClienteIsolado(c) {
    const box = document.getElementById("anaClienteIsoladoBox");
    const grafWrap = document.getElementById("anaGraficoClienteWrap");
    const form = document.getElementById("anaFormMapCliente");
    if (!c) {
      box.innerHTML = '<p class="subtitle">Selecione um cliente ao lado para analisar o consumo isolado.</p>';
      if (grafWrap) grafWrap.classList.add("hidden");
      form.classList.add("hidden");
      return;
    }

    anaState.clienteIdSelecionado = c.idCliente;
    anaState.clienteAtualObj = c;
    const ctx = c.perfilContexto || {};
    const topsChips = (c.topProdutos || []).map((p) =>
      `<span class="metric-chip"><strong>${esc(p.produto)}</strong> (${p.quantidade} • ${moeda(p.valor)})</span>`
    ).join("");

    box.innerHTML = `
      <div class="vinculo-stage">
        <h3>${esc(c.nome)} ${badgePadrao(c.padraoEfetivo)} <small>(Cálculo histórico: ${esc(c.padraoCalculado)})</small></h3>
        <div class="resumo-grid">
          <div class="resumo-tile"><strong>Total Gasto</strong><div>${moeda(c.totalGasto)} (${c.totalCompras} compras)</div></div>
          <div class="resumo-tile"><strong>Ticket &amp; Frequência</strong><div>${moeda(c.ticketMedio)} • a cada ${c.frequenciaMediaDias || 0}d</div></div>
          <div class="resumo-tile"><strong>Melhor Dia</strong><div>${esc(c.melhorDiaSemana)} • Sem comprar: ${c.diasSemComprar >= 0 ? c.diasSemComprar + "d" : "-"}</div></div>
        </div>
        <div style="margin-top:8px;">
          <strong style="font-size:0.86rem;">Top produtos:</strong>
          <div class="metric-chips">${topsChips || '<span class="metric-chip">Sem itens registrados</span>'}</div>
        </div>
        <div style="margin-top:8px;">
          <strong style="font-size:0.86rem;">Contexto de compra:</strong>
          <div class="metric-chips">
            <span class="metric-chip">5º Dia Útil: <strong>${moeda(ctx.quintoDiaUtil)}</strong></span>
            <span class="metric-chip">Dia Útil: <strong>${moeda(ctx.diaUtilComum)}</strong></span>
            <span class="metric-chip">FDS/Feriado: <strong>${moeda(ctx.fimSemanaFeriado)}</strong></span>
            <span class="metric-chip">Calor: <strong>${moeda(ctx.calor)}</strong></span>
            <span class="metric-chip">Chuva: <strong>${moeda(ctx.chuva)}</strong></span>
            <span class="metric-chip">Eventos: <strong>${moeda(ctx.eventos)}</strong></span>
          </div>
        </div>
      </div>
    `;

    if (grafWrap) {
      const escalaEl = document.getElementById("selEscalaCliente");
      const escala = escalaEl ? escalaEl.value : "AUTO";
      const brutaCli = (c.serieMensal && c.serieMensal.length)
        ? c.serieMensal
        : [
            { mes: "5º Dia Útil", valor: Number(ctx.quintoDiaUtil || 0), padrao: "ALTA" },
            { mes: "Dia Útil", valor: Number(ctx.diaUtilComum || 0), padrao: "MEDIA" },
            { mes: "FDS/Feriado", valor: Number(ctx.fimSemanaFeriado || 0), padrao: "MEDIA" },
            { mes: "Calor", valor: Number(ctx.calor || 0), padrao: "ALTA" },
            { mes: "Chuva", valor: Number(ctx.chuva || 0), padrao: "BAIXA" },
            { mes: "Eventos", valor: Number(ctx.eventos || 0), padrao: "ALTA" }
          ];
      const serieCli = agruparSerieClienteEscala(brutaCli, escala);
      const vals = serieCli.map((x) => Number(x.valor || 0)).filter((v) => v > 0).sort((a, b) => a - b);
      const medEst = vals.length ? vals.reduce((a, b) => a + b, 0) / vals.length : 0;
      const q = Math.max(1, Math.floor(vals.length / 3));
      const medBx = vals.length ? vals.slice(0, q).reduce((a, b) => a + b, 0) / q : 0;
      const medAlt = vals.length ? vals.slice(-q).reduce((a, b) => a + b, 0) / q : 0;
      grafWrap.classList.remove("hidden");
      window.SazonaliseiCharts.desenharGraficoClienteMensal("graficoClienteIsolado", serieCli, {
        linhasGuia: vals.length >= 3 ? [
          { valor: medAlt, cor: "#1f6f54", label: "Média Alta" },
          { valor: medEst, cor: "#2b5b84", label: "Média Estável" },
          { valor: medBx, cor: "#c2592c", label: "Média Baixa" }
        ] : []
      });
    }

    const m = c.mapeamento || {};
    document.getElementById("mapCliId").value = String(c.idCliente);
    document.getElementById("mapCliPublico").value = m.publicoAlvo || "Geral / Bairro";
    document.getElementById("mapCliFaixa").value = m.faixaManual || "AUTO";
    document.getElementById("mapCliClima").value = m.sensibilidadeClima || "AUTO";
    document.getElementById("mapCliRio").value = m.sensibilidadeRio || "AUTO";
    document.getElementById("mapCliProds").value = m.produtosPreferidos || "";
    document.getElementById("mapCliDias").value = m.diasPreferidos || "";
    document.getElementById("mapCliObs").value = m.observacoes || "";
    form.classList.remove("hidden");
  }

  function agruparSerieClienteEscala(serie, escala) {
    const lista = Array.isArray(serie) ? serie : [];
    const n = lista.length;
    if (n <= 6 || escala === "MENSAL") return lista;
    let grupo = 1;
    if (escala === "BIMESTRAL") grupo = 2;
    else if (escala === "TRIMESTRAL") grupo = 3;
    else if (escala === "SEMESTRAL") grupo = 6;
    else if (escala === "AUTO") {
      if (n > 20) grupo = 3;
      else if (n > 13) grupo = 2;
    }
    if (grupo === 1) return lista;
    const out = [];
    for (let i = 0; i < n; i += grupo) {
      const sl = lista.slice(i, i + grupo);
      const soma = sl.reduce((s, x) => s + Number(x.valor || 0), 0);
      const ini = String(sl[0]?.mes || "").slice(2, 7);
      const fim = String(sl[sl.length - 1]?.mes || "").slice(2, 7);
      out.push({ mes: `${ini}..${fim}`, valor: soma, padrao: sl[0]?.padrao || "MEDIA" });
    }
    return out;
  }

  function renderizarProdutosPorPadrao(lista, vg) {
    const box = document.getElementById("anaListaProdutosPadrao");
    box.innerHTML = "";
    const validos = (lista || []).filter((p) => p && p.nome && String(p.nome).trim() !== "" && Number(p.quantidade || 0) > 0);
    if (validos.length === 0) {
      box.innerHTML = '<p class="subtitle">Nenhum produto vendido no período.</p>';
      return;
    }
    const mediaFatProd = validos.reduce((s, p) => s + Number(p.faturamento || 0), 0) / validos.length;
    validos.slice(0, 30).forEach((p) => {
      const pad = String(p.padrao || "MEDIA").toUpperCase();
      const rotuloGiro = pad === "ALTA" ? "Giro Alto (+25% média)" : (pad === "BAIXA" ? "Giro Lento (<75% média)" : "Giro Estável (na média)");
      const row = document.createElement("div");
      row.className = "row-card";
      row.style.cursor = "pointer";
      row.innerHTML = `
        <div class="row-card-info">
          <strong>${esc(p.nome)} ${badgePadrao(p.padrao)} <small style="font-weight:600;color:var(--muted);">(${rotuloGiro})</small></strong>
          <div class="metric-chips">
            <span class="metric-chip">Qtd: <strong>${p.quantidade} ${esc(p.unidade)}</strong></span>
            <span class="metric-chip">Faturamento: <strong>${moeda(p.faturamento)}</strong></span>
            <span class="metric-chip">Ocorrências: ${p.ocorrencias}</span>
            <span class="metric-chip">Melhor clima: ${esc(p.melhorClima)}</span>
          </div>
        </div>
        <button type="button" class="btn-soft btn-sm">Ver Análise</button>
      `;
      row.onclick = () => abrirModalProdutoAnalise(p, mediaFatProd);
      box.appendChild(row);
    });
  }

  function abrirModalProdutoAnalise(p, mediaFatLoja) {
    const backdrop = document.getElementById("modalBackdrop");
    const titulo = document.getElementById("modalTitulo");
    const corpo = document.getElementById("modalCorpo");
    if (!backdrop || !titulo || !corpo) return;
    const diffPct = mediaFatLoja > 0 ? (((Number(p.faturamento || 0) - mediaFatLoja) / mediaFatLoja) * 100) : 0;
    const pctBarra = mediaFatLoja > 0 ? Math.min(100, Math.max(8, (Number(p.faturamento || 0) / (mediaFatLoja * 2)) * 100)) : 50;
    titulo.textContent = `Análise Profunda — ${p.nome}`;
    corpo.innerHTML = `
      <div class="evidence-box">
        <strong>Por que este produto foi classificado como ${esc(p.padrao)}?</strong>
        <p class="status-text" style="margin:6px 0;">
          Faturamento do produto: <strong>${moeda(p.faturamento)}</strong> (${diffPct >= 0 ? "+" : ""}${diffPct.toFixed(0)}% comparado à média dos produtos da loja de <strong>${moeda(mediaFatLoja)}</strong>).
        </p>
        <div class="evidence-bar-row">
          <span>Este Produto</span>
          <div class="evidence-bar-track"><div class="evidence-bar-fill" style="width:${pctBarra}%"></div></div>
          <strong>${moeda(p.faturamento)}</strong>
        </div>
        <div class="evidence-bar-row">
          <span>Média da Loja</span>
          <div class="evidence-bar-track"><div class="evidence-bar-fill" style="width:50%;background:var(--info);"></div></div>
          <strong>${moeda(mediaFatLoja)}</strong>
        </div>
      </div>
      <div class="metric-chips" style="margin-top:12px;">
        <span class="metric-chip">Quantidade vendida: <strong>${p.quantidade} ${esc(p.unidade)}</strong></span>
        <span class="metric-chip">Vendas registradas: <strong>${p.ocorrencias}</strong></span>
        <span class="metric-chip">Melhor clima: <strong>${esc(p.melhorClima)}</strong></span>
      </div>
      <div style="margin-top:14px;">
        <button id="btnAnalisarProdIaModal" class="btn-primary btn-sm" type="button">Analisar Produto com IA</button>
        <div id="respProdIaModal" class="evidence-box hidden" style="margin-top:10px;"></div>
      </div>
    `;
    backdrop.classList.remove("hidden");
    const btnIa = document.getElementById("btnAnalisarProdIaModal");
    const respBox = document.getElementById("respProdIaModal");
    if (btnIa && respBox) {
      btnIa.onclick = async () => {
        respBox.classList.remove("hidden");
        respBox.textContent = "Consultando IA sobre este produto...";
        try {
          const r = await api("/api/chat/texto", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
              somenteConsulta: true,
              sessao: "analise-produto",
              mensagem: `Analise de forma pratica e curta o produto '${p.nome}': vendeu ${p.quantidade} ${p.unidade} (faturamento ${moeda(p.faturamento)}, media da loja ${moeda(mediaFatLoja)}, padrao ${p.padrao}, melhor clima ${p.melhorClima}). O que devo fazer de estoque e preco?`
            })
          });
          respBox.textContent = r.resposta || "Sem resposta no momento.";
        } catch (e) {
          respBox.textContent = "Não foi possível consultar a IA agora.";
        }
      };
    }
  }

  async function salvarMapeamentoCliente() {
    const payload = {
      idPessoa: Number(document.getElementById("mapCliId").value),
      publicoAlvo: document.getElementById("mapCliPublico").value,
      faixaManual: document.getElementById("mapCliFaixa").value,
      sensibilidadeClima: document.getElementById("mapCliClima").value,
      sensibilidadeRio: document.getElementById("mapCliRio").value,
      produtosPreferidos: document.getElementById("mapCliProds").value,
      diasPreferidos: document.getElementById("mapCliDias").value,
      observacoes: document.getElementById("mapCliObs").value
    };
    await api("/api/analise/clientes/mapear", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload)
    });
    if (window.SazonaliseiToast) window.SazonaliseiToast("Mapeamento do cliente salvo no banco!");
    await carregarConsumo();
  }

  // ==================== SUB-ABA 2: FORNECEDORES & MULTIPLOS GRAFICOS ====================
  async function carregarFornecimento() {
    const params = new URLSearchParams();
    const idProd = document.getElementById("anaFiltroFornProd").value;
    const iniEl = document.getElementById("anaFornIni");
    const fimEl = document.getElementById("anaFornFim");
    const climaEl = document.getElementById("anaFornClima");
    const rioEl = document.getElementById("anaFornRio");
    if (idProd) params.set("idProduto", idProd);
    if (iniEl && iniEl.value) params.set("inicio", iniEl.value);
    if (fimEl && fimEl.value) params.set("fim", fimEl.value);
    if (climaEl && climaEl.value) params.set("clima", climaEl.value);
    if (rioEl && rioEl.value) params.set("rio", rioEl.value);

    const qs = params.toString() ? "?" + params.toString() : "";
    const d = await api("/api/analise/fornecimento" + qs);
    anaState.dadosFornecimento = d;

    const meta = d.metaPeriodo || {};
    if (iniEl && !iniEl.value && meta.inicioAplicado) iniEl.value = meta.inicioAplicado;
    if (fimEl && !fimEl.value && meta.fimAplicado) fimEl.value = meta.fimAplicado;

    const selProd = document.getElementById("anaFiltroFornProd");
    if (selProd.options.length <= 1 && (d.comparativoPorProduto || []).length > 0) {
      (d.comparativoPorProduto || []).forEach((cp) => {
        const opt = document.createElement("option");
        opt.value = String(cp.idProduto);
        opt.textContent = cp.nomeProduto;
        selProd.appendChild(opt);
      });
    }

    const campeaoBox = document.getElementById("anaCardCampeaoForn");
    const camp = d.melhorFornecedorGeral;
    if (!camp) {
      campeaoBox.innerHTML = `<h2>${icon("factory", 17)} Sem histórico de compras neste filtro</h2><p class="subtitle">Ajuste as datas/clima/rio ou registre Notas de Compra para comparar fornecedores.</p>`;
    } else {
      campeaoBox.innerHTML = `
        <div class="resumo-head">
          <h2>${icon("award", 17)} Melhor Custo-Benefício: ${esc(camp.nomeFornecedor)}</h2>
          <span class="pattern-badge badge-alta">Score ${camp.scoreCustoBeneficio}/100 (${esc(camp.classificacao)})</span>
        </div>
        <p><strong>Por quê:</strong> ${esc(camp.resumoPorQue)}</p>
        <small>Investido: ${moeda(camp.totalInvestido)} • Vendas FIFO geradas: ${moeda(camp.receitaGeradaVendas)} • Margem: ${camp.margemLucroPct}% • Perdas: ${camp.taxaPerdaPct}% • Janela ideal: ${esc(camp.janelaIdealCompra)}</small>
      `;
    }

    const divBox = document.getElementById("anaAlertasDiversificacao");
    divBox.innerHTML = "";
    (d.alertasDiversificacao || []).forEach((al) => {
      const chip = document.createElement("span");
      chip.className = "mini-alert-pill warn";
      chip.innerHTML = `${icon("alert", 13)} ${esc(al.mensagem)}`;
      divBox.appendChild(chip);
    });

    const fornecedores = d.fornecedores || [];

    // 5 visoes complementares de comparacao
    window.SazonaliseiCharts.desenharGraficoBarrasHorizontais(
      "graficoFornRanking",
      fornecedores.map((f) => ({ nome: `#${f.posicaoRanking} ${f.nomeFornecedor}`, valor: f.scoreCustoBeneficio })),
      { maxVal: 100 }
    );
    window.SazonaliseiCharts.desenharGraficoBarrasAgrupadas("graficoFornComparativo", fornecedores);
    window.SazonaliseiCharts.desenharGraficoDispersaoFornecedores("graficoFornMatriz", fornecedores);
    window.SazonaliseiCharts.desenharGraficoRosca(
      "graficoFornParticipacao",
      fornecedores.map((f) => ({ label: f.nomeFornecedor, valor: f.totalInvestido })),
      fornecedores.length + " forn."
    );
    const selProdFlut = document.getElementById("selProdFlutuacao");
    const todasSeriesFlut = d.seriesFlutuacao || [];
    if (selProdFlut) {
      const prodsUnicos = [];
      todasSeriesFlut.forEach((s) => {
        (s.pontos || []).forEach((pt) => {
          const np = String(pt.produto || "").trim();
          if (np && !prodsUnicos.includes(np)) prodsUnicos.push(np);
        });
      });
      const prevSel = selProdFlut.value;
      selProdFlut.innerHTML = prodsUnicos.length
        ? prodsUnicos.map((np) => `<option value="${esc(np)}">${esc(np)}</option>`).join("")
        : '<option value="">Todos os produtos</option>';
      if (prevSel && prodsUnicos.includes(prevSel)) selProdFlut.value = prevSel;
      selProdFlut.onchange = () => desenharFlutuacaoFiltrada(todasSeriesFlut, selProdFlut.value);
      desenharFlutuacaoFiltrada(todasSeriesFlut, selProdFlut.value);
    } else {
      window.SazonaliseiCharts.desenharGraficoFlutuacaoPrecos("graficoFlutuacaoPrecos", todasSeriesFlut);
    }

    const listaF = document.getElementById("anaListaFornecedores");
    listaF.innerHTML = "";
    fornecedores.forEach((f) => {
      const corMargem = f.faixaMargem === "VERDE" ? "bar-verde" : (f.faixaMargem === "AMARELO" ? "bar-amarelo" : "bar-vermelho");
      const larguraMargem = Math.min(100, Math.max(8, Number(f.margemLucroPct || 0)));
      const flutuacaoChips = (f.flutuacaoProdutos || []).map((fp) => {
        const cls = fp.tendencia === "SUBINDO" ? "up" : (fp.tendencia === "CAINDO" ? "down" : "");
        return `<span class="metric-chip ${cls}"><strong>${esc(fp.nomeProduto)}</strong>: ${moeda(fp.custoMedio)} (${fp.variacaoPct}% ${esc(fp.tendencia)})</span>`;
      }).join("");
      const razoes = (f.justificativaPorQue || []).map((r) => `<li>${esc(r)}</li>`).join("");

      const card = document.createElement("div");
      card.className = "forn-card";
      card.innerHTML = `
        <div class="resumo-head">
          <div>
            <strong>#${f.posicaoRanking} ${esc(f.nomeFornecedor)}</strong>
            ${f.melhorCustoBeneficio ? '<span class="pattern-badge badge-alta">CAMPEÃO CUSTO-BENEFÍCIO</span>' : ""}
            ${badgePadrao(f.padraoFornecimento)}
          </div>
          <span class="status-pill status-ok">Score ${f.scoreCustoBeneficio}/100</span>
        </div>
        <div class="resumo-grid">
          <div class="resumo-tile"><strong>Compras &amp; Giro</strong><div>${f.totalNotasCompra} compras (${f.quantidadeComprada} un) • Giro ${f.taxaGiroPct}%</div></div>
          <div class="resumo-tile"><strong>Investido → Lucro FIFO</strong><div>${moeda(f.totalInvestido)} → ${moeda(f.lucroBrutoGerado)} (${f.margemLucroPct}%)</div></div>
          <div class="resumo-tile"><strong>Qualidade &amp; Parados</strong><div>Qualidade ${f.scoreQualidade}/100 • Parados: ${f.lotesParados || 0} lote(s)</div></div>
        </div>
        <div class="evidence-box">
          <div class="evidence-bar-row"><span>Qualidade (Giro/Perdas)</span><div class="evidence-bar-track"><div class="evidence-bar-fill" style="width:${Math.min(100, Number(f.scoreQualidade || 0))}%"></div></div><strong>${f.scoreQualidade}/100</strong></div>
          <div class="evidence-bar-row"><span>Margem FIFO</span><div class="evidence-bar-track"><div class="evidence-bar-fill ${corMargem}" style="width:${larguraMargem}%"></div></div><strong>${f.margemLucroPct}%</strong></div>
        </div>
        <div style="margin-top:8px;">
          <strong style="font-size:0.84rem;">Flutuação por produto:</strong>
          <div class="metric-chips">${flutuacaoChips || '<span class="metric-chip">Sem variação registrada</span>'}</div>
        </div>
        <div style="display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap;margin-top:8px;">
          <details style="flex:1;"><summary><strong>Por quê deste score? (Janela ideal: ${esc(f.janelaIdealCompra)})</strong></summary><ul>${razoes}</ul></details>
          <button type="button" class="btn-soft btn-sm btn-ia-forn">Avaliar Fornecedor com IA</button>
        </div>
      `;
      const btnIaForn = card.querySelector(".btn-ia-forn");
      if (btnIaForn) {
        btnIaForn.onclick = () => window.SazonaliseiChat.enviarMensagem(
          `Avalie o fornecedor '${f.nomeFornecedor}': Score ${f.scoreCustoBeneficio}/100, Qualidade ${f.scoreQualidade}/100, Margem FIFO ${f.margemLucroPct}%, Giro ${f.taxaGiroPct}%, Lotes parados: ${f.lotesParados || 0}. Vale manter ou renegociar?`
        );
      }
      listaF.appendChild(card);
    });

    const compBox = document.getElementById("anaComparativoProdutoForn");
    compBox.innerHTML = "";
    (d.comparativoPorProduto || []).forEach((cp) => {
      const linhas = (cp.fornecedores || [])
        .map((pf) => `${esc(pf.nomeFornecedor)}: ${moeda(pf.custoMedio)} (Score ${pf.scoreCustoBeneficio}, Qual. ${pf.scoreQualidade})`)
        .join(" • ");
      const row = document.createElement("div");
      row.className = "row-card";
      row.innerHTML = `
        <div class="row-card-info">
          <strong>${esc(cp.nomeProduto)}</strong>
          ${cp.riscoFornecedorUnico ? '<span class="status-pill status-atencao">Fornecedor único</span>' : `<span class="status-pill status-ok">${cp.qtdFornecedores} fornecedores</span>`}
          <div><small>Melhor geral: <strong>${esc(cp.melhorFornecedor)}</strong> • Na Cheia: ${esc(cp.vencedorCheia)} • Na Seca: ${esc(cp.vencedorSeca)}</small></div>
          <small>${linhas}</small>
        </div>
      `;
      compBox.appendChild(row);
    });
  }

  function desenharFlutuacaoFiltrada(todasSeries, nomeProd) {
    const filtradas = (todasSeries || []).map((s) => {
      const pts = (s.pontos || []).filter((pt) => !nomeProd || String(pt.produto || "").trim() === nomeProd);
      return { ...s, pontos: pts };
    }).filter((s) => s.pontos && s.pontos.length > 0);
    window.SazonaliseiCharts.desenharGraficoFlutuacaoPrecos("graficoFlutuacaoPrecos", filtradas);
  }

  // ==================== SUB-ABA 3: FATORES EXTERNOS & DIAS UTEIS ====================
  async function carregarFatores() {
    const iniEl = document.getElementById("anaFatIni");
    const fimEl = document.getElementById("anaFatFim");
    const climaEl = document.getElementById("anaFatClima");
    const rioEl = document.getElementById("anaFatRio");
    const params = new URLSearchParams();
    if (iniEl && iniEl.value) params.set("inicio", iniEl.value);
    if (fimEl && fimEl.value) params.set("fim", fimEl.value);
    if (climaEl && climaEl.value) params.set("clima", climaEl.value);
    if (rioEl && rioEl.value) params.set("rio", rioEl.value);

    const qs = params.toString() ? "?" + params.toString() : "";
    const d = await api("/api/analise/fatores-externos" + qs);
    anaState.dadosFatores = d;

    const meta = d.metaPeriodo || {};
    if (iniEl && !iniEl.value && meta.inicioAplicado) iniEl.value = meta.inicioAplicado;
    if (fimEl && !fimEl.value && meta.fimAplicado) fimEl.value = meta.fimAplicado;

    const ctx = d.contextoHoje || {};
    document.getElementById("anaContextoHojeStrip").innerHTML =
      `${icon("mapPin", 14)} ${esc(ctx.cidadeUf || "Manaus/AM")} • ${esc(ctx.calendarioHoje || "")} • Próximo 5º Dia Útil: ${esc(ctx.proximoQuintoDiaUtil || "-")} (${ctx.diasAteQuintoDiaUtil || 0}d) • Clima ${ctx.tempMedia || 0}°C (${esc(ctx.statusClima || "-")}) • Rio ${ctx.vazaoRioM3s || 0} m³/s (${esc(ctx.statusRio || "-")})`;

    const alBox = document.getElementById("anaAlertas3Etapas");
    alBox.innerHTML = "";
    (d.alertasTresEtapas || []).forEach((al) => {
      const card = document.createElement("article");
      card.className = "alert-card " + (al.severidade || "info");
      card.innerHTML = `
        <strong>${esc(al.titulo)}</strong>
        <div><small><strong>O que aconteceu:</strong> ${esc(al.oQueAconteceu)}</small></div>
        <div><small><strong>Por que importa:</strong> ${esc(al.porQueImporta)}</small></div>
        <div><small><strong>O que fazer:</strong> ${esc(al.oQueFazer)}</small></div>
      `;
      alBox.appendChild(card);
    });

    window.SazonaliseiCharts.desenharGraficoBarrasComparativo("graficoTiposDia", d.porTipoDia || [], {
      labelKey: "categoria",
      valKey: "mediaPorDia"
    });

    renderizarEixo("anaListaTiposDia", d.porTipoDia || []);
    renderizarEixo("anaEixoClima", d.eixoClima || []);
    renderizarEixo("anaEixoChuva", d.eixoChuva || []);
    renderizarEixo("anaEixoRio", d.eixoRio || []);
    renderizarEixo("anaEixoTemp", d.eixoFaixaTemperatura || []);
    renderizarEixo("anaEixoEventos", d.eixoEventos || []);
  }

  function renderizarEixo(elId, itens) {
    const box = document.getElementById(elId);
    box.innerHTML = "";
    itens.forEach((it) => {
      const row = document.createElement("div");
      row.className = "row-card";
      const liftTxt = Number(it.liftPct || 0) >= 0 ? `+${it.liftPct}%` : `${it.liftPct}%`;
      row.innerHTML = `
        <div class="row-card-info">
          <strong>${esc(it.categoria)} ${badgePadrao(it.padrao)}</strong>
          <small>${it.vendas} vendas (${it.dias}d) • Média/dia: ${moeda(it.mediaPorDia)} (${liftTxt}) • Perdas: ${moeda(it.valorPerdas)}</small>
          ${(it.topProdutos && it.topProdutos.length > 0) ? `<div><small>Destaques: ${it.topProdutos.map(esc).join(", ")}</small></div>` : ""}
        </div>
      `;
      box.appendChild(row);
    });
  }

  // ==================== SUB-ABA 4: MAPEAMENTO DE EVENTOS OTIMIZADO ====================
  async function carregarEventos() {
    const d = await api("/api/analise/eventos-mapeamento");
    anaState.dadosEventos = d;
    renderizarListaEventos();
  }

  function formatarBadgeDataEvento(dataBr) {
    const partes = String(dataBr || "").split("/");
    if (partes.length >= 2) {
      const meses = ["JAN", "FEV", "MAR", "ABR", "MAI", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ"];
      const mIdx = Math.max(0, Math.min(11, Number(partes[1]) - 1));
      return { dia: partes[0], mes: meses[mIdx] || partes[1] };
    }
    return { dia: "--", mes: "EVT" };
  }

  function renderizarListaEventos() {
    const d = anaState.dadosEventos;
    if (!d) return;
    const termo = (document.getElementById("anaBuscaEvento").value || "").toLowerCase();
    const box = document.getElementById("anaListaEventosMap");
    box.innerHTML = "";

    const filtrados = (d.eventos || []).filter((ev) => {
      const txt = `${ev.nome} ${ev.publicoAlvo} ${ev.bairro} ${ev.localNome}`.toLowerCase();
      const origUp = String(ev.origem || "").toUpperCase();
      let bateFonte = true;
      if (anaState.fonteEvento === "SYMPLA") bateFonte = origUp.includes("SYMPLA");
      else if (anaState.fonteEvento === "REGIONAL") bateFonte = origUp.includes("CALEND") || origUp.includes("MINC") || origUp.includes("REGIONAL");
      else if (anaState.fonteEvento === "PROPRIO") bateFonte = !!ev.idMapeamento || origUp.includes("PROPRIO") || origUp.includes("LOCAL");
      return bateFonte && (!termo || txt.includes(termo));
    });

    if (filtrados.length === 0) {
      box.innerHTML = '<p class="subtitle">Nenhum evento encontrado neste filtro.</p>';
      renderizarDetalheEvento(null);
      return;
    }

    let selecionado = filtrados.find((e) => e.chaveExterna === anaState.eventoChaveSelecionada) || filtrados[0];
    anaState.eventoChaveSelecionada = selecionado.chaveExterna;

    filtrados.forEach((ev) => {
      const cl = ev.climaPrevisto || {};
      const ri = ev.rioPrevisto || {};
      const dist = ev.distanciaKm != null ? ` • ${ev.distanciaKm} km` : "";
      const bd = formatarBadgeDataEvento(ev.dataInicioBr);
      const card = document.createElement("div");
      card.className = "event-card" + (ev.chaveExterna === anaState.eventoChaveSelecionada ? " selected" : "");
      card.innerHTML = `
        <div class="event-date-badge">
          <strong>${esc(bd.dia)}</strong>
          <small>${esc(bd.mes)}</small>
        </div>
        <div class="row-card-info">
          <strong>${esc(ev.nome)} <span class="status-pill status-ok">${esc(ev.origem)}</span></strong>
          <div><small>${ev.diasRestantes >= 0 ? "em " + ev.diasRestantes + "d" : "há " + Math.abs(ev.diasRestantes) + "d"} • ${esc(ev.localNome || ev.cidade)}${dist}</small></div>
          <small>${esc(ev.publicoAlvo)} • ${cl.tempMedia}°C (${esc(cl.condicao)}) • Rio ${esc(ri.regime)}</small>
        </div>
      `;
      card.onclick = () => {
        anaState.eventoChaveSelecionada = ev.chaveExterna;
        renderizarListaEventos();
      };
      box.appendChild(card);
    });

    renderizarDetalheEvento(selecionado);
  }

  function renderizarDetalheEvento(ev) {
    const det = document.getElementById("anaDetalheEventoMap");
    const btnEdit = document.getElementById("btnEditarEventoAtual");
    if (!ev) {
      det.innerHTML = '<p class="subtitle">Selecione um evento para inspecionar clima previsto, nível do rio e sugestões de estoque.</p>';
      btnEdit.classList.add("hidden");
      return;
    }

    btnEdit.classList.remove("hidden");
    btnEdit.onclick = () => abrirEditorEvento(ev);

    const cl = ev.climaPrevisto || {};
    const ri = ev.rioPrevisto || {};
    const prods = ev.produtosRecomendados || [];

    det.innerHTML = `
      <div class="vinculo-stage">
        <h3>${esc(ev.nome)} (${esc(ev.dataInicioBr)})</h3>
        <div class="note-detail-grid">
          <div class="note-detail-box"><small>Local &amp; Distância</small><strong>${esc(ev.localNome || ev.cidade || "-")}</strong><div><small>${esc(ev.bairro || "")}${ev.distanciaKm != null ? " • " + ev.distanciaKm + " km" : ""}</small></div></div>
          <div class="note-detail-box"><small>Público-Alvo</small><strong>${esc(ev.publicoAlvo)}</strong><div><small>Estimado: ${ev.publicoEstimado || 500} • ${ev.clientesMapeadosCompativeis || 0} cliente(s)</small></div></div>
          <div class="note-detail-box"><small>Clima Previsto</small><strong>${cl.tempMedia}°C (${esc(cl.condicao)})</strong><div><small>Chuva: ${cl.chuvaMm ?? 0} mm (${esc(cl.fonte || "")})</small></div></div>
          <div class="note-detail-box"><small>Nível do Rio</small><strong>${esc(ri.regime)} (${ri.vazaoM3s} m³/s)</strong><div><small>${esc(ri.recomendacaoLogistica || "")}</small></div></div>
        </div>
      </div>
      <h3>${icon("cart", 15)} Produtos Indicados para este Evento</h3>
    `;

    if (prods.length === 0) {
      det.innerHTML += '<p class="subtitle">Cadastre produtos no Estoque para gerar recomendações automáticas.</p>';
      return;
    }

    const wrap = document.createElement("div");
    wrap.className = "table-scroll";
    const tbl = document.createElement("table");
    tbl.className = "stock-table";
    tbl.innerHTML = `
      <thead>
        <tr>
          <th>Produto</th>
          <th>Relevância</th>
          <th>Estoque</th>
          <th>Sugestão Compra</th>
          <th>Fornecedor</th>
          <th>Ação</th>
        </tr>
      </thead>
      <tbody></tbody>
    `;
    const tbody = tbl.querySelector("tbody");
    prods.forEach((p) => {
      const pil = p.pilares || {};
      const barCls = p.scoreRelevancia >= 70 ? "" : (p.scoreRelevancia >= 50 ? "med" : "low");
      const tr = document.createElement("tr");
      tr.innerHTML = `
        <td>
          <strong>${esc(p.nomeProduto)}</strong>
          <div><small>${(p.motivos || []).slice(0, 2).map(esc).join(" • ")}</small></div>
        </td>
        <td>
          <strong>${p.scoreRelevancia}/100</strong>
          <div class="stock-level-bar"><div class="stock-level-fill ${barCls}" style="width:${Math.min(100, p.scoreRelevancia)}%"></div></div>
          <small>P:${pil.publicoAlvo} C:${pil.clima} R:${pil.rio}</small>
        </td>
        <td>${p.saldoAtual} ${esc(p.unidade)}</td>
        <td><strong>${p.quantidadeSugerida > 0 ? p.quantidadeSugerida + " " + esc(p.unidade) : "OK"}</strong></td>
        <td><small>${esc(p.fornecedorIndicado || "-")}</small></td>
        <td></td>
      `;
      const tdAcao = tr.lastElementChild;
      if (p.quantidadeSugerida > 0 && window.SazonaliseiChat) {
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "btn-soft btn-sm";
        btn.textContent = "Preparar";
        btn.onclick = () => {
          const msg = `Prepare na bandeja uma compra de ${p.quantidadeSugerida} ${p.unidade} de ${p.nomeProduto} com o fornecedor ${p.fornecedorIndicado} para o evento ${ev.nome}.`;
          window.SazonaliseiChat.enviarMensagem(msg);
        };
        tdAcao.appendChild(btn);
      } else {
        tdAcao.innerHTML = '<small class="status-text">Abastecido</small>';
      }
      tbody.appendChild(tr);
    });
    wrap.appendChild(tbl);
    det.appendChild(wrap);
  }

  function abrirEditorEvento(ev) {
    const form = document.getElementById("anaFormEventoMap");
    form.classList.remove("hidden");
    document.getElementById("anaFormEventoTitulo").textContent = ev ? "Editar Mapeamento do Evento" : "Mapear Novo Evento";
    document.getElementById("mapEvId").value = ev && ev.idMapeamento ? String(ev.idMapeamento) : "";
    document.getElementById("mapEvChave").value = ev && ev.chaveExterna ? ev.chaveExterna : "";
    document.getElementById("mapEvNome").value = ev ? ev.nome : "";
    document.getElementById("mapEvTipo").value = ev ? (ev.tipoEvento || "CULTURAL") : "LOCAL_COMERCIO";
    document.getElementById("mapEvData").value = ev ? ev.dataInicio : new Date().toISOString().slice(0, 10);
    document.getElementById("mapEvPublico").value = ev ? (ev.publicoAlvo || "") : "Famílias e Moradores";
    document.getElementById("mapEvPublicoQtd").value = ev && ev.publicoEstimado ? String(ev.publicoEstimado) : "500";
    document.getElementById("mapEvLocal").value = ev ? (ev.localNome || "") : "";
    document.getElementById("mapEvBairro").value = ev ? (ev.bairro || "") : "";
    document.getElementById("mapEvProdutos").value = ev ? (ev.produtosIndicadosManual || "") : "";
    document.getElementById("mapEvObs").value = ev ? (ev.observacoes || "") : "";
    document.getElementById("btnExcluirEventoMap").classList.toggle("hidden", !(ev && ev.idMapeamento));
    form.scrollIntoView({ behavior: "smooth", block: "nearest" });
  }

  async function salvarEventoMap() {
    const idRaw = document.getElementById("mapEvId").value;
    const payload = {
      id: idRaw ? Number(idRaw) : null,
      chaveExterna: document.getElementById("mapEvChave").value || null,
      nome: document.getElementById("mapEvNome").value,
      tipoEvento: document.getElementById("mapEvTipo").value,
      dataInicio: document.getElementById("mapEvData").value,
      publicoAlvo: document.getElementById("mapEvPublico").value,
      publicoEstimado: Number(document.getElementById("mapEvPublicoQtd").value || 500),
      localNome: document.getElementById("mapEvLocal").value,
      bairro: document.getElementById("mapEvBairro").value,
      produtosIndicadosManual: document.getElementById("mapEvProdutos").value,
      observacoes: document.getElementById("mapEvObs").value
    };
    const r = await api("/api/analise/eventos/mapear", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload)
    });
    anaState.dadosEventos = r.analise;
    document.getElementById("anaFormEventoMap").classList.add("hidden");
    if (window.SazonaliseiToast) window.SazonaliseiToast("Evento salvo e indicadores recalculados!");
    renderizarListaEventos();
  }

  async function excluirEventoMap() {
    const idRaw = document.getElementById("mapEvId").value;
    if (!idRaw) return;
    await api("/api/analise/eventos/" + encodeURIComponent(idRaw), { method: "DELETE" });
    document.getElementById("anaFormEventoMap").classList.add("hidden");
    if (window.SazonaliseiToast) window.SazonaliseiToast("Evento removido.");
    await carregarEventos();
  }

  function vincularEventosDom() {
    if (anaState.inicializado) return;
    anaState.inicializado = true;

    document.querySelectorAll("[data-subana]").forEach((b) => {
      b.onclick = () => alternarSubAba(b.dataset.subana);
    });
    document.querySelectorAll("[data-ana-periodo]").forEach((b) => {
      b.onclick = () => {
        anaState.periodoConsumo = b.dataset.anaPeriodo;
        document.querySelectorAll("[data-ana-periodo]").forEach((x) => x.classList.toggle("active", x === b));
        const ult = anaState.dadosConsumo && anaState.dadosConsumo.metaPeriodo
          ? anaState.dadosConsumo.metaPeriodo.ultimaData
          : "";
        aplicarPresetDatas(anaState.periodoConsumo, "anaDataIni", "anaDataFim", ult);
        carregarConsumo();
      };
    });
    document.getElementById("btnFiltrarConsumo").onclick = carregarConsumo;
    document.getElementById("anaClimaFiltro").onchange = carregarConsumo;
    document.getElementById("anaRioFiltro").onchange = carregarConsumo;
    document.getElementById("anaSelectCliente").onchange = (e) => {
      anaState.clienteIdSelecionado = e.target.value ? Number(e.target.value) : null;
      carregarConsumo();
    };
    document.getElementById("anaFiltroPadraoCli").onchange = renderizarListaClientesConsumo;
    document.getElementById("btnSalvarMapCliente").onclick = salvarMapeamentoCliente;

    document.getElementById("btnAtualizarFornecimento").onclick = carregarFornecimento;
    document.getElementById("anaFiltroFornProd").onchange = carregarFornecimento;
    document.getElementById("anaFornClima").onchange = carregarFornecimento;
    document.getElementById("anaFornRio").onchange = carregarFornecimento;

    document.getElementById("btnFiltrarFatores").onclick = carregarFatores;
    document.getElementById("anaFatClima").onchange = carregarFatores;
    document.getElementById("anaFatRio").onchange = carregarFatores;

    document.getElementById("anaBuscaEvento").oninput = renderizarListaEventos;
    document.querySelectorAll("[data-ev-fonte]").forEach((b) => {
      b.onclick = () => {
        anaState.fonteEvento = b.dataset.evFonte;
        document.querySelectorAll("[data-ev-fonte]").forEach((x) => x.classList.toggle("active", x === b));
        renderizarListaEventos();
      };
    });
    document.getElementById("btnNovoEventoMap").onclick = () => abrirEditorEvento(null);
    document.getElementById("btnCancelarEventoMap").onclick = () => document.getElementById("anaFormEventoMap").classList.add("hidden");
    document.getElementById("btnSalvarEventoMap").onclick = salvarEventoMap;
    document.getElementById("btnExcluirEventoMap").onclick = excluirEventoMap;

    document.getElementById("btnChatConsumo").onclick = () => window.SazonaliseiChat.enviarMensagem("Me mostre os padrões de consumo dos clientes em baixa, média e alta.");
    const btnComoCalc = document.getElementById("btnComoCalculamosConsumo");
    if (btnComoCalc) {
      btnComoCalc.onclick = () => {
        const box = document.getElementById("anaConsProvaBox");
        if (box) box.classList.toggle("hidden");
      };
    }
    const selEscala = document.getElementById("selEscalaCliente");
    if (selEscala) {
      selEscala.onchange = () => {
        if (anaState.clienteAtualObj) renderizarClienteIsolado(anaState.clienteAtualObj);
      };
    }
    document.getElementById("btnChatFornecedores").onclick = () => window.SazonaliseiChat.enviarMensagem("Qual fornecedor tem o melhor custo-benefício, por quê e como está a flutuação de preços?");
    document.getElementById("btnChatFatores").onclick = () => window.SazonaliseiChat.enviarMensagem("Analise o desempenho em dias úteis, 5º dia útil, clima e nível dos rios.");
    document.getElementById("btnChatEventos").onclick = () => window.SazonaliseiChat.enviarMensagem("Quais eventos próximos, público-alvo e produtos indicados?");
  }

  window.SazonaliseiAnalise = { carregar, alternarSubAba };
})();
