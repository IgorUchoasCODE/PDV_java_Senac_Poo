package br.com.senac.service;

import br.com.senac.controller.RoteadorController;
import br.com.senac.integracao.calendario.CalendarioService;
import br.com.senac.integracao.calendario.DiaNaoUtil;
import br.com.senac.integracao.clima.ClimaDiario;
import br.com.senac.integracao.clima.ClimaService;
import br.com.senac.integracao.eventos.EventoSympla;
import br.com.senac.integracao.eventos.MinisterioCulturaService;
import br.com.senac.integracao.eventos.ProjetoCulturalMinC;
import br.com.senac.integracao.eventos.SymplaService;
import br.com.senac.integracao.geolocalizacao.Coordenada;
import br.com.senac.integracao.geolocalizacao.GeolocalizacaoService;
import br.com.senac.integracao.rios.NivelRioDiario;
import br.com.senac.integracao.rios.NivelRioService;
import br.com.senac.repository.dao.analise.MapeamentoAnaliseDAO;
import br.com.senac.repository.modal.analise.MapeamentoConsumoCliente;
import br.com.senac.repository.modal.analise.MapeamentoEventoSazonal;
import br.com.senac.repository.modal.nota.*;
import br.com.senac.repository.modal.pessoa.Pessoa;
import br.com.senac.repository.modal.pessoa.PessoaFisica;
import br.com.senac.repository.modal.pessoa.PessoaJuridica;
import br.com.senac.repository.modal.produto.Produto;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Motor avançado de análise de dados do Sazonalisei PDV (compatível com H2 Embarcado e MySQL 8.0).
 * Consolida padrões de consumo (geral e isolado por cliente em Baixa/Média/Alta),
 * padrões de fornecimento e flutuação de preços/qualidade (melhor custo-benefício),
 * fatores externos (clima, rios, calendário útil/5º dia útil, eventos) e mapeamento estratégico de eventos.
 */
public class AnaliseAvancadaDadosService {

    private static final DateTimeFormatter FMT_BR = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final String[] DIAS_SEMANA_PT = {"Seg", "Ter", "Qua", "Qui", "Sex", "Sáb", "Dom"};

    private final RoteadorController roteador;
    private final MapeamentoAnaliseDAO mapeamentoDAO;
    private final ClimaService climaService;
    private final NivelRioService nivelRioService;
    private final CalendarioService calendarioService;
    private final SymplaService symplaService;
    private final MinisterioCulturaService minCulturaService;
    private final GeolocalizacaoService geoService;

    public AnaliseAvancadaDadosService(RoteadorController roteador) {
        this(
                roteador,
                new MapeamentoAnaliseDAO(),
                new ClimaService(),
                new NivelRioService(),
                new CalendarioService(),
                new SymplaService(),
                new MinisterioCulturaService(),
                new GeolocalizacaoService()
        );
    }

    public AnaliseAvancadaDadosService(
            RoteadorController roteador,
            MapeamentoAnaliseDAO mapeamentoDAO,
            ClimaService climaService,
            NivelRioService nivelRioService,
            CalendarioService calendarioService,
            SymplaService symplaService,
            MinisterioCulturaService minCulturaService,
            GeolocalizacaoService geoService) {
        this.roteador = roteador;
        this.mapeamentoDAO = mapeamentoDAO;
        this.climaService = climaService;
        this.nivelRioService = nivelRioService;
        this.calendarioService = calendarioService;
        this.symplaService = symplaService;
        this.minCulturaService = minCulturaService;
        this.geoService = geoService;
    }

    // ==================== 1. PADRÕES DE CONSUMO (GERAL & CLIENTES ISOLADOS) ====================

    public Map<String, Object> analisarPadroesConsumo(Long idClienteFiltro, LocalDate inicio, LocalDate fim) {
        return analisarPadroesConsumo(idClienteFiltro, inicio, fim, "TODOS", "TODOS");
    }

    public Map<String, Object> analisarPadroesConsumo(
            Long idClienteFiltro,
            LocalDate inicio,
            LocalDate fim,
            String filtroClima,
            String filtroRio) {
        List<Nota> todasNotas = safeList(roteador.notas().listarTodasNotas());
        List<Pessoa> todasPessoas = safeList(roteador.pessoas().listarTodasPessoas());
        List<Produto> todosProdutos = safeList(roteador.produtos().listarTodosProdutos());
        Map<Long, MapeamentoConsumoCliente> mapeamentos = new HashMap<>();
        for (MapeamentoConsumoCliente m : safeList(mapeamentoDAO.listarMapeamentosClientes())) {
            if (m.getIdPessoa() != null) mapeamentos.put(m.getIdPessoa(), m);
        }

        Coordenada coord = obterCoordenadaPadrao();
        Map<LocalDate, Boolean> cacheDiaUtil = new ConcurrentHashMap<>();
        Map<YearMonth, LocalDate> cacheQuintoUtil = new ConcurrentHashMap<>();

        LocalDate primeiraData = null;
        LocalDate ultimaData = null;
        List<NotaVenda> vendas = new ArrayList<>();
        for (Nota n : todasNotas) {
            if (n instanceof NotaVenda nv) {
                LocalDate dt = nv.getDataGerada() != null ? nv.getDataGerada().toLocalDate() : LocalDate.now();
                if (primeiraData == null || dt.isBefore(primeiraData)) primeiraData = dt;
                if (ultimaData == null || dt.isAfter(ultimaData)) ultimaData = dt;
                if (inicio != null && dt.isBefore(inicio)) continue;
                if (fim != null && dt.isAfter(fim)) continue;
                if (!notaAtendeClimaRio(nv, filtroClima, filtroRio)) continue;
                vendas.add(nv);
            }
        }

        double faturamentoTotal = 0.0;
        double totalItensVendidos = 0.0;
        Map<LocalDate, Double> fatPorDia = new TreeMap<>();
        double[] fatDiaSemana = new double[7];
        int[] qtdVendasDiaSemana = new int[7];

        // Acumuladores por produto
        Map<Long, ProdConsumoAcc> accProdutos = new LinkedHashMap<>();
        for (Produto p : todosProdutos) {
            accProdutos.put(p.getId(), new ProdConsumoAcc(p.getId(), p.getNome(), p.getUm() != null ? p.getUm().getSigla() : "UN"));
        }

        // Acumuladores por cliente
        Map<Long, ClienteConsumoAcc> accClientes = new LinkedHashMap<>();
        for (Pessoa p : todasPessoas) {
            if (p.isCliente()) {
                accClientes.put(p.getId(), new ClienteConsumoAcc(p));
            }
        }

        for (NotaVenda nv : vendas) {
            double val = nz(nv.getValorTotal());
            faturamentoTotal += val;
            LocalDate dt = nv.getDataGerada() != null ? nv.getDataGerada().toLocalDate() : LocalDate.now();
            fatPorDia.merge(dt, val, Double::sum);
            int idxDow = dt.getDayOfWeek().getValue() - 1;
            fatDiaSemana[idxDow] += val;
            qtdVendasDiaSemana[idxDow]++;

            Pessoa cli = nv.getPessoa();
            ClienteConsumoAcc cAcc = null;
            if (cli != null && cli.getId() != null) {
                cAcc = accClientes.computeIfAbsent(cli.getId(), id -> new ClienteConsumoAcc(cli));
                cAcc.registrarVenda(nv, dt, val, isDiaUtilMemo(dt, coord, cacheDiaUtil), isQuintoDiaUtilMemo(dt, coord, cacheQuintoUtil));
            }

            if (nv.getItens() != null) {
                for (Item<?> it : nv.getItens()) {
                    double q = nz(it.getQuantidade());
                    double sub = nz(it.getSubtotal());
                    totalItensVendidos += q;
                    if (it.getProduto() != null && it.getProduto().getId() != null) {
                        ProdConsumoAcc pAcc = accProdutos.computeIfAbsent(
                                it.getProduto().getId(),
                                id -> new ProdConsumoAcc(id, it.getProduto().getNome(),
                                        it.getProduto().getUm() != null ? it.getProduto().getUm().getSigla() : "UN"));
                        pAcc.registrarItem(q, sub, nv.getVinculoFatorExterno());
                        if (cAcc != null) {
                            cAcc.registrarProduto(it.getProduto().getId(), it.getProduto().getNome(), q, sub);
                        }
                    }
                }
            }
        }

        int totalVendas = vendas.size();
        double ticketMedioGeral = totalVendas > 0 ? faturamentoTotal / totalVendas : 0.0;
        int diasComVenda = fatPorDia.size();
        double mediaDiaria = diasComVenda > 0 ? faturamentoTotal / diasComVenda : 0.0;
        double desvioDiario = calcularDesvioPadrao(fatPorDia.values(), mediaDiaria);

        // Média por dia da semana
        List<Double> mediasDow = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            mediasDow.add(fatDiaSemana[i]);
        }
        double mediaDowGeral = mediaPositivos(mediasDow);

        List<Map<String, Object>> porDiaSemana = new ArrayList<>();
        String melhorDiaSemana = "-";
        double maiorFatDow = -1;
        for (int i = 0; i < 7; i++) {
            if (fatDiaSemana[i] > maiorFatDow && qtdVendasDiaSemana[i] > 0) {
                maiorFatDow = fatDiaSemana[i];
                melhorDiaSemana = DIAS_SEMANA_PT[i];
            }
            String padrao = classificarFaixa(fatDiaSemana[i], mediaDowGeral);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dia", DIAS_SEMANA_PT[i]);
            m.put("vendas", qtdVendasDiaSemana[i]);
            m.put("faturamento", round2(fatDiaSemana[i]));
            m.put("ticketMedio", qtdVendasDiaSemana[i] > 0 ? round2(fatDiaSemana[i] / qtdVendasDiaSemana[i]) : 0.0);
            m.put("padrao", padrao);
            porDiaSemana.add(m);
        }

        // Classificação dos clientes em BAIXA / MEDIA / ALTA
        List<Double> gastosClientesComCompra = accClientes.values().stream()
                .filter(c -> c.totalCompras > 0)
                .map(c -> c.totalGasto)
                .toList();
        double mediaGastoCliente = mediaPositivos(gastosClientesComCompra);

        int cliAlta = 0, cliMedia = 0, cliBaixa = 0;
        List<Map<String, Object>> clientesDto = new ArrayList<>();
        Map<String, Object> clienteSelecionado = null;

        List<ClienteConsumoAcc> ordenadosClientes = new ArrayList<>(accClientes.values());
        ordenadosClientes.sort(Comparator.comparingDouble((ClienteConsumoAcc c) -> c.totalGasto).reversed()
                .thenComparing(Comparator.comparingInt((ClienteConsumoAcc c) -> c.totalCompras).reversed())
                .thenComparing(c -> c.nome));

        for (ClienteConsumoAcc c : ordenadosClientes) {
            MapeamentoConsumoCliente mapSalvo = mapeamentos.get(c.id);
            String padraoCalc = c.totalCompras == 0 ? "BAIXA" : classificarFaixa(c.totalGasto, mediaGastoCliente);
            String faixaManual = mapSalvo != null && mapSalvo.getFaixaManual() != null ? mapSalvo.getFaixaManual().toUpperCase(Locale.ROOT) : "AUTO";
            String padraoEfetivo = ("BAIXA".equals(faixaManual) || "MEDIA".equals(faixaManual) || "ALTA".equals(faixaManual))
                    ? faixaManual
                    : padraoCalc;

            if ("ALTA".equals(padraoEfetivo)) cliAlta++;
            else if ("MEDIA".equals(padraoEfetivo)) cliMedia++;
            else cliBaixa++;

            Map<String, Object> dto = c.toDto(padraoCalc, padraoEfetivo, mapSalvo);
            clientesDto.add(dto);

            if (idClienteFiltro != null && Objects.equals(c.id, idClienteFiltro)) {
                clienteSelecionado = dto;
            }
        }
        if (clienteSelecionado == null && !clientesDto.isEmpty()) {
            clienteSelecionado = clientesDto.get(0);
        }

        // Classificação dos produtos em BAIXA / MEDIA / ALTA
        List<Double> fatProds = accProdutos.values().stream()
                .filter(p -> p.faturamento > 0)
                .map(p -> p.faturamento)
                .toList();
        double mediaFatProd = mediaPositivos(fatProds);
        int prodAlta = 0, prodMedia = 0, prodBaixa = 0;

        List<ProdConsumoAcc> prodsOrd = new ArrayList<>(accProdutos.values());
        prodsOrd.sort(Comparator.comparingDouble((ProdConsumoAcc p) -> p.faturamento).reversed()
                .thenComparing(Comparator.comparingDouble((ProdConsumoAcc p) -> p.quantidade).reversed()));

        List<Map<String, Object>> produtosDto = new ArrayList<>();
        for (ProdConsumoAcc p : prodsOrd) {
            if (p.nome == null || p.nome.isBlank()) continue;
            if (p.ocorrencias == 0 && p.faturamento <= 0) continue;
            String padrao = p.ocorrencias == 0 ? "BAIXA" : classificarFaixa(p.faturamento, mediaFatProd);
            if ("ALTA".equals(padrao)) prodAlta++;
            else if ("MEDIA".equals(padrao)) prodMedia++;
            else prodBaixa++;
            produtosDto.add(p.toDto(padrao, mediaFatProd, faturamentoTotal));
        }

        List<Double> diasOrdenados = new ArrayList<>(fatPorDia.values());
        Collections.sort(diasOrdenados);
        double mediaBaixaDia = 0.0;
        double mediaAltaDia = 0.0;
        double picoDiario = 0.0;
        double pisoDiario = 0.0;
        if (!diasOrdenados.isEmpty()) {
            pisoDiario = diasOrdenados.get(0);
            picoDiario = diasOrdenados.get(diasOrdenados.size() - 1);
            int q1 = Math.max(1, diasOrdenados.size() / 4);
            double sBaixa = 0, sAlta = 0;
            for (int i = 0; i < q1; i++) {
                sBaixa += diasOrdenados.get(i);
                sAlta += diasOrdenados.get(diasOrdenados.size() - 1 - i);
            }
            mediaBaixaDia = sBaixa / q1;
            mediaAltaDia = sAlta / q1;
        }

        Map<String, Object> visaoGeral = new LinkedHashMap<>();
        visaoGeral.put("totalVendas", totalVendas);
        visaoGeral.put("faturamentoTotal", round2(faturamentoTotal));
        visaoGeral.put("ticketMedioGeral", round2(ticketMedioGeral));
        visaoGeral.put("totalItensVendidos", round2(totalItensVendidos));
        visaoGeral.put("diasComVenda", diasComVenda);
        visaoGeral.put("mediaDiaria", round2(mediaDiaria));
        visaoGeral.put("mediaAltaDiaria", round2(mediaAltaDia));
        visaoGeral.put("mediaBaixaDiaria", round2(mediaBaixaDia));
        visaoGeral.put("picoDiario", round2(picoDiario));
        visaoGeral.put("pisoDiario", round2(pisoDiario));
        visaoGeral.put("mediaGastoCliente", round2(mediaGastoCliente));
        visaoGeral.put("mediaFaturamentoProduto", round2(mediaFatProd));
        visaoGeral.put("desvioPadraoDiario", round2(desvioDiario));
        visaoGeral.put("melhorDiaSemana", melhorDiaSemana);
        visaoGeral.put("criterioClassificacao", "Giro Alto: >= 125% da media (" + moedaBr(mediaFatProd * 1.25) + ") | Giro Estavel: entre 75% e 125% | Giro Lento: <= 75% (" + moedaBr(mediaFatProd * 0.75) + ")");

        int totCli = Math.max(1, cliAlta + cliMedia + cliBaixa);
        visaoGeral.put("distribuicaoClientes", Map.of(
                "alta", cliAlta,
                "media", cliMedia,
                "baixa", cliBaixa,
                "total", cliAlta + cliMedia + cliBaixa,
                "pctAlta", round2((cliAlta * 100.0) / totCli),
                "pctMedia", round2((cliMedia * 100.0) / totCli),
                "pctBaixa", round2((cliBaixa * 100.0) / totCli)
        ));
        visaoGeral.put("distribuicaoProdutos", Map.of(
                "alta", prodAlta,
                "media", prodMedia,
                "baixa", prodBaixa,
                "total", prodAlta + prodMedia + prodBaixa
        ));
        visaoGeral.put("porDiaSemana", porDiaSemana);

