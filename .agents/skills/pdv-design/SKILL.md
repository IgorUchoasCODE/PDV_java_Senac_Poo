---
name: pdv-design
description: >-
  Sistema de Design, Proporções de Dashboard, Tipografia Acessível, Estética Natureza/Clima Amazônico
  e Transparência Analítica para a interface Web/UI do Sazonalisei (PDV Java Senac).
  REGRA ESTRITA: ZERO EMOJIS em toda a interface (usar exclusivamente ícones vetoriais SVG limpos).
---

# Sistema de Design Oficial — `pdv-design` (Sazonalisei PDV)

Sempre ative e siga esta skill ao criar, revisar ou refatorar telas, modais, gráficos (`charts.js`), componentes HTML (`index.html`), estilos (`styles.css`) ou textos de retorno visual no projeto `PDV_java_Senac_Poo`.

---

## 1. Regra Inegociável: ZERO EMOJIS na Interface

- **Proibição Absoluta de Emojis**: Nunca utilize caracteres emoji Unicode em botões, títulos, badges, gráficos Canvas, tooltips, placeholders, toasts, avatares ou cards gerados pela UI.
- **Substituição por Ícones Vetoriais SVG (`icons.js`)**:
  - Todo elemento visual simbólico deve usar ícones SVG lineares/geométricos limpos (`stroke-width: 1.9`, `stroke-linecap: round`, `stroke-linejoin: round`) registrados em `src/main/resources/web/icons.js`.
  - Nos gráficos HTML5 `<canvas>`, use formas vetoriais nativas (`arc`, `bezierCurveTo`, `roundRect`, gradientes suaves e indicadores geométricos) — jamais desenhe emojis em `fillText`.
  - No avatar do Assistente IA, represente estados emocionais e climáticos (calor/suor, frio/calafrio, chuva, escuta, fala) exclusivamente com **traços vetoriais SVG animados** (gotas vetoriais na testa, rubor térmico em gradiente, ondas sonoras, expressão de sobrancelhas e boca).

---

## 2. Proporções de Tela & Layout de Dashboards

1. **Largura Fluida Widescreen (`1480px`)**:
   - O container principal (`.main-content`) utiliza `max-width: 1480px` com *padding* respirável (`20px 28px`), evitando compressão horizontal de tabelas e gráficos duplos.
2. **Grids Assimétricos e Responsivos**:
   - **KPIs Principais**: Grid fluido `repeat(auto-fit, minmax(230px, 1fr))` com números tabulares (`font-variant-numeric: tabular-nums`) e hierarquia clara em 3 níveis (Rótulo -> Valor Principal -> Comparativo/Subtexto).
   - **Gráficos Duplos (`.charts-two-col`)**: `grid-template-columns: repeat(2, minmax(0, 1fr))` acima de `1120px`, colapsando para `1fr` abaixo disso para nunca espremer eixos X/Y.
   - **Alturas de Canvas Generosas**:
     - Gráfico Principal Sazonal (Início) e Séries Temporais Principais: `330px–360px`.
     - Matrizes, Roscas e Comparativos: `300px–330px`, sempre reservando margens calculadas via `ctx.measureText(...)`.
3. **Zero Estouro Visual**:
   - O topo do eixo Y deve sempre adotar o **maior valor real do período multiplicado por fator de respiro (`1.15x`)**, impedindo que picos encostem ou cortem no topo do gráfico.
   - Eixos X com muitos pontos jamais empilham datas: o motor gráfico deve **adaptar automaticamente a granularidade** (`Diário` $\rightarrow$ `Semanal` $\rightarrow$ `Mensal` $\rightarrow$ `Bimestral/Trimestral/Semestral`) conforme o volume de dados.

---

## 3. Tipografia Editorial & Leitura Sem Cansaço

- **Escala Tipográfica Legível**:
  - Base global: `16px` (`19px` no modo Letra Grande `A+`).
  - Textos secundários e metadados: mínimo `0.86rem` (`~14px`), com contraste AA/AAA (`--muted` nítido sobre `--surface`).
  - Fontes no Canvas HiDPI: mínimo `12px` (`600`/`700`), sem cortes abruptos incompreensíveis como `2026-`.
- **Escaneabilidade (Fim do "Muro de Texto")**:
  - Nunca concatenar 5 ou mais métricas em uma única frase longa separada por `|` ou `•`.
  - Agrupar métricas secundárias em **Pílulas de Dados (`.metric-chip`)**, **Grades Resumidas (`.resumo-grid`)** ou **Barras de Progresso Comparativas**.

---

## 4. Estética Natureza & Clima Amazônico (Gráfico Bipartido)

- **Identidade Sazonal Limpa**:
  - **Metade Superior (Atmosfera / Temperatura)**: Gradiente vertical translúcido que transita suavemente conforme a temperatura real registrada: de azul-neblina/frio (`< 24°C`), passando por verde-ameno (`24–28°C`), até âmbar/vermelho-terracota quente (`>= 29°C`, intensificando conforme o calor sobe).
  - **Metade Inferior (Hidrologia / Nível dos Rios)**: Silhueta orgânica contínua em curva suave na base do gráfico refletindo o nível/vazão do rio. Na cheia, a lâmina d'água azul-profundo sobe; na seca/vazante, a lâmina recua para baixo assumindo tom mais baixo/seco em sintonia visual com a queda de índices logísticos.
- **Hover Card Explicativo Enxuto + IA**:
  - Passar o mouse sobre os pontos do gráfico exibe um card limpo classificando o dia (`Dia Bom`, `Dia Estável`, `Dia Fraco`), o resumo objetivo de 1 linha (Faturamento, Lucro, Clima e Rio) e ação direta para explicação concisa da IA.

---

## 5. Transparência Algorítmica Convincente ("Como chegamos a esta conclusão")

O comerciante nunca deve ver rótulos abstratos (`ALTA`, `MEDIA`, `BAIXA`, `Score 89.2`) sem entender o significado prático e a prova matemática:

1. **Rótulos Autoexplicativos**:
   - Clientes: `Fiéis / Alto Consumo`, `Regulares / Na Média`, `Ocasionais / Baixo Giro`.
   - Produtos: `Giro Alto (Acima da Média)`, `Giro Estável (Na Média)`, `Giro Lento (Abaixo da Média)`.
   - Participação de Fornecedores: quando 1 ou 2 líderes concentram $\ge 70\%$ do volume comprado, consolidar os demais em `Outros (N fornecedores)` para destacar quem realmente move o caixa, mantendo opção de expandir os minoritários.
2. **Bloco de Evidência & Prova Real**:
   - Sempre destacar nos gráficos temporais as **3 referências fundamentais**: **Média Estável do Período**, **Média/Teto de Alta (Pico)** e **Média/Piso de Baixa**.
   - Oferecer gaveta ou modal **"Ver como calculamos"** mostrando: base de notas analisadas, média de referência em R$, desvio/diferença percentual do item e impacto de lotes parados/vencidos na nota de qualidade do fornecedor, integrado a um botão de **Análise com IA** contextualizada.
