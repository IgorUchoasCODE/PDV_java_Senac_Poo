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
    window.SazonaliseiCharts.desenharGraficoMovimento("graficoConsumoDiario", d.serieDiaria || [], null);
    window.SazonaliseiCharts.desenharGraficoRosca("graficoConsumoFaixas", [
      { label: "Alta Demanda", valor: dist.alta || 0 },
      { label: "Média Demanda", valor: dist.media || 0 },
      { label: "Baixa Demanda", valor: dist.baixa || 0 }
    ], (dist.total || 0) + " clientes");

    renderizarListaClientesConsumo();
    renderizarClienteIsolado(d.clienteSelecionado);
    renderizarProdutosPorPadrao(d.produtosPorPadrao || []);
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
    const ctx = c.perfilContexto || {};
    const tops = (c.topProdutos || []).map((p) => `${esc(p.produto)} (${p.quantidade} / ${moeda(p.valor)})`).join(" • ");

    box.innerHTML = `
      <div class="vinculo-stage">
        <h3>${esc(c.nome)} ${badgePadrao(c.padraoEfetivo)} <small>(Cálculo histórico: ${esc(c.padraoCalculado)})</small></h3>
        <div class="resumo-grid">
          <div class="resumo-tile"><strong>Total Gasto</strong><div>${moeda(c.totalGasto)} (${c.totalCompras} compras)</div></div>
          <div class="resumo-tile"><strong>Ticket &amp; Frequência</strong><div>${moeda(c.ticketMedio)} • a cada ${c.frequenciaMediaDias || 0}d</div></div>
          <div class="resumo-tile"><strong>Melhor Dia</strong><div>${esc(c.melhorDiaSemana)} • Sem comprar: ${c.diasSemComprar >= 0 ? c.diasSemComprar + "d" : "-"}</div></div>
        </div>
        <p class="status-text"><strong>Top produtos:</strong> ${tops || "Sem itens registrados"}</p>
        <p class="status-text"><strong>Contexto (R$):</strong> 5º Dia Útil ${moeda(ctx.quintoDiaUtil)} • Dia Útil ${moeda(ctx.diaUtilComum)} • FDS/Feriado ${moeda(ctx.fimSemanaFeriado)} • Calor ${moeda(ctx.calor)} • Chuva ${moeda(ctx.chuva)} • Eventos ${moeda(ctx.eventos)}</p>
      </div>
    `;

    if (grafWrap) {
      const serieCli = (c.serieMensal && c.serieMensal.length)
        ? c.serieMensal
        : [
            { mes: "5º Dia Útil", valor: Number(ctx.quintoDiaUtil || 0), padrao: "ALTA" },
            { mes: "Dia Útil", valor: Number(ctx.diaUtilComum || 0), padrao: "MEDIA" },
            { mes: "FDS/Feriado", valor: Number(ctx.fimSemanaFeriado || 0), padrao: "MEDIA" },
            { mes: "Calor", valor: Number(ctx.calor || 0), padrao: "ALTA" },
            { mes: "Chuva", valor: Number(ctx.chuva || 0), padrao: "BAIXA" },
            { mes: "Eventos", valor: Number(ctx.eventos || 0), padrao: "ALTA" }
          ];
      grafWrap.classList.remove("hidden");
      window.SazonaliseiCharts.desenharGraficoClienteMensal("graficoClienteIsolado", serieCli);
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

  function renderizarProdutosPorPadrao(lista) {
    const box = document.getElementById("anaListaProdutosPadrao");
    box.innerHTML = "";
    if (lista.length === 0) {
      box.innerHTML = '<p class="subtitle">Nenhum produto vendido no período.</p>';
      return;
    }
    lista.slice(0, 30).forEach((p) => {
      const row = document.createElement("div");
      row.className = "row-card";
      row.innerHTML = `
        <div class="row-card-info">
          <strong>${esc(p.nome)} ${badgePadrao(p.padrao)}</strong>
          <small>Qtd: ${p.quantidade} ${esc(p.unidade)} • Faturamento: ${moeda(p.faturamento)} • Ocorrências: ${p.ocorrencias} • Melhor clima: ${esc(p.melhorClima)}</small>
        </div>
      `;
      box.appendChild(row);
    });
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
    window.SazonaliseiCharts.desenharGraficoFlutuacaoPrecos("graficoFlutuacaoPrecos", d.seriesFlutuacao || []);

    const listaF = document.getElementById("anaListaFornecedores");
    listaF.innerHTML = "";
    fornecedores.forEach((f) => {
      const corMargem = f.faixaMargem === "VERDE" ? "bar-verde" : (f.faixaMargem === "AMARELO" ? "bar-amarelo" : "bar-vermelho");
      const larguraMargem = Math.min(100, Math.max(8, Number(f.margemLucroPct || 0)));
      const flutuacoes = (f.flutuacaoProdutos || [])
        .map((fp) => `${esc(fp.nomeProduto)}: médio ${moeda(fp.custoMedio)} (${moeda(fp.menorCusto)}–${moeda(fp.maiorCusto)}, var ${fp.variacaoPct}% ${esc(fp.tendencia)})`)
        .join(" | ");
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
          <div class="resumo-tile"><strong>Qualidade &amp; Perdas</strong><div>Qualidade ${f.scoreQualidade}/100 • Perda ${f.taxaPerdaPct}% (${f.totalDevolucoes} devol.)</div></div>
        </div>
        <div class="margin-bar-wrap"><div class="margin-bar-fill ${corMargem}" style="width:${larguraMargem}%"></div></div>
        <p class="status-text"><strong>Flutuação de preços:</strong> ${flutuacoes || "Sem variação registrada"}</p>
        <details><summary><strong>Por quê deste score? (Janela ideal: ${esc(f.janelaIdealCompra)})</strong></summary><ul>${razoes}</ul></details>
      `;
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
    document.getElementById("btnChatFornecedores").onclick = () => window.SazonaliseiChat.enviarMensagem("Qual fornecedor tem o melhor custo-benefício, por quê e como está a flutuação de preços?");
    document.getElementById("btnChatFatores").onclick = () => window.SazonaliseiChat.enviarMensagem("Analise o desempenho em dias úteis, 5º dia útil, clima e nível dos rios.");
    document.getElementById("btnChatEventos").onclick = () => window.SazonaliseiChat.enviarMensagem("Quais eventos próximos, público-alvo e produtos indicados?");
  }

  window.SazonaliseiAnalise = { carregar, alternarSubAba };
})();