        List<Map<String, Object>> serieDiaria = new ArrayList<>();
        for (Map.Entry<LocalDate, Double> e : fatPorDia.entrySet()) {
            serieDiaria.add(Map.of(
                    "data", e.getKey().format(FMT_BR),
                    "iso", e.getKey().toString(),
                    "faturamento", round2(e.getValue())
            ));
        }

        Map<String, Object> metaPeriodo = montarMetaPeriodo(primeiraData, ultimaData, inicio, fim, filtroClima, filtroRio);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visaoGeral", visaoGeral);
        out.put("clientes", clientesDto);
        out.put("clienteSelecionado", clienteSelecionado);
        out.put("produtosPorPadrao", produtosDto);
        out.put("serieDiaria", serieDiaria);
        out.put("metaPeriodo", metaPeriodo);
        return out;
    }

    public MapeamentoConsumoCliente salvarMapeamentoCliente(Map<String, Object> body) {
        Long idPessoa = parseLong(body.get("idPessoa"));
        if (idPessoa == null) {
            throw new IllegalArgumentException("Selecione um cliente para salvar o mapeamento.");
        }
        MapeamentoConsumoCliente m = mapeamentoDAO.buscarMapeamentoClientePorPessoa(idPessoa)
                .orElseGet(() -> new MapeamentoConsumoCliente(idPessoa));
        if (body.containsKey("publicoAlvo")) m.setPublicoAlvo(str(body.get("publicoAlvo"), "Geral / Bairro"));
        if (body.containsKey("faixaManual")) m.setFaixaManual(str(body.get("faixaManual"), "AUTO").toUpperCase(Locale.ROOT));
        if (body.containsKey("produtosPreferidos")) m.setProdutosPreferidos(str(body.get("produtosPreferidos"), ""));
        if (body.containsKey("sensibilidadeClima")) m.setSensibilidadeClima(str(body.get("sensibilidadeClima"), "AUTO").toUpperCase(Locale.ROOT));
        if (body.containsKey("sensibilidadeRio")) m.setSensibilidadeRio(str(body.get("sensibilidadeRio"), "AUTO").toUpperCase(Locale.ROOT));
        if (body.containsKey("diasPreferidos")) m.setDiasPreferidos(str(body.get("diasPreferidos"), ""));
        if (body.containsKey("observacoes")) m.setObservacoes(str(body.get("observacoes"), ""));
        return mapeamentoDAO.salvarOuAtualizarCliente(m);
    }

    // ==================== 2. PADRÕES DE FORNECIMENTO, PREÇOS & CUSTO-BENEFÍCIO ====================

    public Map<String, Object> analisarPadroesFornecimento(Long idProdutoFiltro, Long idFornecedorFiltro) {
        return analisarPadroesFornecimento(idProdutoFiltro, idFornecedorFiltro, null, null, "TODOS", "TODOS");
    }

    public Map<String, Object> analisarPadroesFornecimento(
            Long idProdutoFiltro,
            Long idFornecedorFiltro,
            LocalDate inicio,
            LocalDate fim,
            String filtroClima,
            String filtroRio) {
        List<Nota> todasNotas = safeList(roteador.notas().listarTodasNotas());
        List<Pessoa> todasPessoas = safeList(roteador.pessoas().listarTodasPessoas());

        Map<Long, FornecedorAcc> accPorForn = new LinkedHashMap<>();
        for (Pessoa p : todasPessoas) {
            if (p.isFornecedor()) {
                accPorForn.put(p.getId(), new FornecedorAcc(p));
            }
        }

        // Indexa loteCompraId -> idFornecedor para rastrear vendas FIFO, perdas e devoluções
        Map<Long, Long> loteParaFornecedor = new HashMap<>();
        Map<Long, Long> notaCompraParaFornecedor = new HashMap<>();
        LocalDate primeiraCompra = null;
        LocalDate ultimaCompra = null;

        // 1ª passada: Notas de Compra
        for (Nota n : todasNotas) {
            if (!(n instanceof NotaCompra nc) || nc.getPessoa() == null || nc.getPessoa().getId() == null) continue;
            LocalDate dtCompra = nc.getDataGerada() != null ? nc.getDataGerada().toLocalDate() : LocalDate.now();
            if (primeiraCompra == null || dtCompra.isBefore(primeiraCompra)) primeiraCompra = dtCompra;
            if (ultimaCompra == null || dtCompra.isAfter(ultimaCompra)) ultimaCompra = dtCompra;
            if (inicio != null && dtCompra.isBefore(inicio)) continue;
            if (fim != null && dtCompra.isAfter(fim)) continue;
            if (!notaAtendeClimaRio(nc, filtroClima, filtroRio)) continue;

            Long idForn = nc.getPessoa().getId();
            if (idFornecedorFiltro != null && !Objects.equals(idFornecedorFiltro, idForn)) continue;

            notaCompraParaFornecedor.put(nc.getId(), idForn);
            FornecedorAcc fAcc = accPorForn.computeIfAbsent(idForn, id -> new FornecedorAcc(nc.getPessoa()));
            fAcc.datasCompra.add(dtCompra);
            fAcc.totalNotasCompra++;

            if (nc.getItens() != null) {
                for (Item<?> it : nc.getItens()) {
                    if (it.getProduto() == null) continue;
                    Long idProd = it.getProduto().getId();
                    if (idProdutoFiltro != null && !Objects.equals(idProdutoFiltro, idProd)) continue;

                    if (it.getId() != null) {
                        loteParaFornecedor.put(it.getId(), idForn);
                    }
                    double qtd = nz(it.getQuantidade());
                    double dispRestante = nz(it.getQuantidadeDisponivel());
                    double custoUnit = nz(it.getValor());
                    double sub = nz(it.getSubtotal());
                    fAcc.totalLotes++;
                    fAcc.quantidadeComprada += qtd;
                    fAcc.totalInvestido += sub;
                    if (dispRestante > 0) {
                        long idadeLoteDias = Math.max(0, ChronoUnit.DAYS.between(dtCompra, LocalDate.now()));
                        boolean vencidoParado = it.getDataValidade() != null && it.getDataValidade().isBefore(LocalDate.now());
                        if (vencidoParado || idadeLoteDias >= 15 || dispRestante >= qtd * 0.5) {
                            fAcc.lotesParadosCount++;
                            fAcc.qtdParadaEstoque += dispRestante;
                            fAcc.somaDiasParado += idadeLoteDias;
                        }
                    }
                    if (it.getDataValidade() != null) {
                        long diasVal = ChronoUnit.DAYS.between(dtCompra, it.getDataValidade());
                        fAcc.somaDiasValidade += Math.max(0, diasVal);
                        fAcc.contValidade++;
                    }
                    fAcc.registrarPrecoProduto(it.getProduto(), dtCompra, custoUnit, qtd, nc.getVinculoFatorExterno());
                }
            }
        }

        // 2ª passada: Vendas FIFO (lucro e giro por fornecedor), Perdas e Devoluções
        for (Nota n : todasNotas) {
            LocalDate dtNota = n.getDataGerada() != null ? n.getDataGerada().toLocalDate() : LocalDate.now();
            if (inicio != null && dtNota.isBefore(inicio)) continue;
            if (fim != null && dtNota.isAfter(fim)) continue;
            if (!notaAtendeClimaRio(n, filtroClima, filtroRio)) continue;
            if (n instanceof NotaVenda nv && nv.getItens() != null) {
                for (Item<?> iv : nv.getItens()) {
                    if (iv.getItemOrigem() == null || iv.getItemOrigem().getId() == null) continue;
                    if (idProdutoFiltro != null && (iv.getProduto() == null || !Objects.equals(idProdutoFiltro, iv.getProduto().getId()))) continue;
                    Long idForn = loteParaFornecedor.get(iv.getItemOrigem().getId());
                    if (idForn == null && iv.getItemOrigem().getNota() != null) {
                        idForn = notaCompraParaFornecedor.get(iv.getItemOrigem().getNota().getId());
                    }
                    if (idForn != null && accPorForn.containsKey(idForn)) {
                        FornecedorAcc fAcc = accPorForn.get(idForn);
                        fAcc.quantidadeVendidaDosLotes += nz(iv.getQuantidade());
                        fAcc.receitaGeradaVendas += nz(iv.getSubtotal());
                        fAcc.cmvVendidoDosLotes += nz(iv.getCustoTotalMercadoria());
                        fAcc.lucroBrutoGerado += nz(iv.getLucroLiquidoItem());
                    }
                }
            } else if (n instanceof NotaPerda np && np.getItens() != null) {
                for (Item<?> ip : np.getItens()) {
                    if (idProdutoFiltro != null && (ip.getProduto() == null || !Objects.equals(idProdutoFiltro, ip.getProduto().getId()))) continue;
                    Long idForn = resolverFornecedorPerda(np, ip, loteParaFornecedor, notaCompraParaFornecedor);
                    if (idForn != null && accPorForn.containsKey(idForn)) {
                        FornecedorAcc fAcc = accPorForn.get(idForn);
                        fAcc.totalPerdas++;
                        double qp = nz(ip.getQuantidade());
                        fAcc.qtdPerdida += qp;
                        fAcc.valorPerdido += nz(ip.getSubtotal());
                        LocalDate dtPerda = np.getDataGerada() != null ? np.getDataGerada().toLocalDate() : LocalDate.now();
                        if (ip.getDataValidade() == null || !dtPerda.isAfter(ip.getDataValidade())) {
                            fAcc.qtdPerdaPrematura += qp;
                            if (np.getNotaCompraAbatimento() != null) {
                                fAcc.qtdRessarcidaAbatida += qp;
                            }
                        }
                    }
                }
            } else if (n instanceof NotaDevolucao nd && nd.getItens() != null) {
                for (Item<?> idv : nd.getItens()) {
                    if (idProdutoFiltro != null && (idv.getProduto() == null || !Objects.equals(idProdutoFiltro, idv.getProduto().getId()))) continue;
                    Item<?> itemVendaOrig = idv.getItemOrigem();
                    if (itemVendaOrig != null && itemVendaOrig.getItemOrigem() != null) {
                        Long idForn = loteParaFornecedor.get(itemVendaOrig.getItemOrigem().getId());
                        if (idForn != null && accPorForn.containsKey(idForn)) {
                            accPorForn.get(idForn).totalDevolucoes++;
                        }
                    }
                }
            }
        }

        // Calcula menor custo por produto para benchmark competitivo de preço
        Map<Long, Double> menorCustoPorProduto = new HashMap<>();
        Map<Long, List<ProdFornLinha>> linhasPorProduto = new LinkedHashMap<>();
        for (FornecedorAcc fAcc : accPorForn.values()) {
            for (ProdutoPrecoAcc ppa : fAcc.precosPorProduto.values()) {
                double cmp = ppa.custoMedioPonderado();
                if (cmp > 0) {
                    menorCustoPorProduto.merge(ppa.idProduto, cmp, Math::min);
                }
            }
        }

        List<Double> volumesForn = accPorForn.values().stream()
                .filter(f -> f.totalInvestido > 0)
                .map(f -> f.totalInvestido)
                .toList();
        double mediaInvestidoForn = mediaPositivos(volumesForn);

        List<Map<String, Object>> fornecedoresDto = new ArrayList<>();
        for (FornecedorAcc fAcc : accPorForn.values()) {
            if (idProdutoFiltro != null && fAcc.precosPorProduto.isEmpty()) continue;
            if (fAcc.totalNotasCompra == 0 && idFornecedorFiltro == null) continue;
            Map<String, Object> dto = fAcc.finalizarDto(menorCustoPorProduto, mediaInvestidoForn, linhasPorProduto);
            fornecedoresDto.add(dto);
        }

        // Ordena por score Custo-Benefício decrescente
        fornecedoresDto.sort(Comparator.comparingDouble((Map<String, Object> m) -> asDouble(m.get("scoreCustoBeneficio"))).reversed()
                .thenComparing(Comparator.comparingDouble((Map<String, Object> m) -> asDouble(m.get("totalInvestido"))).reversed()));

        Map<String, Object> melhorGeral = null;
        for (int i = 0; i < fornecedoresDto.size(); i++) {
            Map<String, Object> f = fornecedoresDto.get(i);
            f.put("posicaoRanking", i + 1);
            f.put("melhorCustoBeneficio", i == 0 && asInt(f.get("totalNotasCompra")) > 0);
            if (i == 0) melhorGeral = f;
        }

        // Comparativo por Produto + alerta de diversificação (Pesquisa Campo Lacuna 3)
        List<Map<String, Object>> comparativoPorProduto = new ArrayList<>();
        List<Map<String, Object>> alertasDiversificacao = new ArrayList<>();
        for (Map.Entry<Long, List<ProdFornLinha>> e : linhasPorProduto.entrySet()) {
            List<ProdFornLinha> lista = e.getValue();
            if (lista.isEmpty()) continue;
            lista.sort(Comparator.comparingDouble((ProdFornLinha l) -> l.scoreForn).reversed()
                    .thenComparingDouble(l -> l.custoMedio));
            String nomeProd = lista.get(0).nomeProduto;

            ProdFornLinha vencedorCheia = lista.stream()
                    .filter(l -> l.custoCheia > 0)
                    .min(Comparator.comparingDouble(l -> l.custoCheia))
                    .orElse(lista.get(0));
            ProdFornLinha vencedorSeca = lista.stream()
                    .filter(l -> l.custoSeca > 0)
                    .min(Comparator.comparingDouble(l -> l.custoSeca))
                    .orElse(lista.get(0));

            boolean riscoUnico = lista.size() == 1;
            if (riscoUnico) {
                alertasDiversificacao.add(Map.of(
                        "idProduto", e.getKey(),
                        "produto", nomeProd,
                        "fornecedorAtual", lista.get(0).nomeFornecedor,
                        "mensagem", nomeProd + " depende de apenas 1 fornecedor (" + lista.get(0).nomeFornecedor
                                + "). Na Taxa Seca dos rios, diversifique para evitar ruptura ou frete abusivo."
                ));
            }

            List<Map<String, Object>> fornProds = new ArrayList<>();
            for (ProdFornLinha l : lista) {
                fornProds.add(l.toDto());
            }

            Map<String, Object> cmpProd = new LinkedHashMap<>();
            cmpProd.put("idProduto", e.getKey());
            cmpProd.put("nomeProduto", nomeProd);
            cmpProd.put("qtdFornecedores", lista.size());
            cmpProd.put("riscoFornecedorUnico", riscoUnico);
            cmpProd.put("melhorFornecedor", lista.get(0).nomeFornecedor);
            cmpProd.put("vencedorCheia", vencedorCheia.nomeFornecedor);
            cmpProd.put("vencedorSeca", vencedorSeca.nomeFornecedor);
            cmpProd.put("fornecedores", fornProds);
            comparativoPorProduto.add(cmpProd);
        }

        // Monta séries de flutuação de preços para o gráfico Canvas
        List<Map<String, Object>> seriesFlutuacao = new ArrayList<>();
        int limSeries = Math.min(5, fornecedoresDto.size());
        for (int i = 0; i < limSeries; i++) {
            Map<String, Object> f = fornecedoresDto.get(i);
            Object hist = f.get("seriePrecos");
            if (hist instanceof List<?> l && !l.isEmpty()) {
                seriesFlutuacao.add(Map.of(
                        "fornecedor", f.get("nomeFornecedor"),
                        "pontos", l
                ));
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("fornecedores", fornecedoresDto);
        out.put("melhorFornecedorGeral", melhorGeral);
        out.put("comparativoPorProduto", comparativoPorProduto);
        out.put("alertasDiversificacao", alertasDiversificacao);
        out.put("seriesFlutuacao", seriesFlutuacao);
        out.put("metaPeriodo", montarMetaPeriodo(primeiraCompra, ultimaCompra, inicio, fim, filtroClima, filtroRio));
        return out;
    }

    // ==================== 3. FATORES EXTERNOS, DIAS ÚTEIS, CLIMA & RIOS ====================

    public Map<String, Object> analisarFatoresExternosECalendario(LocalDate inicio, LocalDate fim, Coordenada coordArg) {
        return analisarFatoresExternosECalendario(inicio, fim, coordArg, "TODOS", "TODOS");
    }

    public Map<String, Object> analisarFatoresExternosECalendario(
            LocalDate inicio,
            LocalDate fim,
            Coordenada coordArg,
            String filtroClima,
            String filtroRio) {
        Coordenada coord = coordArg != null ? coordArg : obterCoordenadaPadrao();
        List<Nota> todasNotas = safeList(roteador.notas().listarTodasNotas());

        Map<LocalDate, Boolean> cacheDiaUtil = new ConcurrentHashMap<>();
        Map<YearMonth, LocalDate> cacheQuintoUtil = new ConcurrentHashMap<>();

        EixoAcc quintoDiaAcc = new EixoAcc("5º Dia Útil");
        EixoAcc diaUtilAcc = new EixoAcc("Dia Útil Comum");
        EixoAcc fimSemanaAcc = new EixoAcc("Fim de Semana");
        EixoAcc feriadoAcc = new EixoAcc("Feriado / Ponto Fac.");
        EixoAcc diaEventoAcc = new EixoAcc("Dia com Evento Ativo");

        EixoAcc climaQuente = new EixoAcc("QUENTE (>=29°C)");
        EixoAcc climaAmeno = new EixoAcc("AMENO (24-29°C)");
        EixoAcc climaFrio = new EixoAcc("FRIO (<24°C)");

        EixoAcc chuvaSeco = new EixoAcc("SECO (<2mm)");
        EixoAcc chuvaMod = new EixoAcc("MODERADO (2-10mm)");
        EixoAcc chuvaForte = new EixoAcc("CHUVOSO (>10mm)");

        EixoAcc rioSeca = new EixoAcc("SECA (<2.5 m³/s)");
        EixoAcc rioNormal = new EixoAcc("NORMAL (2.5-7 m³/s)");
        EixoAcc rioCheia = new EixoAcc("CHEIA (>7 m³/s)");

        EixoAcc faixaAte20 = new EixoAcc("<= 20°C");
        EixoAcc faixa20_25 = new EixoAcc("20°C - 25°C");
        EixoAcc faixa25_30 = new EixoAcc("25°C - 30°C");
        EixoAcc faixa30_35 = new EixoAcc("30°C - 35°C");
        EixoAcc faixaAcima35 = new EixoAcc("> 35°C");

        EixoAcc evZero = new EixoAcc("0 eventos");
        EixoAcc ev1_2 = new EixoAcc("1-2 eventos");
        EixoAcc ev3Mais = new EixoAcc("3+ eventos");

        double faturamentoGlobal = 0;
        int totalVendasGlobal = 0;
        Set<LocalDate> diasGlobais = new HashSet<>();
        LocalDate primeiraDataFat = null;
        LocalDate ultimaDataFat = null;

        for (Nota n : todasNotas) {
            LocalDate dt = n.getDataGerada() != null ? n.getDataGerada().toLocalDate() : LocalDate.now();
            if (primeiraDataFat == null || dt.isBefore(primeiraDataFat)) primeiraDataFat = dt;
            if (ultimaDataFat == null || dt.isAfter(ultimaDataFat)) ultimaDataFat = dt;
            if (inicio != null && dt.isBefore(inicio)) continue;
            if (fim != null && dt.isAfter(fim)) continue;
            if (!notaAtendeClimaRio(n, filtroClima, filtroRio)) continue;

            VinculoFatorExternoNota vf = n.getVinculoFatorExterno();
            double temp = vf != null ? vf.getClimaRegistrado().temperaturaMedia() : 29.0;
            double chuva = vf != null ? vf.getClimaRegistrado().precipitacaoMm() : 0.0;
            double vazao = vf != null ? vf.getNivelRioRegistrado().vazaoM3s() : 5.0;
            int totalEv = vf != null ? vf.getTotalEventosAtivos() : 0;

            boolean quinto = vf != null ? vf.isQuintoDiaUtil() : isQuintoDiaUtilMemo(dt, coord, cacheQuintoUtil);
            boolean util = vf != null ? vf.isDiaUtil() : isDiaUtilMemo(dt, coord, cacheDiaUtil);
            boolean fds = dt.getDayOfWeek().getValue() >= 6;

            if (n instanceof NotaVenda nv) {
                double val = nz(nv.getValorTotal());
                faturamentoGlobal += val;
                totalVendasGlobal++;
                diasGlobais.add(dt);

                List<Item<?>> itens = safeList(nv.getItens());
                if (quinto) quintoDiaAcc.addVenda(dt, val, itens);
                else if (util) diaUtilAcc.addVenda(dt, val, itens);
                else if (fds) fimSemanaAcc.addVenda(dt, val, itens);
                else feriadoAcc.addVenda(dt, val, itens);

                if (totalEv > 0) diaEventoAcc.addVenda(dt, val, itens);

                // Eixo 1: Clima
                if (temp >= 29.0) climaQuente.addVenda(dt, val, itens);
                else if (temp >= 24.0) climaAmeno.addVenda(dt, val, itens);
                else climaFrio.addVenda(dt, val, itens);

                // Eixo 2: Chuva
                if (chuva > 10.0) chuvaForte.addVenda(dt, val, itens);
                else if (chuva >= 2.0) chuvaMod.addVenda(dt, val, itens);
                else chuvaSeco.addVenda(dt, val, itens);

                // Eixo 3: Rio
                if (vazao < 2.5) rioSeca.addVenda(dt, val, itens);
                else if (vazao > 7.0) rioCheia.addVenda(dt, val, itens);
                else rioNormal.addVenda(dt, val, itens);

                // Eixo 4: Faixa de Temperatura 5°C
                if (temp <= 20.0) faixaAte20.addVenda(dt, val, itens);
                else if (temp <= 25.0) faixa20_25.addVenda(dt, val, itens);
                else if (temp <= 30.0) faixa25_30.addVenda(dt, val, itens);
                else if (temp <= 35.0) faixa30_35.addVenda(dt, val, itens);
                else faixaAcima35.addVenda(dt, val, itens);

                // Eixo 5: Eventos
                if (totalEv >= 3) ev3Mais.addVenda(dt, val, itens);
                else if (totalEv >= 1) ev1_2.addVenda(dt, val, itens);
                else evZero.addVenda(dt, val, itens);
            } else if (n instanceof NotaCompra nc) {
                double val = nz(nc.getValorTotal());
                double qtd = nc.getItens() != null ? nc.getItens().stream().mapToDouble(i -> nz(i.getQuantidade())).sum() : 0.0;
                if (vazao < 2.5) rioSeca.addCompra(val, qtd);
                else if (vazao > 7.0) rioCheia.addCompra(val, qtd);
                else rioNormal.addCompra(val, qtd);
            } else if (n instanceof NotaPerda np) {
                double val = nz(np.getValorCustoPerda());
                if (temp >= 29.0) climaQuente.addPerda(val);
                else if (temp >= 24.0) climaAmeno.addPerda(val);
                else climaFrio.addPerda(val);

                if (chuva > 10.0) chuvaForte.addPerda(val);
                else if (chuva >= 2.0) chuvaMod.addPerda(val);
                else chuvaSeco.addPerda(val);

                if (vazao < 2.5) rioSeca.addPerda(val);
                else if (vazao > 7.0) rioCheia.addPerda(val);
                else rioNormal.addPerda(val);
            }
        }

        double mediaGeralPorDia = !diasGlobais.isEmpty() ? faturamentoGlobal / diasGlobais.size() : 0.0;
        List<EixoAcc> tiposDia = List.of(quintoDiaAcc, diaUtilAcc, fimSemanaAcc, feriadoAcc, diaEventoAcc);
        List<Map<String, Object>> porTipoDia = tiposDia.stream()
                .map(e -> e.toDto(mediaGeralPorDia))
                .toList();

        List<Map<String, Object>> eixoClima = List.of(climaQuente, climaAmeno, climaFrio).stream().map(e -> e.toDto(mediaGeralPorDia)).toList();
        List<Map<String, Object>> eixoChuva = List.of(chuvaSeco, chuvaMod, chuvaForte).stream().map(e -> e.toDto(mediaGeralPorDia)).toList();
        List<Map<String, Object>> eixoRio = List.of(rioSeca, rioNormal, rioCheia).stream().map(e -> e.toDto(mediaGeralPorDia)).toList();
        List<Map<String, Object>> eixoTemp = List.of(faixaAte20, faixa20_25, faixa25_30, faixa30_35, faixaAcima35).stream().map(e -> e.toDto(mediaGeralPorDia)).toList();
        List<Map<String, Object>> eixoEventos = List.of(evZero, ev1_2, ev3Mais).stream().map(e -> e.toDto(mediaGeralPorDia)).toList();

        // Contexto vivo de hoje usando integracao
        LocalDate hoje = LocalDate.now();
        ClimaDiario climaHoje = climaService.obterClimaDiarioAtualComCache6h(coord);
        NivelRioDiario rioHoje = nivelRioService.obterNivelRioAtualComCache6h(coord);
        String resumoHojeCal = calendarioService.obterResumoDiaUtil(hoje, coord);
        LocalDate proxQuinto = calendarioService.obterQuintoDiaUtil(hoje.getYear(), hoje.getMonthValue(), coord);
        if (proxQuinto.isBefore(hoje)) {
            LocalDate proxMes = hoje.plusMonths(1);
            proxQuinto = calendarioService.obterQuintoDiaUtil(proxMes.getYear(), proxMes.getMonthValue(), coord);
        }
        List<DiaNaoUtil> feriadosAno = safeList(calendarioService.listarFeriadosEPontosFacultativos(hoje.getYear(), coord));
        List<Map<String, Object>> proxFeriados = new ArrayList<>();
        for (DiaNaoUtil dnu : feriadosAno) {
            if (!dnu.data().isBefore(hoje) && proxFeriados.size() < 5) {
                proxFeriados.add(Map.of(
                        "data", dnu.data().format(FMT_BR),
                        "nome", dnu.nome(),
                        "categoria", dnu.categoria(),
                        "diasRestantes", ChronoUnit.DAYS.between(hoje, dnu.data())
                ));
            }
        }

        String statusRioHoje = rioHoje.vazaoM3s() < 2.5 ? "SECA" : (rioHoje.vazaoM3s() > 7.0 ? "CHEIA" : "NORMAL");
        String statusClimaHoje = climaHoje.precipitacaoMm() > 10.0 ? "CHUVOSO" : (climaHoje.temperaturaMedia() >= 29.0 ? "QUENTE" : "AMENO");

        Map<String, Object> contextoHoje = new LinkedHashMap<>();
        contextoHoje.put("cidadeUf", coord.cidade() + "/" + coord.uf());
        contextoHoje.put("tempMedia", round2(climaHoje.temperaturaMedia()));
        contextoHoje.put("chuvaMm", round2(climaHoje.precipitacaoMm()));
        contextoHoje.put("statusClima", statusClimaHoje);
        contextoHoje.put("vazaoRioM3s", round2(rioHoje.vazaoM3s()));
        contextoHoje.put("statusRio", statusRioHoje);
        contextoHoje.put("calendarioHoje", resumoHojeCal);
        contextoHoje.put("proximoQuintoDiaUtil", proxQuinto.format(FMT_BR));
        contextoHoje.put("diasAteQuintoDiaUtil", ChronoUnit.DAYS.between(hoje, proxQuinto));
        contextoHoje.put("proximosFeriados", proxFeriados);

        // Alertas em 3 etapas (O que aconteceu -> Por que importa -> O que fazer)
        List<Map<String, Object>> alertasTresEtapas = montarAlertasTresEtapas(
                hoje, climaHoje, rioHoje, statusClimaHoje, statusRioHoje, proxQuinto,
                quintoDiaAcc, climaQuente, chuvaForte, rioSeca, diaEventoAcc, mediaGeralPorDia);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("resumoGeral", Map.of(
                "totalVendas", totalVendasGlobal,
                "faturamentoTotal", round2(faturamentoGlobal),
                "diasAnalisados", diasGlobais.size(),
                "mediaDiaria", round2(mediaGeralPorDia)
        ));
        out.put("contextoHoje", contextoHoje);
        out.put("porTipoDia", porTipoDia);
        out.put("eixoClima", eixoClima);
        out.put("eixoChuva", eixoChuva);
        out.put("eixoRio", eixoRio);
        out.put("eixoFaixaTemperatura", eixoTemp);
        out.put("eixoEventos", eixoEventos);
        out.put("alertasTresEtapas", alertasTresEtapas);
        out.put("metaPeriodo", montarMetaPeriodo(primeiraDataFat, ultimaDataFat, inicio, fim, filtroClima, filtroRio));
        return out;
    }

    private boolean notaAtendeClimaRio(Nota n, String filtroClima, String filtroRio) {
        String c = filtroClima != null ? filtroClima.trim().toUpperCase(Locale.ROOT) : "TODOS";
        String r = filtroRio != null ? filtroRio.trim().toUpperCase(Locale.ROOT) : "TODOS";
        boolean checarClima = !c.isBlank() && !"TODOS".equals(c);
        boolean checarRio = !r.isBlank() && !"TODOS".equals(r);
        if (!checarClima && !checarRio) return true;

        VinculoFatorExternoNota vf = n.getVinculoFatorExterno();
        double temp = vf != null ? vf.getClimaRegistrado().temperaturaMedia() : 29.0;
        double chuva = vf != null ? vf.getClimaRegistrado().precipitacaoMm() : 0.0;
        double vazao = vf != null ? vf.getNivelRioRegistrado().vazaoM3s() : 5.0;

        if (checarClima) {
            String estadoClima = chuva > 10.0 ? "CHUVOSO" : (temp >= 29.0 ? "QUENTE" : "AMENO");
            if (!c.equals(estadoClima)) return false;
        }
        if (checarRio) {
            String estadoRio = vazao < 2.5 ? "SECA" : (vazao > 7.0 ? "CHEIA" : "NORMAL");
            if (!r.equals(estadoRio)) return false;
        }
        return true;
    }

    private Map<String, Object> montarMetaPeriodo(
            LocalDate primeira,
            LocalDate ultima,
            LocalDate inicioAplicado,
            LocalDate fimAplicado,
            String filtroClima,
            String filtroRio) {
        LocalDate fimEfetivo = fimAplicado != null ? fimAplicado : ultima;
        LocalDate iniEfetivo = inicioAplicado != null ? inicioAplicado : primeira;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("primeiraData", primeira != null ? primeira.toString() : "");
        m.put("ultimaData", ultima != null ? ultima.toString() : "");
        m.put("ultimaDataBr", ultima != null ? ultima.format(FMT_BR) : "-");
        m.put("inicioAplicado", iniEfetivo != null ? iniEfetivo.toString() : "");
        m.put("fimAplicado", fimEfetivo != null ? fimEfetivo.toString() : "");
        m.put("clima", filtroClima != null ? filtroClima.toUpperCase(Locale.ROOT) : "TODOS");
        m.put("rio", filtroRio != null ? filtroRio.toUpperCase(Locale.ROOT) : "TODOS");
        return m;
    }

    // ==================== 4. MAPEAMENTO DE EVENTOS, CLIMA PREVISTO, PÚBLICO & PRODUTOS ====================

    @SuppressWarnings("unchecked")
    public Map<String, Object> analisarEMapearEventos(Coordenada coordArg) {
        Coordenada coord = coordArg != null ? coordArg : obterCoordenadaPadrao();
        LocalDate hoje = LocalDate.now();

        List<MapeamentoEventoSazonal> salvos = safeList(mapeamentoDAO.listarMapeamentosEventos());
        Map<String, MapeamentoEventoSazonal> salvosPorChave = new LinkedHashMap<>();
        for (MapeamentoEventoSazonal m : salvos) {
            if (m.getChaveExterna() != null && !m.getChaveExterna().isBlank()) {
                salvosPorChave.put(m.getChaveExterna(), m);
            }
        }

        // Previsão de 7 dias do ClimaService + Rio atual
        List<ClimaDiario> previsao7d = safeList(climaService.buscarPrevisaoProximosDiasComCache6h(coord, 7));
        Map<LocalDate, ClimaDiario> mapaPrev7d = new HashMap<>();
        for (ClimaDiario c : previsao7d) {
            mapaPrev7d.put(c.data(), c);
        }
        NivelRioDiario rioAtual = nivelRioService.obterNivelRioAtualComCache6h(coord);

        // Consolida candidatos de eventos: Mapeados no BD + Sympla + MinC + Fixos RF08 Manaus
        List<EventoCandidato> candidatos = consolidarEventosCandidatos(coord, hoje, salvos, salvosPorChave);

        // Prepara inteligência histórica de consumo e fornecimento para o motor de relevância
        List<Nota> todasNotas = safeList(roteador.notas().listarTodasNotas());
        List<Produto> produtos = safeList(roteador.produtos().listarTodosProdutos());
        List<MapeamentoConsumoCliente> mapsClientes = safeList(mapeamentoDAO.listarMapeamentosClientes());
        Map<Long, Double> saldoPorProd = carregarSaldoPorProduto();

        Map<String, Object> fornAnalise = analisarPadroesFornecimento(null, null);
        List<Map<String, Object>> compProdutos = (List<Map<String, Object>>) fornAnalise.getOrDefault("comparativoPorProduto", List.of());
        Map<Long, Map<String, Object>> melhorFornPorProd = new HashMap<>();
        for (Map<String, Object> cp : compProdutos) {
            Long idProd = parseLong(cp.get("idProduto"));
            List<Map<String, Object>> listF = (List<Map<String, Object>>) cp.get("fornecedores");
            if (idProd != null && listF != null && !listF.isEmpty()) {
                melhorFornPorProd.put(idProd, listF.get(0));
            }
        }
        List<Map<String, Object>> fornecedoresRank = (List<Map<String, Object>>) fornAnalise.getOrDefault("fornecedores", List.of());
        Map<String, Object> fornCampeaoGeral = fornecedoresRank.isEmpty() ? null : fornecedoresRank.get(0);

        // Histórico por produto: vendas totais, vendas em evento, calor, chuva, seca/cheia
        Map<Long, ProdEventoHist> histProdutos = calcularHistoricoProdutoParaEventos(produtos, todasNotas);

        List<Map<String, Object>> eventosDto = new ArrayList<>();
        for (EventoCandidato ev : candidatos) {
            ClimaPrevistoRes climaPrev = estimarClimaParaData(ev.dataInicio, mapaPrev7d);
            RioPrevistoRes rioPrev = estimarRioParaData(ev.dataInicio, hoje, rioAtual);
            String publicoAlvo = (ev.publicoAlvo != null && !ev.publicoAlvo.isBlank())
                    ? ev.publicoAlvo
                    : inferirPublicoAlvo(ev.nome, ev.tipoEvento, ev.localNome);

            int clientesSegmento = contarClientesSegmento(mapsClientes, publicoAlvo);

            List<Map<String, Object>> produtosIndicados = ranquearProdutosParaEvento(
                    produtos, histProdutos, saldoPorProd, melhorFornPorProd, fornCampeaoGeral,
                    ev, climaPrev, rioPrev, publicoAlvo, clientesSegmento);

            long diasAte = ChronoUnit.DAYS.between(hoje, ev.dataInicio);
            Map<String, Object> evDto = new LinkedHashMap<>();
            evDto.put("idMapeamento", ev.idMapeamento);
            evDto.put("chaveExterna", ev.chaveExterna);
            evDto.put("origem", ev.origem);
            evDto.put("nome", ev.nome);
            evDto.put("tipoEvento", ev.tipoEvento);
            evDto.put("dataInicio", ev.dataInicio.toString());
            evDto.put("dataInicioBr", ev.dataInicio.format(FMT_BR));
            evDto.put("dataFim", ev.dataFim != null ? ev.dataFim.toString() : ev.dataInicio.toString());
            evDto.put("diasRestantes", diasAte);
            evDto.put("localNome", ev.localNome);
            evDto.put("bairro", ev.bairro);
            evDto.put("cidade", ev.cidade);
            evDto.put("uf", ev.uf);
            evDto.put("distanciaKm", ev.distanciaKm >= 0 ? round2(ev.distanciaKm) : null);
            evDto.put("url", ev.url);
            evDto.put("publicoAlvo", publicoAlvo);
            evDto.put("publicoEstimado", ev.publicoEstimado);
            evDto.put("clientesMapeadosCompativeis", clientesSegmento);
            evDto.put("produtosIndicadosManual", ev.produtosIndicadosManual);
            evDto.put("observacoes", ev.observacoes);
            evDto.put("climaPrevisto", climaPrev.toDto());
            evDto.put("rioPrevisto", rioPrev.toDto());
            evDto.put("produtosRecomendados", produtosIndicados);
            eventosDto.add(evDto);
        }

        // Ordena próximos eventos futuros primeiro, depois passados recentes
        eventosDto.sort(Comparator
                .comparing((Map<String, Object> m) -> asLong(m.get("diasRestantes")) < 0 ? 1 : 0)
                .thenComparingLong(m -> Math.abs(asLong(m.get("diasRestantes")))));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cidadeBase", coord.cidade() + "/" + coord.uf());
        out.put("eventos", eventosDto);
        out.put("totalEventos", eventosDto.size());
        return out;
    }

    public MapeamentoEventoSazonal salvarMapeamentoEvento(Map<String, Object> body) {
        String nome = str(body.get("nome"), "").trim();
        if (nome.isBlank()) {
            throw new IllegalArgumentException("Informe o nome do evento para salvar o mapeamento.");
        }
        MapeamentoEventoSazonal ev = new MapeamentoEventoSazonal();
        ev.setId(parseLong(body.get("id")));
        ev.setChaveExterna(strOrNull(body.get("chaveExterna")));
        ev.setNome(nome);
        ev.setTipoEvento(str(body.get("tipoEvento"), "CULTURAL").toUpperCase(Locale.ROOT));
        LocalDate dtIni = parseLocalDate(body.get("dataInicio"), LocalDate.now().plusDays(7));
        LocalDate dtFim = parseLocalDate(body.get("dataFim"), dtIni);
        ev.setDataInicio(dtIni);
        ev.setDataFim(dtFim);
        ev.setLocalNome(str(body.get("localNome"), ""));
        ev.setBairro(str(body.get("bairro"), ""));
        ev.setCidade(str(body.get("cidade"), "Manaus"));
        ev.setUf(str(body.get("uf"), "AM").toUpperCase(Locale.ROOT));
        ev.setPublicoAlvo(str(body.get("publicoAlvo"), inferirPublicoAlvo(nome, ev.getTipoEvento(), ev.getLocalNome())));
        Integer pubEst = parseIntNullable(body.get("publicoEstimado"));
        ev.setPublicoEstimado(pubEst != null ? pubEst : 500);
        ev.setProdutosIndicadosManual(str(body.get("produtosIndicadosManual"), ""));
        ev.setObservacoes(str(body.get("observacoes"), ""));
        return mapeamentoDAO.salvarOuAtualizarEvento(ev);
    }

    public boolean deletarMapeamentoEvento(Long id) {
        return mapeamentoDAO.deletarEvento(id);
    }

    // ==================== 5. RESUMOS DIRETOS PARA PARIDADE NO CHATBOT ====================

    @SuppressWarnings("unchecked")
    public String gerarResumoConsumoParaChat(String mensagemUsuario) {
        Map<String, Object> res = analisarPadroesConsumo(null, null, null);
        Map<String, Object> vg = (Map<String, Object>) res.get("visaoGeral");
        List<Map<String, Object>> clientes = (List<Map<String, Object>>) res.get("clientes");
        List<Map<String, Object>> prods = (List<Map<String, Object>>) res.get("produtosPorPadrao");

        // Verifica se a pergunta cita algum cliente específico
        String normMsg = normalizar(mensagemUsuario);
        Map<String, Object> clienteCitado = null;
        for (Map<String, Object> c : clientes) {
            String nome = String.valueOf(c.get("nome"));
            if (nome.length() > 3 && normMsg.contains(normalizar(nome))) {
                clienteCitado = c;
                break;
            }
        }

        StringBuilder sb = new StringBuilder();
        if (clienteCitado != null) {
            sb.append("Perfil de consumo de ").append(clienteCitado.get("nome")).append(":\n");
            sb.append("• Padrão: ").append(clienteCitado.get("padraoEfetivo"))
              .append(" | Público: ").append(clienteCitado.get("publicoAlvo")).append("\n");
            sb.append("• Compras: ").append(clienteCitado.get("totalCompras"))
              .append(" | Total gasto: ").append(moedaBr(asDouble(clienteCitado.get("totalGasto"))))
              .append(" | Ticket médio: ").append(moedaBr(asDouble(clienteCitado.get("ticketMedio")))).append("\n");
            sb.append("• Melhor dia da semana: ").append(clienteCitado.get("melhorDiaSemana"))
              .append(" | Última compra: ").append(clienteCitado.get("ultimaCompra")).append("\n");
            List<Map<String, Object>> tops = (List<Map<String, Object>>) clienteCitado.get("topProdutos");
            if (tops != null && !tops.isEmpty()) {
                sb.append("• Produtos mais comprados: ");
                sb.append(tops.stream().limit(3).map(t -> String.valueOf(t.get("produto"))).collect(Collectors.joining(", "))).append(".");
            }
            return sb.toString();
        }

        Map<String, Object> dist = (Map<String, Object>) vg.get("distribuicaoClientes");
        sb.append("Padrões de consumo geral da loja:\n");
        sb.append("• Total: ").append(vg.get("totalVendas")).append(" vendas (")
          .append(moedaBr(asDouble(vg.get("faturamentoTotal")))).append(") | Ticket médio: ")
          .append(moedaBr(asDouble(vg.get("ticketMedioGeral")))).append("\n");
        sb.append("• Clientes por faixa: ").append(dist.get("alta")).append(" Alta, ")
          .append(dist.get("media")).append(" Média e ").append(dist.get("baixa")).append(" Baixa.\n");
        sb.append("• Dia mais forte: ").append(vg.get("melhorDiaSemana")).append(".\n");
        if (!prods.isEmpty()) {
            sb.append("• Produtos em ALTA: ").append(
                    prods.stream().filter(p -> "ALTA".equals(p.get("padrao"))).limit(4)
                            .map(p -> p.get("nome") + " (" + p.get("quantidade") + " " + p.get("unidade") + ")")
                            .collect(Collectors.joining(", "))
            );
        }
        return sb.toString().trim();
    }

    @SuppressWarnings("unchecked")
    public String gerarResumoFornecimentoParaChat() {
        Map<String, Object> res = analisarPadroesFornecimento(null, null);
        Map<String, Object> melhor = (Map<String, Object>) res.get("melhorFornecedorGeral");
        List<Map<String, Object>> todos = (List<Map<String, Object>>) res.get("fornecedores");
        if (melhor == null) {
            return "Ainda não há notas de compra cadastradas para ranquear os fornecedores.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Melhor fornecedor custo-benefício: ").append(melhor.get("nomeFornecedor"))
          .append(" (Score ").append(melhor.get("scoreCustoBeneficio")).append("/100 — ")
          .append(melhor.get("classificacao")).append(").\n");
        sb.append("• Por quê: ").append(melhor.get("resumoPorQue")).append("\n");
        sb.append("• Margem gerada: ").append(melhor.get("margemLucroPct")).append("% | Taxa de perda: ")
          .append(melhor.get("taxaPerdaPct")).append("% | Janela ideal: ").append(melhor.get("janelaIdealCompra")).append(".\n");
        if (todos.size() > 1) {
            sb.append("\nRanking completo (top 4):\n");
            for (int i = 0; i < Math.min(4, todos.size()); i++) {
                Map<String, Object> f = todos.get(i);
                sb.append(i + 1).append(". ").append(f.get("nomeFornecedor"))
                  .append(" — Score ").append(f.get("scoreCustoBeneficio"))
                  .append(" | Qualidade ").append(f.get("scoreQualidade"))
                  .append(" | Volatilidade ").append(f.get("volatilidadeMediaPct")).append("%\n");
            }
        }
        return sb.toString().trim();
    }

    @SuppressWarnings("unchecked")
    public String gerarResumoFatoresParaChat() {
        Map<String, Object> res = analisarFatoresExternosECalendario(null, null, null);
        Map<String, Object> ctx = (Map<String, Object>) res.get("contextoHoje");
        List<Map<String, Object>> tipos = (List<Map<String, Object>>) res.get("porTipoDia");
        StringBuilder sb = new StringBuilder();
        sb.append("Calendário & Fatores Externos hoje em ").append(ctx.get("cidadeUf")).append(":\n");
        sb.append("• ").append(ctx.get("calendarioHoje")).append(" | Próximo 5º dia útil: ")
          .append(ctx.get("proximoQuintoDiaUtil")).append("\n");
        sb.append("• Clima: ").append(ctx.get("tempMedia")).append("°C (").append(ctx.get("statusClima"))
          .append(") | Rio: ").append(ctx.get("vazaoRioM3s")).append(" m³/s (").append(ctx.get("statusRio")).append(")\n\n");
        sb.append("Desempenho por Tipo de Dia:\n");
        for (Map<String, Object> td : tipos) {
            sb.append("• ").append(td.get("categoria")).append(": ").append(td.get("vendas"))
              .append(" vendas (média/dia ").append(moedaBr(asDouble(td.get("mediaPorDia"))))
              .append(" — padrão ").append(td.get("padrao")).append(")\n");
        }
        return sb.toString().trim();
    }

    @SuppressWarnings("unchecked")
    public String gerarResumoEventosParaChat() {
        Map<String, Object> res = analisarEMapearEventos(null);
        List<Map<String, Object>> eventos = (List<Map<String, Object>>) res.get("eventos");
        if (eventos.isEmpty()) return "Nenhum evento próximo encontrado para mapear.";
        StringBuilder sb = new StringBuilder();
        sb.append("Eventos mapeados com clima previsto, público-alvo e produtos recomendados:\n");
        for (int i = 0; i < Math.min(3, eventos.size()); i++) {
            Map<String, Object> ev = eventos.get(i);
            Map<String, Object> cl = (Map<String, Object>) ev.get("climaPrevisto");
            Map<String, Object> ri = (Map<String, Object>) ev.get("rioPrevisto");
            List<Map<String, Object>> prods = (List<Map<String, Object>>) ev.get("produtosRecomendados");
            sb.append("\n• ").append(ev.get("nome")).append(" (").append(ev.get("dataInicioBr")).append(") — Público: ")
              .append(ev.get("publicoAlvo")).append("\n");
            sb.append("  Clima: ").append(cl.get("condicao")).append(" ").append(cl.get("tempMedia")).append("°C | Rio: ")
              .append(ri.get("regime")).append("\n");
            if (!prods.isEmpty()) {
                sb.append("  Produtos indicados: ")
                  .append(prods.stream().limit(3).map(p -> p.get("nomeProduto") + " (Score " + p.get("scoreRelevancia") + ")").collect(Collectors.joining(", ")))
                  .append("\n");
            }
        }
        return sb.toString().trim();
    }

    // ==================== HELPERS DE EVENTOS, CLIMA, RIO E ALERTAS ====================

    private List<EventoCandidato> consolidarEventosCandidatos(
            Coordenada coord,
            LocalDate hoje,
            List<MapeamentoEventoSazonal> salvos,
            Map<String, MapeamentoEventoSazonal> salvosPorChave) {
        List<EventoCandidato> lista = new ArrayList<>();
        Set<String> nomesVistos = new HashSet<>();

        // 1. Eventos já salvos manualmente no banco
        for (MapeamentoEventoSazonal m : salvos) {
            EventoCandidato c = new EventoCandidato();
            c.idMapeamento = m.getId();
            c.chaveExterna = m.getChaveExterna() != null ? m.getChaveExterna() : "BD:" + m.getId();
            c.origem = "Mapeado no Banco";
            c.nome = m.getNome();
            c.tipoEvento = m.getTipoEvento();
            c.dataInicio = m.getDataInicio() != null ? m.getDataInicio() : hoje.plusDays(7);
            c.dataFim = m.getDataFim() != null ? m.getDataFim() : c.dataInicio;
            c.localNome = m.getLocalNome();
            c.bairro = m.getBairro();
            c.cidade = m.getCidade();
            c.uf = m.getUf();
            c.publicoAlvo = m.getPublicoAlvo();
            c.publicoEstimado = m.getPublicoEstimado() != null ? m.getPublicoEstimado() : 500;
            c.produtosIndicadosManual = m.getProdutosIndicadosManual();
            c.observacoes = m.getObservacoes();
            lista.add(c);
            nomesVistos.add(normalizar(c.nome));
        }

        // 2. Sympla (Conta + Públicos/Regional)
        List<EventoSympla> todosSympla = new ArrayList<>();
        try {
            todosSympla.addAll(safeList(symplaService.listarEventosPrivadosDaConta(coord)));
            todosSympla.addAll(safeList(symplaService.buscarEventosPublicosPorLocalizacao(coord)));
        } catch (Exception ignored) {
        }
        for (EventoSympla es : todosSympla) {
            String chave = "SYMPLA:" + es.id();
            if (salvosPorChave.containsKey(chave) || !nomesVistos.add(normalizar(es.nome()))) continue;
            EventoCandidato c = new EventoCandidato();
            c.chaveExterna = chave;
            c.origem = (es.id() >= 700000L && es.id() <= 700100L) ? "Calendário Regional AM" : "Sympla";
            c.nome = es.nome();
            c.tipoEvento = (es.id() >= 700000L && es.id() <= 700100L) ? "CULTURAL" : "PRIVADO_SYMPLA";
            c.dataInicio = extrairDataTextoOuFuturo(es.dataHorario(), hoje.plusDays(5));
            c.dataFim = c.dataInicio;
            c.localNome = es.localNome();
            c.bairro = es.bairro();
            c.cidade = coord.cidade();
            c.uf = coord.uf();
            c.distanciaKm = es.distanciaKm();
            c.url = es.url();
            c.publicoEstimado = c.tipoEvento.equals("CULTURAL") ? 3500 : 450;
            lista.add(c);
        }

        // 3. MinC (SALIC)
        try {
            for (ProjetoCulturalMinC pm : safeList(minCulturaService.buscarEventosCulturaisPorCidade(coord, 6))) {
                String chave = "MINC:" + pm.pronac();
                if (salvosPorChave.containsKey(chave) || !nomesVistos.add(normalizar(pm.nome()))) continue;
                EventoCandidato c = new EventoCandidato();
                c.chaveExterna = chave;
                c.origem = "MinC / SALIC";
                c.nome = pm.nome();
                c.tipoEvento = "CULTURAL";
                c.dataInicio = parseLocalDate(pm.dataInicio(), hoje.plusDays(14));
                c.dataFim = parseLocalDate(pm.dataTermino(), c.dataInicio);
                c.localNome = pm.proponente() != null && !pm.proponente().isBlank() ? pm.proponente() : pm.municipio();
                c.cidade = pm.municipio() != null && !pm.municipio().isBlank() ? pm.municipio() : coord.cidade();
                c.uf = pm.uf() != null && !pm.uf().isBlank() ? pm.uf() : coord.uf();
                c.observacoes = pm.resumo();
                c.publicoEstimado = 1200;
                lista.add(c);
            }
        } catch (Exception ignored) {
        }

        // 4. Calendário fixo de Manaus/AM da especificação RF08 (garantindo visibilidade o ano todo)
        int ano = hoje.getYear();
        List<Object[]> fixosRf08 = List.of(
                new Object[]{"RF08:CARNAVAL", "Carnaval & Blocos de Rua", "FERIADO_NACIONAL", LocalDate.of(ano, 2, 16), "Sambódromo / Centro", "Flores", 25000, "Jovens, Foliões e Turistas"},
                new Object[]{"RF08:QUARESMA", "Quaresma & Semana Santa (Pico de Pescados)", "RELIGIOSO", LocalDate.of(ano, 4, 2), "Feiras e Bairros de Manaus", "Centro", 18000, "Famílias e Público Tradicional"},
                new Object[]{"RF08:CHEIA", "Janela de Cheia dos Rios (Frete Baixo FIFO)", "CLIMATICO_LOGISTICO", LocalDate.of(ano, 5, 10), "Porto de Manaus / Balsa", "Centro", 1000, "Comerciantes e Atacadistas"},
                new Object[]{"RF08:SAO_JOAO", "Festival Folclórico & São João", "CULTURAL", LocalDate.of(ano, 6, 18), "Bola da Suframa / Arraiais", "Bairros Diversos", 12000, "Famílias, Jovens e Moradores"},
                new Object[]{"RF08:PARINTINS", "Festival Folclórico de Parintins", "CULTURAL", LocalDate.of(ano, 6, 27), "Bumbódromo / Reflexo em Manaus", "Centro / Flores", 60000, "Turistas, Jovens e Famílias"},
                new Object[]{"RF08:TAXA_SECA", "Início da Vazante / Alerta Taxa Seca", "CLIMATICO_LOGISTICO", LocalDate.of(ano, 8, 15), "Logística Fluvial Amazonas", "Manaus", 1000, "PMEs e Varejistas Locais"},
                new Object[]{"RF08:BOI_MANAUS", "Boi Manaus (Aniversário da Cidade)", "CULTURAL", LocalDate.of(ano, 10, 24), "Sambódromo & Ponta Negra", "Ponta Negra", 45000, "Jovens, Famílias e Foliões"},
                new Object[]{"RF08:NATAL", "Natal & Compras de Fim de Ano", "FERIADO_NACIONAL", LocalDate.of(ano, 12, 25), "Comércio Central & Bairros", "Centro", 50000, "Famílias e Compradores de Presentes"},
                new Object[]{"RF08:REVEILLON", "Réveillon Ponta Negra & Bairros", "FERIADO_NACIONAL", LocalDate.of(ano, 12, 31), "Orla da Ponta Negra", "Ponta Negra", 80000, "Famílias, Jovens e Turistas"}
        );
        for (Object[] f : fixosRf08) {
            String chave = (String) f[0];
            String nome = (String) f[1];
            if (salvosPorChave.containsKey(chave) || !nomesVistos.add(normalizar(nome))) continue;
            LocalDate dt = (LocalDate) f[3];
            if (dt.isBefore(hoje.minusDays(20))) {
                dt = dt.plusYears(1);
            }
            EventoCandidato c = new EventoCandidato();
            c.chaveExterna = chave;
            c.origem = "Calendário Sazonal RF08";
            c.nome = nome;
            c.tipoEvento = (String) f[2];
            c.dataInicio = dt;
            c.dataFim = dt;
            c.localNome = (String) f[4];
            c.bairro = (String) f[5];
            c.cidade = coord.cidade();
            c.uf = coord.uf();
            c.publicoEstimado = (Integer) f[6];
            c.publicoAlvo = (String) f[7];
            lista.add(c);
        }

        return lista;
    }

    private ClimaPrevistoRes estimarClimaParaData(LocalDate data, Map<LocalDate, ClimaDiario> mapaPrev7d) {
        if (mapaPrev7d.containsKey(data)) {
            ClimaDiario c = mapaPrev7d.get(data);
            String cond = c.precipitacaoMm() >= 10.0 ? "CHUVOSO" : (c.temperaturaMedia() >= 29.0 ? "QUENTE" : "AMENO");
            return new ClimaPrevistoRes(c.temperaturaMedia(), c.temperaturaMin(), c.temperaturaMax(),
                    c.precipitacaoMm(), cond, "Previsão Open-Meteo (7 dias)");
        }
        // Climatologia real de Manaus/AM por mês (Dez-Mai = Inverno Amazônico chuvoso; Jun-Nov = Verão quente)
        int mes = data.getMonthValue();
        boolean invernoAmazonico = mes >= 12 || mes <= 5;
        double tempMed = invernoAmazonico ? 27.6 : (mes >= 8 && mes <= 10 ? 32.4 : 30.8);
        double chuva = invernoAmazonico ? 14.5 : (mes == 6 || mes == 7 ? 4.2 : 1.5);
        String cond = chuva >= 10.0 ? "CHUVOSO" : "QUENTE";
        return new ClimaPrevistoRes(tempMed, tempMed - 4.0, tempMed + 3.8, chuva, cond,
                "Tendência Sazonal Manaus/AM (" + data.getMonth().getDisplayName(java.time.format.TextStyle.SHORT, Locale.of("pt", "BR")) + ")");
    }

    private RioPrevistoRes estimarRioParaData(LocalDate data, LocalDate hoje, NivelRioDiario rioAtual) {
        long diff = Math.abs(ChronoUnit.DAYS.between(hoje, data));
        if (diff <= 7 && rioAtual != null && rioAtual.vazaoM3s() > 0) {
            String reg = rioAtual.vazaoM3s() < 2.5 ? "SECA" : (rioAtual.vazaoM3s() > 7.0 ? "CHEIA" : "NORMAL");
            String rec = "SECA".equals(reg) ? "Antecipe compras e priorize fornecedor local (Taxa Seca)"
                    : ("CHEIA".equals(reg) ? "Janela favorável para compras em volume (frete baixo)" : "Fluxo fluvial regular");
            return new RioPrevistoRes(rioAtual.vazaoM3s(), reg, rec, "Telemetria GloFAS Atual");
        }
        int mes = data.getMonthValue();
        if (mes >= 4 && mes <= 7) {
            return new RioPrevistoRes(8.2, "CHEIA", "Período de Cheia: frete fluvial mais barato para estocar antes dos eventos", "Ciclo Hidrológico AM");
        }
        if (mes >= 8 && mes <= 11) {
            return new RioPrevistoRes(2.1, "SECA", "Período de Vazante/Seca: risco de Taxa Seca e atraso logístico — antecipe o pedido", "Ciclo Hidrológico AM");
        }
        return new RioPrevistoRes(5.0, "NORMAL", "Nível em enchente/normalidade; acompanhe fornecedores semanais", "Ciclo Hidrológico AM");
    }

    private String inferirPublicoAlvo(String nome, String tipo, String local) {
        String s = normalizar(nome + " " + tipo + " " + local);
        if (s.contains("parintins") || s.contains("boi") || s.contains("show") || s.contains("festival")
                || s.contains("rock") || s.contains("pagode") || s.contains("samba") || s.contains("carnaval")) {
            return "Jovens, Foliões e Turistas";
        }
        if (s.contains("quaresma") || s.contains("santa") || s.contains("cirio") || s.contains("religioso")) {
            return "Famílias e Público Tradicional";
        }
        if (s.contains("feira") || s.contains("gastronom") || s.contains("natal") || s.contains("sao joao") || s.contains("junin")) {
            return "Famílias e Moradores do Bairro";
        }
        if (s.contains("negocio") || s.contains("work") || s.contains("tech") || s.contains("sebrae") || s.contains("climatico")) {
            return "Empreendedores e Comerciantes";
        }
        return "Famílias e Público Geral";
    }

    private int contarClientesSegmento(List<MapeamentoConsumoCliente> maps, String publicoEvento) {
        String normEv = normalizar(publicoEvento);
        int count = 0;
        for (MapeamentoConsumoCliente m : maps) {
            String pubCli = normalizar(m.getPublicoAlvo());
            if (pubCli.isBlank()) continue;
            for (String tok : normEv.split("[^a-z0-9]+")) {
                if (tok.length() >= 4 && pubCli.contains(tok)) {
                    count++;
                    break;
                }
            }
        }
        return count;
    }

    private List<Map<String, Object>> ranquearProdutosParaEvento(
            List<Produto> produtos,
            Map<Long, ProdEventoHist> histProdutos,
            Map<Long, Double> saldoPorProd,
            Map<Long, Map<String, Object>> melhorFornPorProd,
            Map<String, Object> fornCampeaoGeral,
            EventoCandidato ev,
            ClimaPrevistoRes climaPrev,
            RioPrevistoRes rioPrev,
            String publicoAlvo,
            int clientesSegmento) {

        String normEvCompleto = normalizar(ev.nome + " " + ev.tipoEvento + " " + publicoAlvo + " " + ev.observacoes);
        String normManual = normalizar(ev.produtosIndicadosManual);

        List<Map<String, Object>> recomendados = new ArrayList<>();
        for (Produto p : produtos) {
            ProdEventoHist h = histProdutos.getOrDefault(p.getId(), new ProdEventoHist(p));
            String normProd = normalizar(p.getNome() + " " + (p.getDescricao() != null ? p.getDescricao() : ""));
            List<String> motivos = new ArrayList<>();

            // Pilar 1: Público-Alvo (0 a 25 pts)
            double pPublico = 8.0;
            boolean citadoManual = !normManual.isBlank() && (normManual.contains(normalizar(p.getNome()))
                    || Arrays.stream(normProd.split("\\s+")).anyMatch(w -> w.length() >= 4 && normManual.contains(w)));
            if (citadoManual) {
                pPublico = 25.0;
                motivos.add("Indicado manualmente para o evento");
            } else {
                pPublico += pontuarAfinidadePublico(normProd, normEvCompleto, motivos);
                if (clientesSegmento > 0) {
                    pPublico = Math.min(25.0, pPublico + Math.min(4.0, clientesSegmento * 1.5));
                }
            }

            // Pilar 2: Clima Previsto (0 a 20 pts)
            double pClima = 7.0;
            if ("QUENTE".equals(climaPrev.condicao)) {
                if (h.qtdQuente > h.qtdChuva || isBebidaOuFresco(normProd)) {
                    pClima = 19.0;
                    motivos.add("Alta aderência a clima QUENTE (" + round1(climaPrev.tempMedia) + "°C)");
                }
            } else if ("CHUVOSO".equals(climaPrev.condicao)) {
                if (h.qtdChuva > 0 || isProdutoChuva(normProd)) {
                    pClima = 18.0;
                    motivos.add("Procura elevada ou conforto em período chuvoso");
                } else if (isPerecivelSensivelChuva(normProd)) {
                    pClima = 6.0;
                    motivos.add("Atenção à umidade: compre em lotes menores na chuva");
                }
            } else {
                pClima = 12.0;
            }

            // Pilar 3: Nível dos Rios (0 a 15 pts)
            double pRio = 7.0;
            if ("SECA".equals(rioPrev.regime)) {
                pRio = isEssencialOuSeco(normProd) ? 14.0 : 10.0;
                if (h.qtdSeca > 0) pRio = 15.0;
                motivos.add("Rio em SECA: priorize compra antecipada para evitar Taxa Seca");
            } else if ("CHEIA".equals(rioPrev.regime)) {
                pRio = isNaoPerecivelOuCaixa(normProd) ? 14.0 : 11.0;
                motivos.add("Rio em CHEIA: frete reduzido favorece reforço de estoque");
            }

            // Pilar 4: Padrão de Consumo (0 a 20 pts)
            double pConsumo = Math.min(12.0, h.qtdTotalVendida > 0 ? (4.0 + Math.log1p(h.qtdTotalVendida) * 2.5) : 3.0);
            if (h.qtdEmEventos > 0) {
                pConsumo = Math.min(20.0, pConsumo + 8.0);
                motivos.add("Já teve saída comprovada em dias com eventos");
            }

            // Pilar 5: Padrão de Fornecimento & Estoque (0 a 20 pts)
            double saldoAtual = saldoPorProd.getOrDefault(p.getId(), 0.0);
            Map<String, Object> melhorForn = melhorFornPorProd.getOrDefault(p.getId(), fornCampeaoGeral);
            double scoreForn = melhorForn != null ? asDouble(melhorForn.getOrDefault("scoreForn", melhorForn.get("scoreCustoBeneficio"))) : 50.0;
            double pFornecimento = Math.min(12.0, (scoreForn / 100.0) * 12.0);

            double demandaBase = Math.max(5.0, h.mediaPorDiaComVenda > 0 ? h.mediaPorDiaComVenda * 3.0 : 10.0);
            double fatorEvento = ev.publicoEstimado != null && ev.publicoEstimado >= 10000 ? 1.5 : 1.2;
            double qtdSugerida = Math.max(0.0, Math.ceil((demandaBase * fatorEvento) - saldoAtual));
            if (saldoAtual <= 5.0) {
                pFornecimento = Math.min(20.0, pFornecimento + 8.0);
                motivos.add("Estoque atual baixo (" + round1(saldoAtual) + ") frente à demanda do evento");
            } else {
                pFornecimento = Math.min(20.0, pFornecimento + 4.0);
            }

            double scoreTotal = Math.min(100.0, Math.round(pPublico + pClima + pRio + pConsumo + pFornecimento));
            if (motivos.isEmpty()) {
                motivos.add("Item compatível com o perfil geral e histórico da loja");
            }

            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("idProduto", p.getId());
            rec.put("nomeProduto", p.getNome());
            rec.put("unidade", p.getUm() != null ? p.getUm().getSigla() : "UN");
            rec.put("saldoAtual", round2(saldoAtual));
            rec.put("quantidadeSugerida", round2(qtdSugerida));
            rec.put("scoreRelevancia", (int) scoreTotal);
            rec.put("pilares", Map.of(
                    "publicoAlvo", round1(pPublico),
                    "clima", round1(pClima),
                    "rio", round1(pRio),
                    "consumo", round1(pConsumo),
                    "fornecimento", round1(pFornecimento)
            ));
            rec.put("fornecedorIndicado", melhorForn != null ? String.valueOf(melhorForn.getOrDefault("nomeFornecedor", "A definir")) : "Sem fornecedor cadastrado");
            rec.put("custoBeneficioFornecedor", round1(scoreForn));
            rec.put("motivos", motivos);
            recomendados.add(rec);
        }

        recomendados.sort(Comparator.comparingInt((Map<String, Object> m) -> asInt(m.get("scoreRelevancia"))).reversed());
        return recomendados.size() > 8 ? new ArrayList<>(recomendados.subList(0, 8)) : recomendados;
    }

    private double pontuarAfinidadePublico(String normProd, String normEv, List<String> motivos) {
        double bonus = 4.0;
        if ((normEv.contains("quaresma") || normEv.contains("santa") || normEv.contains("religioso"))
                && (normProd.contains("peixe") || normProd.contains("tambaqui") || normProd.contains("pirarucu") || normProd.contains("ovo") || normProd.contains("farinha"))) {
            bonus = 16.0;
            motivos.add("Produto típico da Quaresma / Semana Santa");
        } else if ((normEv.contains("parintins") || normEv.contains("boi") || normEv.contains("carnaval") || normEv.contains("reveillon") || normEv.contains("jovens") || normEv.contains("foli"))
                && (normProd.contains("agua") || normProd.contains("cerveja") || normProd.contains("refri") || normProd.contains("gelo") || normProd.contains("descart") || normProd.contains("salgad"))) {
            bonus = 16.0;
            motivos.add("Alta procura em festivais e público de eventos");
        } else if ((normEv.contains("sao joao") || normEv.contains("junin"))
                && (normProd.contains("milho") || normProd.contains("canjica") || normProd.contains("coco") || normProd.contains("amendoim") || normProd.contains("bebida"))) {
            bonus = 15.0;
            motivos.add("Item tradicional de festas juninas");
        } else if ((normEv.contains("famil") || normEv.contains("feira") || normEv.contains("natal"))
                && (normProd.contains("ovo") || normProd.contains("frango") || normProd.contains("arroz") || normProd.contains("acai") || normProd.contains("fruta") || normProd.contains("panet"))) {
            bonus = 13.0;
            motivos.add("Item de cesta familiar e fluxo de feira");
        }
        return bonus;
    }

    private List<Map<String, Object>> montarAlertasTresEtapas(
            LocalDate hoje, ClimaDiario climaHoje, NivelRioDiario rioHoje,
            String statusClimaHoje, String statusRioHoje, LocalDate proxQuinto,
            EixoAcc quintoDiaAcc, EixoAcc climaQuente, EixoAcc chuvaForte,
            EixoAcc rioSeca, EixoAcc diaEventoAcc, double mediaGeralDia) {

        List<Map<String, Object>> lista = new ArrayList<>();
        long diasQuinto = ChronoUnit.DAYS.between(hoje, proxQuinto);

        // 1. Clima
        if ("QUENTE".equals(statusClimaHoje)) {
            lista.add(Map.of(
                    "titulo", "Calor Intenso (" + round1(climaHoje.temperaturaMedia()) + "°C)",
                    "severidade", "warn",
                    "oQueAconteceu", "Temperatura média hoje em " + round1(climaHoje.temperaturaMedia()) + "°C.",
                    "porQueImporta", climaQuente.vendas > 0
                            ? "Dias quentes geram média de " + moedaBr(climaQuente.mediaPorDia()) + "/dia e elevam saída de bebidas/frescos."
                            : "Calor acima de 29°C costuma acelerar bebidas e aumentar risco de perecíveis sem refrigeração.",
                    "oQueFazer", "Reforçar estoque de bebidas, gelo e itens frescos; checar validade dos lotes FIFO."
            ));
        } else if ("CHUVOSO".equals(statusClimaHoje)) {
            lista.add(Map.of(
                    "titulo", "Dia Chuvoso (" + round1(climaHoje.precipitacaoMm()) + " mm)",
                    "severidade", "info",
                    "oQueAconteceu", "Precipitação registrada de " + round1(climaHoje.precipitacaoMm()) + " mm.",
                    "porQueImporta", "Chuva reduz circulação presencial, mas aumenta perdas de itens sensíveis à umidade.",
                    "oQueFazer", "Reduzir pedidos de perecíveis de giro rápido e focar em entregas/itens essenciais."
            ));
        }

        // 2. Rio
        if ("SECA".equals(statusRioHoje)) {
            lista.add(Map.of(
                    "titulo", "Alerta Hidrológico: Rio em SECA (" + round2(rioHoje.vazaoM3s()) + " m³/s)",
                    "severidade", "danger",
                    "oQueAconteceu", "Vazão fluvial abaixo de 2,5 m³/s indica regime de seca / vazante.",
                    "porQueImporta", "Fretes sobem (Taxa Seca) e barcos atrasam. Produtos de fornecedor único correm risco de falta.",
                    "oQueFazer", "Antecipar compras de não-perecíveis e acionar fornecedores locais com menor custo de frete."
            ));
        } else if ("CHEIA".equals(statusRioHoje)) {
            lista.add(Map.of(
                    "titulo", "Janela Logística: Rio em CHEIA (" + round2(rioHoje.vazaoM3s()) + " m³/s)",
                    "severidade", "ok",
                    "oQueAconteceu", "Vazão acima de 7,0 m³/s confirma janela favorável de navegação.",
                    "porQueImporta", "Frete fluvial fica mais barato — historicamente a melhor janela para comprar em volume.",
                    "oQueFazer", "Negociar lotes maiores com o fornecedor melhor colocado no ranking de custo-benefício."
            ));
        }

        // 3. 5º Dia Útil
        if (diasQuinto >= 0 && diasQuinto <= 5) {
            lista.add(Map.of(
                    "titulo", "Proximidade do 5º Dia Útil (" + proxQuinto.format(FMT_BR) + ")",
                    "severidade", "ok",
                    "oQueAconteceu", diasQuinto == 0 ? "Hoje é o 5º dia útil do mês." : "Faltam " + diasQuinto + " dia(s) para o 5º dia útil.",
                    "porQueImporta", quintoDiaAcc.vendas > 0
                            ? "Histórico mostra média de " + moedaBr(quintoDiaAcc.mediaPorDia()) + "/dia no 5º dia útil."
                            : "Entrada de salários gera pico de abastecimento nos mercadinhos e distribuidoras.",
                    "oQueFazer", "Garantir prateleira cheia dos produtos de Giro Alto antes do pagamento salarial."
            ));
        }

        // 4. Eventos
        if (diaEventoAcc.vendas > 0 && mediaGeralDia > 0) {
            double lift = ((diaEventoAcc.mediaPorDia() - mediaGeralDia) / mediaGeralDia) * 100.0;
            lista.add(Map.of(
                    "titulo", "Impacto Histórico de Eventos Regionais",
                    "severidade", lift >= 0 ? "ok" : "info",
                    "oQueAconteceu", diaEventoAcc.vendas + " venda(s) registradas em datas com eventos ativos.",
                    "porQueImporta", String.format(Locale.US, "Média diária em eventos: %s (%+.1f%% vs média geral).", moedaBr(diaEventoAcc.mediaPorDia()), lift),
                    "oQueFazer", "Abrir a aba 'Mapeamento de Eventos' para conferir os produtos recomendados para o próximo evento."
            ));
        }

        if (lista.isEmpty()) {
            lista.add(Map.of(
                    "titulo", "Operação Estável Hoje",
                    "severidade", "info",
                    "oQueAconteceu", "Clima em " + round1(climaHoje.temperaturaMedia()) + "°C e rio estável (" + round2(rioHoje.vazaoM3s()) + " m³/s).",
                    "porQueImporta", "Sem anomalias climáticas ou de transporte no momento.",
                    "oQueFazer", "Acompanhar os padrões de consumo e repor itens de Giro Alto via FIFO."
            ));
        }
        return lista;
    }

    // ==================== ESTRUTURAS INTERNAS DE ACUMULAÇÃO ====================

    private static class ProdConsumoAcc {
        final Long id;
        final String nome;
        final String unidade;
        double quantidade = 0;
        double faturamento = 0;
        int ocorrencias = 0;
        double qtdQuente = 0, qtdChuva = 0, qtdAmeno = 0;
        double fatQuente = 0, fatChuva = 0, fatAmeno = 0;
        final Map<YearMonth, Double> serieMensal = new TreeMap<>();

        ProdConsumoAcc(Long id, String nome, String unidade) {
            this.id = id;
            this.nome = nome;
            this.unidade = unidade;
        }

        void registrarItem(double q, double sub, VinculoFatorExternoNota vf) {
            quantidade += q;
            faturamento += sub;
            ocorrencias++;
            if (vf != null) {
                if (vf.getClimaRegistrado().data() != null) {
                    serieMensal.merge(YearMonth.from(vf.getClimaRegistrado().data()), sub, Double::sum);
                }
                if (vf.getClimaRegistrado().precipitacaoMm() > 10.0) {
                    qtdChuva += q;
                    fatChuva += sub;
                } else if (vf.getClimaRegistrado().temperaturaMedia() >= 29.0) {
                    qtdQuente += q;
                    fatQuente += sub;
                } else {
                    qtdAmeno += q;
                    fatAmeno += sub;
                }
            }
        }

        Map<String, Object> toDto(String padrao, double mediaFatLoja, double fatTotalLoja) {
            String melhorClima = "Estável";
            if (qtdQuente >= qtdChuva && qtdQuente > qtdAmeno) melhorClima = "Quente";
            else if (qtdChuva > qtdQuente && qtdChuva > qtdAmeno) melhorClima = "Chuvoso";
            double pctDaMedia = mediaFatLoja > 0 ? (faturamento / mediaFatLoja) * 100.0 : 0.0;
            double diffMediaPct = mediaFatLoja > 0 ? ((faturamento - mediaFatLoja) / mediaFatLoja) * 100.0 : 0.0;
            double partLojaPct = fatTotalLoja > 0 ? (faturamento / fatTotalLoja) * 100.0 : 0.0;
            String rotuloHumano = switch (padrao) {
                case "ALTA" -> "Giro Alto (Acima da Media)";
                case "MEDIA" -> "Giro Estavel (Na Media)";
                default -> "Giro Lento (Abaixo da Media)";
            };
            String explicacaoCalculo = String.format(Locale.forLanguageTag("pt-BR"),
                    "Faturou R$ %,.2f em %d venda(s), equivalente a %.0f%% da media dos produtos (R$ %,.2f) e %.1f%% do faturamento total.",
                    faturamento, ocorrencias, pctDaMedia, mediaFatLoja, partLojaPct);

            List<Map<String, Object>> serieDto = serieMensal.entrySet().stream()
                    .map(e -> Map.<String, Object>of("mes", e.getKey().toString(), "valor", round2(e.getValue())))
                    .toList();

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("idProduto", id);
            m.put("nome", nome);
            m.put("unidade", unidade);
            m.put("quantidade", round2(quantidade));
            m.put("faturamento", round2(faturamento));
            m.put("ocorrencias", ocorrencias);
            m.put("ticketMedioItem", ocorrencias > 0 ? round2(faturamento / ocorrencias) : 0.0);
            m.put("melhorClima", melhorClima);
            m.put("padrao", padrao);
            m.put("rotuloPadrao", rotuloHumano);
            m.put("mediaReferenciaLoja", round2(mediaFatLoja));
            m.put("pctDaMediaLoja", round1(pctDaMedia));
            m.put("diferencaMediaPct", round1(diffMediaPct));
            m.put("participacaoTotalPct", round1(partLojaPct));
            m.put("explicacaoCalculo", explicacaoCalculo);
            m.put("porClima", List.of(
                    Map.of("clima", "Calor (>=29C)", "quantidade", round2(qtdQuente), "faturamento", round2(fatQuente)),
                    Map.of("clima", "Estavel/Ameno", "quantidade", round2(qtdAmeno), "faturamento", round2(fatAmeno)),
                    Map.of("clima", "Chuva Forte", "quantidade", round2(qtdChuva), "faturamento", round2(fatChuva))
            ));
            m.put("serieMensal", serieDto);
            return m;
        }
    }

    private static class ClienteConsumoAcc {
        final Long id;
        final String nome;
        final String documento;
        int totalCompras = 0;
        double quantidadeItens = 0;
        double totalGasto = 0;
        LocalDate primeiraCompra = null;
        LocalDate ultimaCompra = null;
        final Set<LocalDate> datasUnicas = new TreeSet<>();
        final int[] comprasDow = new int[7];
        final Map<Long, double[]> prodQtdVal = new HashMap<>();
        final Map<Long, String> prodNomes = new HashMap<>();
        final Map<YearMonth, Double> serieMensal = new TreeMap<>();
        final List<Map<String, Object>> ultimasNotas = new ArrayList<>();

        double gastoDiaUtil = 0, gastoQuintoDiaUtil = 0, gastoFds = 0;
        double gastoCalor = 0, gastoChuva = 0, gastoEstavel = 0;
        double gastoRioSeca = 0, gastoRioCheia = 0, gastoEventos = 0;

        ClienteConsumoAcc(Pessoa p) {
            this.id = p.getId();
            this.nome = p.getNome();
            if (p instanceof PessoaFisica pf && pf.getCpf() != null) this.documento = pf.getCpf();
            else if (p instanceof PessoaJuridica pj && pj.getCnpj() != null) this.documento = pj.getCnpj();
            else this.documento = "-";
        }

        void registrarVenda(NotaVenda nv, LocalDate dt, double val, boolean util, boolean quinto) {
            totalCompras++;
            totalGasto += val;
            datasUnicas.add(dt);
            if (primeiraCompra == null || dt.isBefore(primeiraCompra)) primeiraCompra = dt;
            if (ultimaCompra == null || dt.isAfter(ultimaCompra)) ultimaCompra = dt;
            comprasDow[dt.getDayOfWeek().getValue() - 1]++;
            serieMensal.merge(YearMonth.from(dt), val, Double::sum);

            if (quinto) gastoQuintoDiaUtil += val;
            else if (util) gastoDiaUtil += val;
            else gastoFds += val;

            VinculoFatorExternoNota vf = nv.getVinculoFatorExterno();
            if (vf != null) {
                double t = vf.getClimaRegistrado().temperaturaMedia();
                double ch = vf.getClimaRegistrado().precipitacaoMm();
                double vz = vf.getNivelRioRegistrado().vazaoM3s();
                if (ch > 10.0) gastoChuva += val;
                else if (t >= 29.0) gastoCalor += val;
                else gastoEstavel += val;
                if (vz < 2.5) gastoRioSeca += val;
                else if (vz > 7.0) gastoRioCheia += val;
                if (vf.getTotalEventosAtivos() > 0) gastoEventos += val;
            }
            if (ultimasNotas.size() < 6) {
                ultimasNotas.add(Map.of(
                        "idNota", nv.getId() != null ? nv.getId() : 0L,
                        "data", dt.format(FMT_BR),
                        "valor", round2(val)
                ));
            }
        }

        void registrarProduto(Long idProd, String nomeProd, double q, double v) {
            quantidadeItens += q;
            prodNomes.put(idProd, nomeProd);
            double[] arr = prodQtdVal.computeIfAbsent(idProd, k -> new double[2]);
            arr[0] += q;
            arr[1] += v;
        }

        Map<String, Object> toDto(String padraoCalc, String padraoEfetivo, MapeamentoConsumoCliente map) {
            double ticket = totalCompras > 0 ? totalGasto / totalCompras : 0.0;
            double freqDias = 0.0;
            if (datasUnicas.size() > 1 && primeiraCompra != null && ultimaCompra != null) {
                freqDias = (double) ChronoUnit.DAYS.between(primeiraCompra, ultimaCompra) / Math.max(1, datasUnicas.size() - 1);
            }
            long diasSem = ultimaCompra != null ? ChronoUnit.DAYS.between(ultimaCompra, LocalDate.now()) : -1;
            int idxMelhor = 0;
            for (int i = 1; i < 7; i++) {
                if (comprasDow[i] > comprasDow[idxMelhor]) idxMelhor = i;
            }
            String melhorDow = totalCompras > 0 ? DIAS_SEMANA_PT[idxMelhor] : "-";

            List<Map<String, Object>> topProds = prodQtdVal.entrySet().stream()
                    .sorted((a, b) -> Double.compare(b.getValue()[1], a.getValue()[1]))
                    .limit(5)
                    .map(e -> {
                        Map<String, Object> pm = new LinkedHashMap<>();
                        pm.put("idProduto", e.getKey());
                        pm.put("produto", prodNomes.getOrDefault(e.getKey(), "Produto"));
                        pm.put("quantidade", round2(e.getValue()[0]));
                        pm.put("valor", round2(e.getValue()[1]));
                        return pm;
                    }).toList();

            List<Map<String, Object>> serieDto = serieMensal.entrySet().stream()
                    .map(e -> Map.<String, Object>of("mes", e.getKey().toString(), "valor", round2(e.getValue())))
                    .toList();

            Map<String, Object> mapDto = new LinkedHashMap<>();
            mapDto.put("publicoAlvo", map != null ? nzStr(map.getPublicoAlvo(), "Geral / Bairro") : "Geral / Bairro");
            mapDto.put("faixaManual", map != null ? nzStr(map.getFaixaManual(), "AUTO") : "AUTO");
            mapDto.put("produtosPreferidos", map != null ? nzStr(map.getProdutosPreferidos(), "") : "");
            mapDto.put("sensibilidadeClima", map != null ? nzStr(map.getSensibilidadeClima(), "AUTO") : "AUTO");
            mapDto.put("sensibilidadeRio", map != null ? nzStr(map.getSensibilidadeRio(), "AUTO") : "AUTO");
            mapDto.put("diasPreferidos", map != null ? nzStr(map.getDiasPreferidos(), "") : "");
            mapDto.put("observacoes", map != null ? nzStr(map.getObservacoes(), "") : "");

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("idCliente", id);
            out.put("nome", nome);
            out.put("documento", documento);
            out.put("totalCompras", totalCompras);
            out.put("quantidadeItens", round2(quantidadeItens));
            out.put("totalGasto", round2(totalGasto));
            out.put("ticketMedio", round2(ticket));
            out.put("frequenciaMediaDias", round1(freqDias));
            out.put("ultimaCompra", ultimaCompra != null ? ultimaCompra.format(FMT_BR) : "Sem compras");
            out.put("diasSemComprar", diasSem);
            out.put("padraoCalculado", padraoCalc);
            out.put("padraoEfetivo", padraoEfetivo);
            out.put("publicoAlvo", mapDto.get("publicoAlvo"));
            out.put("melhorDiaSemana", melhorDow);
            out.put("topProdutos", topProds);
            out.put("ultimasNotas", ultimasNotas);
            out.put("serieMensal", serieDto);
            out.put("perfilContexto", Map.of(
                    "diaUtilComum", round2(gastoDiaUtil),
                    "quintoDiaUtil", round2(gastoQuintoDiaUtil),
                    "fimSemanaFeriado", round2(gastoFds),
                    "calor", round2(gastoCalor),
                    "chuva", round2(gastoChuva),
                    "estavel", round2(gastoEstavel),
                    "rioSeca", round2(gastoRioSeca),
                    "rioCheia", round2(gastoRioCheia),
                    "eventos", round2(gastoEventos)
            ));
            out.put("mapeamento", mapDto);
            return out;
        }
    }

    private static class PrecoPonto {
        final LocalDate data;
        final double custoUnitario;
        final String regimeRio;
        final String clima;

        PrecoPonto(LocalDate data, double custoUnitario, String regimeRio, String clima) {
            this.data = data;
            this.custoUnitario = custoUnitario;
            this.regimeRio = regimeRio;
            this.clima = clima;
        }
    }

    private static class ProdutoPrecoAcc {
        final Long idProduto;
        final String nomeProduto;
        double somaQtd = 0;
        double somaCustoQtd = 0;
        double menorCusto = Double.MAX_VALUE;
        double maiorCusto = 0;
        double somaCheia = 0; int cntCheia = 0;
        double somaSeca = 0; int cntSeca = 0;
        double somaNormal = 0; int cntNormal = 0;
        final List<PrecoPonto> historico = new ArrayList<>();

        ProdutoPrecoAcc(Long idProduto, String nomeProduto) {
            this.idProduto = idProduto;
            this.nomeProduto = nomeProduto;
        }

        void registrar(LocalDate dt, double custoUnit, double qtd, VinculoFatorExternoNota vf) {
            somaQtd += qtd;
            somaCustoQtd += (custoUnit * qtd);
            if (custoUnit > 0 && custoUnit < menorCusto) menorCusto = custoUnit;
            if (custoUnit > maiorCusto) maiorCusto = custoUnit;

            String regimeRio = "NORMAL";
            String clima = "ESTAVEL";
            if (vf != null) {
                double vz = vf.getNivelRioRegistrado().vazaoM3s();
                if (vz < 2.5) { regimeRio = "SECA"; somaSeca += custoUnit; cntSeca++; }
                else if (vz > 7.0) { regimeRio = "CHEIA"; somaCheia += custoUnit; cntCheia++; }
                else { somaNormal += custoUnit; cntNormal++; }
                if (vf.getClimaRegistrado().precipitacaoMm() > 10.0) clima = "CHUVOSO";
                else if (vf.getClimaRegistrado().temperaturaMedia() >= 29.0) clima = "QUENTE";
            } else {
                somaNormal += custoUnit;
                cntNormal++;
            }
            historico.add(new PrecoPonto(dt, custoUnit, regimeRio, clima));
        }

        double custoMedioPonderado() {
            return somaQtd > 0 ? somaCustoQtd / somaQtd : 0.0;
        }

        double variacaoPct() {
            double min = menorCusto == Double.MAX_VALUE ? 0 : menorCusto;
            return min > 0 ? ((maiorCusto - min) / min) * 100.0 : 0.0;
        }

        String tendencia() {
            if (historico.size() < 2) return "ESTAVEL";
            historico.sort(Comparator.comparing(p -> p.data));
            double primeiro = historico.get(0).custoUnitario;
            double ultimo = historico.get(historico.size() - 1).custoUnitario;
            if (primeiro <= 0) return "ESTAVEL";
            double var = ((ultimo - primeiro) / primeiro) * 100.0;
            if (var >= 5.0) return "SUBINDO";
            if (var <= -5.0) return "CAINDO";
            return "ESTAVEL";
        }
    }

    private record ProdFornLinha(
            Long idFornecedor,
            String nomeFornecedor,
            Long idProduto,
            String nomeProduto,
            double custoMedio,
            double menorCusto,
            double maiorCusto,
            double variacaoPct,
            String tendencia,
            double custoCheia,
            double custoSeca,
            double scoreQualidade,
            double scoreForn
    ) {
        Map<String, Object> toDto() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("idFornecedor", idFornecedor);
            m.put("nomeFornecedor", nomeFornecedor);
            m.put("custoMedio", round2(custoMedio));
            m.put("menorCusto", round2(menorCusto));
            m.put("maiorCusto", round2(maiorCusto));
            m.put("variacaoPct", round1(variacaoPct));
            m.put("tendencia", tendencia);
            m.put("custoCheia", round2(custoCheia));
            m.put("custoSeca", round2(custoSeca));
            m.put("scoreQualidade", round1(scoreQualidade));
            m.put("scoreCustoBeneficio", round1(scoreForn));
            return m;
        }
    }

    private static class FornecedorAcc {
        final Long id;
        final String nome;
        final String documento;
        int totalNotasCompra = 0;
        int totalLotes = 0;
        double quantidadeComprada = 0;
        double totalInvestido = 0;
        final List<LocalDate> datasCompra = new ArrayList<>();

        double quantidadeVendidaDosLotes = 0;
        double receitaGeradaVendas = 0;
        double cmvVendidoDosLotes = 0;
        double lucroBrutoGerado = 0;

        int totalPerdas = 0;
        int totalDevolucoes = 0;
        double qtdPerdida = 0;
        double valorPerdido = 0;
        double qtdPerdaPrematura = 0;
        double qtdRessarcidaAbatida = 0;
        double somaDiasValidade = 0;
        int contValidade = 0;
        int lotesParadosCount = 0;
        double qtdParadaEstoque = 0;
        double somaDiasParado = 0;

        final Map<Long, ProdutoPrecoAcc> precosPorProduto = new LinkedHashMap<>();

        FornecedorAcc(Pessoa p) {
            this.id = p.getId();
            this.nome = p.getNome();
            if (p instanceof PessoaJuridica pj && pj.getCnpj() != null) this.documento = pj.getCnpj();
            else if (p instanceof PessoaFisica pf && pf.getCpf() != null) this.documento = pf.getCpf();
            else this.documento = "-";
        }

        void registrarPrecoProduto(Produto prod, LocalDate dt, double custoUnit, double qtd, VinculoFatorExternoNota vf) {
            ProdutoPrecoAcc acc = precosPorProduto.computeIfAbsent(prod.getId(), k -> new ProdutoPrecoAcc(prod.getId(), prod.getNome()));
            acc.registrar(dt, custoUnit, qtd, vf);
        }

        Map<String, Object> finalizarDto(
                Map<Long, Double> menorCustoMercado,
                double mediaInvestidoGeral,
                Map<Long, List<ProdFornLinha>> linhasPorProduto) {

            double margemPct = cmvVendidoDosLotes > 0
                    ? (lucroBrutoGerado / cmvVendidoDosLotes) * 100.0
                    : (totalInvestido > 0 && receitaGeradaVendas > 0 ? ((receitaGeradaVendas - totalInvestido) / totalInvestido) * 100.0 : 0.0);
            String faixaMargem = margemPct >= 30.0 ? "VERDE" : (margemPct >= 15.0 ? "AMARELO" : "VERMELHO");
            double taxaGiroPct = quantidadeComprada > 0 ? Math.min(100.0, (quantidadeVendidaDosLotes / quantidadeComprada) * 100.0) : 0.0;
            double taxaPerdaPct = quantidadeComprada > 0 ? Math.min(100.0, (qtdPerdida / quantidadeComprada) * 100.0) : 0.0;
            double taxaParadoPct = quantidadeComprada > 0 ? Math.min(100.0, (qtdParadaEstoque / quantidadeComprada) * 100.0) : 0.0;
            double diasMedioParado = lotesParadosCount > 0 ? (somaDiasParado / lotesParadosCount) : 0.0;
            double taxaRessarcimentoPct = qtdPerdaPrematura > 0 ? Math.min(100.0, (qtdRessarcidaAbatida / qtdPerdaPrematura) * 100.0) : 100.0;
            double durabilidadeMedia = contValidade > 0 ? (somaDiasValidade / contValidade) : 0.0;

            // Lotes parados / encalhados reduzem o score de qualidade comercial (correlacionado a aceitacao/qualidade percebida)
            double penalidadeParado = (taxaParadoPct * 0.35) + Math.min(12.0, diasMedioParado * 0.15);
            double scoreQualidade = Math.max(0.0, Math.min(100.0,
                    100.0 - (taxaPerdaPct * 1.6) - (totalDevolucoes * 3.5) - penalidadeParado
                            + (qtdPerdaPrematura > 0 && taxaRessarcimentoPct >= 80.0 ? 5.0 : 0.0)));

            // Competitividade de preço comparada ao menor custo de mercado nos mesmos produtos
            double somaRatioPreco = 0;
            int cntPreco = 0;
            double somaVolatilidade = 0;
            double somaCheia = 0; int cntCheia = 0;
            double somaSeca = 0; int cntSeca = 0;

            List<Map<String, Object>> flutuacaoProdutos = new ArrayList<>();
            List<Map<String, Object>> seriePrecos = new ArrayList<>();

            for (ProdutoPrecoAcc ppa : precosPorProduto.values()) {
                double cmp = ppa.custoMedioPonderado();
                double menorMerc = menorCustoMercado.getOrDefault(ppa.idProduto, cmp);
                if (cmp > 0 && menorMerc > 0) {
                    somaRatioPreco += Math.min(1.0, menorMerc / cmp);
                    cntPreco++;
                }
                double varPct = ppa.variacaoPct();
                somaVolatilidade += varPct;
                if (ppa.cntCheia > 0) { somaCheia += ppa.somaCheia / ppa.cntCheia; cntCheia++; }
                if (ppa.cntSeca > 0) { somaSeca += ppa.somaSeca / ppa.cntSeca; cntSeca++; }

                double minC = ppa.menorCusto == Double.MAX_VALUE ? 0 : ppa.menorCusto;
                Map<String, Object> fp = new LinkedHashMap<>();
                fp.put("idProduto", ppa.idProduto);
                fp.put("nomeProduto", ppa.nomeProduto);
                fp.put("custoMedio", round2(cmp));
                fp.put("menorCusto", round2(minC));
                fp.put("maiorCusto", round2(ppa.maiorCusto));
                fp.put("variacaoPct", round1(varPct));
                fp.put("tendencia", ppa.tendencia());
                flutuacaoProdutos.add(fp);

                for (PrecoPonto pt : ppa.historico) {
                    if (seriePrecos.size() < 48) {
                        seriePrecos.add(Map.of(
                                "data", pt.data.toString(),
                                "dataBr", pt.data.format(FMT_BR),
                                "idProduto", ppa.idProduto,
                                "produto", ppa.nomeProduto,
                                "custo", round2(pt.custoUnitario),
                                "rio", pt.regimeRio
                        ));
                    }
                }
            }
            seriePrecos.sort(Comparator.comparing(m -> String.valueOf(m.get("data"))));

            double scorePreco = cntPreco > 0 ? (somaRatioPreco / cntPreco) * 100.0 : 50.0;
            double volatilidadeMedia = !precosPorProduto.isEmpty() ? (somaVolatilidade / precosPorProduto.size()) : 0.0;
            double scoreEstabilidade = Math.max(0.0, 100.0 - Math.min(100.0, volatilidadeMedia * 1.5));
            double scoreLucroGiro = Math.min(100.0, Math.max(0.0, (Math.max(0.0, Math.min(60.0, margemPct)) / 60.0) * 60.0 + (taxaGiroPct * 0.40)));
            double scoreRegularidade = totalNotasCompra >= 3 ? 100.0 : (totalNotasCompra == 2 ? 75.0 : (totalNotasCompra == 1 ? 50.0 : 0.0));

            double scoreCustoBeneficio = (scorePreco * 0.35)
                    + (scoreQualidade * 0.25)
                    + (scoreLucroGiro * 0.20)
                    + (scoreEstabilidade * 0.10)
                    + (scoreRegularidade * 0.10);
            scoreCustoBeneficio = Math.max(0.0, Math.min(100.0, scoreCustoBeneficio));

            String classificacao = scoreCustoBeneficio >= 80.0 ? "EXCELENTE"
                    : (scoreCustoBeneficio >= 65.0 ? "BOM" : (scoreCustoBeneficio >= 45.0 ? "REGULAR" : "ATENCAO"));

            double mediaCheia = cntCheia > 0 ? somaCheia / cntCheia : 0;
            double mediaSeca = cntSeca > 0 ? somaSeca / cntSeca : 0;
            String janelaIdeal = "QUALQUER";
            if (mediaCheia > 0 && mediaSeca > 0) {
                janelaIdeal = mediaCheia <= mediaSeca ? "CHEIA" : "SECA";
            }

            List<String> razoes = new ArrayList<>();
            razoes.add(String.format(Locale.US, "Competitividade de preco: %.0f/100 (volatilidade media de %.1f%%)", scorePreco, volatilidadeMedia));
            razoes.add(String.format(Locale.US, "Qualidade e aceitacao dos lotes: %.0f/100 (perdas: %.1f%%, lotes parados: %.1f%% em %d lote(s))",
                    scoreQualidade, taxaPerdaPct, taxaParadoPct, lotesParadosCount));
            razoes.add(String.format(Locale.US, "Retorno FIFO real: margem de %.1f%% com giro efetivo de %.0f%% dos lotes comprados", margemPct, taxaGiroPct));
            if (mediaCheia > 0 && mediaSeca > 0) {
                razoes.add(String.format(Locale.US, "Custo na Cheia %s vs Seca %s -> melhor janela: %s", moedaBr(mediaCheia), moedaBr(mediaSeca), janelaIdeal));
            }

            // Registra nas linhas comparativas por produto
            for (ProdutoPrecoAcc ppa : precosPorProduto.values()) {
                double minC = ppa.menorCusto == Double.MAX_VALUE ? 0 : ppa.menorCusto;
                linhasPorProduto.computeIfAbsent(ppa.idProduto, k -> new ArrayList<>())
                        .add(new ProdFornLinha(
                                id, nome, ppa.idProduto, ppa.nomeProduto,
                                ppa.custoMedioPonderado(), minC, ppa.maiorCusto, ppa.variacaoPct(), ppa.tendencia(),
                                ppa.cntCheia > 0 ? ppa.somaCheia / ppa.cntCheia : 0,
                                ppa.cntSeca > 0 ? ppa.somaSeca / ppa.cntSeca : 0,
                                scoreQualidade, scoreCustoBeneficio
                        ));
            }

            double intervaloReposicao = 0;
            if (datasCompra.size() > 1) {
                Collections.sort(datasCompra);
                long span = ChronoUnit.DAYS.between(datasCompra.get(0), datasCompra.get(datasCompra.size() - 1));
                intervaloReposicao = (double) span / (datasCompra.size() - 1);
            }
            String padraoFornecimento = classificarFaixa(totalInvestido, mediaInvestidoGeral);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("idFornecedor", id);
            out.put("nomeFornecedor", nome);
            out.put("documento", documento);
            out.put("totalNotasCompra", totalNotasCompra);
            out.put("totalLotes", totalLotes);
            out.put("quantidadeComprada", round2(quantidadeComprada));
            out.put("totalInvestido", round2(totalInvestido));
            out.put("intervaloMedioReposicaoDias", round1(intervaloReposicao));
            out.put("padraoFornecimento", padraoFornecimento);
            out.put("quantidadeVendidaDosLotes", round2(quantidadeVendidaDosLotes));
            out.put("receitaGeradaVendas", round2(receitaGeradaVendas));
            out.put("lucroBrutoGerado", round2(lucroBrutoGerado));
            out.put("margemLucroPct", round1(margemPct));
            out.put("faixaMargem", faixaMargem);
            out.put("taxaGiroPct", round1(taxaGiroPct));
            out.put("totalPerdas", totalPerdas);
            out.put("totalDevolucoes", totalDevolucoes);
            out.put("qtdPerdida", round2(qtdPerdida));
            out.put("valorPerdido", round2(valorPerdido));
            out.put("taxaPerdaPct", round1(taxaPerdaPct));
            out.put("lotesParados", lotesParadosCount);
            out.put("qtdParadaEstoque", round2(qtdParadaEstoque));
            out.put("taxaParadoPct", round1(taxaParadoPct));
            out.put("diasMedioParado", round1(diasMedioParado));
            out.put("scorePreco", round1(scorePreco));
            out.put("scoreEstabilidade", round1(scoreEstabilidade));
            out.put("scoreLucroGiro", round1(scoreLucroGiro));
            out.put("taxaRessarcimentoPct", round1(taxaRessarcimentoPct));
            out.put("durabilidadeMediaDias", round1(durabilidadeMedia));
            out.put("scoreQualidade", round1(scoreQualidade));
            out.put("volatilidadeMediaPct", round1(volatilidadeMedia));
            out.put("scoreCustoBeneficio", round1(scoreCustoBeneficio));
            out.put("classificacao", classificacao);
            out.put("janelaIdealCompra", janelaIdeal);
            out.put("justificativaPorQue", razoes);
            out.put("resumoPorQue", String.join(" • ", razoes));
            out.put("flutuacaoProdutos", flutuacaoProdutos);
            out.put("seriePrecos", seriePrecos);
            return out;
        }
    }

    private static class EixoAcc {
        final String categoria;
        int vendas = 0;
        double faturamento = 0;
        final Set<LocalDate> dias = new HashSet<>();
        double compras = 0, qtdComprada = 0;
        double valorPerdas = 0;
        int qtdPerdas = 0;
        final Map<String, Double> topProds = new HashMap<>();

        EixoAcc(String categoria) {
            this.categoria = categoria;
        }

        void addVenda(LocalDate dt, double val, List<Item<?>> itens) {
            vendas++;
            faturamento += val;
            dias.add(dt);
            for (Item<?> it : itens) {
                if (it.getProduto() != null) {
                    topProds.merge(it.getProduto().getNome(), nz(it.getQuantidade()), Double::sum);
                }
            }
        }

        void addCompra(double val, double qtd) {
            compras += val;
            qtdComprada += qtd;
        }

        void addPerda(double val) {
            qtdPerdas++;
            valorPerdas += val;
        }

        double mediaPorDia() {
            return !dias.isEmpty() ? faturamento / dias.size() : 0.0;
        }

        Map<String, Object> toDto(double mediaGlobalDia) {
            double medDia = mediaPorDia();
            double ticket = vendas > 0 ? faturamento / vendas : 0.0;
            double lift = mediaGlobalDia > 0 && vendas > 0 ? ((medDia - mediaGlobalDia) / mediaGlobalDia) * 100.0 : 0.0;
            String padrao = vendas == 0 ? "BAIXA" : classificarFaixa(medDia, mediaGlobalDia);
            List<String> tops = topProds.entrySet().stream()
                    .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                    .limit(3)
                    .map(Map.Entry::getKey)
                    .toList();

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("categoria", categoria);
            m.put("dias", dias.size());
            m.put("vendas", vendas);
            m.put("faturamento", round2(faturamento));
            m.put("mediaPorDia", round2(medDia));
            m.put("ticketMedio", round2(ticket));
            m.put("liftPct", round1(lift));
            m.put("padrao", padrao);
            m.put("qtdPerdas", qtdPerdas);
            m.put("valorPerdas", round2(valorPerdas));
            m.put("custoMedioCompraUnit", qtdComprada > 0 ? round2(compras / qtdComprada) : 0.0);
            m.put("topProdutos", tops);
            return m;
        }
    }

    private static class EventoCandidato {
        Long idMapeamento;
        String chaveExterna;
        String origem;
        String nome;
        String tipoEvento = "CULTURAL";
        LocalDate dataInicio = LocalDate.now();
        LocalDate dataFim;
        String localNome = "";
        String bairro = "";
        String cidade = "Manaus";
        String uf = "AM";
        double distanciaKm = -1;
        String url = "";
        String publicoAlvo = "";
        Integer publicoEstimado = 500;
        String produtosIndicadosManual = "";
        String observacoes = "";
    }

    private record ClimaPrevistoRes(double tempMedia, double tempMin, double tempMax, double chuvaMm, String condicao, String fonte) {
        Map<String, Object> toDto() {
            return Map.of(
                    "tempMedia", round1(tempMedia),
                    "tempMin", round1(tempMin),
                    "tempMax", round1(tempMax),
                    "chuvaMm", round1(chuvaMm),
                    "condicao", condicao,
                    "fonte", fonte
            );
        }
    }

    private record RioPrevistoRes(double vazaoM3s, String regime, String recomendacaoLogistica, String fonte) {
        Map<String, Object> toDto() {
            return Map.of(
                    "vazaoM3s", round2(vazaoM3s),
                    "regime", regime,
                    "recomendacaoLogistica", recomendacaoLogistica,
                    "fonte", fonte
            );
        }
    }

    private static class ProdEventoHist {
        double qtdTotalVendida = 0;
        double qtdQuente = 0, qtdChuva = 0, qtdSeca = 0, qtdEmEventos = 0;
        double mediaPorDiaComVenda = 0;
        final Set<LocalDate> diasVenda = new HashSet<>();

        ProdEventoHist(Produto p) {}

        void registrar(LocalDate dt, double q, VinculoFatorExternoNota vf) {
            qtdTotalVendida += q;
            diasVenda.add(dt);
            if (vf != null) {
                if (vf.getClimaRegistrado().precipitacaoMm() > 10.0) qtdChuva += q;
                else if (vf.getClimaRegistrado().temperaturaMedia() >= 29.0) qtdQuente += q;
                if (vf.getNivelRioRegistrado().vazaoM3s() < 2.5) qtdSeca += q;
                if (vf.getTotalEventosAtivos() > 0) qtdEmEventos += q;
            }
            mediaPorDiaComVenda = !diasVenda.isEmpty() ? qtdTotalVendida / diasVenda.size() : 0.0;
        }
    }

    // ==================== MÉTODOS AUXILIARES ====================

    private Map<Long, ProdEventoHist> calcularHistoricoProdutoParaEventos(List<Produto> produtos, List<Nota> todasNotas) {
        Map<Long, ProdEventoHist> mapa = new HashMap<>();
        for (Produto p : produtos) {
            mapa.put(p.getId(), new ProdEventoHist(p));
        }
        for (Nota n : todasNotas) {
            if (n instanceof NotaVenda nv && nv.getItens() != null) {
                LocalDate dt = nv.getDataGerada() != null ? nv.getDataGerada().toLocalDate() : LocalDate.now();
                for (Item<?> it : nv.getItens()) {
                    if (it.getProduto() != null && it.getProduto().getId() != null) {
                        mapa.computeIfAbsent(it.getProduto().getId(), k -> new ProdEventoHist(it.getProduto()))
                                .registrar(dt, nz(it.getQuantidade()), nv.getVinculoFatorExterno());
                    }
                }
            }
        }
        return mapa;
    }

    private Map<Long, Double> carregarSaldoPorProduto() {
        Map<Long, Double> saldos = new HashMap<>();
        for (Item<? extends Produto> lote : safeList(roteador.estoque().listarTodosLotesComEstoqueValido())) {
            if (lote.getProduto() != null && lote.getProduto().getId() != null) {
                saldos.merge(lote.getProduto().getId(), nz(lote.getQuantidadeDisponivel()), Double::sum);
            }
        }
        return saldos;
    }

    private Long resolverFornecedorPerda(
            NotaPerda np,
            Item<?> ip,
            Map<Long, Long> loteParaFornecedor,
            Map<Long, Long> notaCompraParaFornecedor) {
        if (np.getPessoa() != null && np.getPessoa().getId() != null && np.getPessoa().isFornecedor()) {
            return np.getPessoa().getId();
        }
        if (np.getNotaCompraOrigem() != null && np.getNotaCompraOrigem().getId() != null) {
            Long idF = notaCompraParaFornecedor.get(np.getNotaCompraOrigem().getId());
            if (idF != null) return idF;
            if (np.getNotaCompraOrigem().getPessoa() != null) return np.getNotaCompraOrigem().getPessoa().getId();
        }
        if (ip.getItemOrigem() != null && ip.getItemOrigem().getId() != null) {
            Long idF = loteParaFornecedor.get(ip.getItemOrigem().getId());
            if (idF != null) return idF;
            if (ip.getItemOrigem().getNota() != null && ip.getItemOrigem().getNota().getPessoa() != null) {
                return ip.getItemOrigem().getNota().getPessoa().getId();
            }
        }
        return null;
    }

    private Coordenada obterCoordenadaPadrao() {
        return geoService.obterCoordenadasDispositivo()
                .orElse(new Coordenada(-3.1190, -60.0217, 100.0, "Manaus", "AM", "Centro", ""));
    }

    private boolean isDiaUtilMemo(LocalDate dt, Coordenada coord, Map<LocalDate, Boolean> cache) {
        return cache.computeIfAbsent(dt, d -> calendarioService.isDiaUtil(d, coord));
    }

    private boolean isQuintoDiaUtilMemo(LocalDate dt, Coordenada coord, Map<YearMonth, LocalDate> cache) {
        LocalDate quinto = cache.computeIfAbsent(YearMonth.from(dt), ym -> calendarioService.obterQuintoDiaUtil(ym.getYear(), ym.getMonthValue(), coord));
        return dt.equals(quinto);
    }

    private LocalDate extrairDataTextoOuFuturo(String texto, LocalDate padrao) {
        if (texto == null || texto.isBlank()) return padrao;
        var mIso = java.util.regex.Pattern.compile("(\\d{4}-\\d{2}-\\d{2})").matcher(texto);
        if (mIso.find()) {
            try { return LocalDate.parse(mIso.group(1)); } catch (Exception ignored) {}
        }
        var mBr = java.util.regex.Pattern.compile("(\\d{2}/\\d{2}/\\d{4})").matcher(texto);
        if (mBr.find()) {
            try { return LocalDate.parse(mBr.group(1), FMT_BR); } catch (Exception ignored) {}
        }
        return padrao;
    }

    private static boolean isBebidaOuFresco(String s) {
        return s.contains("agua") || s.contains("cerveja") || s.contains("refri") || s.contains("suco")
                || s.contains("gelo") || s.contains("acai") || s.contains("sorvete") || s.contains("fruta");
    }

    private static boolean isProdutoChuva(String s) {
        return s.contains("guarda") || s.contains("sopa") || s.contains("cafe") || s.contains("capa") || s.contains("pao");
    }

    private static boolean isPerecivelSensivelChuva(String s) {
        return s.contains("pastel") || s.contains("folha") || s.contains("verdura") || s.contains("salgado") || s.contains("fruta");
    }

    private static boolean isEssencialOuSeco(String s) {
        return s.contains("ovo") || s.contains("arroz") || s.contains("feijao") || s.contains("farinha")
                || s.contains("agua") || s.contains("oleo") || s.contains("acucar");
    }

    private static boolean isNaoPerecivelOuCaixa(String s) {
        return s.contains("caixa") || s.contains("cx") || s.contains("fardo") || s.contains("farinha")
                || s.contains("oleo") || s.contains("arroz") || s.contains("feijao") || s.contains("agua") || s.contains("cerveja");
    }

    private static String classificarFaixa(double valor, double mediaReferencia) {
        if (mediaReferencia <= 0) return valor > 0 ? "MEDIA" : "BAIXA";
        if (valor >= mediaReferencia * 1.25) return "ALTA";
        if (valor <= mediaReferencia * 0.75) return "BAIXA";
        return "MEDIA";
    }

    private static double mediaPositivos(Collection<Double> vals) {
        double soma = 0;
        int n = 0;
        for (Double v : vals) {
            if (v != null && v > 0) {
                soma += v;
                n++;
            }
        }
        return n > 0 ? soma / n : 0.0;
    }

    private static double calcularDesvioPadrao(Collection<Double> vals, double media) {
        if (vals == null || vals.isEmpty()) return 0.0;
        double somaSq = 0;
        for (Double v : vals) {
            double d = (v != null ? v : 0.0) - media;
            somaSq += d * d;
        }
        return Math.sqrt(somaSq / vals.size());
    }

    private static String normalizar(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.toLowerCase(Locale.ROOT).trim();
    }

    private static String moedaBr(double v) {
        return String.format(Locale.forLanguageTag("pt-BR"), "R$ %,.2f", v);
    }

    private static double nz(BigDecimal v) {
        return v != null ? v.doubleValue() : 0.0;
    }

    private static String nzStr(String v, String padrao) {
        return (v != null && !v.isBlank()) ? v : padrao;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static <T> List<T> safeList(List<T> l) {
        return l != null ? l : List.of();
    }

    private static Long parseLong(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        try {
            String s = o.toString().trim();
            return s.isEmpty() ? null : Long.parseLong(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static Integer parseIntNullable(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.intValue();
        try {
            String s = o.toString().trim();
            return s.isEmpty() ? null : Integer.parseInt(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static LocalDate parseLocalDate(Object o, LocalDate padrao) {
        if (o == null) return padrao;
        String s = o.toString().trim();
        if (s.isEmpty()) return padrao;
        try { return LocalDate.parse(s); } catch (Exception ignored) {}
        try { return LocalDate.parse(s, FMT_BR); } catch (Exception ignored) {}
        return padrao;
    }

    private static String str(Object o, String padrao) {
        if (o == null) return padrao;
        String s = o.toString().trim();
        return s.isEmpty() ? padrao : s;
    }

    private static String strOrNull(Object o) {
        if (o == null) return null;
        String s = o.toString().trim();
        return s.isEmpty() ? null : s;
    }

    private static double asDouble(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0.0;
    }

    private static int asInt(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    private static long asLong(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }
}
