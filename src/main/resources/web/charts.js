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

  function desenharGraficoMovimento(canvasId, serie, climaRio, opcoes) {
    registerDraw(canvasId, () => desenharGraficoMovimento(canvasId, serie, climaRio, opcoes));
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const pal = getThemePalette();
    const { ctx, width, height, isMobile } = setupHiDPI(canvas, 350);

    if (!serie || serie.length === 0) {
      canvas._movPoints = [];
      desenharMensagemVazia(ctx, pal, "Sem vendas registradas para os filtros selecionados.", width, height);
      return;
    }

    let rawMax = 50;
    for (const p of serie) {
      const fat = Number(p.faturamento || 0);
      const luc = Number(p.lucro || 0);
      const per = Number(p.perdas || 0);
      if (fat > rawMax) rawMax = fat;
      if (luc > rawMax) rawMax = luc;
      if (per > rawMax) rawMax = per;
    }
    // Escala com respiro generoso (1.22x) arredondada para evitar qualquer estouro no topo
    const alvoMax = rawMax * 1.22;
    const mag = Math.pow(10, Math.floor(Math.log10(Math.max(10, alvoMax))));
    const stepNice = mag >= 100 ? mag / 2 : mag;
    const maxVal = Math.ceil(alvoMax / stepNice) * stepNice;

    ctx.font = "600 12px Segoe UI, sans-serif";
    const maxLblW = Math.max(
      ctx.measureText(formatCompactBRL(maxVal)).width,
      ctx.measureText(formatCompactBRL(maxVal * 0.5)).width
    );
    const padLeft = Math.max(isMobile ? 58 : 74, Math.ceil(maxLblW) + 18);
    const padRight = 22;
    const padTop = 32;
    const padBottom = 58;
    const plotW = Math.max(60, width - padLeft - padRight);
    const plotH = Math.max(60, height - padTop - padBottom);

    // Atmosfera termica esfumacada e disfarcada (media movel + blur suave)
    const nPts = serie.length;
    ctx.save();
    ctx.beginPath();
    ctx.rect(padLeft, padTop, plotW, plotH);
    ctx.clip();

    const gradHoriz = ctx.createLinearGradient(padLeft, 0, padLeft + plotW, 0);
    for (let i = 0; i < nPts; i++) {
      // Suaviza temperatura/chuva com vizinhos para transicao ainda mais disfarcada
      let sTemp = 0, sChuva = 0, cnt = 0;
      for (let k = Math.max(0, i - 2); k <= Math.min(nPts - 1, i + 2); k++) {
        sTemp += Number(serie[k].tempMedia ?? climaRio?.tempMedia ?? 28);
        sChuva += Number(serie[k].chuvaMm ?? 0);
        cnt++;
      }
      const temp = sTemp / cnt;
      const chuva = sChuva / cnt;
      const stop = nPts === 1 ? 0 : i / (nPts - 1);
      let corDia;
      if (chuva >= 5) {
        corDia = pal.dark ? "rgba(88, 132, 224, 0.34)" : "rgba(96, 145, 236, 0.32)";
      } else if (temp >= 31) {
        corDia = pal.dark ? "rgba(239, 92, 76, 0.44)" : "rgba(244, 96, 82, 0.42)";
      } else if (temp >= 29) {
        corDia = pal.dark ? "rgba(245, 138, 86, 0.38)" : "rgba(249, 146, 98, 0.36)";
      } else if (temp < 24) {
        corDia = pal.dark ? "rgba(76, 154, 246, 0.34)" : "rgba(96, 165, 250, 0.30)";
      } else {
        corDia = pal.dark ? "rgba(245, 174, 112, 0.28)" : "rgba(251, 186, 128, 0.28)";
      }
      gradHoriz.addColorStop(stop, corDia);
    }

    ctx.save();
    ctx.filter = "blur(18px)";
    ctx.fillStyle = gradHoriz;
    ctx.fillRect(padLeft - 24, padTop - 24, plotW + 48, plotH * 0.85);
    ctx.restore();

    const surfaceRgb = pal.dark ? "19, 28, 24" : "255, 255, 255";
    const gradFade = ctx.createLinearGradient(0, padTop, 0, padTop + plotH);
    gradFade.addColorStop(0, `rgba(${surfaceRgb}, 0.04)`);
    gradFade.addColorStop(0.50, `rgba(${surfaceRgb}, 0.48)`);
    gradFade.addColorStop(1, `rgba(${surfaceRgb}, 0.94)`);
    ctx.fillStyle = gradFade;
    ctx.fillRect(padLeft, padTop, plotW, plotH);

    // Silhueta fluida e esfumacada do nivel dos rios (vazaoRio) na base do grafico
    const baseRioY = padTop + plotH;
    const maxRioH = plotH * 0.44;
    const rioPts = serie.map((p, idx) => {
      const x = padLeft + (nPts === 1 ? plotW / 2 : (idx / (nPts - 1)) * plotW);
      const vazao = Math.max(0.4, Math.min(10, Number(p.vazaoRio ?? climaRio?.vazaoRio ?? 4.8)));
      const y = baseRioY - Math.max(8, (vazao / 10) * maxRioH);
      return { x, y };
    });

    const rioMedio = serie.reduce((s, p) => s + Number(p.vazaoRio ?? 4.8), 0) / nPts;
    const gradRio = ctx.createLinearGradient(0, baseRioY - maxRioH, 0, baseRioY);
    if (rioMedio <= 2.5) {
      gradRio.addColorStop(0, pal.dark ? "rgba(217, 155, 67, 0.36)" : "rgba(194, 120, 44, 0.30)");
      gradRio.addColorStop(1, pal.dark ? "rgba(217, 155, 67, 0.08)" : "rgba(194, 120, 44, 0.06)");
    } else {
      gradRio.addColorStop(0, pal.dark ? "rgba(56, 158, 224, 0.46)" : "rgba(49, 130, 206, 0.40)");
      gradRio.addColorStop(1, pal.dark ? "rgba(56, 158, 224, 0.12)" : "rgba(99, 179, 237, 0.10)");
    }

    ctx.save();
    ctx.filter = "blur(3px)";
    ctx.beginPath();
    ctx.moveTo(padLeft - 8, baseRioY + 8);
    rioPts.forEach((pt, idx) => {
      if (idx === 0) ctx.lineTo(pt.x, pt.y);
      else {
        const prev = rioPts[idx - 1];
        const midX = (prev.x + pt.x) / 2;
        ctx.bezierCurveTo(midX, prev.y, midX, pt.y, pt.x, pt.y);
      }
    });
    ctx.lineTo(padLeft + plotW + 8, baseRioY + 8);
    ctx.closePath();
    ctx.fillStyle = gradRio;
    ctx.fill();
    ctx.restore();
    ctx.restore();

    ctx.lineWidth = 1;
    for (let i = 0; i <= 4; i++) {
      const y = padTop + (i / 4) * plotH;
      ctx.strokeStyle = pal.dark ? "rgba(255,255,255,0.09)" : "rgba(15, 23, 42, 0.08)";
      ctx.beginPath();
      ctx.moveTo(padLeft, y);
      ctx.lineTo(width - padRight, y);
      ctx.stroke();

      const val = maxVal - (i / 4) * maxVal;
      ctx.fillStyle = pal.muted;
      ctx.font = "600 12px Segoe UI, sans-serif";
      ctx.textAlign = "right";
      ctx.fillText(formatCompactBRL(val), padLeft - 8, y + 4);
    }
    ctx.textAlign = "left";

    // Linha guia de media estavel
    const mediaEstavel = Number(serie[0]?.mediaEstavelRef || 0);
    if (mediaEstavel > 0 && mediaEstavel < maxVal) {
      const yMed = padTop + plotH - (mediaEstavel / maxVal) * plotH;
      ctx.save();
      ctx.setLineDash([4, 4]);
      ctx.strokeStyle = pal.dark ? "rgba(255,255,255,0.32)" : "rgba(71, 85, 105, 0.45)";
      ctx.lineWidth = 1.2;
      ctx.beginPath();
      ctx.moveTo(padLeft, yMed);
      ctx.lineTo(width - padRight, yMed);
      ctx.stroke();
      ctx.restore();
    }

    function plotSmoothLine(key, color, dashed, lineWidth) {
      const temCampo = serie.some((p) => p[key] !== undefined && p[key] !== null);
      if (!temCampo) return;
      const pts = serie.map((p, idx) => {
        const rawY = padTop + plotH - (Math.max(0, Number(p[key] || 0)) / maxVal) * plotH;
        return {
          x: padLeft + (nPts === 1 ? plotW / 2 : (idx / (nPts - 1)) * plotW),
          y: Math.max(padTop + 5, Math.min(padTop + plotH - 2, rawY))
        };
      });
      ctx.save();
      ctx.strokeStyle = color;
      ctx.lineWidth = lineWidth || 2.8;
      ctx.lineCap = "round";
      ctx.lineJoin = "round";
      if (dashed) ctx.setLineDash([5, 4]);
      ctx.beginPath();
      pts.forEach((pt, idx) => {
        if (idx === 0) ctx.moveTo(pt.x, pt.y);
        else {
          const prev = pts[idx - 1];
          const midX = (prev.x + pt.x) / 2;
          ctx.bezierCurveTo(midX, prev.y, midX, pt.y, pt.x, pt.y);
        }
      });
      ctx.stroke();
      ctx.setLineDash([]);

      const stepPts = Math.max(1, Math.ceil(nPts / 32));
      pts.forEach((pt, idx) => {
        if (idx % stepPts !== 0 && idx !== nPts - 1 && nPts > 32) return;
        ctx.fillStyle = pal.dark ? "#131c18" : "#ffffff";
        ctx.beginPath();
        ctx.arc(pt.x, pt.y, 4.4, 0, Math.PI * 2);
        ctx.fill();
        ctx.fillStyle = color;
        ctx.beginPath();
        ctx.arc(pt.x, pt.y, 3.0, 0, Math.PI * 2);
        ctx.fill();
      });
      ctx.restore();
    }

    const corFat = pal.dark ? "#34d399" : "#16a34a";
    const corLucro = pal.dark ? "#93c5fd" : "#0f172a";
    const corPerda = pal.dark ? "#f87171" : "#dc2626";

    plotSmoothLine("perdas", corPerda, false, 2.0);
    plotSmoothLine("lucro", corLucro, true, 2.4);
    plotSmoothLine("faturamento", corFat, false, 2.8);

    canvas._movPoints = serie.map((p, idx) => ({
      x: padLeft + (nPts === 1 ? plotW / 2 : (idx / (nPts - 1)) * plotW),
      y: padTop + plotH - (Math.max(0, Number(p.faturamento || 0)) / maxVal) * plotH,
      data: p
    }));

    if (!canvas._hoverBound && opcoes && opcoes.hoverCardId) {
      canvas._hoverBound = true;
      canvas.addEventListener("mousemove", (ev) => {
        const pts = canvas._movPoints || [];
        const card = document.getElementById(opcoes.hoverCardId);
        if (!card || pts.length === 0) return;
        const rect = canvas.getBoundingClientRect();
        const mx = ev.clientX - rect.left;
        let closest = null;
        let minDist = Infinity;
        for (const pt of pts) {
          const d = Math.abs(pt.x - mx);
          if (d < minDist) { minDist = d; closest = pt; }
        }
        if (!closest || minDist > 26) {
          return;
        }
        const d = closest.data;
        const st = d.classificacaoDia || "ESTAVEL";
        const stLabel = st === "BOM" ? "Dia Bom" : (st === "RUIM" ? "Dia Fraco" : "Dia Estável");
        card.innerHTML = `
          <div class="chart-hover-head">
            <strong>${d.data || ""}</strong>
            <span class="badge-dia ${st}">${stLabel}</span>
          </div>
          <div style="font-size:0.84rem;color:var(--ink);margin-bottom:4px;">${d.resumoDia || ""}</div>
          <div class="metric-chips">
            <span class="metric-chip">Fat: <strong>${formatCompactBRL(d.faturamento || 0)}</strong></span>
            <span class="metric-chip">Lucro: <strong>${formatCompactBRL(d.lucro || 0)}</strong></span>
            <span class="metric-chip">${Number(d.tempMedia || 28).toFixed(1)}°C</span>
            <span class="metric-chip">Rio: ${d.statusRio || "NORMAL"}</span>
          </div>
          <button type="button" class="btn-soft btn-sm full-width" style="margin-top:8px;" id="btnHoverExplicarDiaIA">Por que foi assim? (IA)</button>
          <div id="hoverDiaIaResp" class="chart-hover-ia-resp hidden"></div>
        `;
        const leftPos = Math.min(Math.max(8, closest.x - 140), Math.max(8, rect.width - 292));
        card.style.left = leftPos + "px";
        card.style.top = "10px";
        card.classList.remove("hidden");
        const btnIa = document.getElementById("btnHoverExplicarDiaIA");
        if (btnIa && typeof opcoes.onExplicarDia === "function") {
          btnIa.onclick = () => opcoes.onExplicarDia(d, document.getElementById("hoverDiaIaResp"));
        }
      });
      const wrap = canvas.parentElement;
      if (wrap) {
        wrap.addEventListener("mouseleave", () => {
          const card = document.getElementById(opcoes.hoverCardId);
          if (card) card.classList.add("hidden");
        });
      }
    }

    const maxTicks = isMobile ? 5 : 14;
    const stepX = Math.max(1, Math.ceil(nPts / maxTicks));
    const yTick = padTop + plotH + 18;
    ctx.fillStyle = pal.muted;
    ctx.font = "600 11.5px Segoe UI, sans-serif";
    ctx.textAlign = "center";
    for (let idx = 0; idx < nPts; idx += stepX) {
      const p = serie[idx];
      const x = padLeft + (nPts === 1 ? plotW / 2 : (idx / (nPts - 1)) * plotW);
      const raw = String(p.dia || p.data || "");
      const lbl = raw.length >= 5 ? raw.slice(0, 5) : raw;
      ctx.fillText(lbl, x, yTick);
    }
    if (nPts > 1 && (nPts - 1) % stepX !== 0) {
      const pUlt = serie[nPts - 1];
      const lblUlt = String(pUlt.dia || pUlt.data || "").slice(0, 5);
      ctx.fillText(lblUlt, padLeft + plotW, yTick);
    }

    // Legenda centralizada na base (igual ao modelo de referencia)
    const corRioLeg = rioMedio <= 2.5
      ? (pal.dark ? "#eab358" : "#b46c24")
      : (pal.dark ? "#60b9f6" : "#3b82f6");
    const itensLeg = [
      { label: "Perdas de Estoque (R$)", cor: corPerda, tipo: "ring" },
      { label: "Lucro Líquido (R$)", cor: corLucro, tipo: "fill" },
      { label: "Faturamento de Vendas (R$)", cor: corFat, tipo: "ring" },
      { label: "Nível do Rio (m) - Fundo", cor: corRioLeg, tipo: "fill" }
    ];
    ctx.font = "600 11.5px Segoe UI, sans-serif";
    ctx.textAlign = "left";
    const gapLeg = isMobile ? 10 : 18;
    const larguras = itensLeg.map((it) => 16 + ctx.measureText(it.label).width);
    const totalLegW = larguras.reduce((a, b) => a + b, 0) + gapLeg * (itensLeg.length - 1);
    let lx = Math.max(padLeft, (width - totalLegW) / 2);
    const ly = height - 11;
    itensLeg.forEach((it, idx) => {
      if (lx + larguras[idx] > width - 8) return;
      ctx.beginPath();
      ctx.arc(lx + 5, ly - 4, 5, 0, Math.PI * 2);
      if (it.tipo === "ring") {
        ctx.strokeStyle = it.cor;
        ctx.lineWidth = 2.2;
        ctx.stroke();
      } else {
        ctx.fillStyle = it.cor;
        ctx.fill();
      }
      ctx.fillStyle = pal.muted;
      ctx.fillText(it.label, lx + 14, ly);
      lx += larguras[idx] + gapLeg;
    });

    ctx.fillStyle = pal.muted;
    ctx.font = "600 11px Segoe UI, sans-serif";
    ctx.textAlign = "right";
    ctx.fillText("Céu = Temperatura  |  Base = Nível do Rio", width - padRight, 16);
    ctx.textAlign = "left";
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

    let rawMax = 1;
    itens.forEach((it) => {
      const v = Number(it[valKey] || 0);
      if (v > rawMax) rawMax = v;
    });
    if (opcoes && Array.isArray(opcoes.linhasGuia)) {
      opcoes.linhasGuia.forEach((g) => {
        if (Number(g.valor || 0) > rawMax) rawMax = Number(g.valor);
      });
    }
    const maxVal = rawMax * 1.15;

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

      const showX = itens.length <= 10 || idx % Math.ceil(itens.length / 8) === 0 || idx === itens.length - 1;
      if (showX) {
        ctx.fillStyle = pal.muted;
        ctx.font = "600 11px Segoe UI, sans-serif";
        ctx.textAlign = "center";
        const lbl = String(it[labelKey] || "").slice(0, isMobile ? 9 : 14);
        ctx.fillText(lbl, x + barW / 2, height - 14);
      }
    });
    if (opcoes && Array.isArray(opcoes.linhasGuia)) {
      opcoes.linhasGuia.forEach((g) => {
        const gv = Number(g.valor || 0);
        if (gv <= 0 || gv > maxVal) return;
        const gy = padTop + plotH - (gv / maxVal) * plotH;
        ctx.save();
        ctx.setLineDash([5, 4]);
        ctx.strokeStyle = g.cor || pal.muted;
        ctx.lineWidth = 1.6;
        ctx.beginPath();
        ctx.moveTo(padLeft, gy);
        ctx.lineTo(width - padRight, gy);
        ctx.stroke();
        ctx.fillStyle = g.cor || pal.muted;
        ctx.font = "700 11px Segoe UI, sans-serif";
        ctx.textAlign = "right";
        ctx.fillText(`${g.label || ""}: ${formatCompactBRL(gv)}`, width - padRight - 4, Math.max(padTop + 10, gy - 4));
        ctx.restore();
      });
    }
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
    const { ctx, width, height } = setupHiDPI(canvas, 300);

    const lista = (fornecedores || []).filter((f) => Number(f.totalNotasCompra || 0) > 0).slice(0, 8);
    if (lista.length === 0) {
      desenharMensagemVazia(ctx, pal, "Sem compras para posicionar fornecedores na matriz.", width, height);
      return;
    }

    const padLeft = 54;
    const padRight = 24;
    const padTop = 34;
    const padBot = 40;
    const plotW = Math.max(60, width - padLeft - padRight);
    const plotH = Math.max(60, height - padTop - padBot);

    let maxMargem = 30;
    let maxInv = 100;
    let minQual = 100;
    lista.forEach((f) => {
      const m = Number(f.margemLucroPct || 0);
      const inv = Number(f.totalInvestido || 0);
      const q = Number(f.scoreQualidade || 0);
      if (m > maxMargem) maxMargem = m * 1.18;
      if (inv > maxInv) maxInv = inv;
      if (q < minQual) minQual = q;
    });
    const xMin = Math.max(0, Math.floor((minQual - 12) / 5) * 5);
    const xMax = 100;
    const xSpan = Math.max(10, xMax - xMin);

    ctx.strokeStyle = pal.border;
    ctx.lineWidth = 1;
    for (let i = 0; i <= 4; i++) {
      const y = padTop + (i / 4) * plotH;
      ctx.beginPath();
      ctx.moveTo(padLeft, y);
      ctx.lineTo(width - padRight, y);
      ctx.stroke();
      ctx.fillStyle = pal.muted;
      ctx.font = "600 12px Segoe UI, sans-serif";
      ctx.textAlign = "right";
      ctx.fillText(((1 - i / 4) * maxMargem).toFixed(0) + "%", padLeft - 6, y + 4);
    }

    const xMid = padLeft + plotW * 0.5;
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
    ctx.font = "600 12px Segoe UI, sans-serif";
    ctx.textAlign = "center";
    ctx.fillText(`Qualidade (${xMin}–100, inclui giro/lotes parados) — Bolha = Investido`, padLeft + plotW / 2, height - 10);
    ctx.textAlign = "left";
    ctx.fillText("Margem FIFO %", padLeft, 18);

    const cores = [pal.success, pal.info, pal.warn, pal.amber, pal.purple];
    const placed = [];
    lista.forEach((f, idx) => {
      const qual = Math.max(xMin, Math.min(100, Number(f.scoreQualidade || 0)));
      const marg = Math.max(0, Math.min(maxMargem, Number(f.margemLucroPct || 0)));
      const inv = Math.max(1, Number(f.totalInvestido || 0));
      const x = padLeft + ((qual - xMin) / xSpan) * plotW;
      const y = padTop + plotH - (marg / maxMargem) * plotH;
      const r = 10 + Math.sqrt(inv / maxInv) * 15;
      const cor = cores[idx % cores.length];

      ctx.save();
      ctx.globalAlpha = 0.80;
      ctx.fillStyle = cor;
      ctx.beginPath();
      ctx.arc(x, y, r, 0, Math.PI * 2);
      ctx.fill();
      ctx.globalAlpha = 1;
      ctx.strokeStyle = pal.surface;
      ctx.lineWidth = 2;
      ctx.stroke();
      ctx.restore();

      ctx.fillStyle = "#fff";
      ctx.font = "700 11px Segoe UI, sans-serif";
      ctx.textAlign = "center";
      ctx.fillText(`#${idx + 1}`, x, y + 4);

      let lblY = Math.max(padTop + 12, y - r - 6);
      for (const prev of placed) {
        if (Math.abs(prev.x - x) < 90 && Math.abs(prev.y - lblY) < 16) {
          lblY = y + r + 14;
        }
      }
      placed.push({ x, y: lblY });
      ctx.fillStyle = pal.ink;
      ctx.font = "700 12px Segoe UI, sans-serif";
      ctx.fillText(`#${idx + 1} ${String(f.nomeFornecedor || "").slice(0, 16)}`, Math.min(width - 65, Math.max(padLeft + 55, x)), lblY);
    });
    ctx.textAlign = "left";
  }

  function desenharGraficoRosca(canvasId, fatias, tituloCentro) {
    registerDraw(canvasId, () => desenharGraficoRosca(canvasId, fatias, tituloCentro));
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const pal = getThemePalette();
    const { ctx, width, height, isMobile } = setupHiDPI(canvas, 300);

    let validas = (fatias || []).filter((f) => Number(f.valor || 0) > 0);
    if (validas.length === 0) {
      desenharMensagemVazia(ctx, pal, "Sem dados para composição percentual.", width, height);
      return;
    }

    const total = validas.reduce((acc, f) => acc + Number(f.valor || 0), 0);
    if (validas.length > 3 && total > 0) {
      const ordenadas = [...validas].sort((a, b) => Number(b.valor || 0) - Number(a.valor || 0));
      const top1 = Number(ordenadas[0].valor || 0) / total;
      const top2 = (Number(ordenadas[0].valor || 0) + Number(ordenadas[1].valor || 0)) / total;
      if (top1 >= 0.70 || top2 >= 0.70) {
        const keep = top1 >= 0.70 ? 1 : 2;
        const principais = ordenadas.slice(0, keep);
        const menores = ordenadas.slice(keep);
        const somaOutros = menores.reduce((s, f) => s + Number(f.valor || 0), 0);
        if (somaOutros > 0) {
          principais.push({ label: `Outros (${menores.length} forn.)`, valor: somaOutros, cor: pal.muted });
        }
        validas = principais;
      }
    }

    const coresDefault = [pal.primary, pal.info, pal.warn, pal.amber, pal.purple, pal.danger];

    const cx = isMobile ? width * 0.5 : Math.min(width * 0.30, 145);
    const cy = isMobile ? height * 0.38 : height * 0.52;
    const outerR = Math.min(cx - 14, (isMobile ? height * 0.32 : height * 0.40), 96);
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

    ctx.fillStyle = pal.surface;
    ctx.beginPath();
    ctx.arc(cx, cy, innerR, 0, Math.PI * 2);
    ctx.fill();

    ctx.fillStyle = pal.ink;
    ctx.font = "700 12px Segoe UI, sans-serif";
    ctx.textAlign = "center";
    ctx.fillText(tituloCentro || "Total", cx, cy + 4);
    ctx.textAlign = "left";

    const startLegX = isMobile ? 16 : cx + outerR + 24;
    let legY = isMobile ? cy + outerR + 22 : 34;
    const maxRows = isMobile ? 4 : 7;
    validas.slice(0, maxRows).forEach((f, idx) => {
      const cor = f.cor || coresDefault[idx % coresDefault.length];
      const pct = total > 0 ? ((Number(f.valor || 0) / total) * 100).toFixed(1) : "0.0";
      ctx.fillStyle = cor;
      ctx.fillRect(startLegX, legY - 9, 10, 10);
      ctx.fillStyle = pal.ink;
      ctx.font = "600 12px Segoe UI, sans-serif";
      const txt = `${String(f.label || "").slice(0, 26)} (${pct}%)`;
      ctx.fillText(txt, startLegX + 16, legY);
      legY += 22;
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
      ctx.font = "600 12px Segoe UI, sans-serif";
      ctx.textAlign = "center";
      for (let i = 0; i < pontosLegenda.length; i += step) {
        const x = padLeft + (pontosLegenda.length === 1 ? plotW / 2 : (i / (pontosLegenda.length - 1)) * plotW);
        const rawDt = String(pontosLegenda[i].data || "");
        const fmtDt = /^\d{4}-\d{2}-\d{2}/.test(rawDt) ? `${rawDt.slice(8, 10)}/${rawDt.slice(5, 7)}/${rawDt.slice(2, 4)}` : rawDt.slice(0, 8);
        ctx.fillText(fmtDt, x, height - 10);
      }
      ctx.textAlign = "left";
    }
  }

  function desenharGraficoClienteMensal(canvasId, serieMensal, opcoes) {
    const formatada = (serieMensal || []).map((pt) => {
      const raw = String(pt.mes || "");
      let lbl = raw;
      if (/^\d{4}-\d{2}$/.test(raw)) {
        const meses = ["Jan", "Fev", "Mar", "Abr", "Mai", "Jun", "Jul", "Ago", "Set", "Out", "Nov", "Dez"];
        const mIdx = parseInt(raw.slice(5, 7), 10) - 1;
        lbl = (meses[mIdx] || raw.slice(5, 7)) + "/" + raw.slice(2, 4);
      }
      return { ...pt, mesLabel: lbl };
    });
    desenharGraficoBarrasComparativo(canvasId, formatada, {
      labelKey: "mesLabel",
      valKey: "valor",
      ...(opcoes || {})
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
