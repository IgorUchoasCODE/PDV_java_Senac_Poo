(function () {
  const chartRegistry = new Map();
  let resizeTimer = null;
  let observer = null;

  function ensureObserver() {
    if (observer || typeof ResizeObserver === "undefined") return;
    observer = new ResizeObserver(() => {
      scheduleRedrawVisible();
    });
  }

  function scheduleRedrawVisible() {
    if (resizeTimer) clearTimeout(resizeTimer);
    resizeTimer = setTimeout(() => {
      chartRegistry.forEach((fn, id) => {
        const el = document.getElementById(id);
        if (el && el.offsetParent !== null) {
          fn();
        }
      });
    }, 60);
  }

  window.addEventListener("resize", scheduleRedrawVisible);

  function registerDraw(canvasId, drawFn) {
    chartRegistry.set(canvasId, drawFn);
    const el = document.getElementById(canvasId);
    if (el && el.parentElement) {
      ensureObserver();
      if (observer) observer.observe(el.parentElement);
    }
  }

  function getThemePalette() {
    const cs = getComputedStyle(document.body);
    const dark = document.body.classList.contains("theme-dark");
    return {
      dark,
      ink: (cs.getPropertyValue("--ink") || (dark ? "#ede8df" : "#1c1917")).trim(),
      muted: (cs.getPropertyValue("--muted") || (dark ? "#b0a89d" : "#57534e")).trim(),
      border: (cs.getPropertyValue("--border") || (dark ? "#3a342e" : "#e5dfd5")).trim(),
      surface: (cs.getPropertyValue("--surface") || (dark ? "#211e1b" : "#fffdf9")).trim(),
      primary: (cs.getPropertyValue("--primary") || (dark ? "#3b9c79" : "#1f6f54")).trim(),
      info: (cs.getPropertyValue("--info") || (dark ? "#689ecb" : "#2b5b84")).trim(),
      warn: (cs.getPropertyValue("--warn") || (dark ? "#e07c52" : "#c2592c")).trim(),
      danger: (cs.getPropertyValue("--danger") || (dark ? "#e26b6b" : "#9f2d2d")).trim(),
      success: (cs.getPropertyValue("--success") || (dark ? "#4eb88f" : "#1f6f54")).trim(),
      amber: dark ? "#d99b38" : "#b87414",
      purple: dark ? "#b58ee0" : "#6c488f"
    };
  }

  function setupHiDPI(canvas, defaultHeight) {
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const parent = canvas.parentElement;
    const rect = (parent || canvas).getBoundingClientRect();
    const fallbackW = window.innerWidth < 600 ? Math.max(260, window.innerWidth - 48) : 640;
    const width = Math.max(240, Math.floor(rect.width > 40 ? rect.width : fallbackW));
    const isMobile = width < 480;
    const baseH = Number(canvas.dataset.height || canvas.getAttribute("height")) || defaultHeight || 290;
    const height = isMobile ? Math.min(baseH, 240) : Math.max(200, Math.floor(rect.height > 150 ? rect.height : baseH));

    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);
    canvas.style.width = width + "px";
    canvas.style.height = height + "px";

    const ctx = canvas.getContext("2d");
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, height);
    return { ctx, width, height, isMobile };
  }

  function formatCompactBRL(v) {
    const num = Number(v || 0);
    if (Math.abs(num) >= 1000000) return "R$" + (num / 1000000).toFixed(1).replace(".0", "") + "M";
    if (Math.abs(num) >= 1000) return "R$" + (num / 1000).toFixed(1).replace(".0", "") + "k";
    return "R$" + Math.round(num).toLocaleString("pt-BR");
  }

  function desenharMensagemVazia(ctx, pal, msg, width, height) {
    ctx.fillStyle = pal.muted;
    ctx.font = "600 13px Segoe UI, sans-serif";
    ctx.textAlign = "center";
    ctx.fillText(msg, width / 2, height / 2);
    ctx.textAlign = "left";
  }

  function desenharGraficoMovimento(canvasId, serie, climaRio) {
    registerDraw(canvasId, () => desenharGraficoMovimento(canvasId, serie, climaRio));
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const pal = getThemePalette();
    const { ctx, width, height, isMobile } = setupHiDPI(canvas, 300);

    const estado = (climaRio && climaRio.estadoClima) || "AMENO";
    const gradCeu = ctx.createLinearGradient(0, 0, 0, height * 0.55);
    if (estado === "QUENTE") {
      gradCeu.addColorStop(0, pal.dark ? "rgba(224, 124, 82, 0.10)" : "rgba(249, 115, 22, 0.12)");
      gradCeu.addColorStop(1, "rgba(0, 0, 0, 0)");
    } else if (estado === "CHUVOSO") {
      gradCeu.addColorStop(0, pal.dark ? "rgba(104, 158, 203, 0.10)" : "rgba(37, 99, 235, 0.12)");
      gradCeu.addColorStop(1, "rgba(0, 0, 0, 0)");
    } else {
      gradCeu.addColorStop(0, pal.dark ? "rgba(78, 184, 143, 0.10)" : "rgba(16, 185, 129, 0.11)");
      gradCeu.addColorStop(1, "rgba(0, 0, 0, 0)");
    }
    ctx.fillStyle = gradCeu;
    ctx.fillRect(0, 0, width, height * 0.6);

    if (!serie || serie.length === 0) {
      desenharMensagemVazia(ctx, pal, "Sem vendas registradas para os filtros selecionados.", width, height);
      return;
    }

    const padLeft = isMobile ? 50 : 62;
    const padRight = 18;
    const padTop = 34;
    const padBottom = 34;
    const plotW = Math.max(60, width - padLeft - padRight);
    const plotH = Math.max(60, height - padTop - padBottom);

    let maxVal = 50;
    for (const p of serie) {
      const fat = Number(p.faturamento || 0);
      const luc = Number(p.lucro || 0);
      if (fat > maxVal) maxVal = fat;
      if (luc > maxVal) maxVal = luc;
    }

    ctx.lineWidth = 1;
    for (let i = 0; i <= 4; i++) {
      const y = padTop + (i / 4) * plotH;
      ctx.strokeStyle = pal.border;
      ctx.beginPath();
      ctx.moveTo(padLeft, y);
      ctx.lineTo(width - padRight, y);
      ctx.stroke();

      const val = maxVal - (i / 4) * maxVal;
      ctx.fillStyle = pal.muted;
      ctx.font = "600 11px Segoe UI, sans-serif";
      ctx.textAlign = "right";
      ctx.fillText(formatCompactBRL(val), padLeft - 7, y + 4);
    }
    ctx.textAlign = "left";

    // Area sob faturamento
    ctx.save();
    ctx.beginPath();
    serie.forEach((p, idx) => {
      const x = padLeft + (serie.length === 1 ? plotW / 2 : (idx / (serie.length - 1)) * plotW);
      const y = padTop + plotH - (Math.max(0, Number(p.faturamento || 0)) / maxVal) * plotH;
      if (idx === 0) ctx.moveTo(x, y);
      else ctx.lineTo(x, y);
    });
    const lastX = padLeft + (serie.length === 1 ? plotW / 2 : plotW);
    const firstX = padLeft + (serie.length === 1 ? plotW / 2 : 0);
    ctx.lineTo(lastX, padTop + plotH);
    ctx.lineTo(firstX, padTop + plotH);
    ctx.closePath();
    const gradArea = ctx.createLinearGradient(0, padTop, 0, padTop + plotH);
    gradArea.addColorStop(0, pal.dark ? "rgba(78, 184, 143, 0.25)" : "rgba(31, 111, 84, 0.18)");
    gradArea.addColorStop(1, "rgba(31, 111, 84, 0.01)");
    ctx.fillStyle = gradArea;
    ctx.fill();
    ctx.restore();

    function plotLine(key, color, dashed) {
      const temCampo = serie.some((p) => p[key] !== undefined && p[key] !== null);
      if (!temCampo) return;
      ctx.save();
      ctx.strokeStyle = color;
      ctx.lineWidth = 2.6;
      if (dashed) ctx.setLineDash([6, 4]);
      ctx.beginPath();
      serie.forEach((p, idx) => {
        const x = padLeft + (serie.length === 1 ? plotW / 2 : (idx / (serie.length - 1)) * plotW);
        const y = padTop + plotH - (Math.max(0, Number(p[key] || 0)) / maxVal) * plotH;
        if (idx === 0) ctx.moveTo(x, y);
        else ctx.lineTo(x, y);
      });
      ctx.stroke();

      const stepPts = Math.max(1, Math.ceil(serie.length / 20));
      serie.forEach((p, idx) => {
        if (idx % stepPts !== 0 && idx !== serie.length - 1) return;
        const x = padLeft + (serie.length === 1 ? plotW / 2 : (idx / (serie.length - 1)) * plotW);
        const y = padTop + plotH - (Math.max(0, Number(p[key] || 0)) / maxVal) * plotH;
        ctx.fillStyle = color;
        ctx.beginPath();
        ctx.arc(x, y, 3, 0, Math.PI * 2);
        ctx.fill();
      });
      ctx.restore();
    }

    plotLine("faturamento", pal.success, false);
    plotLine("lucro", pal.info, true);

    const maxTicks = isMobile ? 4 : 6;
    const stepX = Math.max(1, Math.ceil(serie.length / maxTicks));
    ctx.fillStyle = pal.muted;
    ctx.font = "600 11px Segoe UI, sans-serif";
    ctx.textAlign = "center";
    for (let idx = 0; idx < serie.length; idx += stepX) {
      const p = serie[idx];
      const x = padLeft + (serie.length === 1 ? plotW / 2 : (idx / (serie.length - 1)) * plotW);
      const raw = String(p.dia || p.data || "");
      const lbl = raw.length >= 5 ? raw.slice(0, 5) : raw;
      ctx.fillText(lbl, x, height - 10);
    }
    if (serie.length > 1) {
      const pUlt = serie[serie.length - 1];
      const lblUlt = String(pUlt.dia || pUlt.data || "").slice(0, 5);
      ctx.fillText(lblUlt, padLeft + plotW, height - 10);
    }
    ctx.textAlign = "left";

    ctx.fillStyle = pal.success;
    ctx.fillRect(padLeft, 11, 14, 4);
    ctx.fillStyle = pal.ink;
    ctx.font = "700 12px Segoe UI, sans-serif";
    ctx.fillText("Faturamento", padLeft + 20, 17);

    if (serie.some((p) => p.lucro !== undefined && p.lucro !== null)) {
      ctx.fillStyle = pal.info;
      ctx.fillRect(padLeft + 115, 11, 14, 4);
      ctx.fillStyle = pal.ink;
      ctx.fillText("Lucro Real", padLeft + 135, 17);
    }
  }

  function desenharGraficoBarrasComparativo(canvasId, itens, opcoes) {
    registerDraw(canvasId, () => desenharGraficoBarrasComparativo(canvasId, itens, opcoes));
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const pal = getThemePalette();
    const { ctx, width, height, isMobile } = setupHiDPI(canvas, 290);

    if (!itens || itens.length === 0) {
      desenharMensagemVazia(ctx, pal, "Sem dados suficientes para exibir o gráfico.", width, height);
      return;
    }

    const labelKey = (opcoes && opcoes.labelKey) || "categoria";
    const valKey = (opcoes && opcoes.valKey) || "faturamento";
    const padLeft = isMobile ? 50 : 62;
    const padRight = 16;
    const padTop = 30;
    const padBot = 42;
    const plotW = Math.max(60, width - padLeft - padRight);
    const plotH = Math.max(60, height - padTop - padBot);

    let maxVal = 1;
    itens.forEach((it) => {
      const v = Number(it[valKey] || 0);
      if (v > maxVal) maxVal = v;
    });

    ctx.lineWidth = 1;
    for (let i = 0; i <= 4; i++) {
      const y = padTop + (i / 4) * plotH;
      ctx.strokeStyle = pal.border;
      ctx.beginPath();
      ctx.moveTo(padLeft, y);
      ctx.lineTo(width - padRight, y);
      ctx.stroke();

      const val = maxVal - (i / 4) * maxVal;
      ctx.fillStyle = pal.muted;
      ctx.font = "600 11px Segoe UI, sans-serif";
      ctx.textAlign = "right";
      ctx.fillText(formatCompactBRL(val), padLeft - 7, y + 4);
    }

    const slotW = plotW / itens.length;
    const barW = Math.min(56, Math.max(16, slotW * 0.56));

    itens.forEach((it, idx) => {
      const v = Math.max(0, Number(it[valKey] || 0));
      const h = (v / maxVal) * plotH;
      const x = padLeft + idx * slotW + (slotW - barW) / 2;
      const y = padTop + plotH - h;
      const padrao = String(it.padrao || "MEDIA").toUpperCase();
      const cor = padrao === "ALTA" ? pal.primary : (padrao === "BAIXA" ? pal.warn : pal.amber);

      ctx.fillStyle = cor;
      ctx.beginPath();
      if (ctx.roundRect) ctx.roundRect(x, y, barW, Math.max(4, h), [5, 5, 0, 0]);
      else ctx.rect(x, y, barW, Math.max(4, h));
      ctx.fill();

      if (slotW >= 42 || idx % 2 === 0) {
        ctx.fillStyle = pal.ink;
        ctx.font = "700 11px Segoe UI, sans-serif";
        ctx.textAlign = "center";
        ctx.fillText(formatCompactBRL(v), x + barW / 2, Math.max(15, y - 6));
      }

      ctx.fillStyle = pal.muted;
      ctx.font = "600 11px Segoe UI, sans-serif";
      ctx.textAlign = "center";
      const lbl = String(it[labelKey] || "").slice(0, isMobile ? 9 : 14);
      ctx.fillText(lbl, x + barW / 2, height - 14);
    });
    ctx.textAlign = "left";
  }

  function desenharGraficoBarrasHorizontais(canvasId, itens, opcoes) {
    registerDraw(canvasId, () => desenharGraficoBarrasHorizontais(canvasId, itens, opcoes));
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const pal = getThemePalette();
    const { ctx, width, height, isMobile } = setupHiDPI(canvas, 280);

    if (!itens || itens.length === 0) {
      desenharMensagemVazia(ctx, pal, "Sem fornecedores neste filtro.", width, height);
      return;
    }

    const labelKey = (opcoes && opcoes.labelKey) || "nome";
    const valKey = (opcoes && opcoes.valKey) || "valor";
    const maxRef = Number((opcoes && opcoes.maxVal) || 100);
    const padLeft = isMobile ? 105 : 145;
    const padRight = 56;
    const padTop = 18;
    const padBot = 16;
    const plotW = Math.max(60, width - padLeft - padRight);
    const plotH = Math.max(60, height - padTop - padBot);
    const show = itens.slice(0, 7);
    const slotH = plotH / show.length;
    const barH = Math.min(26, Math.max(12, slotH * 0.56));

    show.forEach((it, idx) => {
      const val = Math.max(0, Math.min(maxRef, Number(it[valKey] || 0)));
      const w = (val / maxRef) * plotW;
      const y = padTop + idx * slotH + (slotH - barH) / 2;

      ctx.fillStyle = pal.ink;
      ctx.font = "600 12px Segoe UI, sans-serif";
      ctx.textAlign = "right";
      ctx.fillText(String(it[labelKey] || "").slice(0, isMobile ? 14 : 20), padLeft - 10, y + barH * 0.72);

      // Trilho de fundo
      ctx.fillStyle = pal.border;
      ctx.beginPath();
      if (ctx.roundRect) ctx.roundRect(padLeft, y, plotW, barH, 6);
      else ctx.rect(padLeft, y, plotW, barH);
      ctx.fill();

      const cor = idx === 0 ? pal.success : (val >= 75 ? pal.primary : (val >= 55 ? pal.amber : pal.warn));
      ctx.fillStyle = cor;
      ctx.beginPath();
      if (ctx.roundRect) ctx.roundRect(padLeft, y, Math.max(6, w), barH, 6);
      else ctx.rect(padLeft, y, Math.max(6, w), barH);
      ctx.fill();

      ctx.fillStyle = pal.ink;
      ctx.font = "700 12px Segoe UI, sans-serif";
      ctx.textAlign = "left";
      ctx.fillText(val.toFixed(1), padLeft + plotW + 8, y + barH * 0.74);
    });
  }

  function desenharGraficoBarrasAgrupadas(canvasId, fornecedores) {
    registerDraw(canvasId, () => desenharGraficoBarrasAgrupadas(canvasId, fornecedores));
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const pal = getThemePalette();
    const { ctx, width, height, isMobile } = setupHiDPI(canvas, 290);

    const lista = (fornecedores || []).slice(0, isMobile ? 4 : 5);
    if (lista.length === 0) {
      desenharMensagemVazia(ctx, pal, "Sem dados para comparar dimensões de fornecimento.", width, height);
      return;
    }

    const series = [
      { key: "scorePreco", label: "Preço", cor: pal.info },
      { key: "scoreQualidade", label: "Qualidade", cor: pal.success },
      { key: "margemLucroPct", label: "Margem %", cor: pal.warn }
    ];

    const padLeft = 44;
    const padRight = 14;
    const padTop = 36;
    const padBot = 42;
    const plotW = Math.max(60, width - padLeft - padRight);
    const plotH = Math.max(60, height - padTop - padBot);

    let maxVal = 100;
    lista.forEach((f) => {
      series.forEach((s) => {
        const v = Number(f[s.key] || 0);
        if (v > maxVal) maxVal = v;
      });
    });

    ctx.lineWidth = 1;
    for (let i = 0; i <= 4; i++) {
      const y = padTop + (i / 4) * plotH;
      ctx.strokeStyle = pal.border;
      ctx.beginPath();
      ctx.moveTo(padLeft, y);
      ctx.lineTo(width - padRight, y);
      ctx.stroke();
      ctx.fillStyle = pal.muted;
      ctx.font = "600 10px Segoe UI, sans-serif";
      ctx.textAlign = "right";
      ctx.fillText(String(Math.round(maxVal - (i / 4) * maxVal)), padLeft - 6, y + 4);
    }

    // Legenda superior
    let lx = padLeft;
    series.forEach((s) => {
      ctx.fillStyle = s.cor;
      ctx.fillRect(lx, 12, 11, 11);
      ctx.fillStyle = pal.ink;
      ctx.font = "700 11px Segoe UI, sans-serif";
      ctx.textAlign = "left";
      ctx.fillText(s.label, lx + 15, 22);
      lx += 82;
    });

    const slotW = plotW / lista.length;
    const subBarW = Math.min(20, Math.max(8, (slotW * 0.7) / series.length));

    lista.forEach((f, idx) => {
      const groupW = subBarW * series.length + 4 * (series.length - 1);
      const startX = padLeft + idx * slotW + (slotW - groupW) / 2;
      series.forEach((s, sIdx) => {
        const v = Math.max(0, Number(f[s.key] || 0));
        const h = (v / maxVal) * plotH;
        const x = startX + sIdx * (subBarW + 4);
        const y = padTop + plotH - h;
        ctx.fillStyle = s.cor;
        ctx.beginPath();
        if (ctx.roundRect) ctx.roundRect(x, y, subBarW, Math.max(3, h), [4, 4, 0, 0]);
        else ctx.rect(x, y, subBarW, Math.max(3, h));
        ctx.fill();
      });

      ctx.fillStyle = pal.muted;
      ctx.font = "600 11px Segoe UI, sans-serif";
      ctx.textAlign = "center";
      ctx.fillText(String(f.nomeFornecedor || "").slice(0, isMobile ? 10 : 15), padLeft + idx * slotW + slotW / 2, height - 14);
    });
    ctx.textAlign = "left";
  }

  function desenharGraficoDispersaoFornecedores(canvasId, fornecedores) {
    registerDraw(canvasId, () => desenharGraficoDispersaoFornecedores(canvasId, fornecedores));
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const pal = getThemePalette();
    const { ctx, width, height } = setupHiDPI(canvas, 290);

    const lista = (fornecedores || []).filter((f) => Number(f.totalNotasCompra || 0) > 0);
    if (lista.length === 0) {
      desenharMensagemVazia(ctx, pal, "Sem compras para posicionar fornecedores na matriz.", width, height);
      return;
    }

    const padLeft = 52;
    const padRight = 22;
    const padTop = 32;
    const padBot = 38;
    const plotW = Math.max(60, width - padLeft - padRight);
    const plotH = Math.max(60, height - padTop - padBot);

    let maxMargem = 35;
    let maxInv = 100;
    lista.forEach((f) => {
      const m = Number(f.margemLucroPct || 0);
      const inv = Number(f.totalInvestido || 0);
      if (m > maxMargem) maxMargem = m * 1.15;
      if (inv > maxInv) maxInv = inv;
    });

    // Grade + eixos
    ctx.strokeStyle = pal.border;
    ctx.lineWidth = 1;
    for (let i = 0; i <= 4; i++) {
      const y = padTop + (i / 4) * plotH;
      ctx.beginPath();
      ctx.moveTo(padLeft, y);
      ctx.lineTo(width - padRight, y);
      ctx.stroke();
      ctx.fillStyle = pal.muted;
      ctx.font = "600 10px Segoe UI, sans-serif";
      ctx.textAlign = "right";
      ctx.fillText(((1 - i / 4) * maxMargem).toFixed(0) + "%", padLeft - 6, y + 4);
    }

    const xMid = padLeft + plotW * 0.75;
    const yMid = padTop + plotH * 0.5;
    ctx.save();
    ctx.setLineDash([4, 4]);
    ctx.strokeStyle = pal.muted;
    ctx.beginPath();
    ctx.moveTo(xMid, padTop);
    ctx.lineTo(xMid, padTop + plotH);
    ctx.moveTo(padLeft, yMid);
    ctx.lineTo(width - padRight, yMid);
    ctx.stroke();
    ctx.restore();

    ctx.fillStyle = pal.muted;
    ctx.font = "600 11px Segoe UI, sans-serif";
    ctx.textAlign = "center";
    ctx.fillText("Qualidade dos lotes (0–100) — Tamanho da bolha = Volume investido", padLeft + plotW / 2, height - 10);
    ctx.textAlign = "left";
    ctx.fillText("Margem FIFO %", padLeft, 18);

    const cores = [pal.success, pal.info, pal.warn, pal.amber, pal.purple];
    lista.slice(0, 8).forEach((f, idx) => {
      const qual = Math.max(0, Math.min(100, Number(f.scoreQualidade || 0)));
      const marg = Math.max(0, Math.min(maxMargem, Number(f.margemLucroPct || 0)));
      const inv = Math.max(1, Number(f.totalInvestido || 0));
      const x = padLeft + (qual / 100) * plotW;
      const y = padTop + plotH - (marg / maxMargem) * plotH;
      const r = 8 + Math.sqrt(inv / maxInv) * 16;
      const cor = cores[idx % cores.length];

      ctx.save();
      ctx.globalAlpha = 0.78;
      ctx.fillStyle = cor;
      ctx.beginPath();
      ctx.arc(x, y, r, 0, Math.PI * 2);
      ctx.fill();
      ctx.globalAlpha = 1;
      ctx.strokeStyle = pal.surface;
      ctx.lineWidth = 2;
      ctx.stroke();
      ctx.restore();

      ctx.fillStyle = pal.ink;
      ctx.font = "700 11px Segoe UI, sans-serif";
      ctx.textAlign = "center";
      ctx.fillText(String(f.nomeFornecedor || "").slice(0, 14), x, Math.max(padTop + 10, y - r - 5));
    });
    ctx.textAlign = "left";
  }

  function desenharGraficoRosca(canvasId, fatias, tituloCentro) {
    registerDraw(canvasId, () => desenharGraficoRosca(canvasId, fatias, tituloCentro));
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const pal = getThemePalette();
    const { ctx, width, height, isMobile } = setupHiDPI(canvas, 280);

    const validas = (fatias || []).filter((f) => Number(f.valor || 0) > 0);
    if (validas.length === 0) {
      desenharMensagemVazia(ctx, pal, "Sem dados para composição percentual.", width, height);
      return;
    }

    const total = validas.reduce((acc, f) => acc + Number(f.valor || 0), 0);
    const coresDefault = [pal.primary, pal.info, pal.warn, pal.amber, pal.purple, pal.danger];

    const cx = isMobile ? width * 0.5 : Math.min(width * 0.34, 150);
    const cy = isMobile ? height * 0.40 : height * 0.52;
    const outerR = Math.min(cx - 16, (isMobile ? height * 0.34 : height * 0.40), 96);
    const innerR = outerR * 0.56;

    let ang = -Math.PI / 2;
    validas.forEach((f, idx) => {
      const sliceAng = (Number(f.valor || 0) / total) * Math.PI * 2;
      const cor = f.cor || coresDefault[idx % coresDefault.length];
      ctx.fillStyle = cor;
      ctx.beginPath();
      ctx.moveTo(cx, cy);
      ctx.arc(cx, cy, outerR, ang, ang + sliceAng);
      ctx.closePath();
      ctx.fill();
      ang += sliceAng;
    });

    // Recorte interno da rosca
    ctx.fillStyle = pal.surface;
    ctx.beginPath();
    ctx.arc(cx, cy, innerR, 0, Math.PI * 2);
    ctx.fill();

    ctx.fillStyle = pal.ink;
    ctx.font = "700 12px Segoe UI, sans-serif";
    ctx.textAlign = "center";
    ctx.fillText(tituloCentro || "Total", cx, cy + 4);
    ctx.textAlign = "left";

    // Legenda
    const startLegX = isMobile ? 16 : cx + outerR + 24;
    let legY = isMobile ? cy + outerR + 20 : 28;
    const maxRows = isMobile ? 4 : 7;
    validas.slice(0, maxRows).forEach((f, idx) => {
      const cor = f.cor || coresDefault[idx % coresDefault.length];
      const pct = total > 0 ? ((Number(f.valor || 0) / total) * 100).toFixed(1) : "0.0";
      ctx.fillStyle = cor;
      ctx.fillRect(startLegX, legY - 9, 10, 10);
      ctx.fillStyle = pal.ink;
      ctx.font = "600 11px Segoe UI, sans-serif";
      const txt = `${String(f.label || "").slice(0, 18)} (${pct}%)`;
      ctx.fillText(txt, startLegX + 16, legY);
      legY += 20;
    });
  }

  function desenharGraficoFlutuacaoPrecos(canvasId, series) {
    registerDraw(canvasId, () => desenharGraficoFlutuacaoPrecos(canvasId, series));
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const pal = getThemePalette();
    const { ctx, width, height, isMobile } = setupHiDPI(canvas, 300);

    if (!series || series.length === 0) {
      desenharMensagemVazia(ctx, pal, "Sem histórico de compras para plotar flutuação de preços.", width, height);
      return;
    }

    const cores = [pal.primary, pal.warn, pal.info, pal.amber, pal.purple];
    let minVal = Infinity;
    let maxVal = 0;
    let pontosLegenda = [];
    series.forEach((s) => {
      const pts = s.pontos || [];
      if (pts.length > pontosLegenda.length) pontosLegenda = pts;
      pts.forEach((p) => {
        const c = Number(p.custo || 0);
        if (c > 0 && c < minVal) minVal = c;
        if (c > maxVal) maxVal = c;
      });
    });
    if (!isFinite(minVal)) minVal = 0;
    if (maxVal <= minVal) maxVal = minVal + 10;

    const maxCols = Math.max(1, Math.floor((width - 40) / 155));
    const legendRows = Math.ceil(series.length / maxCols);
    const padLeft = isMobile ? 52 : 64;
    const padRight = 18;
    const padTop = 24 + legendRows * 20;
    const padBot = 34;
    const plotW = Math.max(60, width - padLeft - padRight);
    const plotH = Math.max(60, height - padTop - padBot);

    ctx.lineWidth = 1;
    for (let i = 0; i <= 4; i++) {
      const y = padTop + (i / 4) * plotH;
      ctx.strokeStyle = pal.border;
      ctx.beginPath();
      ctx.moveTo(padLeft, y);
      ctx.lineTo(width - padRight, y);
      ctx.stroke();

      const valRef = maxVal - (i / 4) * (maxVal - minVal);
      ctx.fillStyle = pal.muted;
      ctx.font = "600 11px Segoe UI, sans-serif";
      ctx.textAlign = "right";
      ctx.fillText("R$" + valRef.toFixed(2).replace(".", ","), padLeft - 7, y + 4);
    }
    ctx.textAlign = "left";

    series.forEach((s, sIdx) => {
      const pts = s.pontos || [];
      const cor = cores[sIdx % cores.length];
      ctx.strokeStyle = cor;
      ctx.lineWidth = 2.5;
      ctx.beginPath();
      pts.forEach((p, idx) => {
        const x = padLeft + (pts.length === 1 ? plotW / 2 : (idx / (pts.length - 1)) * plotW);
        const y = padTop + plotH - ((Number(p.custo || 0) - minVal) / (maxVal - minVal)) * plotH;
        if (idx === 0) ctx.moveTo(x, y);
        else ctx.lineTo(x, y);
      });
      ctx.stroke();

      pts.forEach((p, idx) => {
        const x = padLeft + (pts.length === 1 ? plotW / 2 : (idx / (pts.length - 1)) * plotW);
        const y = padTop + plotH - ((Number(p.custo || 0) - minVal) / (maxVal - minVal)) * plotH;
        ctx.fillStyle = cor;
        ctx.beginPath();
        ctx.arc(x, y, 4, 0, Math.PI * 2);
        ctx.fill();
      });

      const col = sIdx % maxCols;
      const row = Math.floor(sIdx / maxCols);
      const lx = padLeft + col * 155;
      const ly = 16 + row * 20;
      ctx.fillStyle = cor;
      ctx.fillRect(lx, ly - 8, 10, 4);
      ctx.fillStyle = pal.ink;
      ctx.font = "700 11px Segoe UI, sans-serif";
      ctx.fillText(String(s.fornecedor || "Fornecedor").slice(0, 19), lx + 15, ly - 3);
    });

    if (pontosLegenda.length > 0) {
      const step = Math.max(1, Math.ceil(pontosLegenda.length / 5));
      ctx.fillStyle = pal.muted;
      ctx.font = "600 11px Segoe UI, sans-serif";
      ctx.textAlign = "center";
      for (let i = 0; i < pontosLegenda.length; i += step) {
        const x = padLeft + (pontosLegenda.length === 1 ? plotW / 2 : (i / (pontosLegenda.length - 1)) * plotW);
        ctx.fillText(String(pontosLegenda[i].data || "").slice(0, 5), x, height - 10);
      }
      ctx.textAlign = "left";
    }
  }

  function desenharGraficoClienteMensal(canvasId, serieMensal) {
    desenharGraficoBarrasComparativo(canvasId, serieMensal || [], {
      labelKey: "mes",
      valKey: "valor"
    });
  }

  window.SazonaliseiCharts = {
    desenharGraficoMovimento,
    desenharGraficoBarrasComparativo,
    desenharGraficoBarrasHorizontais,
    desenharGraficoBarrasAgrupadas,
    desenharGraficoDispersaoFornecedores,
    desenharGraficoRosca,
    desenharGraficoFlutuacaoPrecos,
    desenharGraficoClienteMensal,
    redesenharVisiveis: scheduleRedrawVisible
  };
})();
