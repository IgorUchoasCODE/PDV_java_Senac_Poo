package br.com.senac.view.web;

import br.com.senac.controller.RespostaEndpoint;
import br.com.senac.controller.RotaSistema;
import br.com.senac.controller.RoteadorController;
import br.com.senac.integracao.clima.ClimaDiario;
import br.com.senac.integracao.clima.ClimaService;
import br.com.senac.integracao.eventos.EventoSympla;
import br.com.senac.integracao.eventos.SymplaService;
import br.com.senac.integracao.facade.ConsultaIntegracaoFacade;
import br.com.senac.integracao.gemini.GeminiAgenteOperacional;
import br.com.senac.integracao.gemini.GeminiClientService;
import br.com.senac.integracao.gemini.GeminiConfig;
import br.com.senac.integracao.geolocalizacao.Coordenada;
import br.com.senac.integracao.geolocalizacao.GeolocalizacaoService;
import br.com.senac.integracao.ia.BandejaOperacoesContexto;
import br.com.senac.integracao.ia.ConfigIA;
import br.com.senac.integracao.ia.FormatadorSaidaIA;
import br.com.senac.integracao.ia.ItemBandeja;
import br.com.senac.integracao.ia.JapiimOpenWebUiProvedor;
import br.com.senac.integracao.ia.ProvedorIA;
import br.com.senac.integracao.ia.validacao.ValidadorLoteBandeja;
import br.com.senac.integracao.rios.NivelRioDiario;
import br.com.senac.integracao.rios.NivelRioService;
import br.com.senac.repository.dao.BuscaPalavrasParciaisUtil;
import br.com.senac.repository.dao.JPAUtil;
import br.com.senac.repository.dao.produto.ProdutoImagemDAO;
import br.com.senac.service.AnaliseAvancadaDadosService;
import br.com.senac.repository.modal.nota.Item;
import br.com.senac.repository.modal.nota.Nota;
import br.com.senac.repository.modal.nota.NotaCompra;
import br.com.senac.repository.modal.nota.NotaDevolucao;
import br.com.senac.repository.modal.nota.NotaPerda;
import br.com.senac.repository.modal.nota.NotaVenda;
import br.com.senac.repository.modal.pagamento.FormaPagamento;
import br.com.senac.repository.modal.pagamento.NotaPagamento;
import br.com.senac.repository.modal.pagamento.PagamentoAPrazo;
import br.com.senac.repository.modal.pagamento.PagamentoParcelado;
import br.com.senac.repository.modal.pagamento.ParcelaPagamento;
import br.com.senac.repository.modal.pessoa.Pessoa;
import br.com.senac.repository.modal.pessoa.PessoaFisica;
import br.com.senac.repository.modal.pessoa.PessoaJuridica;
import br.com.senac.repository.modal.produto.ConjuntoProduto;
import br.com.senac.repository.modal.produto.LinkProdutoDigital;
import br.com.senac.repository.modal.produto.Produto;
import br.com.senac.repository.modal.produto.ProdutoDigital;
import br.com.senac.repository.modal.produto.ProdutoFisico;
import br.com.senac.repository.modal.produto.ProdutoImagem;
import br.com.senac.repository.modal.produto.Um;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Executors;

/**
 * Servidor Web HTTP Embutido (JDK 21 + Virtual Threads) para a Interface Web Acessivel Sazonalisei (HTML/CSS/JS).
 *
 * <p>Expoe endpoints REST ligados diretamente ao {@link RoteadorController}, {@link GeminiAgenteOperacional},
 * {@link BandejaOperacoesContexto}, {@link SymplaService} e {@link ConsultaIntegracaoFacade}, garantindo
 * paridade total entre acoes na tela e comandos no ChatBot (texto, voz e extracao por foto).</p>
 */
public class SazonaliseiWebServer {

    private static final DateTimeFormatter FMT_DATA_BR = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter FMT_DATA_HORA_BR = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final int portaSolicitada;
    private final GeminiAgenteOperacional agente;
    private final RoteadorController roteador;
    private final ClimaService climaService;
    private final NivelRioService nivelRioService;
    private final SymplaService symplaService;
    private final GeolocalizacaoService geoService;
    private final ConsultaIntegracaoFacade facadeExterno;
    private final AnaliseAvancadaDadosService analiseAvancada;
    private final ObjectMapper om;

    private volatile HttpServer server;
    private volatile String cidadeLoja = "Manaus";
    private volatile String ufLoja = "AM";

    public SazonaliseiWebServer() {
        this(8080);
    }

    public SazonaliseiWebServer(int porta) {
        this(porta, new GeminiAgenteOperacional());
    }

    public SazonaliseiWebServer(int porta, GeminiAgenteOperacional agente) {
        this.portaSolicitada = porta;
        this.agente = agente;
        this.roteador = agente.getRoteadorController();
        this.climaService = new ClimaService();
        this.nivelRioService = new NivelRioService();
        this.symplaService = new SymplaService();
        this.geoService = new GeolocalizacaoService();
        var minC = new br.com.senac.integracao.eventos.MinisterioCulturaService();
        var cal = new br.com.senac.integracao.calendario.CalendarioService();
        this.facadeExterno = new ConsultaIntegracaoFacade(
                climaService,
                nivelRioService,
                symplaService,
                minC,
                cal,
                geoService
        );
        this.analiseAvancada = new AnaliseAvancadaDadosService(
                this.roteador,
                new br.com.senac.repository.dao.analise.MapeamentoAnaliseDAO(),
                climaService,
                nivelRioService,
                cal,
                symplaService,
                minC,
                geoService
        );
        this.om = new ObjectMapper();
    }

    public static void main(String[] args) throws Exception {
        iniciarEAbrirPagina(args);
    }

    /**
     * Inicia o servidor Web (com fallback de porta caso 8080 esteja ocupada), registra shutdown hook
     * e abre automaticamente a pagina no navegador padrao (desative com {@code --no-browser}).
     */
    public static void iniciarEAbrirPagina(String[] args) throws Exception {
        int portaPreferida = 8080;
        boolean abrirNavegador = true;
        if (args != null) {
            for (String arg : args) {
                if ("--no-browser".equalsIgnoreCase(arg)) {
                    abrirNavegador = false;
                } else {
                    try {
                        portaPreferida = Integer.parseInt(arg.trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        SazonaliseiWebServer web = null;
        int[] tentativas = portaPreferida == 8080
                ? new int[]{8080, 8081, 8082, 8083, 8084, 8085, 0}
                : new int[]{portaPreferida, 0};

        IOException ultimoErro = null;
        for (int p : tentativas) {
            SazonaliseiWebServer candidato = new SazonaliseiWebServer(p);
            try {
                candidato.garantirDadosBasicosInicializados();
                candidato.iniciar();
                web = candidato;
                break;
            } catch (java.net.BindException be) {
                ultimoErro = be;
                candidato.parar();
            }
        }
        if (web == null) {
            throw ultimoErro != null ? ultimoErro : new IOException("Nao foi possivel iniciar o servidor HTTP.");
        }

        final SazonaliseiWebServer servidorAtivo = web;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            servidorAtivo.parar();
            br.com.senac.repository.dao.JPAUtil.close();
        }, "SazonaliseiWebShutdown"));

        String urlLocal = "http://localhost:" + web.getPortaAtiva();
        String ip = web.obterIpLocal();
        System.out.println("================================================================================");
        System.out.println(" SAZONALISEI WEB — INTERFACE ACESSIVEL INICIADA");
        System.out.println("================================================================================");
        System.out.println(" Computador: " + urlLocal);
        System.out.println(" Celular (mesmo Wi-Fi): http://" + ip + ":" + web.getPortaAtiva());
        System.out.println(" Pressione Ctrl+C para encerrar.");
        System.out.println("================================================================================");

        if (abrirNavegador) {
            abrirNoNavegador(urlLocal);
        }
        Thread.currentThread().join();
    }

    public static void abrirNoNavegador(String url) {
        try {
            if (java.awt.Desktop.isDesktopSupported()) {
                java.awt.Desktop desktop = java.awt.Desktop.getDesktop();
                if (desktop.isSupported(java.awt.Desktop.Action.BROWSE)) {
                    desktop.browse(java.net.URI.create(url));
                    return;
                }
            }
        } catch (Exception ignored) {
        }
        try {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.contains("win")) {
                new ProcessBuilder("cmd", "/c", "start", "", url).start();
            }
        } catch (Exception e) {
            System.err.println("Abra manualmente no navegador: " + url);
        }
    }

    public void garantirDadosBasicosInicializados() {
        try {
            if (roteador.produtos().listarUnidadesMedida().isEmpty()
                    || roteador.pagamentos().listarFormasPagamentoAtivas().isEmpty()) {
                roteador.executarEndpoint(RotaSistema.SISTEMA_INICIALIZAR_DADOS_PADRAO, Map.of());
            }
        } catch (Exception e) {
            System.err.println("Aviso na carga basica inicial: " + e.getMessage());
        }
    }

    public synchronized void iniciar() throws IOException {
        if (server != null) return;
        server = HttpServer.create(new InetSocketAddress(portaSolicitada), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        server.createContext("/", new EstaticoHandler());
        server.createContext("/api/resumo-inicial", new JsonHandler(this::handleResumoInicial));
        server.createContext("/api/dashboard", new JsonHandler(this::handleDashboard));
        server.createContext("/api/dashboard/explicar-dia", new PostJsonHandler(this::handleExplicarDiaDashboard));
        server.createContext("/api/produtos", new ProdutosHandler());
        server.createContext("/api/imagens/arquivo", new ImagensArquivoHandler());
        server.createContext("/api/unidades", new UnidadesHandler());
        server.createContext("/api/estoque", new JsonHandler(this::handleEstoque));
        server.createContext("/api/lotes", new LotesHandler());
        server.createContext("/api/pdv/interpretar-voz", new PostJsonHandler(this::handleInterpretarVozPdv));
        server.createContext("/api/pdv/assistente-carrinho", new PostJsonHandler(this::handleAssistenteCarrinhoPdv));
        server.createContext("/api/notas", new NotasHandler());
        server.createContext("/api/pessoas", new PessoasHandler());
        server.createContext("/api/financeiro", new JsonHandler(this::handleFinanceiro));
        server.createContext("/api/pagamentos/quitar", new PostJsonHandler(this::handleQuitarPagamento));
        server.createContext("/api/sazonalidade", new JsonHandler(this::handleSazonalidade));
        server.createContext("/api/rota", new PostJsonHandler(this::handleRotaGenerica));

        // Banco de Dados e Analise Avancada de Dados
        server.createContext("/api/banco/status", new JsonHandler(ex -> JPAUtil.getStatusConexaoBanco()));
        server.createContext("/api/banco/config", new PostJsonHandler(this::handleSalvarConfigBanco));
        server.createContext("/api/analise/consumo", new JsonHandler(this::handleAnaliseConsumo));
        server.createContext("/api/analise/clientes/mapear", new PostJsonHandler(this::handleMapearCliente));
        server.createContext("/api/analise/fornecimento", new JsonHandler(this::handleAnaliseFornecimento));
        server.createContext("/api/analise/fatores-externos", new JsonHandler(this::handleAnaliseFatoresExternos));
        server.createContext("/api/analise/eventos-mapeamento", new JsonHandler(this::handleAnaliseEventosMapeamento));
        server.createContext("/api/analise/eventos/mapear", new PostJsonHandler(this::handleMapearEvento));
        server.createContext("/api/analise/eventos", new EventosAnaliseDeleteHandler());

        server.createContext("/api/chat/texto", new PostJsonHandler(this::handleChatTexto));
        server.createContext("/api/chat/audio", new PostJsonHandler(this::handleChatAudio));
        server.createContext("/api/chat/imagem", new PostJsonHandler(this::handleChatImagem));

        server.createContext("/api/bandeja", new BandejaHandler());
        server.createContext("/api/config", new ConfigHandler());

        server.start();
    }

    public synchronized void parar() {
        if (server != null) {
            server.stop(1);
            server = null;
        }
    }

    public int getPortaAtiva() {
        return server != null ? server.getAddress().getPort() : portaSolicitada;
    }

    public RoteadorController getRoteador() {
        return roteador;
    }

    public GeminiAgenteOperacional getAgente() {
        return agente;
    }

    // ==================== DASHBOARD & SAZONALIDADE ====================

    private Map<String, Object> handleDashboard(HttpExchange ex) {
        String q = ex.getRequestURI() != null ? ex.getRequestURI().getRawQuery() : "";
        String periodoParam = extrairQueryParam(q, "periodo", "30d").toLowerCase(Locale.ROOT);
        LocalDate inicioReq = parseLocalDateOpt(extrairQueryParam(q, "inicio", ""));
        LocalDate fimReq = parseLocalDateOpt(extrairQueryParam(q, "fim", ""));
        String filtroClima = extrairQueryParam(q, "clima", "TODOS").toUpperCase(Locale.ROOT);
        String filtroRio = extrairQueryParam(q, "rio", "TODOS").toUpperCase(Locale.ROOT);
        String focoParam = extrairQueryParam(q, "foco", "").toUpperCase(Locale.ROOT);

        LocalDate hoje = LocalDate.now();
        List<Nota> todasNotas = safeList(roteador.notas().listarTodasNotas());
        List<Produto> produtos = safeList(roteador.produtos().listarTodosProdutos());
        List<Pessoa> pessoas = safeList(roteador.pessoas().listarTodasPessoas());
        List<Item<? extends Produto>> lotesValidos = safeList(roteador.estoque().listarTodosLotesComEstoqueValido());
        List<Item<? extends Produto>> lotesProxVenc = safeList(roteador.estoque().consultarLotesProximosAoVencimento(hoje.plusDays(7)));

        LocalDate primeiraDataReg = null;
        LocalDate ultimaDataReg = null;
        for (Nota n : todasNotas) {
            if (n.getDataGerada() == null) continue;
            if (n instanceof NotaVenda || n instanceof NotaPerda) {
                LocalDate d = n.getDataGerada().toLocalDate();
                if (primeiraDataReg == null || d.isBefore(primeiraDataReg)) primeiraDataReg = d;
                if (ultimaDataReg == null || d.isAfter(ultimaDataReg)) ultimaDataReg = d;
            }
        }

        List<Map<String, Object>> atalhosSazonais = calcularAtalhosSazonais(todasNotas, ultimaDataReg);
        String alvoAtalhoId = resolverIdAtalhoPorFiltro(focoParam, filtroClima, filtroRio);
        Map<String, Object> atalhoJump = (inicioReq == null && fimReq == null && alvoAtalhoId != null)
                ? atalhosSazonais.stream().filter(a -> alvoAtalhoId.equals(a.get("id"))).findFirst().orElse(null)
                : null;

        LocalDate dataRefFim;
        LocalDate inicioJanela;
        if (atalhoJump != null) {
            inicioJanela = LocalDate.parse(String.valueOf(atalhoJump.get("inicio")));
            dataRefFim = LocalDate.parse(String.valueOf(atalhoJump.get("fim")));
        } else {
            dataRefFim = fimReq != null ? fimReq : (ultimaDataReg != null ? ultimaDataReg : hoje);
            if (inicioReq != null) {
                inicioJanela = inicioReq;
            } else if ("7d".equals(periodoParam)) {
                inicioJanela = dataRefFim.minusDays(6);
            } else if ("90d".equals(periodoParam)) {
                inicioJanela = dataRefFim.minusDays(89);
            } else if ("tudo".equals(periodoParam)) {
                inicioJanela = primeiraDataReg != null ? primeiraDataReg : dataRefFim.minusDays(29);
            } else {
                inicioJanela = dataRefFim.minusDays(29);
            }
        }
        if (inicioJanela.isAfter(dataRefFim)) {
            inicioJanela = dataRefFim;
        }
        boolean aplicarFiltroNotaPorDia = atalhoJump == null && focoParam.isBlank();

        BigDecimal fatHoje = BigDecimal.ZERO;
        BigDecimal fatPeriodo = BigDecimal.ZERO;
        BigDecimal lucroPeriodo = BigDecimal.ZERO;
        BigDecimal perdasPeriodo = BigDecimal.ZERO;

        // arr: [0]=faturamento, [1]=lucro, [2]=perdas, [3]=somaTemp, [4]=somaChuva, [5]=somaRio, [6]=cntFator, [7]=qtdVendas
        Map<LocalDate, double[]> mapaDiario = new TreeMap<>();
        Map<LocalDate, Map<String, Double>> topProdDia = new HashMap<>();
        long spanDias = Math.max(0, java.time.temporal.ChronoUnit.DAYS.between(inicioJanela, dataRefFim));
        if (spanDias <= 120) {
            for (long i = 0; i <= spanDias; i++) {
                mapaDiario.put(inicioJanela.plusDays(i), new double[8]);
            }
        }

        for (Nota n : todasNotas) {
            if (n.getDataGerada() == null) continue;
            LocalDate d = n.getDataGerada().toLocalDate();
            if (n instanceof NotaVenda nv) {
                BigDecimal val = nz(nv.getValorTotal());
                if (d.equals(hoje)) fatHoje = fatHoje.add(val);
            }
            if (d.isBefore(inicioJanela) || d.isAfter(dataRefFim)) continue;
            if (aplicarFiltroNotaPorDia && !notaAtendeClimaRioWeb(n, filtroClima, filtroRio)) continue;

            double[] arr = mapaDiario.computeIfAbsent(d, k -> new double[8]);
            if (n.getVinculoFatorExterno() != null) {
                var vf = n.getVinculoFatorExterno();
                if (vf.getClimaRegistrado() != null) {
                    arr[3] += vf.getClimaRegistrado().temperaturaMedia();
                    arr[4] += vf.getClimaRegistrado().precipitacaoMm();
                }
                if (vf.getNivelRioRegistrado() != null) {
                    arr[5] += vf.getNivelRioRegistrado().vazaoM3s();
                }
                arr[6] += 1.0;
            }

            if (n instanceof NotaVenda nv) {
                BigDecimal val = nz(nv.getValorTotal());
                BigDecimal luc = nv.getLucroLiquidoVenda() != null ? nv.getLucroLiquidoVenda() : val.multiply(new BigDecimal("0.25"));
                fatPeriodo = fatPeriodo.add(val);
                lucroPeriodo = lucroPeriodo.add(luc);
                arr[0] += val.doubleValue();
                arr[1] += luc.doubleValue();
                arr[7] += 1.0;
                if (nv.getItens() != null) {
                    Map<String, Double> mp = topProdDia.computeIfAbsent(d, k -> new HashMap<>());
                    for (Item<?> it : nv.getItens()) {
                        if (it.getProduto() != null && it.getProduto().getNome() != null) {
                            mp.merge(it.getProduto().getNome(), nz(it.getSubtotal()).doubleValue(), Double::sum);
                        }
                    }
                }
            } else if (n instanceof NotaPerda np) {
                BigDecimal perdaVal = nz(np.getValorCustoPerda());
                perdasPeriodo = perdasPeriodo.add(perdaVal);
                arr[2] += perdaVal.doubleValue();
            }
        }

        Map<Long, BigDecimal> saldosValidosPorProd = new HashMap<>();
        for (Item<? extends Produto> l : lotesValidos) {
            if (l.getProduto() != null && l.getProduto().getId() != null) {
                saldosValidosPorProd.merge(l.getProduto().getId(), nz(l.getQuantidadeDisponivel()), BigDecimal::add);
            }
        }
        int itensEstoqueBaixo = 0;
        for (Produto p : produtos) {
            BigDecimal saldo = saldosValidosPorProd.getOrDefault(p.getId(), BigDecimal.ZERO);
            if (saldo.compareTo(new BigDecimal("5")) <= 0) {
                itensEstoqueBaixo++;
            }
        }

        Map<String, Object> climaRio = montarContextoClimaRio(hoje);
        List<Map<String, Object>> alertas = montarTop3Alertas(lotesProxVenc, itensEstoqueBaixo, produtos, climaRio);
        Coordenada coord = facadeExterno.obterCoordenada(cidadeLoja, ufLoja);
        List<Map<String, Object>> eventosProximos = coletarEventosDto(coord);
        if (eventosProximos.size() > 5) {
            eventosProximos = new ArrayList<>(eventosProximos.subList(0, 5));
        }

        double tempPadrao = climaRio.get("tempMedia") instanceof Number numT ? numT.doubleValue() : 29.0;
        double rioPadrao = climaRio.get("vazaoRio") instanceof Number numR ? numR.doubleValue() : 4.8;
        double somaFatPositivos = 0;
        int diasComMov = 0;
        for (double[] vals : mapaDiario.values()) {
            if (vals[0] > 0) {
                somaFatPositivos += vals[0];
                diasComMov++;
            }
        }
        double mediaEstavelDia = diasComMov > 0 ? (somaFatPositivos / diasComMov) : 0.0;

        List<Map<String, Object>> serie = new ArrayList<>();
        for (var e : mapaDiario.entrySet()) {
            LocalDate dtPt = e.getKey();
            double[] v = e.getValue();
            double tempDia = v[6] > 0 ? (v[3] / v[6]) : tempPadrao;
            double chuvaDia = v[6] > 0 ? (v[4] / v[6]) : 0.0;
            double rioDia = v[6] > 0 ? (v[5] / v[6]) : rioPadrao;
            String stRioDia = rioDia >= 7.0 ? "CHEIA" : (rioDia <= 2.5 ? "SECA" : "NORMAL");
            String stClimaDia = chuvaDia >= 5.0 ? "CHUVOSO" : (tempDia >= 29.0 ? "QUENTE" : (tempDia < 24.0 ? "FRIO" : "AMENO"));

            String topProd = "";
            Map<String, Double> mpDia = topProdDia.get(dtPt);
            if (mpDia != null && !mpDia.isEmpty()) {
                topProd = mpDia.entrySet().stream()
                        .max(Map.Entry.comparingByValue())
                        .map(Map.Entry::getKey)
                        .orElse("");
            }

            String classifDia = "SEM_MOVIMENTO";
            String resumoDia = "Sem vendas registradas nesta data.";
            if (v[0] > 0 || v[2] > 0) {
                double ratio = mediaEstavelDia > 0 ? (v[0] / mediaEstavelDia) : 1.0;
                double diffPct = mediaEstavelDia > 0 ? ((v[0] - mediaEstavelDia) / mediaEstavelDia) * 100.0 : 0.0;
                if (v[2] > v[1] && v[2] > 0) {
                    classifDia = "RUIM";
                    resumoDia = String.format(Locale.forLanguageTag("pt-BR"),
                            "Dia pressionado por perdas (R$ %,.2f) com clima %s (%.1f°C) e rio em %s.",
                            v[2], stClimaDia.toLowerCase(Locale.ROOT), tempDia, stRioDia.toLowerCase(Locale.ROOT));
                } else if (ratio >= 1.18) {
                    classifDia = "BOM";
                    resumoDia = String.format(Locale.forLanguageTag("pt-BR"),
                            "Dia forte (+%.0f%% vs media estavel) com %d venda(s)%s.",
                            diffPct, (int) v[7], !topProd.isBlank() ? ", destaque para " + topProd : "");
                } else if (ratio <= 0.78) {
                    classifDia = "RUIM";
                    resumoDia = String.format(Locale.forLanguageTag("pt-BR"),
                            "Movimento abaixo da media (%.0f%%) sob %s (%.1f°C) e rio %s.",
                            diffPct, stClimaDia.toLowerCase(Locale.ROOT), tempDia, stRioDia.toLowerCase(Locale.ROOT));
                } else {
                    classifDia = "ESTAVEL";
                    resumoDia = String.format(Locale.forLanguageTag("pt-BR"),
                            "Dia estavel dentro da media da loja (%d venda(s), lucro R$ %,.2f).",
                            (int) v[7], v[1]);
                }
            }

            Map<String, Object> pt = new LinkedHashMap<>();
            pt.put("data", dtPt.format(FMT_DATA_BR));
            pt.put("iso", dtPt.toString());
            pt.put("faturamento", round2(v[0]));
            pt.put("lucro", round2(v[1]));
            pt.put("perdas", round2(v[2]));
            pt.put("tempMedia", round2(tempDia));
            pt.put("chuvaMm", round2(chuvaDia));
            pt.put("vazaoRio", round2(rioDia));
            pt.put("statusRio", stRioDia);
            pt.put("estadoClima", stClimaDia);
            pt.put("qtdVendas", (int) v[7]);
            pt.put("principalProduto", topProd);
            pt.put("classificacaoDia", classifDia);
            pt.put("resumoDia", resumoDia);
            pt.put("mediaEstavelRef", round2(mediaEstavelDia));
            serie.add(pt);
        }

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("faturamentoHoje", fatHoje.setScale(2, RoundingMode.HALF_EVEN).doubleValue());
        kpis.put("faturamento30d", fatPeriodo.setScale(2, RoundingMode.HALF_EVEN).doubleValue());
        kpis.put("lucro30d", lucroPeriodo.setScale(2, RoundingMode.HALF_EVEN).doubleValue());
        kpis.put("perdas30d", perdasPeriodo.setScale(2, RoundingMode.HALF_EVEN).doubleValue());
        kpis.put("totalProdutos", produtos.size());
        kpis.put("alertasEstoque", itensEstoqueBaixo + lotesProxVenc.size());
        kpis.put("totalLotesValidos", lotesValidos.size());
        kpis.put("totalClientes", pessoas.stream().filter(Pessoa::isCliente).count());

        Map<String, Object> metaPeriodo = new LinkedHashMap<>();
        metaPeriodo.put("primeiraData", primeiraDataReg != null ? primeiraDataReg.toString() : "");
        metaPeriodo.put("ultimaData", ultimaDataReg != null ? ultimaDataReg.toString() : "");
        metaPeriodo.put("ultimaDataBr", ultimaDataReg != null ? ultimaDataReg.format(FMT_DATA_BR) : "-");
        metaPeriodo.put("inicioAplicado", inicioJanela.toString());
        metaPeriodo.put("fimAplicado", dataRefFim.toString());
        metaPeriodo.put("inicioAplicadoBr", inicioJanela.format(FMT_DATA_BR));
        metaPeriodo.put("fimAplicadoBr", dataRefFim.format(FMT_DATA_BR));
        metaPeriodo.put("periodo", periodoParam);
        metaPeriodo.put("clima", filtroClima);
        metaPeriodo.put("rio", filtroRio);
        metaPeriodo.put("foco", focoParam);
        metaPeriodo.put("atalhoAtivo", atalhoJump != null ? atalhoJump.get("id") : "");
        metaPeriodo.put("pulouParaAtalho", atalhoJump != null);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("kpis", kpis);
        resp.put("metaPeriodo", metaPeriodo);
        resp.put("atalhosSazonais", atalhosSazonais);
        resp.put("climaRio", climaRio);
        resp.put("localizacaoAtual", climaRio.get("localizacaoAtual"));
        resp.put("previsaoDias", climaRio.get("previsaoDias"));
        resp.put("eventosProximos", eventosProximos);
        resp.put("alertas", alertas);
        resp.put("serieDiaria", serie);
        return resp;
    }

    private Map<String, Object> handleExplicarDiaDashboard(Map<String, Object> body) {
        String dataBr = String.valueOf(body.getOrDefault("data", "hoje"));
        double fat = parseDoubleSafe(body.get("faturamento"), 0.0);
        double lucro = parseDoubleSafe(body.get("lucro"), 0.0);
        double perdas = parseDoubleSafe(body.get("perdas"), 0.0);
        double temp = parseDoubleSafe(body.get("tempMedia"), 28.0);
        double chuva = parseDoubleSafe(body.get("chuvaMm"), 0.0);
        double vazao = parseDoubleSafe(body.get("vazaoRio"), 4.8);
        String stRio = String.valueOf(body.getOrDefault("statusRio", "NORMAL"));
        String stClima = String.valueOf(body.getOrDefault("estadoClima", "AMENO"));
        int qtdVendas = (int) parseDoubleSafe(body.get("qtdVendas"), 0);
        String topProd = String.valueOf(body.getOrDefault("principalProduto", ""));
        double mediaEstavel = parseDoubleSafe(body.get("mediaEstavelRef"), 0.0);
        String classif = String.valueOf(body.getOrDefault("classificacaoDia", "ESTAVEL"));

        double diffPct = mediaEstavel > 0 ? ((fat - mediaEstavel) / mediaEstavel) * 100.0 : 0.0;
        String sinal = diffPct >= 0 ? "+" : "";
        String resumoLocal = String.format(Locale.forLanguageTag("pt-BR"),
                "Em %s (%s): faturamento de R$ %,.2f (%s%.0f%% vs media estavel de R$ %,.2f), lucro real de R$ %,.2f em %d venda(s)%s. Clima %s (%.1f°C, chuva %.1f mm) e rio em %s (%.1f m3/s)%s.",
                dataBr, classif, fat, sinal, diffPct, mediaEstavel, lucro, qtdVendas,
                !topProd.isBlank() ? " com destaque para " + topProd : "",
                stClima.toLowerCase(Locale.ROOT), temp, chuva, stRio.toLowerCase(Locale.ROOT), vazao,
                perdas > 0 ? String.format(Locale.forLanguageTag("pt-BR"), "; perdas registradas de R$ %,.2f", perdas) : "");

        String explicacao = resumoLocal;
        try {
            ProvedorIA prov = agente != null ? agente.getProvedor() : null;
            if (prov != null && prov.verificarPronto() == null) {
                String prompt = "Explique em no maximo 2 frases curtas e praticas para o dono de um comercio amazonico o resultado deste dia, sem usar emojis: " + resumoLocal;
                ProvedorIA.RespostaIA respIa = prov.conversar(new ProvedorIA.PedidoIA(prompt, null, null));
                if (respIa != null && respIa.texto() != null && !respIa.texto().isBlank()
                        && !respIa.texto().toLowerCase(Locale.ROOT).contains("erro")) {
                    explicacao = FormatadorSaidaIA.limparParaChatWeb(respIa.texto());
                }
            }
        } catch (Exception ignored) {
        }
        return Map.of("sucesso", true, "data", dataBr, "explicacao", explicacao, "resumoBase", resumoLocal);
    }

    private double parseDoubleSafe(Object val, double fallback) {
        if (val == null) return fallback;
        if (val instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(val).trim().replace(",", "."));
        } catch (Exception e) {
            return fallback;
        }
    }

    private Map<String, Object> handleAssistenteCarrinhoPdv(Map<String, Object> body) {
        String texto = body != null && body.get("texto") != null ? String.valueOf(body.get("texto")).trim() : "";
        if (texto.isBlank()) {
            return Map.of("sucesso", false, "mensagem", "Digite ou dite os itens para adicionar ao carrinho.");
        }
        String norm = normalizarTextoSemAcento(texto).toLowerCase(Locale.ROOT);
        if (norm.matches("(?s).*\\b(cadastrar|cadastra|apagar|apaga|excluir|exclui|deletar|editar|edita|fornecedor|relatorio|financeiro|quitar|banco|configuracao)\\b.*")) {
            return Map.of("sucesso", false, "bloqueado", true,
                    "mensagem", "O Copiloto do PDV atua somente no carrinho atual (adicionar/ajustar itens, cliente e forma de pagamento). Use a aba Assistente IA para outras operacoes.");
        }
        return handleInterpretarVozPdv(body);
    }

    private boolean notaAtendeClimaRioWeb(Nota n, String filtroClima, String filtroRio) {
        boolean checarClima = filtroClima != null && !filtroClima.isBlank() && !"TODOS".equals(filtroClima);
        boolean checarRio = filtroRio != null && !filtroRio.isBlank() && !"TODOS".equals(filtroRio);
        if (!checarClima && !checarRio) return true;
        var vf = n.getVinculoFatorExterno();
        double temp = vf != null ? vf.getClimaRegistrado().temperaturaMedia() : 29.0;
        double chuva = vf != null ? vf.getClimaRegistrado().precipitacaoMm() : 0.0;
        double vazao = vf != null ? vf.getNivelRioRegistrado().vazaoM3s() : 5.0;
        if (checarClima) {
            String estadoClima = chuva > 10.0 ? "CHUVOSO" : (temp >= 29.0 ? "QUENTE" : "AMENO");
            if (!filtroClima.equals(estadoClima)) return false;
        }
        if (checarRio) {
            String estadoRio = vazao < 2.5 ? "SECA" : (vazao > 7.0 ? "CHEIA" : "NORMAL");
            if (!filtroRio.equals(estadoRio)) return false;
        }
        return true;
    }

    private String resolverIdAtalhoPorFiltro(String foco, String clima, String rio) {
        if ("SECA".equals(foco) || "SECA".equals(rio)) return "SECA_RIO";
        if ("CHEIA".equals(foco) || "CHEIA".equals(rio)) return "CHEIA_RIO";
        if ("CHUVOSO".equals(foco) || "CHUVOSO".equals(clima)) return "SEMANAS_CHUVOSAS";
        if ("QUENTE".equals(foco) || "QUENTE".equals(clima)) return "DIAS_QUENTES";
        if ("BOM".equals(foco)) return "PICO_FATURAMENTO";
        return null;
    }

    private List<Map<String, Object>> calcularAtalhosSazonais(List<Nota> todasNotas, LocalDate ultimaDataReg) {
        if (todasNotas == null || todasNotas.isEmpty()) return List.of();

        class AcumMes {
            double fat = 0, perdas = 0;
            double somaVazao = 0, somaChuva = 0, somaTemp = 0;
            int cntFator = 0, cntSeca = 0, cntCheia = 0, cntChuva = 0, cntQuente = 0, cntNotas = 0;
        }
        Map<java.time.YearMonth, AcumMes> porMes = new TreeMap<>();
        for (Nota n : todasNotas) {
            if (n.getDataGerada() == null) continue;
            if (!(n instanceof NotaVenda) && !(n instanceof NotaPerda)) continue;
            java.time.YearMonth ym = java.time.YearMonth.from(n.getDataGerada().toLocalDate());
            AcumMes m = porMes.computeIfAbsent(ym, k -> new AcumMes());
            m.cntNotas++;
            if (n instanceof NotaVenda nv) {
                m.fat += nz(nv.getValorTotal()).doubleValue();
            } else if (n instanceof NotaPerda np) {
                m.perdas += nz(np.getValorCustoPerda()).doubleValue();
            }
            var vf = n.getVinculoFatorExterno();
            if (vf != null) {
                double temp = vf.getClimaRegistrado() != null ? vf.getClimaRegistrado().temperaturaMedia() : 28.0;
                double chuva = vf.getClimaRegistrado() != null ? vf.getClimaRegistrado().precipitacaoMm() : 0.0;
                double vazao = vf.getNivelRioRegistrado() != null ? vf.getNivelRioRegistrado().vazaoM3s() : 5.0;
                m.somaTemp += temp;
                m.somaChuva += chuva;
                m.somaVazao += vazao;
                m.cntFator++;
                if (vazao <= 2.5) m.cntSeca++;
                if (vazao >= 7.0) m.cntCheia++;
                if (chuva >= 5.0) m.cntChuva++;
                if (temp >= 29.0) m.cntQuente++;
            }
        }
        if (porMes.isEmpty()) return List.of();

        java.time.YearMonth picoFatYm = null, baixaFatYm = null, maiorPerdaYm = null;
        java.time.YearMonth cheiaYm = null, secaYm = null, chuvaYm = null, quenteYm = null;

        for (var e : porMes.entrySet()) {
            java.time.YearMonth ym = e.getKey();
            AcumMes m = e.getValue();
            if (m.fat > 0 && (picoFatYm == null || m.fat > porMes.get(picoFatYm).fat)) picoFatYm = ym;
            if (m.fat > 0 && (baixaFatYm == null || m.fat < porMes.get(baixaFatYm).fat)) baixaFatYm = ym;
            if (m.perdas > 0 && (maiorPerdaYm == null || m.perdas > porMes.get(maiorPerdaYm).perdas)) maiorPerdaYm = ym;

            if (m.cntFator > 0) {
                if (cheiaYm == null || m.cntCheia > porMes.get(cheiaYm).cntCheia
                        || (m.cntCheia == porMes.get(cheiaYm).cntCheia
                        && (m.somaVazao / m.cntFator) > (porMes.get(cheiaYm).somaVazao / Math.max(1, porMes.get(cheiaYm).cntFator)))) {
                    cheiaYm = ym;
                }
                if (secaYm == null || m.cntSeca > porMes.get(secaYm).cntSeca
                        || (m.cntSeca == porMes.get(secaYm).cntSeca
                        && (m.somaVazao / m.cntFator) < (porMes.get(secaYm).somaVazao / Math.max(1, porMes.get(secaYm).cntFator)))) {
                    secaYm = ym;
                }
                if (chuvaYm == null || m.cntChuva > porMes.get(chuvaYm).cntChuva
                        || (m.cntChuva == porMes.get(chuvaYm).cntChuva
                        && (m.somaChuva / m.cntFator) > (porMes.get(chuvaYm).somaChuva / Math.max(1, porMes.get(chuvaYm).cntFator)))) {
                    chuvaYm = ym;
                }
                if (quenteYm == null || m.cntQuente > porMes.get(quenteYm).cntQuente
                        || (m.cntQuente == porMes.get(quenteYm).cntQuente
                        && (m.somaTemp / m.cntFator) > (porMes.get(quenteYm).somaTemp / Math.max(1, porMes.get(quenteYm).cntFator)))) {
                    quenteYm = ym;
                }
            }
        }

        List<Map<String, Object>> out = new ArrayList<>();
        if (picoFatYm != null) out.add(criarAtalhoSazonal("PICO_FATURAMENTO", "Pico de Faturamento", picoFatYm, ultimaDataReg, "chart", "pico", "BOM"));
        if (baixaFatYm != null && !baixaFatYm.equals(picoFatYm)) out.add(criarAtalhoSazonal("BAIXA_FATURAMENTO", "Baixa no Faturamento", baixaFatYm, ultimaDataReg, "dollar", "baixa", ""));
        if (maiorPerdaYm != null) out.add(criarAtalhoSazonal("MAIOR_PERDA", "Maior Perda de Estoque", maiorPerdaYm, ultimaDataReg, "alert", "perda", ""));
        if (cheiaYm != null) out.add(criarAtalhoSazonal("CHEIA_RIO", "Época de Cheia do Rio", cheiaYm, ultimaDataReg, "waves", "cheia", "CHEIA"));
        if (secaYm != null) out.add(criarAtalhoSazonal("SECA_RIO", "Época de Seca do Rio", secaYm, ultimaDataReg, "sun", "seca", "SECA"));
        if (chuvaYm != null) out.add(criarAtalhoSazonal("SEMANAS_CHUVOSAS", "Semanas Chuvosas", chuvaYm, ultimaDataReg, "cloudRain", "chuva", "CHUVOSO"));
        if (quenteYm != null) out.add(criarAtalhoSazonal("DIAS_QUENTES", "Período Mais Quente", quenteYm, ultimaDataReg, "thermometer", "quente", "QUENTE"));
        return out;
    }

    private Map<String, Object> criarAtalhoSazonal(
            String id, String label, java.time.YearMonth ym, LocalDate ultimaDataReg, String icone, String tom, String foco) {
        LocalDate ini = ym.atDay(1);
        LocalDate fim = ym.atEndOfMonth();
        if (ultimaDataReg != null && fim.isAfter(ultimaDataReg)) {
            fim = ultimaDataReg;
        }
        String mesNome = ym.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.forLanguageTag("pt-BR"));
        if (!mesNome.isEmpty()) {
            mesNome = Character.toUpperCase(mesNome.charAt(0)) + mesNome.substring(1);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("label", label);
        m.put("periodoTexto", mesNome + " " + ym.getYear());
        m.put("inicio", ini.toString());
        m.put("fim", fim.toString());
        m.put("icone", icone);
        m.put("tom", tom);
        m.put("foco", foco);
        return m;
    }

    private Map<String, Object> handleResumoInicial(HttpExchange ex) {
        Map<String, Object> dash = handleDashboard(ex);
        ProvedorIA p = agente.getProvedor();
        String provedorId = agente.getIdProvedorAtivo();
        String provedorNome = p != null ? p.getDescricao() : "Assistente Local";

        int hora = LocalDateTime.now().getHour();
        String saudacao = hora < 12 ? "Bom dia" : (hora < 18 ? "Boa tarde" : "Boa noite");

        Map<String, Object> out = new LinkedHashMap<>(dash);
        out.put("saudacao", saudacao);
        out.put("provedorId", provedorId);
        out.put("provedorNome", provedorNome);
        out.put("dataHoraAtual", LocalDateTime.now().format(FMT_DATA_HORA_BR));
        return out;
    }

    private Map<String, Object> montarContextoClimaRio(LocalDate hoje) {
        Coordenada coord = facadeExterno.obterCoordenada(cidadeLoja, ufLoja);
        double temp = 30.0;
        double chuva = 0.0;
        double vazao = 4.8;
        try {
            ClimaDiario c = climaService.obterClimaDiarioAtualComCache6h(coord);
            if (c != null) {
                temp = c.temperaturaMedia();
                chuva = c.precipitacaoMm();
            }
        } catch (Exception ignored) {
        }
        try {
            NivelRioDiario r = nivelRioService.obterNivelRioAtualComCache6h(coord);
            if (r != null) {
                vazao = r.vazaoM3s();
            }
        } catch (Exception ignored) {
        }

        List<Map<String, Object>> previsaoDias = new ArrayList<>();
        try {
            List<ClimaDiario> prev = climaService.buscarPrevisaoProximosDiasComCache6h(coord, 5);
            for (ClimaDiario cd : safeList(prev)) {
                String cond = cd.precipitacaoMm() >= 5.0 ? "Chuva" : (cd.temperaturaMedia() >= 29.0 ? "Quente" : "Ameno");
                Map<String, Object> dMap = new LinkedHashMap<>();
                dMap.put("data", cd.data() != null ? cd.data().format(FMT_DATA_BR) : "");
                dMap.put("diaSemana", cd.data() != null ? diaSemanaCurto(cd.data()) : "");
                dMap.put("tempMin", round2(cd.temperaturaMin()));
                dMap.put("tempMax", round2(cd.temperaturaMax()));
                dMap.put("tempMedia", round2(cd.temperaturaMedia()));
                dMap.put("chuvaMm", round2(cd.precipitacaoMm()));
                dMap.put("condicao", cond);
                previsaoDias.add(dMap);
            }
        } catch (Exception ignored) {
        }

        String estadoClima = chuva >= 5.0 ? "CHUVOSO" : (temp >= 29.0 ? "QUENTE" : (temp < 24.0 ? "FRIO" : "AMENO"));
        String tituloClima = switch (estadoClima) {
            case "CHUVOSO" -> "Chuva Amazonica";
            case "QUENTE" -> "Calor Intenso";
            case "FRIO" -> "Friagem";
            default -> "Clima Ameno";
        };
        String statusRio = vazao >= 7.0 ? "CHEIA" : (vazao <= 2.5 ? "SECA" : "NORMAL");
        String rotuloRio = switch (statusRio) {
            case "CHEIA" -> "Rio em Cheia (janela boa para estoque)";
            case "SECA" -> "Rio em Vazante / Taxa Seca";
            default -> "Rio em Nivel Normal";
        };
        String impactoCurto = switch (estadoClima) {
            case "CHUVOSO" -> "Movimento menor na rua: evite excesso de pereciveis e reforce entrega.";
            case "QUENTE" -> "Calor forte hoje: destaque bebidas geladas e agua na frente da loja.";
            default -> "Clima estavel hoje: bom momento para reposicao e vendas do mix regular.";
        };
        if ("SECA".equals(statusRio)) {
            impactoCurto = "Frete fluvial pressionado pela seca: priorize fornecedores locais e itens de giro rapido.";
        }

        Map<String, Object> loc = new LinkedHashMap<>();
        loc.put("cidade", coord.cidade());
        loc.put("uf", coord.uf());
        loc.put("bairro", coord.bairro() != null && !coord.bairro().isBlank() ? coord.bairro() : "Centro");
        loc.put("logradouro", coord.logradouro() != null ? coord.logradouro() : "");
        loc.put("latitude", round4(coord.latitude()));
        loc.put("longitude", round4(coord.longitude()));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cidade", coord.cidade());
        out.put("uf", coord.uf());
        out.put("bairro", loc.get("bairro"));
        out.put("data", hoje.format(FMT_DATA_BR));
        out.put("tempMedia", round2(temp));
        out.put("chuvaMm", round2(chuva));
        out.put("estadoClima", estadoClima);
        out.put("tituloClima", tituloClima);
        out.put("vazaoRio", round2(vazao));
        out.put("statusRio", statusRio);
        out.put("rotuloRio", rotuloRio);
        out.put("impactoCurto", impactoCurto);
        out.put("localizacaoAtual", loc);
        out.put("previsaoDias", previsaoDias);
        return out;
    }

    private String diaSemanaCurto(LocalDate data) {
        return switch (data.getDayOfWeek()) {
            case MONDAY -> "Seg";
            case TUESDAY -> "Ter";
            case WEDNESDAY -> "Qua";
            case THURSDAY -> "Qui";
            case FRIDAY -> "Sex";
            case SATURDAY -> "Sab";
            case SUNDAY -> "Dom";
        };
    }

    private double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private List<Map<String, Object>> montarTop3Alertas(
            List<Item<? extends Produto>> lotesProxVenc,
            int itensEstoqueBaixo,
            List<Produto> produtos,
            Map<String, Object> climaRio) {
        List<Map<String, Object>> alertas = new ArrayList<>();

        if (!lotesProxVenc.isEmpty()) {
            Item<? extends Produto> primeiro = lotesProxVenc.get(0);
            String nomeProd = primeiro.getProduto() != null ? primeiro.getProduto().getNome() : "Produto";
            String valStr = primeiro.getDataValidade() != null ? primeiro.getDataValidade().format(FMT_DATA_BR) : "breve";
            alertas.add(criarAlerta(
                    "Produtos perto do vencimento",
                    lotesProxVenc.size() + " lote(s) vencem nos proximos 7 dias (ex.: " + nomeProd + " em " + valStr + ").",
                    "Se vencer sem vender, vira perda direta no caixa.",
                    "Ver no Estoque",
                    "estoque",
                    "Quais produtos estao perto de vencer e qual promocao devo fazer hoje?",
                    "critico"
            ));
        }

        if (itensEstoqueBaixo > 0) {
            alertas.add(criarAlerta(
                    "Estoque baixo em produtos",
                    itensEstoqueBaixo + " produto(s) estao com 5 unidades ou menos no balcao.",
                    "Falta de mercadoria faz o cliente comprar no concorrente.",
                    "Repor Estoque",
                    "estoque",
                    "Quais produtos estao com estoque baixo e quanto devo comprar para 15 dias?",
                    "atencao"
            ));
        }

        String statusRio = String.valueOf(climaRio.getOrDefault("statusRio", "NORMAL"));
        String estadoClima = String.valueOf(climaRio.getOrDefault("estadoClima", "AMENO"));
        if ("SECA".equals(statusRio) || "QUENTE".equals(estadoClima) || "CHUVOSO".equals(estadoClima)) {
            alertas.add(criarAlerta(
                    String.valueOf(climaRio.get("tituloClima")) + " + " + String.valueOf(climaRio.get("rotuloRio")),
                    String.valueOf(climaRio.get("impactoCurto")),
                    "Ajustar o mix de hoje evita perda de mercadoria e aumenta o ticket.",
                    "Perguntar a IA",
                    "chat",
                    "Com o clima e o nivel do rio de hoje, o que devo destacar no balcao e cuidar no estoque?",
                    "SECA".equals(statusRio) ? "atencao" : "info"
            ));
        }

        if (alertas.isEmpty()) {
            alertas.add(criarAlerta(
                    produtos.isEmpty() ? "Comece cadastrando seus produtos" : "Operacao em dia hoje",
                    produtos.isEmpty()
                            ? "Seu catalogo ainda esta vazio. Voce pode cadastrar por texto, voz ou foto de nota."
                            : "Estoque e validade estao equilibrados no momento.",
                    "Manter os registros diarios alimenta suas dicas automaticas de compra.",
                    produtos.isEmpty() ? "Cadastrar Produto" : "Nova Venda",
                    produtos.isEmpty() ? "estoque" : "vender",
                    "Me de um resumo simples de como esta minha loja hoje.",
                    "info"
            ));
        }

        return alertas.size() > 3 ? alertas.subList(0, 3) : alertas;
    }

    private Map<String, Object> criarAlerta(
            String titulo, String fato, String impacto,
            String acaoLabel, String acaoDestino, String promptIA, String severidade) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("titulo", titulo);
        m.put("fato", fato);
        m.put("impacto", impacto);
        m.put("acaoLabel", acaoLabel);
        m.put("acaoDestino", acaoDestino);
        m.put("promptIA", promptIA);
        m.put("severidade", severidade);
        return m;
    }

    private Map<String, Object> handleSazonalidade(HttpExchange ex) {
        LocalDate hoje = LocalDate.now();
        Coordenada coord = facadeExterno.obterCoordenada(cidadeLoja, ufLoja);
        Map<String, Object> climaRio = montarContextoClimaRio(hoje);
        List<Map<String, Object>> eventosDto = coletarEventosDto(coord);

        List<Map<String, Object>> planoCompras = List.of();
        try {
            planoCompras = safeList(roteador.estatisticas().planoEstrategico(hoje, 30));
        } catch (Exception ignored) {
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("climaRio", climaRio);
        out.put("localizacaoAtual", climaRio.get("localizacaoAtual"));
        out.put("previsaoDias", climaRio.get("previsaoDias"));
        out.put("eventos", eventosDto);
        out.put("planoCompras", planoCompras);
        out.put("symplaConfigurado", symplaService.isTokenConfigurado());
        return out;
    }

    private List<Map<String, Object>> coletarEventosDto(Coordenada coord) {
        List<Map<String, Object>> eventosDto = new ArrayList<>();
        Set<String> nomesVistos = new HashSet<>();

        for (EventoSympla ev : symplaService.listarEventosPrivadosDaConta(coord)) {
            if (nomesVistos.add(ev.nome().toLowerCase(Locale.ROOT))) {
                eventosDto.add(eventoParaDto(ev, "Sua Conta Sympla"));
            }
        }
        for (EventoSympla ev : symplaService.buscarEventosPublicosPorLocalizacao(coord)) {
            if (nomesVistos.add(ev.nome().toLowerCase(Locale.ROOT))) {
                String fonte = ev.id() >= 700000L && ev.id() <= 700100L ? "Calendario Regional AM" : "Sympla Cidade";
                eventosDto.add(eventoParaDto(ev, fonte));
            }
        }
        return eventosDto;
    }

    private Map<String, Object> eventoParaDto(EventoSympla ev, String fonte) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", ev.id());
        m.put("nome", ev.nome());
        m.put("dataHorario", ev.dataHorario());
        m.put("localNome", ev.localNome());
        m.put("bairro", ev.bairro());
        m.put("cidadeUf", ev.cidadeUf());
        m.put("distanciaKm", ev.distanciaKm() >= 0 ? round2(ev.distanciaKm()) : null);
        m.put("url", ev.url());
        m.put("fonte", fonte);
        return m;
    }

    // ==================== PRODUTOS, UNIDADES E ESTOQUE ====================

    private class ProdutosHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            configurarCors(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            try {
                String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
                String path = ex.getRequestURI().getPath();
                String[] parts = path.split("/");

                if ("GET".equals(method)) {
                    if (path.matches(".*/api/produtos/\\d+/imagens/?$")) {
                        Long idProd = Long.parseLong(parts[3]);
                        enviarJson(ex, 200, Map.of("imagens", listarImagensProdutoDto(idProd)));
                        return;
                    }
                    String qRaw = extrairQueryParam(ex.getRequestURI().getRawQuery(), "q", "");
                    String q = qRaw.isBlank() ? "" : java.net.URLDecoder.decode(qRaw, StandardCharsets.UTF_8);
                    enviarJson(ex, 200, Map.of("produtos", listarProdutosDto(q)));
                    return;
                }
                if ("POST".equals(method) && path.endsWith("/preco")) {
                    Map<String, Object> body = lerBodyMap(ex);
                    RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.PRODUTO_CATALOGO_ATUALIZAR_PRECO, body);
                    enviarRespostaEndpoint(ex, resp);
                    return;
                }
                if ("POST".equals(method) && path.matches(".*/api/produtos/\\d+/editar/?$")) {
                    Long idProd = Long.parseLong(parts[3]);
                    Map<String, Object> body = lerBodyMap(ex);
                    RespostaEndpoint<Object> resp = editarProdutoCompletoViaRoteador(idProd, body);
                    enviarRespostaEndpoint(ex, resp);
                    return;
                }
                if ("POST".equals(method) && path.matches(".*/api/produtos/\\d+/kit/?$")) {
                    Long idProd = Long.parseLong(parts[3]);
                    Map<String, Object> body = lerBodyMap(ex);
                    Map<String, Object> params = new LinkedHashMap<>(body);
                    params.put("idProdutoKit", idProd);
                    RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.PRODUTO_KIT_ADICIONAR_COMPONENTE, params);
                    enviarRespostaEndpoint(ex, resp);
                    return;
                }
                if ("POST".equals(method) && path.matches(".*/api/produtos/\\d+/imagens/\\d+/principal/?$")) {
                    Long idProd = Long.parseLong(parts[3]);
                    Long idImg = Long.parseLong(parts[5]);
                    RespostaEndpoint<Object> resp = roteador.executarEndpoint(
                            RotaSistema.PRODUTO_IMAGEM_DEFINIR_PRINCIPAL,
                            Map.of("idProduto", idProd, "idImagem", idImg));
                    enviarRespostaEndpoint(ex, resp);
                    return;
                }
                if ("POST".equals(method) && path.matches(".*/api/produtos/\\d+/imagens/?$")) {
                    Long idProd = Long.parseLong(parts[3]);
                    Map<String, Object> body = lerBodyMap(ex);
                    Map<String, Object> params = new LinkedHashMap<>(body);
                    params.put("idProduto", idProd);
                    RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.PRODUCE_IMAGEM_ADICIONAR, params);
                    if (resp.sucesso() && resp.dados() instanceof ProdutoImagem pi) {
                        enviarJson(ex, 200, Map.of("sucesso", true, "mensagem", resp.mensagem(), "imagem", imagemParaDto(pi)));
                    } else {
                        enviarRespostaEndpoint(ex, resp);
                    }
                    return;
                }
                if ("POST".equals(method)) {
                    Map<String, Object> body = lerBodyMap(ex);
                    RespostaEndpoint<Object> resp = cadastrarProdutoViaRoteador(body);
                    if (resp.sucesso() && resp.dados() instanceof Produto p) {
                        enviarJson(ex, 200, Map.of("sucesso", true, "mensagem", resp.mensagem(), "id", p.getId()));
                    } else {
                        enviarRespostaEndpoint(ex, resp);
                    }
                    return;
                }
                if ("DELETE".equals(method)) {
                    if (path.matches(".*/api/produtos/\\d+/imagens/\\d+/?$")) {
                        Long idImg = Long.parseLong(parts[5]);
                        RespostaEndpoint<Object> resp = roteador.executarEndpoint(
                                RotaSistema.PRODUTO_IMAGEM_REMOVER,
                                Map.of("idImagem", idImg, "removerArquivoFisico", true));
                        enviarRespostaEndpoint(ex, resp);
                        return;
                    }
                    Long idProd = Long.parseLong(parts[parts.length - 1]);
                    RespostaEndpoint<Object> resp = roteador.executarEndpoint(
                            RotaSistema.PRODUTO_CATALOGO_EXCLUIR,
                            Map.of("idProduto", idProd));
                    enviarRespostaEndpoint(ex, resp);
                    return;
                }
                ex.sendResponseHeaders(405, -1);
            } catch (Exception e) {
                enviarJson(ex, 400, Map.of("sucesso", false, "mensagem", traduzirErro(e.getMessage())));
            }
        }
    }

    private class UnidadesHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            configurarCors(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            try {
                String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
                String path = ex.getRequestURI().getPath();
                String[] parts = path.split("/");
                String siglaPath = parts.length >= 4
                        ? java.net.URLDecoder.decode(parts[3], StandardCharsets.UTF_8).trim().toUpperCase(Locale.ROOT)
                        : "";

                if ("GET".equals(method)) {
                    enviarJson(ex, 200, Map.of("unidades", listarUnidadesDto()));
                    return;
                }
                if ("POST".equals(method)) {
                    Map<String, Object> body = lerBodyMap(ex);
                    Map<String, Object> params = new LinkedHashMap<>(body);
                    Object rawBase = params.containsKey("base") ? params.get("base") : params.get("baseFracionamento");
                    String baseLimpa = "1.000000";
                    if (rawBase instanceof Number num && num.doubleValue() > 0) {
                        baseLimpa = BigDecimal.valueOf(num.doubleValue()).toPlainString();
                    } else if (rawBase != null && !rawBase.toString().isBlank() && !"true".equalsIgnoreCase(rawBase.toString()) && !"false".equalsIgnoreCase(rawBase.toString())) {
                        baseLimpa = rawBase.toString().trim().replace(",", ".");
                    }
                    params.put("base", baseLimpa);
                    RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.PRODUTO_UNIDADE_CADASTRAR, params);
                    enviarRespostaEndpoint(ex, resp);
                    return;
                }
                if ("PUT".equals(method)) {
                    Map<String, Object> body = lerBodyMap(ex);
                    Map<String, Object> params = new LinkedHashMap<>(body);
                    if (!siglaPath.isBlank()) {
                        params.put("sigla", siglaPath);
                    }
                    if (params.containsKey("base")) {
                        Object rawBase = params.get("base");
                        if (rawBase instanceof Number num && num.doubleValue() > 0) {
                            params.put("base", BigDecimal.valueOf(num.doubleValue()).toPlainString());
                        } else if (rawBase != null) {
                            params.put("base", rawBase.toString().trim().replace(",", "."));
                        }
                    }
                    RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.PRODUTO_UNIDADE_ATUALIZAR, params);
                    enviarRespostaEndpoint(ex, resp);
                    return;
                }
                if ("DELETE".equals(method)) {
                    String siglaAlvo = !siglaPath.isBlank()
                            ? siglaPath
                            : extrairQueryParam(ex.getRequestURI().getRawQuery(), "sigla", "").toUpperCase(Locale.ROOT);
                    RespostaEndpoint<Object> resp = roteador.executarEndpoint(
                            RotaSistema.PRODUTO_UNIDADE_EXCLUIR,
                            Map.of("sigla", siglaAlvo));
                    enviarRespostaEndpoint(ex, resp);
                    return;
                }
                ex.sendResponseHeaders(405, -1);
            } catch (Exception e) {
                enviarJson(ex, 400, Map.of("sucesso", false, "mensagem", traduzirErro(e.getMessage())));
            }
        }
    }

    private class ImagensArquivoHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            configurarCors(ex);
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(405, -1);
                return;
            }
            try {
                String[] parts = ex.getRequestURI().getPath().split("/");
                Long idImg = Long.parseLong(parts[parts.length - 1]);
                ProdutoImagem pi = new ProdutoImagemDAO().buscarPorId(idImg);
                if (pi == null || pi.getCaminhoArquivo() == null) {
                    ex.sendResponseHeaders(404, -1);
                    return;
                }
                Path arq = Paths.get(pi.getCaminhoArquivo());
                if (!Files.exists(arq) || !Files.isRegularFile(arq)) {
                    ex.sendResponseHeaders(404, -1);
                    return;
                }
                byte[] bytes = Files.readAllBytes(arq);
                String fmt = pi.getFormato() != null ? pi.getFormato().toLowerCase(Locale.ROOT) : "png";
                String ct = switch (fmt) {
                    case "jpg", "jpeg" -> "image/jpeg";
                    case "webp" -> "image/webp";
                    case "gif" -> "image/gif";
                    case "svg" -> "image/svg+xml";
                    case "bmp" -> "image/bmp";
                    default -> "image/png";
                };
                ex.getResponseHeaders().set("Content-Type", ct);
                ex.getResponseHeaders().set("Cache-Control", "public, max-age=300");
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
            } catch (Exception e) {
                ex.sendResponseHeaders(404, -1);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private RespostaEndpoint<Object> cadastrarProdutoViaRoteador(Map<String, Object> body) {
        String siglaUm = String.valueOf(body.getOrDefault("siglaUm", "UN")).trim().toUpperCase(Locale.ROOT);
        if (siglaUm.isBlank()) siglaUm = "UN";
        if (!roteador.produtos().unidadeExiste(siglaUm)) {
            roteador.executarEndpoint(RotaSistema.PRODUTO_UNIDADE_CADASTRAR, Map.of(
                    "sigla", siglaUm,
                    "nome", siglaUm,
                    "descricao", "Unidade " + siglaUm,
                    "base", "1.0"
            ));
        }
        Map<String, Object> params = new LinkedHashMap<>(body);
        params.put("siglaUm", siglaUm);
        boolean digital = Boolean.parseBoolean(String.valueOf(body.getOrDefault("digital", "false")));
        if (digital && body.get("links") instanceof List<?> rawLinks) {
            List<LinkProdutoDigital> linksConvertidos = new ArrayList<>();
            for (Object item : rawLinks) {
                if (item instanceof Map<?, ?> lm) {
                    String titulo = String.valueOf(lm.get("titulo"));
                    String url = String.valueOf(lm.get("url"));
                    if (url != null && !url.isBlank() && !"null".equals(url)) {
                        linksConvertidos.add(new LinkProdutoDigital(
                                (titulo == null || titulo.isBlank() || "null".equals(titulo)) ? "Link de Acesso" : titulo,
                                url.trim()));
                    }
                }
            }
            params.put("links", linksConvertidos);
        }
        RotaSistema rota = digital ? RotaSistema.PRODUTO_DIGITAL_CADASTRAR : RotaSistema.PRODUTO_FISICO_CADASTRAR;
        RespostaEndpoint<Object> resp = roteador.executarEndpoint(rota, params);

        if (resp.sucesso() && resp.dados() instanceof Produto prodCriado
                && body.get("componentesKit") instanceof List<?> comps) {
            for (Object obj : comps) {
                if (obj instanceof Map<?, ?> cm) {
                    Long idComp = parseLong(cm.get("idProduto"));
                    String qtd = String.valueOf(cm.get("quantidade") != null ? cm.get("quantidade") : "1");
                    if (idComp != null) {
                        roteador.executarEndpoint(RotaSistema.PRODUTO_KIT_ADICIONAR_COMPONENTE, Map.of(
                                "idProdutoKit", prodCriado.getId(),
                                "idProdutoComponente", idComp,
                                "quantidade", qtd
                        ));
                    }
                }
            }
        }
        return resp;
    }

    @SuppressWarnings("unchecked")
    private RespostaEndpoint<Object> editarProdutoCompletoViaRoteador(Long idProd, Map<String, Object> body) {
        Map<String, Object> paramsCat = new LinkedHashMap<>();
        paramsCat.put("idProduto", idProd);
        if (body.get("nome") != null && !String.valueOf(body.get("nome")).isBlank()) {
            paramsCat.put("novoNome", String.valueOf(body.get("nome")).trim());
        }
        if (body.get("descricao") != null) {
            paramsCat.put("descricao", String.valueOf(body.get("descricao")));
        }
        if (body.get("siglaUm") != null && !String.valueOf(body.get("siglaUm")).isBlank()) {
            paramsCat.put("siglaUnidade", String.valueOf(body.get("siglaUm")).trim());
        }
        if (body.containsKey("durabilidadeDias") && body.get("durabilidadeDias") != null
                && !String.valueOf(body.get("durabilidadeDias")).isBlank()) {
            paramsCat.put("durabilidadeDias", body.get("durabilidadeDias"));
        }
        if (body.containsKey("dataValidadeLotes") && body.get("dataValidadeLotes") != null
                && !String.valueOf(body.get("dataValidadeLotes")).isBlank()) {
            paramsCat.put("dataValidadeLotes", body.get("dataValidadeLotes"));
        }
        if (body.containsKey("atualizarLotes")) {
            paramsCat.put("atualizarLotes", body.get("atualizarLotes"));
        }
        RespostaEndpoint<Object> r = roteador.executarEndpoint(RotaSistema.PRODUTO_CATALOGO_ATUALIZAR, paramsCat);
        if (!r.sucesso()) return r;

        if (body.get("precoVenda") != null && !String.valueOf(body.get("precoVenda")).isBlank()) {
            roteador.executarEndpoint(RotaSistema.PRODUTO_CATALOGO_ATUALIZAR_PRECO, Map.of(
                    "idProduto", idProd,
                    "novoPreco", String.valueOf(body.get("precoVenda"))
            ));
        }

        Produto pAtual = roteador.produtos().buscarPorId(idProd);
        boolean temDim = body.containsKey("alturaCm") || body.containsKey("larguraCm")
                || body.containsKey("comprimentoCm") || body.containsKey("pesoBrutoKg")
                || body.containsKey("pesoLiquidoKg");
        if (pAtual instanceof ProdutoFisico pf && temDim) {
            Map<String, Object> dim = new LinkedHashMap<>();
            dim.put("idProduto", idProd);
            dim.put("alturaCm", body.containsKey("alturaCm") ? body.get("alturaCm") : pf.getAlturaCm());
            dim.put("larguraCm", body.containsKey("larguraCm") ? body.get("larguraCm") : pf.getLarguraCm());
            dim.put("comprimentoCm", body.containsKey("comprimentoCm") ? body.get("comprimentoCm") : pf.getComprimentoCm());
            dim.put("pesoBrutoKg", body.containsKey("pesoBrutoKg") ? body.get("pesoBrutoKg") : pf.getPesoBrutoKg());
            dim.put("pesoLiquidoKg", body.containsKey("pesoLiquidoKg") ? body.get("pesoLiquidoKg") : pf.getPesoLiquidoKg());
            roteador.executarEndpoint(RotaSistema.PRODUTO_FISICO_ATUALIZAR_DIMENSOES, dim);
        }

        if (body.get("componentesKit") instanceof List<?> comps) {
            Map<Long, BigDecimal> mapaNovosComps = new LinkedHashMap<>();
            for (Object obj : comps) {
                if (obj instanceof Map<?, ?> cm) {
                    Long idComp = parseLong(cm.get("idProduto"));
                    String qtdStr = String.valueOf(cm.get("quantidade") != null ? cm.get("quantidade") : "1").replace(",", ".");
                    if (idComp != null && !Objects.equals(idComp, idProd)) {
                        try {
                            BigDecimal qtdBd = new BigDecimal(qtdStr);
                            if (qtdBd.compareTo(BigDecimal.ZERO) > 0) {
                                mapaNovosComps.merge(idComp, qtdBd, BigDecimal::add);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            roteador.produtos().sincronizarComponentesKit(idProd, mapaNovosComps);
        }
        return r;
    }

    private List<Map<String, Object>> listarImagensProdutoDto(Long idProduto) {
        List<ProdutoImagem> imgs = safeList(new ProdutoImagemDAO().listarPorProduto(idProduto));
        List<Map<String, Object>> out = new ArrayList<>();
        for (ProdutoImagem pi : imgs) {
            out.add(imagemParaDto(pi));
        }
        return out;
    }

    private Map<String, Object> imagemParaDto(ProdutoImagem pi) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", pi.getId());
        m.put("nomeOriginal", pi.getNomeOriginal() != null ? pi.getNomeOriginal() : pi.getNomeArquivo());
        m.put("formato", pi.getFormato());
        m.put("principal", pi.isPrincipal());
        m.put("urlArquivo", "/api/imagens/arquivo/" + pi.getId());
        return m;
    }

    private List<Map<String, Object>> listarProdutosDto() {
        return listarProdutosDto("");
    }

    private List<Map<String, Object>> listarProdutosDto(String query) {
        List<Produto> produtos = safeList(roteador.produtos().listarTodosProdutos());
        if (query != null && !query.isBlank()) {
            String qTrim = query.trim();
            if (qTrim.matches("^#\\d+$")) {
                Long idBuscado = parseLong(qTrim.substring(1));
                produtos = produtos.stream().filter(p -> Objects.equals(p.getId(), idBuscado)).toList();
            } else {
                produtos = BuscaPalavrasParciaisUtil.filtrarEOrdenar(produtos, Produto::getNome, qTrim);
            }
        }
        List<Item<? extends Produto>> todosLotes = safeList(roteador.estoque().listarTodosLotesFisicosComSaldo());
        List<ProdutoImagem> todasImgs = safeList(new ProdutoImagemDAO().listarTodos());
        LocalDate hoje = LocalDate.now();

        Map<Long, Long> imgPrincipalPorProd = new HashMap<>();
        Map<Long, Integer> totalImgsPorProd = new HashMap<>();
        for (ProdutoImagem pi : todasImgs) {
            if (pi.getProduto() == null || pi.getProduto().getId() == null) continue;
            Long idP = pi.getProduto().getId();
            totalImgsPorProd.merge(idP, 1, Integer::sum);
            if (pi.isPrincipal() || !imgPrincipalPorProd.containsKey(idP)) {
                imgPrincipalPorProd.put(idP, pi.getId());
            }
        }

        Map<Long, BigDecimal> saldoValidoPorProd = new HashMap<>();
        Map<Long, BigDecimal> saldoVencidoPorProd = new HashMap<>();
        Map<Long, Integer> qtdLotesPorProd = new HashMap<>();
        Map<Long, LocalDate> proxValPorProd = new HashMap<>();
        Map<Long, BigDecimal> custoPondSomaPorProd = new HashMap<>();
        Map<Long, BigDecimal> custoPondQtdPorProd = new HashMap<>();
        Map<Long, List<Map<String, Object>>> lotesPorProdDto = new HashMap<>();

        for (Item<? extends Produto> l : todosLotes) {
            if (l.getProduto() == null || l.getProduto().getId() == null) continue;
            Long idProd = l.getProduto().getId();
            BigDecimal disp = nz(l.getQuantidadeDisponivel());
            if (disp.compareTo(BigDecimal.ZERO) <= 0) continue;
            boolean vencido = l.getDataValidade() != null && l.getDataValidade().isBefore(hoje);
            boolean venceLogo = !vencido && l.getDataValidade() != null && !l.getDataValidade().isAfter(hoje.plusDays(7));
            if (vencido) {
                saldoVencidoPorProd.merge(idProd, disp, BigDecimal::add);
            } else {
                saldoValidoPorProd.merge(idProd, disp, BigDecimal::add);
                qtdLotesPorProd.merge(idProd, 1, Integer::sum);
                if (l.getDataValidade() != null) {
                    proxValPorProd.merge(idProd, l.getDataValidade(), (a, b) -> a.isBefore(b) ? a : b);
                }
            }
            BigDecimal custoUnit = nz(l.getValor());
            custoPondSomaPorProd.merge(idProd, custoUnit.multiply(disp), BigDecimal::add);
            custoPondQtdPorProd.merge(idProd, disp, BigDecimal::add);

            Map<String, Object> loteMap = new LinkedHashMap<>();
            loteMap.put("idLote", l.getId());
            loteMap.put("saldo", disp.doubleValue());
            loteMap.put("custoUnitario", custoUnit.doubleValue());
            loteMap.put("validade", l.getDataValidade() != null ? l.getDataValidade().format(FMT_DATA_BR) : "");
            loteMap.put("validadeIso", l.getDataValidade() != null ? l.getDataValidade().toString() : "");
            loteMap.put("status", vencido ? "VENCIDO" : (venceLogo ? "VENCE_EM_BREVE" : "BOM"));
            loteMap.put("idNotaCompra", l.getNota() != null ? l.getNota().getId() : null);
            lotesPorProdDto.computeIfAbsent(idProd, k -> new ArrayList<>()).add(loteMap);
        }

        List<Map<String, Object>> lista = new ArrayList<>();
        for (Produto p : produtos) {
            BigDecimal saldo = saldoValidoPorProd.getOrDefault(p.getId(), BigDecimal.ZERO);
            BigDecimal vencido = saldoVencidoPorProd.getOrDefault(p.getId(), BigDecimal.ZERO);
            LocalDate proxValidade = proxValPorProd.get(p.getId());
            int qtdLotes = qtdLotesPorProd.getOrDefault(p.getId(), 0);
            BigDecimal sumQtd = custoPondQtdPorProd.getOrDefault(p.getId(), BigDecimal.ZERO);
            BigDecimal custoMedioBd = sumQtd.compareTo(BigDecimal.ZERO) > 0
                    ? custoPondSomaPorProd.getOrDefault(p.getId(), BigDecimal.ZERO).divide(sumQtd, 2, RoundingMode.HALF_EVEN)
                    : BigDecimal.ZERO;
            BigDecimal saldoTotalBd = saldo.add(vencido);
            // Para Kits/Conjuntos sem lote fisico proprio, calcula quantos kits podem ser montados a partir do estoque dos componentes
            double saldoMontavelKit = 0.0;
            if (p.isConjunto() && p.getItensConjunto() != null && !p.getItensConjunto().isEmpty()) {
                double maxMontavel = Double.MAX_VALUE;
                double somaCustoComp = 0.0;
                for (ConjuntoProduto cp : p.getItensConjunto()) {
                    if (cp.getItem() == null || cp.getItem().getId() == null) continue;
                    double qNec = Math.max(0.0001, nz(cp.getQuantidade()).doubleValue());
                    BigDecimal sCompVal = saldoValidoPorProd.getOrDefault(cp.getItem().getId(), BigDecimal.ZERO);
                    BigDecimal sCompVenc = saldoVencidoPorProd.getOrDefault(cp.getItem().getId(), BigDecimal.ZERO);
                    double dispComp = sCompVal.add(sCompVenc).doubleValue();
                    maxMontavel = Math.min(maxMontavel, Math.floor((dispComp / qNec) * 100.0) / 100.0);
                    BigDecimal qCustoComp = custoPondQtdPorProd.getOrDefault(cp.getItem().getId(), BigDecimal.ZERO);
                    if (qCustoComp.compareTo(BigDecimal.ZERO) > 0) {
                        double cUnit = custoPondSomaPorProd.getOrDefault(cp.getItem().getId(), BigDecimal.ZERO)
                                .divide(qCustoComp, 4, RoundingMode.HALF_EVEN).doubleValue();
                        somaCustoComp += cUnit * qNec;
                    }
                }
                if (maxMontavel < Double.MAX_VALUE && maxMontavel > 0) {
                    saldoMontavelKit = round2(maxMontavel);
                }
                if (custoMedioBd.compareTo(BigDecimal.ZERO) <= 0 && somaCustoComp > 0) {
                    custoMedioBd = BigDecimal.valueOf(somaCustoComp).setScale(2, RoundingMode.HALF_EVEN);
                }
            }

            double precoVendaVal = p.getPrecoVenda() != null ? p.getPrecoVenda().doubleValue() : 0.0;
            double custoMedioVal = custoMedioBd.doubleValue();
            double saldoTotalFisico = saldoTotalBd.doubleValue();
            double saldoExibicaoTotal = saldoTotalFisico > 0 ? saldoTotalFisico : saldoMontavelKit;
            double baseUmVal = (p.getUm() != null && p.getUm().getBase() != null) ? p.getUm().getBase().doubleValue() : 1.0;

            String status = "OK";
            if (saldoExibicaoTotal <= 0 || vencido.compareTo(BigDecimal.ZERO) > 0
                    || (proxValidade != null && !proxValidade.isAfter(hoje.plusDays(3)))) {
                status = "CRITICO";
            } else if (saldoExibicaoTotal <= 5.0
                    || (proxValidade != null && !proxValidade.isAfter(hoje.plusDays(7)))) {
                status = "ATENCAO";
            }

            Long idImgPrinc = imgPrincipalPorProd.get(p.getId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("nome", p.getNome());
            m.put("descricao", p.getDescricao() != null ? p.getDescricao() : "");
            m.put("precoVenda", precoVendaVal);
            m.put("custoMedio", custoMedioVal);
            m.put("valorEstoqueVenda", round2(precoVendaVal * saldoExibicaoTotal));
            m.put("valorEstoqueCusto", round2(custoMedioVal * saldoExibicaoTotal));
            m.put("unidade", p.getUm() != null ? p.getUm().getSigla() : "UN");
            m.put("baseUnidade", baseUmVal);
            m.put("durabilidadeDias", p.getDurabilidadeDias());
            m.put("conjunto", p.isConjunto());
            m.put("digital", p.isDigital());
            m.put("saldo", round2(saldoExibicaoTotal));
            m.put("saldoValido", saldo.doubleValue());
            m.put("saldoVencido", vencido.doubleValue());
            m.put("saldoMontavelKit", saldoMontavelKit);
            m.put("proximaValidade", proxValidade != null ? proxValidade.format(FMT_DATA_BR) : "");
            m.put("proximaValidadeIso", proxValidade != null ? proxValidade.toString() : "");
            m.put("status", status);
            m.put("qtdLotes", qtdLotes);
            m.put("lotesAtivos", lotesPorProdDto.getOrDefault(p.getId(), List.of()));
            m.put("imagemPrincipalId", idImgPrinc);
            m.put("imagemPrincipalUrl", idImgPrinc != null ? ("/api/imagens/arquivo/" + idImgPrinc) : null);
            m.put("totalImagens", totalImgsPorProd.getOrDefault(p.getId(), 0));

            if (p instanceof ProdutoFisico pf) {
                m.put("alturaCm", nz(pf.getAlturaCm()).doubleValue());
                m.put("larguraCm", nz(pf.getLarguraCm()).doubleValue());
                m.put("comprimentoCm", nz(pf.getComprimentoCm()).doubleValue());
                m.put("pesoBrutoKg", nz(pf.getPesoBrutoKg()).doubleValue());
                m.put("pesoLiquidoKg", nz(pf.getPesoLiquidoKg()).doubleValue());
                m.put("volumeCm3", nz(pf.calcularVolumeCm3()).doubleValue());
            } else if (p instanceof ProdutoDigital pd) {
                List<Map<String, Object>> linksDto = new ArrayList<>();
                if (pd.getLinks() != null) {
                    for (LinkProdutoDigital lpd : pd.getLinks()) {
                        linksDto.add(Map.of(
                                "titulo", lpd.getTitulo() != null ? lpd.getTitulo() : "Acesso",
                                "url", lpd.getUrl() != null ? lpd.getUrl() : ""
                        ));
                    }
                }
                m.put("linksDigitais", linksDto);
            }

            List<Map<String, Object>> compsDto = new ArrayList<>();
            if (p.isConjunto() && p.getItensConjunto() != null) {
                for (ConjuntoProduto cp : p.getItensConjunto()) {
                    if (cp.getItem() != null) {
                        compsDto.add(Map.of(
                                "idProduto", cp.getItem().getId(),
                                "nome", cp.getItem().getNome(),
                                "quantidade", nz(cp.getQuantidade()).doubleValue(),
                                "unidade", cp.getItem().getUm() != null ? cp.getItem().getUm().getSigla() : "UN"
                        ));
                    }
                }
            }
            m.put("componentesKit", compsDto);
            lista.add(m);
        }
        return lista;
    }

    private List<Map<String, Object>> listarUnidadesDto() {
        List<Um> ums = safeList(roteador.produtos().listarUnidadesMedida());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Um u : ums) {
            Map<String, Object> umDto = new LinkedHashMap<>();
            umDto.put("id", u.getId());
            umDto.put("sigla", u.getSigla());
            umDto.put("nome", u.getNome() != null ? u.getNome() : u.getSigla());
            umDto.put("descricao", u.getDescricao() != null ? u.getDescricao() : "");
            umDto.put("base", u.getBase() != null ? u.getBase().doubleValue() : 1.0);
            out.add(umDto);
        }
        return out;
    }

    private Map<String, Object> handleEstoque(HttpExchange ex) {
        LocalDate hoje = LocalDate.now();
        List<Item<? extends Produto>> lotes = safeList(roteador.estoque().listarTodosLotesFisicosComSaldo());
        List<Map<String, Object>> lotesDto = new ArrayList<>();
        for (Item<? extends Produto> l : lotes) {
            boolean vencido = l.getDataValidade() != null && l.getDataValidade().isBefore(hoje);
            boolean venceLogo = !vencido && l.getDataValidade() != null && !l.getDataValidade().isAfter(hoje.plusDays(7));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("idLote", l.getId());
            m.put("idProduto", l.getProduto() != null ? l.getProduto().getId() : null);
            m.put("produto", l.getProduto() != null ? l.getProduto().getNome() : "Produto");
            m.put("unidade", l.getProduto() != null && l.getProduto().getUm() != null ? l.getProduto().getUm().getSigla() : "UN");
            m.put("quantidadeDisponivel", nz(l.getQuantidadeDisponivel()).doubleValue());
            m.put("custoUnitario", nz(l.getValor()).doubleValue());
            m.put("validade", l.getDataValidade() != null ? l.getDataValidade().format(FMT_DATA_BR) : "Sem validade");
            m.put("validadeIso", l.getDataValidade() != null ? l.getDataValidade().toString() : "");
            m.put("idNotaCompra", l.getNota() != null ? l.getNota().getId() : null);
            m.put("status", vencido ? "VENCIDO" : (venceLogo ? "VENCE_EM_BREVE" : "BOM"));
            lotesDto.add(m);
        }
        return Map.of("lotes", lotesDto, "produtos", listarProdutosDto());
    }

    private class LotesHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            configurarCors(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            try {
                String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
                String path = ex.getRequestURI().getPath();
                if ("POST".equals(method) && path.matches(".*/api/lotes/\\d+/validade/?$")) {
                    String[] parts = path.split("/");
                    Long idLote = Long.parseLong(parts[3]);
                    Map<String, Object> body = lerBodyMap(ex);
                    String valRaw = body.get("dataValidade") != null ? String.valueOf(body.get("dataValidade")).trim() : "";
                    LocalDate novaData = valRaw.isBlank() ? null : parseLocalDateOpt(valRaw);
                    Item<?> atualizado = roteador.produtos().atualizarValidadeLote(idLote, novaData);
                    enviarJson(ex, 200, Map.of(
                            "sucesso", true,
                            "mensagem", "Validade do lote #" + idLote + " atualizada.",
                            "idLote", idLote,
                            "validade", atualizado.getDataValidade() != null ? atualizado.getDataValidade().format(FMT_DATA_BR) : "",
                            "validadeIso", atualizado.getDataValidade() != null ? atualizado.getDataValidade().toString() : ""
                    ));
                    return;
                }
                ex.sendResponseHeaders(404, -1);
            } catch (Exception e) {
                enviarJson(ex, 400, Map.of("sucesso", false, "mensagem", traduzirErro(e.getMessage())));
            }
        }
    }

    private String normalizarTextoSemAcento(String txt) {
        if (txt == null) return "";
        return java.text.Normalizer.normalize(txt, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
    }

    /**
     * Interpreta comando de voz falado no PDV sem gravar ou confirmar nada no banco.
     * Preenche itens do carrinho, cliente, forma de pagamento e troco para conferência manual.
     */
    private Map<String, Object> handleInterpretarVozPdv(Map<String, Object> body) {
        String textoOriginal = body != null && body.get("texto") != null ? String.valueOf(body.get("texto")).trim() : "";
        if (textoOriginal.isBlank()) {
            return Map.of("sucesso", false, "mensagem", "Nenhum texto de voz recebido.");
        }

        String norm = normalizarTextoSemAcento(textoOriginal).toLowerCase(Locale.ROOT);
        norm = norm.replaceAll("\\bmeia\\s+duzia\\b", "6")
                .replaceAll("\\buma\\s+duzia\\b", "12")
                .replaceAll("\\bduzia\\b", "12")
                .replaceAll("\\b(um|uma)\\b", "1")
                .replaceAll("\\b(dois|duas)\\b", "2")
                .replaceAll("\\btres\\b", "3")
                .replaceAll("\\bquatro\\b", "4")
                .replaceAll("\\bcinco\\b", "5")
                .replaceAll("\\bseis\\b", "6")
                .replaceAll("\\bsete\\b", "7")
                .replaceAll("\\boito\\b", "8")
                .replaceAll("\\bnove\\b", "9")
                .replaceAll("\\bdez\\b", "10");

        String formaPagamento = null;
        if (norm.contains("pix")) formaPagamento = "PIX";
        else if (norm.contains("dinheiro") || norm.contains("especie")) formaPagamento = "DINHEIRO";
        else if (norm.contains("cartao") || norm.contains("credito") || norm.contains("debito")) formaPagamento = "CARTAO";
        else if (norm.contains("fiado") || norm.contains("caderno") || norm.contains("a prazo")) formaPagamento = "FIADO";

        Double valorRecebido = null;
        var mTroco = java.util.regex.Pattern.compile("(?:deu|recebido|troco\\s+para|pago\\s+com)\\s*(?:r\\$)?\\s*(\\d+(?:[.,]\\d+)?)").matcher(norm);
        if (mTroco.find()) {
            try {
                valorRecebido = Double.parseDouble(mTroco.group(1).replace(",", "."));
            } catch (Exception ignored) {}
        }

        List<Pessoa> clientes = safeList(roteador.pessoas().listarTodasPessoas()).stream().filter(Pessoa::isCliente).toList();
        Long idCliente = null;
        String nomeCliente = null;
        var mCli = java.util.regex.Pattern.compile("(?:para\\s+o\\s+cliente|para\\s+a\\s+cliente|cliente|para)\\s+([a-z0-9\\s]{3,40}?)(?:\\s+(?:no|em|com|pelo|via)\\s+(?:pix|dinheiro|cartao|fiado)|$|,)").matcher(norm);
        if (mCli.find()) {
            String candCli = mCli.group(1).trim();
            List<Pessoa> achados = BuscaPalavrasParciaisUtil.filtrarEOrdenar(clientes, Pessoa::getNome, candCli);
            if (!achados.isEmpty()) {
                idCliente = achados.get(0).getId();
                nomeCliente = achados.get(0).getNome();
            }
        }
        if (idCliente == null) {
            for (Pessoa c : clientes) {
                String cn = normalizarTextoSemAcento(c.getNome()).toLowerCase(Locale.ROOT);
                if (cn.length() >= 4 && norm.contains(cn)) {
                    idCliente = c.getId();
                    nomeCliente = c.getNome();
                    break;
                }
            }
        }

        String corpoItens = norm
                .replaceAll("\\b(vender|vendi|vende|venda|adicionar|adicione|bota|coloca|registra|lancar|quero|vou|para|o|a|os|as|de|do|da|dos|das)\\b", " ")
                .replaceAll("\\b(no|em|com|pelo|via)\\s+(pix|dinheiro|especie|cartao|credito|debito|fiado|a\\s+prazo)\\b", " ")
                .replaceAll("(?:deu|recebido|troco\\s+para|pago\\s+com)\\s*(?:r\\$)?\\s*\\d+(?:[.,]\\d+)?", " ")
                .replaceAll("\\s+", " ").trim();

        List<Produto> todosProdutos = safeList(roteador.produtos().listarTodosProdutos());
        List<Map<String, Object>> itensIdentificados = new ArrayList<>();
        List<String> trechos = Arrays.asList(norm.split("\\s*(?:,|\\be\\b)\\s*"));
        for (String t : trechos) {
            String clean = t.replaceAll("^(?:vender|vendi|vende|venda|adicionar|adicione|quero|vou)\\s+", "")
                    .replaceAll("\\b(no|em|com|pelo|via)\\s+(pix|dinheiro|especie|cartao|credito|debito|fiado).*$", "")
                    .trim();
            if (clean.isBlank()) continue;
            var mQtdProd = java.util.regex.Pattern.compile("^(\\d+(?:[.,]\\d+)?)\\s*(?:x|\\*)?\\s+(.+)$").matcher(clean);
            double qtd = 1.0;
            String termoProd = clean;
            if (mQtdProd.find()) {
                qtd = Math.max(0.01, Double.parseDouble(mQtdProd.group(1).replace(",", ".")));
                termoProd = mQtdProd.group(2).trim();
            }
            termoProd = termoProd.replaceAll("^(?:de|do|da|dos|das|unidades?|cx|caixas?|un|pct|pacotes?|cartelas?)\\s+", "").trim();
            if (termoProd.isBlank()) continue;

            List<Produto> match = BuscaPalavrasParciaisUtil.filtrarEOrdenar(todosProdutos, Produto::getNome, termoProd);
            if (match.isEmpty() && !corpoItens.isBlank()) {
                match = BuscaPalavrasParciaisUtil.filtrarEOrdenar(todosProdutos, Produto::getNome,
                        termoProd.replaceAll("s\\b", ""));
            }
            if (!match.isEmpty()) {
                Produto chosen = match.get(0);
                Map<String, Object> itemDto = new LinkedHashMap<>();
                itemDto.put("idProduto", chosen.getId());
                itemDto.put("nome", chosen.getNome());
                itemDto.put("preco", chosen.getPrecoVenda() != null ? chosen.getPrecoVenda().doubleValue() : 0.0);
                itemDto.put("quantidade", qtd);
                itemDto.put("unidade", chosen.getUm() != null ? chosen.getUm().getSigla() : "UN");
                itensIdentificados.add(itemDto);
            }
        }

        if (itensIdentificados.isEmpty() && !corpoItens.isBlank()) {
            List<Produto> fallback = BuscaPalavrasParciaisUtil.filtrarEOrdenar(todosProdutos, Produto::getNome, corpoItens);
            if (!fallback.isEmpty()) {
                Produto chosen = fallback.get(0);
                Map<String, Object> itemDto = new LinkedHashMap<>();
                itemDto.put("idProduto", chosen.getId());
                itemDto.put("nome", chosen.getNome());
                itemDto.put("preco", chosen.getPrecoVenda() != null ? chosen.getPrecoVenda().doubleValue() : 0.0);
                itemDto.put("quantidade", 1.0);
                itemDto.put("unidade", chosen.getUm() != null ? chosen.getUm().getSigla() : "UN");
                itensIdentificados.add(itemDto);
            }
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("sucesso", !itensIdentificados.isEmpty() || formaPagamento != null || idCliente != null);
        res.put("textoOriginal", textoOriginal);
        res.put("itens", itensIdentificados);
        res.put("idCliente", idCliente);
        res.put("nomeCliente", nomeCliente);
        res.put("formaPagamento", formaPagamento);
        res.put("valorRecebido", valorRecebido);
        res.put("confirmadoAutomaticamente", false);
        res.put("mensagem", itensIdentificados.isEmpty()
                ? "Não identifiquei o produto na fala \"" + textoOriginal + "\". Diga por exemplo: \"2 cartelas de ovo no pix\"."
                : "Adicionado ao cupom do PDV para conferência. Pressione F2 ou clique em Finalizar Venda para confirmar.");
        return res;
    }

    // ==================== NOTAS (VENDA, COMPRA, PERDA, DEVOLUCAO) ====================

    private class NotasHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            configurarCors(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            try {
                String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
                String path = ex.getRequestURI().getPath();
                if ("GET".equals(method)) {
                    if (path.endsWith("/vinculos")) {
                        String[] parts = path.split("/");
                        Long idNota = Long.parseLong(parts[parts.length - 2]);
                        Map<String, Object> rastreio = construirRastreioVinculosNota(idNota);
                        if (rastreio == null) {
                            enviarJson(ex, 404, Map.of("sucesso", false, "mensagem", "Nota #" + idNota + " nao encontrada."));
                        } else {
                            enviarJson(ex, 200, rastreio);
                        }
                        return;
                    }
                    enviarJson(ex, 200, Map.of("notas", listarNotasDto()));
                    return;
                }
                if ("POST".equals(method)) {
                    Map<String, Object> body = lerBodyMap(ex);
                    if (path.endsWith("/venda")) {
                        enviarRespostaEndpoint(ex, processarVendaWeb(body));
                    } else if (path.endsWith("/compra")) {
                        enviarRespostaEndpoint(ex, roteador.executarEndpoint(RotaSistema.NOTA_COMPRA_EMITIR, body));
                    } else if (path.endsWith("/perda")) {
                        enviarRespostaEndpoint(ex, roteador.executarEndpoint(RotaSistema.ESTOQUE_BAIXAR_PERDA_DIRETA, body));
                    } else if (path.endsWith("/devolucao")) {
                        enviarRespostaEndpoint(ex, roteador.executarEndpoint(RotaSistema.NOTA_DEVOLUCAO_REGISTRAR, body));
                    } else {
                        ex.sendResponseHeaders(404, -1);
                    }
                    return;
                }
                ex.sendResponseHeaders(405, -1);
            } catch (Exception e) {
                enviarJson(ex, 400, Map.of("sucesso", false, "mensagem", traduzirErro(e.getMessage())));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private RespostaEndpoint<Object> processarVendaWeb(Map<String, Object> body) {
        // Suporte a Venda Rapida (valor avulso sem produto previo)
        if (Boolean.parseBoolean(String.valueOf(body.getOrDefault("vendaRapida", "false")))) {
            BigDecimal valorAvulso = new BigDecimal(String.valueOf(body.getOrDefault("valorAvulso", "0")));
            if (valorAvulso.compareTo(BigDecimal.ZERO) <= 0) {
                return RespostaEndpoint.erro("/notas/venda", "Informe um valor maior que zero para a venda rapida.");
            }
            String descItem = String.valueOf(body.getOrDefault("descricaoAvulsa", "Item Avulso Balcao")).trim();
            if (descItem.isBlank()) descItem = "Item Avulso Balcao";

            Produto pAvulso = roteador.produtos().buscarPorNome(descItem);
            if (pAvulso == null) {
                roteador.executarEndpoint(RotaSistema.PRODUTO_FISICO_CADASTRAR, Map.of(
                        "nome", descItem,
                        "descricao", "Venda rapida de balcao",
                        "precoVenda", valorAvulso.toPlainString(),
                        "siglaUm", "UN"
                ));
                pAvulso = roteador.produtos().buscarPorNome(descItem);
            } else {
                roteador.executarEndpoint(RotaSistema.PRODUTO_CATALOGO_ATUALIZAR_PRECO, Map.of(
                        "idProduto", pAvulso.getId(),
                        "novoPreco", valorAvulso.toPlainString()
                ));
            }

            List<Pessoa> fornecedores = safeList(roteador.pessoas().listarFornecedores());
            Pessoa forn = fornecedores.isEmpty()
                    ? (Pessoa) roteador.executarEndpoint(RotaSistema.PESSOA_SIMPLES_CADASTRAR,
                            Map.of("nome", "Balcao Interno", "isFornecedor", true, "isCliente", false)).dados()
                    : fornecedores.get(0);

            roteador.executarEndpoint(RotaSistema.NOTA_COMPRA_EMITIR, Map.of(
                    "idFornecedor", forn.getId(),
                    "descricao", "Reposicao automatica venda rapida",
                    "itens", List.of(Map.of("idProduto", pAvulso.getId(), "quantidade", 1, "valor", valorAvulso.toPlainString())),
                    "pagamentos", List.of(Map.of("codigoForma", "DINHEIRO", "valor", valorAvulso.toPlainString()))
            ));

            Map<String, Object> novaBody = new LinkedHashMap<>(body);
            novaBody.put("itens", List.of(Map.of("idProduto", pAvulso.getId(), "quantidade", 1)));
            if (!novaBody.containsKey("pagamentos")) {
                String forma = String.valueOf(body.getOrDefault("formaPagamento", "DINHEIRO"));
                novaBody.put("pagamentos", List.of(Map.of("codigoForma", forma, "valor", valorAvulso.toPlainString())));
            }
            body = novaBody;
        }

        if (body.get("itens") instanceof List<?> listaItens && !listaItens.isEmpty()) {
            Map<Long, BigDecimal> lotesEspecificos = new LinkedHashMap<>();
            Map<Produto, BigDecimal> itensFifo = new LinkedHashMap<>();
            for (Object obj : listaItens) {
                if (!(obj instanceof Map<?, ?> im)) continue;
                Long idLote = parseLong(im.get("idLote"));
                String qStr = String.valueOf(im.get("quantidade") != null ? im.get("quantidade") : "1").replace(",", ".");
                BigDecimal qtd = new BigDecimal(qStr);
                if (idLote != null && idLote > 0) {
                    lotesEspecificos.merge(idLote, qtd, BigDecimal::add);
                } else {
                    Long idProd = parseLong(im.get("idProduto"));
                    if (idProd != null) {
                        Produto pr = roteador.produtos().buscarPorId(idProd);
                        if (pr != null) {
                            itensFifo.merge(pr, qtd, BigDecimal::add);
                        }
                    }
                }
            }
            if (!lotesEspecificos.isEmpty()) {
                if (itensFifo.isEmpty()) {
                    Map<String, Object> bodyLote = new LinkedHashMap<>(body);
                    bodyLote.put("lotesEQuantidades", lotesEspecificos);
                    return roteador.executarEndpoint(RotaSistema.NOTA_VENDA_EMITIR_LOTE_DESEJAVEL, bodyLote);
                } else {
                    Long idCli = parseLong(body.get("idCliente"));
                    Pessoa cli = idCli != null ? roteador.pessoas().buscarPorId(idCli) : null;
                    String desc = String.valueOf(body.getOrDefault("descricao", "Venda Balcao Mista (Lote + FIFO)"));
                    List<NotaPagamento> pagsConvertidos = new ArrayList<>();
                    if (body.get("pagamentos") instanceof List<?> rawPags) {
                        for (Object po : rawPags) {
                            if (po instanceof Map<?, ?> pm) {
                                String cod = String.valueOf(pm.get("codigoForma") != null ? pm.get("codigoForma") : "PIX").toUpperCase(Locale.ROOT);
                                BigDecimal val = new BigDecimal(String.valueOf(pm.get("valor") != null ? pm.get("valor") : "0").replace(",", "."));
                                String mod = String.valueOf(pm.get("modalidade") != null ? pm.get("modalidade") : "");
                                if ("BOLETO".equalsIgnoreCase(cod) || "A_PRAZO".equalsIgnoreCase(mod) || "PRAZO".equalsIgnoreCase(mod)) {
                                    pagsConvertidos.add(roteador.pagamentos().criarPagamentoAPrazo(cod, val, LocalDate.now().plusDays(30)));
                                } else {
                                    pagsConvertidos.add(roteador.pagamentos().criarPagamentoAVista(cod, val, val, BigDecimal.ZERO));
                                }
                            }
                        }
                    }
                    NotaVenda nv = roteador.notas().emitirVendaMistaLoteEFifo(cli, desc, lotesEspecificos, itensFifo, pagsConvertidos, LocalDateTime.now());
                    return RespostaEndpoint.ok(RotaSistema.NOTA_VENDA_EMITIR_LOTE_DESEJAVEL, "Venda registrada com sucesso (Nota #" + nv.getId() + ").", nv);
                }
            }
        }

        boolean temCliente = body.containsKey("idCliente") && body.get("idCliente") != null
                && !String.valueOf(body.get("idCliente")).isBlank();
        RotaSistema rota = temCliente
                ? RotaSistema.NOTA_VENDA_EMITIR_FIFO
                : RotaSistema.NOTA_VENDA_EMITIR_BALCAO_CLIENTE_PADRAO;
        return roteador.executarEndpoint(rota, body);
    }

    private List<Map<String, Object>> listarNotasDto() {
        List<Nota> notas = safeList(roteador.notas().listarTodasNotas());
        List<Map<String, Object>> out = new ArrayList<>();
        int start = Math.max(0, notas.size() - 40);
        for (int i = notas.size() - 1; i >= start; i--) {
            Nota n = notas.get(i);
            String tipo = "Nota";
            if (n instanceof NotaVenda) tipo = "Venda";
            else if (n instanceof NotaCompra) tipo = "Compra";
            else if (n instanceof NotaPerda) tipo = "Perda";
            else if (n instanceof NotaDevolucao) tipo = "Devolucao";

            List<Map<String, Object>> itens = new ArrayList<>();
            if (n.getItens() != null) {
                for (Item<?> it : n.getItens()) {
                    itens.add(Map.of(
                            "idItem", it.getId() != null ? it.getId() : 0L,
                            "idProduto", it.getProduto() != null ? it.getProduto().getId() : 0L,
                            "produto", it.getProduto() != null ? it.getProduto().getNome() : "Produto",
                            "quantidade", nz(it.getQuantidade()).doubleValue(),
                            "valor", nz(it.getValor()).doubleValue(),
                            "subtotal", nz(it.getSubtotal()).doubleValue()
                    ));
                }
            }

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", n.getId());
            m.put("tipo", tipo);
            m.put("pessoa", n.getPessoa() != null ? n.getPessoa().getNome() : "Consumidor Final");
            m.put("data", n.getDataGerada() != null ? n.getDataGerada().format(FMT_DATA_HORA_BR) : "");
            m.put("descricao", n.getDescricao() != null ? n.getDescricao() : "");
            m.put("valorTotal", nz(n.getValorTotal()).doubleValue());
            m.put("saldoRestante", nz(n.getSaldoRestante()).doubleValue());
            m.put("itens", itens);
            out.add(m);
        }
        return out;
    }

    // ==================== PESSOAS (CLIENTES E FORNECEDORES) ====================

    private class PessoasHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            configurarCors(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            try {
                String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
                String path = ex.getRequestURI().getPath();
                if ("GET".equals(method)) {
                    if (path.endsWith("/historico")) {
                        String[] parts = path.split("/");
                        Long idPessoa = Long.parseLong(parts[parts.length - 2]);
                        Map<String, Object> hist = roteador.pessoas().consultarHistoricoCompletoPessoa(idPessoa, null, null);
                        enviarJson(ex, 200, hist != null ? hist : Map.of());
                        return;
                    }
                    enviarJson(ex, 200, Map.of("pessoas", listarPessoasDto()));
                    return;
                }
                if ("POST".equals(method)) {
                    Map<String, Object> body = lerBodyMap(ex);
                    RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.PESSOA_SIMPLES_CADASTRAR, body);
                    enviarRespostaEndpoint(ex, resp);
                    return;
                }
                ex.sendResponseHeaders(405, -1);
            } catch (Exception e) {
                enviarJson(ex, 400, Map.of("sucesso", false, "mensagem", traduzirErro(e.getMessage())));
            }
        }
    }

    private @NotNull List<Map<String, Object>> listarPessoasDto() {
        List<Pessoa> pessoas = safeList(roteador.pessoas().listarTodasPessoas());
        List<Nota> notas = safeList(roteador.notas().listarTodasNotas());
        Map<Long, BigDecimal> receberPorPessoa = new HashMap<>();
        Map<Long, BigDecimal> pagarPorPessoa = new HashMap<>();
        for (Nota n : notas) {
            if (n.getPessoa() == null || n.getPessoa().getId() == null || n.getPagamentos() == null) continue;
            for (NotaPagamento np : n.getPagamentos()) {
                if (np.isLiquidado()) continue;
                BigDecimal v = nz(np.getValor());
                if (np instanceof PagamentoParcelado pp && pp.getParcelas() != null && !pp.getParcelas().isEmpty()) {
                    v = BigDecimal.ZERO;
                    for (ParcelaPagamento parc : pp.getParcelas()) {
                        if (parc.getDataQuitacao() == null) v = v.add(nz(parc.getValorTotalParcela()));
                    }
                }
                if (v.compareTo(BigDecimal.ZERO) > 0) {
                    if (n instanceof NotaVenda) receberPorPessoa.merge(n.getPessoa().getId(), v, BigDecimal::add);
                    else if (n instanceof NotaCompra) pagarPorPessoa.merge(n.getPessoa().getId(), v, BigDecimal::add);
                }
            }
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Pessoa p : pessoas) {
            String doc = "";
            if (p instanceof PessoaFisica pf && pf.getCpf() != null) doc = pf.getCpf();
            else if (p instanceof PessoaJuridica pj && pj.getCnpj() != null) doc = pj.getCnpj();

            String papel = p.isCliente() && p.isFornecedor() ? "Ambos" : (p.isFornecedor() ? "Fornecedor" : "Cliente");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("nome", p.getNome());
            m.put("papel", papel);
            m.put("cliente", p.isCliente());
            m.put("fornecedor", p.isFornecedor());
            m.put("documento", doc);
            m.put("limite", nz(p.getLimite()).doubleValue());
            m.put("saldoReceber", round2(receberPorPessoa.getOrDefault(p.getId(), BigDecimal.ZERO).doubleValue()));
            m.put("saldoPagar", round2(pagarPorPessoa.getOrDefault(p.getId(), BigDecimal.ZERO).doubleValue()));
            out.add(m);
        }
        return out;
    }

    // ==================== FINANCEIRO, DRE BACEN & RASTREIO DE VINCULOS ====================

    private Map<String, Object> handleFinanceiro(HttpExchange ex) {
        List<Nota> notas = safeList(roteador.notas().listarTodasNotas());
        List<FormaPagamento> formas = safeList(roteador.pagamentos().listarFormasPagamentoAtivas());
        LocalDate hoje = LocalDate.now();

        BigDecimal receitaBruta = BigDecimal.ZERO;
        BigDecimal cmvTotal = BigDecimal.ZERO;
        BigDecimal taxasPagamento = BigDecimal.ZERO;
        BigDecimal totalCompras = BigDecimal.ZERO;
        BigDecimal totalPerdas = BigDecimal.ZERO;
        BigDecimal totalDevolucoes = BigDecimal.ZERO;
        BigDecimal perdasElegiveisAbatimento = BigDecimal.ZERO;

        BigDecimal totalEntradasCaixa = BigDecimal.ZERO;
        BigDecimal totalSaidasCaixa = BigDecimal.ZERO;
        BigDecimal totalReceber = BigDecimal.ZERO;
        BigDecimal totalPagar = BigDecimal.ZERO;

        Map<String, double[]> mapaFormas = new LinkedHashMap<>();
        List<Map<String, Object>> titulosEmAberto = new ArrayList<>();
        List<Map<String, Object>> cadeiaNotas = new ArrayList<>();

        for (Nota n : notas) {
            if (n instanceof NotaVenda nv) {
                receitaBruta = receitaBruta.add(nz(nv.getValorTotal()));
                cmvTotal = cmvTotal.add(nz(nv.getCustoTotalMercadoriaVendida()));
                taxasPagamento = taxasPagamento.add(nz(nv.getCustoTaxasPagamento()));
            } else if (n instanceof NotaCompra) {
                totalCompras = totalCompras.add(nz(n.getValorTotal()));
            } else if (n instanceof NotaPerda np) {
                BigDecimal perdaVal = nz(np.getValorCustoPerda());
                totalPerdas = totalPerdas.add(perdaVal);
                if (np.getNotaCompraAbatimento() == null && np.isPerdaDentroDaValidade()) {
                    perdasElegiveisAbatimento = perdasElegiveisAbatimento.add(perdaVal);
                }
            } else if (n instanceof NotaDevolucao) {
                totalDevolucoes = totalDevolucoes.add(nz(n.getValorTotal()));
            }

            if (n.getPagamentos() != null) {
                for (NotaPagamento np : n.getPagamentos()) {
                    BigDecimal val = nz(np.getValor());
                    String nomeForma = np.getFormaPagamento() != null ? np.getFormaPagamento().getNome() : "Outros";

                    if (np.isLiquidado()) {
                        if (n instanceof NotaVenda) {
                            totalEntradasCaixa = totalEntradasCaixa.add(val);
                            double[] acc = mapaFormas.computeIfAbsent(nomeForma, k -> new double[2]);
                            acc[0] += val.doubleValue();
                            acc[1] += 1;
                        } else if (n instanceof NotaCompra) {
                            totalSaidasCaixa = totalSaidasCaixa.add(val);
                        }
                    } else {
                        if (n instanceof NotaVenda) totalReceber = totalReceber.add(val);
                        if (n instanceof NotaCompra) totalPagar = totalPagar.add(val);

                        if (np instanceof PagamentoParcelado pp && pp.getParcelas() != null && !pp.getParcelas().isEmpty()) {
                            for (ParcelaPagamento parc : pp.getParcelas()) {
                                if (parc.getDataQuitacao() != null) continue;
                                String vencP = parc.getDataVencimento() != null ? parc.getDataVencimento().format(FMT_DATA_BR) : "";
                                boolean vencidaP = parc.getDataVencimento() != null && hoje.isAfter(parc.getDataVencimento());
                                Map<String, Object> t = new LinkedHashMap<>();
                                t.put("idPagamento", np.getId());
                                t.put("numeroParcela", parc.getNumeroParcela());
                                t.put("idNota", n.getId());
                                t.put("tipoNota", n instanceof NotaCompra ? "A Pagar (Parcela)" : "A Receber (Parcela)");
                                t.put("pessoa", n.getPessoa() != null ? n.getPessoa().getNome() : "Consumidor Final");
                                t.put("forma", nomeForma + " (" + parc.getNumeroParcela() + "/" + pp.getParcelas().size() + ")");
                                t.put("valor", nz(parc.getValorTotalParcela()).doubleValue());
                                t.put("vencimento", vencP);
                                t.put("vencido", vencidaP);
                                t.put("parcelado", true);
                                titulosEmAberto.add(t);
                            }
                        } else {
                            String venc = "";
                            boolean vencido = false;
                            if (np instanceof PagamentoAPrazo ap && ap.getDataVencimento() != null) {
                                venc = ap.getDataVencimento().format(FMT_DATA_BR);
                                vencido = ap.isVencido(hoje);
                            }
                            Map<String, Object> t = new LinkedHashMap<>();
                            t.put("idPagamento", np.getId());
                            t.put("idNota", n.getId());
                            t.put("tipoNota", n instanceof NotaCompra ? "A Pagar (Compra)" : "A Receber (Fiado/Venda)");
                            t.put("pessoa", n.getPessoa() != null ? n.getPessoa().getNome() : "Consumidor Final");
                            t.put("forma", nomeForma);
                            t.put("valor", val.doubleValue());
                            t.put("vencimento", venc);
                            t.put("vencido", vencido);
                            t.put("parcelado", false);
                            titulosEmAberto.add(t);
                        }
                    }
                }
            }
        }

        BigDecimal lucroBruto = receitaBruta.subtract(cmvTotal);
        BigDecimal lucroLiquido = lucroBruto.subtract(taxasPagamento).subtract(totalPerdas);
        double margemPct = receitaBruta.compareTo(BigDecimal.ZERO) > 0
                ? lucroLiquido.multiply(new BigDecimal("100")).divide(receitaBruta, 2, RoundingMode.HALF_EVEN).doubleValue()
                : 0.0;
        BigDecimal saldoCaixaLiquido = totalEntradasCaixa.subtract(totalSaidasCaixa);

        // Monta resumo rastreavel das 50 notas mais recentes
        int inicioCadeia = Math.max(0, notas.size() - 50);
        for (int i = notas.size() - 1; i >= inicioCadeia; i--) {
            Nota n = notas.get(i);
            cadeiaNotas.add(resumirNotaParaCadeia(n, notas));
        }

        List<Map<String, Object>> porFormaDto = new ArrayList<>();
        for (var e : mapaFormas.entrySet()) {
            porFormaDto.add(Map.of(
                    "forma", e.getKey(),
                    "valor", round2(e.getValue()[0]),
                    "quantidade", (int) e.getValue()[1]
            ));
        }

        List<Map<String, Object>> formasDto = new ArrayList<>();
        for (FormaPagamento fp : formas) {
            formasDto.add(Map.of(
                    "codigo", fp.getCodigo(),
                    "nome", fp.getNome(),
                    "permiteAVista", fp.isPermiteAVista(),
                    "permiteAPrazo", fp.isPermiteAPrazo()
            ));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalVendas", receitaBruta.doubleValue());
        out.put("receitaBruta", receitaBruta.doubleValue());
        out.put("cmvTotal", cmvTotal.doubleValue());
        out.put("taxasPagamento", taxasPagamento.doubleValue());
        out.put("lucroBruto", lucroBruto.doubleValue());
        out.put("lucroLiquido", lucroLiquido.doubleValue());
        out.put("margemPercentual", margemPct);
        out.put("totalCompras", totalCompras.doubleValue());
        out.put("totalPerdas", totalPerdas.doubleValue());
        out.put("totalDevolucoes", totalDevolucoes.doubleValue());
        out.put("perdasElegiveisAbatimento", perdasElegiveisAbatimento.doubleValue());
        out.put("totalEntradasCaixa", totalEntradasCaixa.doubleValue());
        out.put("totalSaidasCaixa", totalSaidasCaixa.doubleValue());
        out.put("saldoCaixaLiquido", saldoCaixaLiquido.doubleValue());
        out.put("totalReceber", totalReceber.doubleValue());
        out.put("totalPagar", totalPagar.doubleValue());
        out.put("porFormaPagamento", porFormaDto);
        out.put("titulosEmAberto", titulosEmAberto);
        out.put("cadeiaNotas", cadeiaNotas);
        out.put("formasPagamento", formasDto);
        return out;
    }

    private String tipoAmigavelNota(Nota n) {
        if (n instanceof NotaVenda) return "Venda";
        if (n instanceof NotaCompra) return "Compra";
        if (n instanceof NotaPerda) return "Perda";
        if (n instanceof NotaDevolucao) return "Devolucao";
        return "Nota";
    }

    private Map<String, Object> resumirNotaParaCadeia(Nota n, List<Nota> todas) {
        int vinculos = 0;
        List<String> tags = new ArrayList<>();

        if (n instanceof NotaVenda nv) {
            Set<Long> comprasOrig = new LinkedHashSet<>();
            if (nv.getItens() != null) {
                for (Item<?> it : nv.getItens()) {
                    if (it.getItemOrigem() != null && it.getItemOrigem().getNota() != null) {
                        comprasOrig.add(it.getItemOrigem().getNota().getId());
                    }
                }
            }
            if (!comprasOrig.isEmpty()) {
                vinculos += comprasOrig.size();
                tags.add("Lote de Compra #" + comprasOrig.iterator().next());
            }
            int devs = nv.getDevolucoes() != null ? nv.getDevolucoes().size() : 0;
            if (devs > 0) {
                vinculos += devs;
                tags.add(devs + " devolucao(oes)");
            }
        } else if (n instanceof NotaCompra nc) {
            long vendasDeriv = contarVendasDaCompra(nc.getId(), todas);
            if (vendasDeriv > 0) {
                vinculos += (int) vendasDeriv;
                tags.add(vendasDeriv + " venda(s) do lote");
            }
            int abat = nc.getNotasPerdaAbatidas() != null ? nc.getNotasPerdaAbatidas().size() : 0;
            if (abat > 0) {
                vinculos += abat;
                tags.add(abat + " perda(s) abatida(s)");
            }
        } else if (n instanceof NotaDevolucao nd) {
            if (nd.getNotaVenda() != null) {
                vinculos++;
                tags.add("Da Venda #" + nd.getNotaVenda().getId());
            }
            if (nd.getNotaPerdaGerada() != null) {
                vinculos++;
                tags.add("Gerou Perda #" + nd.getNotaPerdaGerada().getId());
            }
        } else if (n instanceof NotaPerda np) {
            if (np.getNotaDevolucao() != null) {
                vinculos++;
                tags.add("Da Devolucao #" + np.getNotaDevolucao().getId());
            }
            if (np.getNotaCompraOrigem() != null) {
                vinculos++;
                tags.add("Lote Compra #" + np.getNotaCompraOrigem().getId());
            }
            if (np.getNotaCompraAbatimento() != null) {
                vinculos++;
                tags.add("Abatida na Compra #" + np.getNotaCompraAbatimento().getId());
            }
        }

        if (n.getVinculoFatorExterno() != null) {
            tags.add("Clima/Rio");
        }

        boolean quitada = n.getPagamentos() == null || n.getPagamentos().isEmpty()
                || n.getPagamentos().stream().allMatch(NotaPagamento::isLiquidado);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", n.getId());
        m.put("tipo", tipoAmigavelNota(n));
        m.put("pessoa", n.getPessoa() != null ? n.getPessoa().getNome() : "Consumidor Final");
        m.put("data", n.getDataGerada() != null ? n.getDataGerada().format(FMT_DATA_HORA_BR) : "");
        m.put("valorTotal", nz(n.getValorTotal()).doubleValue());
        m.put("lucroLiquido", (n instanceof NotaVenda nv) ? nz(nv.getLucroLiquidoVenda()).doubleValue() : 0.0);
        m.put("statusPagamento", quitada ? "Quitada" : "Em aberto");
        m.put("qtdVinculos", vinculos);
        m.put("resumoVinculos", tags.isEmpty() ? "Sem vinculos cruzados" : String.join(" • ", tags));
        return m;
    }

    private long contarVendasDaCompra(Long idCompra, List<Nota> todas) {
        if (idCompra == null) return 0;
        long total = 0;
        for (Nota outra : todas) {
            if (outra instanceof NotaVenda nv && nv.getItens() != null) {
                boolean usa = nv.getItens().stream().anyMatch(it ->
                        it.getItemOrigem() != null && it.getItemOrigem().getNota() != null
                                && Objects.equals(it.getItemOrigem().getNota().getId(), idCompra));
                if (usa) total++;
            }
        }
        return total;
    }

    private Nota hidratarNota(Nota possivelProxy, Map<Long, Nota> notasPorId) {
        if (possivelProxy == null) return null;
        Long id = possivelProxy.getId();
        return (id != null && notasPorId.containsKey(id)) ? notasPorId.get(id) : possivelProxy;
    }

    private Map<String, Object> construirRastreioVinculosNota(Long idNota) {
        Nota alvo = roteador.notas().buscarNotaPorId(idNota);
        if (alvo == null) return null;
        List<Nota> todas = safeList(roteador.notas().listarTodasNotas());
        Map<Long, Nota> notasPorId = new LinkedHashMap<>();
        for (Nota n : todas) {
            if (n != null && n.getId() != null) notasPorId.put(n.getId(), n);
        }
        notasPorId.put(alvo.getId(), alvo);

        Map<String, Object> notaDto = new LinkedHashMap<>();
        notaDto.put("id", alvo.getId());
        notaDto.put("tipo", tipoAmigavelNota(alvo));
        notaDto.put("pessoa", alvo.getPessoa() != null ? alvo.getPessoa().getNome() : "Consumidor Final");
        notaDto.put("data", alvo.getDataGerada() != null ? alvo.getDataGerada().format(FMT_DATA_HORA_BR) : "");
        notaDto.put("descricao", alvo.getDescricao() != null ? alvo.getDescricao() : "");
        notaDto.put("valorTotal", nz(alvo.getValorTotal()).doubleValue());
        notaDto.put("cmv", (alvo instanceof NotaVenda nv) ? nz(nv.getCustoTotalMercadoriaVendida()).doubleValue() : 0.0);
        notaDto.put("lucroLiquido", (alvo instanceof NotaVenda nv) ? nz(nv.getLucroLiquidoVenda()).doubleValue() : 0.0);
        notaDto.put("margemPct", (alvo instanceof NotaVenda nv && nv.getMargemLucroPercentual() != null) ? nv.getMargemLucroPercentual().doubleValue() : 0.0);

        List<Map<String, Object>> origens = new ArrayList<>();
        List<Map<String, Object>> derivadas = new ArrayList<>();
        Set<Long> origensVistas = new HashSet<>();
        Set<Long> derivadasVistas = new HashSet<>();

        List<Map<String, Object>> itensDto = new ArrayList<>();
        if (alvo.getItens() != null) {
            for (Item<?> it : alvo.getItens()) {
                Long idLoteOrig = it.getItemOrigem() != null ? it.getItemOrigem().getId() : null;
                Nota notaCompraOrig = (it.getItemOrigem() != null && it.getItemOrigem().getNota() != null)
                        ? hidratarNota(it.getItemOrigem().getNota(), notasPorId)
                        : null;
                if (notaCompraOrig != null && !Objects.equals(notaCompraOrig.getId(), alvo.getId()) && origensVistas.add(notaCompraOrig.getId())) {
                    origens.add(linkNotaDto(notaCompraOrig, "Forneceu lote #" + idLoteOrig));
                }
                boolean isItemRessarcimento = alvo instanceof NotaCompra nc
                        && (it.getDesconto() != null && it.getDesconto().compareTo(it.getSubtotalBruto()) >= 0
                        && nc.getNotasPerdaAbatidas() != null && !nc.getNotasPerdaAbatidas().isEmpty());

                Map<String, Object> im = new LinkedHashMap<>();
                im.put("idItem", it.getId());
                im.put("produto", it.getProduto() != null ? it.getProduto().getNome() : "Produto");
                im.put("quantidade", nz(it.getQuantidade()).doubleValue());
                im.put("valor", nz(it.getValor()).doubleValue());
                im.put("subtotal", nz(it.getSubtotal()).doubleValue());
                im.put("custoUnitario", nz(it.getCustoUnitarioOrigem()).doubleValue());
                im.put("lucroItem", (alvo instanceof NotaVenda) ? nz(it.getLucroLiquidoItem()).doubleValue() : 0.0);
                im.put("idLoteOrigem", idLoteOrig);
                im.put("idNotaCompraOrigem", notaCompraOrig != null ? notaCompraOrig.getId() : null);
                im.put("fornecedorOrigem", notaCompraOrig != null && notaCompraOrig.getPessoa() != null ? notaCompraOrig.getPessoa().getNome() : "");
                im.put("itemRessarcimento", isItemRessarcimento);
                itensDto.add(im);
            }
        }

        // Vinculos explicitos diretos
        if (alvo instanceof NotaDevolucao nd) {
            Nota nvHid = hidratarNota(nd.getNotaVenda(), notasPorId);
            if (nvHid != null && origensVistas.add(nvHid.getId())) {
                origens.add(linkNotaDto(nvHid, "Venda original devolvida"));
            }
            Nota npHid = hidratarNota(nd.getNotaPerdaGerada(), notasPorId);
            if (npHid != null && derivadasVistas.add(npHid.getId())) {
                derivadas.add(linkNotaDto(npHid, "Perda pos-venda gerada"));
            }
        } else if (alvo instanceof NotaPerda np) {
            Nota ndHid = hidratarNota(np.getNotaDevolucao(), notasPorId);
            if (ndHid != null && origensVistas.add(ndHid.getId())) {
                origens.add(linkNotaDto(ndHid, "Devolucao que originou a perda"));
            }
            Nota ncOrig = hidratarNota(np.getNotaCompraOrigem(), notasPorId);
            if (ncOrig != null && origensVistas.add(ncOrig.getId())) {
                origens.add(linkNotaDto(ncOrig, "Compra original do lote perdido"));
            }
            Nota ncAbat = hidratarNota(np.getNotaCompraAbatimento(), notasPorId);
            if (ncAbat != null && derivadasVistas.add(ncAbat.getId())) {
                derivadas.add(linkNotaDto(ncAbat, "Compra de ressarcimento / abatimento"));
            }
        }

        // Procura derivadas reversas em todas as notas hidratadas
        for (Nota outra : todas) {
            if (Objects.equals(outra.getId(), alvo.getId())) continue;
            if (alvo instanceof NotaCompra && outra instanceof NotaVenda nv && nv.getItens() != null) {
                boolean consumiu = nv.getItens().stream().anyMatch(it ->
                        it.getItemOrigem() != null && it.getItemOrigem().getNota() != null
                                && Objects.equals(it.getItemOrigem().getNota().getId(), alvo.getId()));
                if (consumiu && derivadasVistas.add(nv.getId())) {
                    derivadas.add(linkNotaDto(nv, "Venda que consumiu lote desta compra"));
                }
            }
            if (alvo instanceof NotaCompra && outra instanceof NotaPerda np) {
                if (np.getNotaCompraOrigem() != null && Objects.equals(np.getNotaCompraOrigem().getId(), alvo.getId()) && derivadasVistas.add(np.getId())) {
                    derivadas.add(linkNotaDto(np, "Perda vinculada a lote desta compra"));
                }
                if (np.getNotaCompraAbatimento() != null && Objects.equals(np.getNotaCompraAbatimento().getId(), alvo.getId()) && origensVistas.add(np.getId())) {
                    origens.add(linkNotaDto(np, "Perda ressarcida/abatida nesta compra"));
                }
            }
            if (alvo instanceof NotaVenda && outra instanceof NotaDevolucao nd
                    && nd.getNotaVenda() != null && Objects.equals(nd.getNotaVenda().getId(), alvo.getId())
                    && derivadasVistas.add(nd.getId())) {
                derivadas.add(linkNotaDto(nd, "Devolucao desta venda"));
            }
        }

        // Cadeia completa em 5 estagios: Origem (Compra) -> Venda -> Devolucao -> Perda -> Ressarcimento (Compra + Item de Ressarcimento)
        Map<String, Object> cadeiaCompleta = construirCadeiaCincoEstagios(alvo, todas, notasPorId);

        List<Map<String, Object>> pagsDto = new ArrayList<>();
        if (alvo.getPagamentos() != null) {
            for (NotaPagamento np : alvo.getPagamentos()) {
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("idPagamento", np.getId());
                pm.put("forma", np.getFormaPagamento() != null ? np.getFormaPagamento().getNome() : "Pagamento");
                pm.put("valor", nz(np.getValor()).doubleValue());
                pm.put("liquidado", np.isLiquidado());
                pm.put("modalidade", np instanceof PagamentoParcelado ? "Parcelado" : (np instanceof PagamentoAPrazo ? "A Prazo" : "A Vista"));
                if (np instanceof PagamentoAPrazo ap && ap.getDataVencimento() != null) {
                    pm.put("vencimento", ap.getDataVencimento().format(FMT_DATA_BR));
                }
                pagsDto.add(pm);
            }
        }

        Map<String, Object> fatorDto = null;
        if (alvo.getVinculoFatorExterno() != null) {
            var vf = alvo.getVinculoFatorExterno();
            Coordenada coordVf = vf.getCoordenada();
            ClimaDiario climaVf = vf.getClimaRegistrado();
            NivelRioDiario rioVf = vf.getNivelRioRegistrado();
            fatorDto = new LinkedHashMap<>();
            fatorDto.put("cidadeUf", (coordVf.cidade() != null && !coordVf.cidade().isBlank() ? coordVf.cidade() : cidadeLoja)
                    + "/" + (coordVf.uf() != null && !coordVf.uf().isBlank() ? coordVf.uf() : ufLoja));
            fatorDto.put("tempMedia", climaVf.temperaturaMedia());
            fatorDto.put("chuvaMm", climaVf.precipitacaoMm());
            fatorDto.put("vazaoRio", rioVf.vazaoM3s());
            fatorDto.put("eventosAtivos", vf.getTotalEventosAtivos());
            fatorDto.put("calendario", vf.getResumoCalendario() != null ? vf.getResumoCalendario() : "");
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nota", notaDto);
        out.put("itens", itensDto);
        out.put("origens", origens);
        out.put("derivadas", derivadas);
        out.put("cadeiaCompleta", cadeiaCompleta);
        out.put("pagamentos", pagsDto);
        out.put("fatorExterno", fatorDto);
        return out;
    }

    private Map<String, Object> construirCadeiaCincoEstagios(Nota alvo, List<Nota> todas, Map<Long, Nota> notasPorId) {
        Set<Long> idsOrigemCompra = new LinkedHashSet<>();
        if (alvo instanceof NotaCompra nc) {
            idsOrigemCompra.add(nc.getId());
        } else if (alvo instanceof NotaVenda nv && nv.getItens() != null) {
            for (Item<?> it : nv.getItens()) {
                if (it.getItemOrigem() != null && it.getItemOrigem().getNota() != null) {
                    idsOrigemCompra.add(it.getItemOrigem().getNota().getId());
                }
            }
        } else if (alvo instanceof NotaDevolucao nd) {
            Nota vendaOrig = hidratarNota(nd.getNotaVenda(), notasPorId);
            if (vendaOrig != null && vendaOrig.getItens() != null) {
                for (Item<?> it : vendaOrig.getItens()) {
                    if (it.getItemOrigem() != null && it.getItemOrigem().getNota() != null) {
                        idsOrigemCompra.add(it.getItemOrigem().getNota().getId());
                    }
                }
            }
        } else if (alvo instanceof NotaPerda np) {
            if (np.getNotaCompraOrigem() != null) idsOrigemCompra.add(np.getNotaCompraOrigem().getId());
            if (np.getNotaCompraAbatimento() != null) idsOrigemCompra.add(np.getNotaCompraAbatimento().getId());
            if (np.getItens() != null) {
                for (Item<?> it : np.getItens()) {
                    if (it.getItemOrigem() != null && it.getItemOrigem().getNota() != null) {
                        idsOrigemCompra.add(it.getItemOrigem().getNota().getId());
                    }
                }
            }
        }

        Set<Long> idsLotesOrigem = new LinkedHashSet<>();
        List<Map<String, Object>> notasOrigem = new ArrayList<>();
        for (Long idC : idsOrigemCompra) {
            Nota c = notasPorId.get(idC);
            if (c instanceof NotaCompra nc) {
                notasOrigem.add(linkNotaDto(nc, "Nota de Compra Origem (Entrada FIFO)"));
                if (nc.getItens() != null) {
                    for (Item<?> it : nc.getItens()) {
                        if (it.getId() != null) idsLotesOrigem.add(it.getId());
                    }
                }
            }
        }

        Set<Long> idsVendas = new LinkedHashSet<>();
        List<Map<String, Object>> notasVenda = new ArrayList<>();
        for (Nota n : todas) {
            if (n instanceof NotaVenda nv) {
                boolean match = (alvo instanceof NotaVenda av && Objects.equals(av.getId(), nv.getId()))
                        || (nv.getItens() != null && nv.getItens().stream().anyMatch(it ->
                        it.getItemOrigem() != null && idsLotesOrigem.contains(it.getItemOrigem().getId())));
                if (match && idsVendas.add(nv.getId())) {
                    notasVenda.add(linkNotaDto(nv, "Venda (consumiu lote FIFO)"));
                }
            }
        }

        Set<Long> idsDevs = new LinkedHashSet<>();
        List<Map<String, Object>> notasDevolucao = new ArrayList<>();
        for (Nota n : todas) {
            if (n instanceof NotaDevolucao nd) {
                boolean match = (alvo instanceof NotaDevolucao ad && Objects.equals(ad.getId(), nd.getId()))
                        || (nd.getNotaVenda() != null && idsVendas.contains(nd.getNotaVenda().getId()))
                        || (alvo instanceof NotaPerda ap && ap.getNotaDevolucao() != null && Objects.equals(ap.getNotaDevolucao().getId(), nd.getId()));
                if (match && idsDevs.add(nd.getId())) {
                    notasDevolucao.add(linkNotaDto(nd, "Devolucao"));
                }
            }
        }

        Set<Long> idsPerdas = new LinkedHashSet<>();
        List<Map<String, Object>> notasPerda = new ArrayList<>();
        Set<Long> idsComprasRessarc = new LinkedHashSet<>();
        for (Nota n : todas) {
            if (n instanceof NotaPerda np) {
                boolean match = (alvo instanceof NotaPerda ap && Objects.equals(ap.getId(), np.getId()))
                        || (np.getNotaCompraOrigem() != null && idsOrigemCompra.contains(np.getNotaCompraOrigem().getId()))
                        || (np.getNotaCompraAbatimento() != null && idsOrigemCompra.contains(np.getNotaCompraAbatimento().getId()))
                        || (np.getNotaDevolucao() != null && idsDevs.contains(np.getNotaDevolucao().getId()))
                        || (np.getItens() != null && np.getItens().stream().anyMatch(it ->
                        it.getItemOrigem() != null && idsLotesOrigem.contains(it.getItemOrigem().getId())));
                if (match && idsPerdas.add(np.getId())) {
                    String papel = np.getNotaCompraAbatimento() != null
                            ? "Perda abatida na Compra #" + np.getNotaCompraAbatimento().getId()
                            : (np.isPerdaDentroDaValidade() ? "Perda elegivel para ressarcimento" : "Perda registrada");
                    notasPerda.add(linkNotaDto(np, papel));
                    if (np.getNotaCompraAbatimento() != null && np.getNotaCompraAbatimento().getId() != null) {
                        idsComprasRessarc.add(np.getNotaCompraAbatimento().getId());
                    }
                }
            }
        }

        List<Map<String, Object>> notasRessarcimento = new ArrayList<>();
        List<Map<String, Object>> itensRessarcimento = new ArrayList<>();
        for (Long idRes : idsComprasRessarc) {
            Nota cr = notasPorId.get(idRes);
            if (cr instanceof NotaCompra nc) {
                notasRessarcimento.add(linkNotaDto(nc, "Nota de Compra com Ressarcimento / Abatimento"));
                if (nc.getItens() != null) {
                    for (Item<?> it : nc.getItens()) {
                        boolean ehReposto = it.getDesconto() != null && it.getDesconto().compareTo(it.getSubtotalBruto()) >= 0;
                        if (ehReposto) {
                            itensRessarcimento.add(Map.of(
                                    "idNotaCompra", nc.getId(),
                                    "idItem", it.getId() != null ? it.getId() : 0L,
                                    "produto", it.getProduto() != null ? it.getProduto().getNome() : "Produto",
                                    "quantidade", nz(it.getQuantidade()).doubleValue(),
                                    "valorAbatido", nz(it.getDesconto()).doubleValue(),
                                    "descricao", "Item de ressarcimento (reposicao sem custo adicional)"
                            ));
                        }
                    }
                }
            }
        }
        // Inclui tambem o abatimento monetario das perdas vinculadas mesmo quando nao gerou item reposto gratuito
        for (Long idPerda : idsPerdas) {
            Nota p = notasPorId.get(idPerda);
            if (p instanceof NotaPerda np && np.getNotaCompraAbatimento() != null && np.getItens() != null) {
                Long idAbat = np.getNotaCompraAbatimento().getId();
                for (Item<?> ip : np.getItens()) {
                    itensRessarcimento.add(Map.of(
                            "idNotaCompra", idAbat,
                            "idItem", ip.getId() != null ? ip.getId() : 0L,
                            "produto", ip.getProduto() != null ? ip.getProduto().getNome() : "Produto",
                            "quantidade", nz(ip.getQuantidade()).doubleValue(),
                            "valorAbatido", nz(ip.getSubtotal()).doubleValue(),
                            "descricao", "Item de ressarcimento (abatido da Perda #" + np.getId() + " na Compra #" + idAbat + ")"
                    ));
                }
            }
        }

        Map<String, Object> cad = new LinkedHashMap<>();
        cad.put("notasOrigem", notasOrigem);
        cad.put("notasVenda", notasVenda);
        cad.put("notasDevolucao", notasDevolucao);
        cad.put("notasPerda", notasPerda);
        cad.put("notasRessarcimento", notasRessarcimento);
        cad.put("itensRessarcimento", itensRessarcimento);
        return cad;
    }

    private Map<String, Object> linkNotaDto(Nota n, String papel) {
        return Map.of(
                "id", n.getId(),
                "tipo", tipoAmigavelNota(n),
                "pessoa", n.getPessoa() != null ? n.getPessoa().getNome() : "Consumidor Final",
                "data", n.getDataGerada() != null ? n.getDataGerada().format(FMT_DATA_HORA_BR) : "",
                "valorTotal", nz(n.getValorTotal()).doubleValue(),
                "relacao", papel
        );
    }

    private Map<String, Object> handleQuitarPagamento(Map<String, Object> body) {
        Long idPagamento = parseLong(body.get("idPagamento"));
        if (idPagamento == null) {
            return Map.of("sucesso", false, "mensagem", "Informe o pagamento para quitar.");
        }
        NotaPagamento alvo = null;
        for (Nota n : safeList(roteador.notas().listarTodasNotas())) {
            if (n.getPagamentos() == null) continue;
            for (NotaPagamento np : n.getPagamentos()) {
                if (Objects.equals(np.getId(), idPagamento)) {
                    alvo = np;
                    break;
                }
            }
            if (alvo != null) break;
        }
        if (alvo == null) {
            return Map.of("sucesso", false, "mensagem", "Pagamento nao encontrado.");
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("pagamento", alvo);
        params.put("dataQuitacao", LocalDateTime.now());
        if (alvo instanceof PagamentoParcelado) {
            params.put("numeroParcela", body.containsKey("numeroParcela") ? body.get("numeroParcela") : 1);
        }
        RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.PAGAMENTO_QUITAR_TITULO_OU_PARCELA, params);
        return Map.of("sucesso", resp.sucesso(), "mensagem", resp.sucesso() ? "Pagamento quitado com sucesso!" : resp.mensagem());
    }

    private Map<String, Object> handleRotaGenerica(Map<String, Object> body) {
        String rota = String.valueOf(body.getOrDefault("rota", ""));
        @SuppressWarnings("unchecked")
        Map<String, Object> params = body.get("parametros") instanceof Map<?, ?> m
                ? (Map<String, Object>) m
                : Map.of();
        RespostaEndpoint<Object> resp = roteador.executarEndpoint(rota, params);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sucesso", resp.sucesso());
        out.put("mensagem", resp.mensagem());
        out.put("dados", resp.dados());
        return out;
    }

    // ==================== CHATBOT MULTIMODAL & BANDEJA (PARIDADE TOTAL) ====================

    private Map<String, Object> handleChatTexto(Map<String, Object> body) {
        String mensagem = String.valueOf(body.getOrDefault("mensagem", "")).trim();
        String sessao = String.valueOf(body.getOrDefault("sessao", "web-user"));
        boolean somenteConsulta = Boolean.parseBoolean(String.valueOf(body.getOrDefault("somenteConsulta", "false")));
        if (mensagem.isBlank()) {
            return Map.of("sucesso", false, "resposta", "Digite ou fale o que voce precisa.", "humorAvatar", "idle");
        }

        if (somenteConsulta) {
            String lowMsg = normalizarTextoSemAcento(mensagem).toLowerCase(Locale.ROOT);
            boolean pedeEscrita = lowMsg.matches("(?s).*\\b(cadastrar|cadastra|criar|cria|apagar|apaga|excluir|exclui|deletar|atualizar|atualiza|editar|edita|modificar|vendi|comprei|quitar|lancar|registrar perda|confirmar)\\b.*")
                    || lowMsg.trim().startsWith("$$");
            if (pedeEscrita) {
                Map<String, Object> bloqueio = montarRespostaChat(sessao,
                        "Este balao rapido realiza apenas consultas e pesquisas seguras (saldos, clientes, estoque, clima, notas e explicacoes). Para cadastrar, vender ou alterar registros, use a aba correspondente ou o Assistente IA principal.",
                        false);
                bloqueio.put("somenteConsulta", true);
                return bloqueio;
            }
        }

        boolean iaPronta = agente.getProvedor() != null && agente.getProvedor().verificarPronto() == null;
        if (!iaPronta && !mensagem.trim().startsWith("$$")) {
            String respostaAmbiente = tentarResponderAmbienteLocalmente(mensagem);
            if (respostaAmbiente != null) {
                Map<String, Object> out = montarRespostaChat(sessao, respostaAmbiente, false);
                out.put("provedorId", "local");
                out.put("provedorNome", "Monitor Local + Clima/Sympla");
                out.put("humorAvatar", "happy");
                return out;
            }
            String respostaFinanceiro = tentarResponderFinanceiroLocalmente(mensagem);
            if (respostaFinanceiro != null) {
                Map<String, Object> out = montarRespostaChat(sessao, respostaFinanceiro, false);
                out.put("provedorId", "local");
                out.put("provedorNome", "Financeiro e Notas Sazonalisei");
                out.put("humorAvatar", "happy");
                return out;
            }
            String respostaAnalise = tentarResponderAnaliseLocalmente(mensagem);
            if (respostaAnalise != null) {
                Map<String, Object> out = montarRespostaChat(sessao, respostaAnalise, false);
                out.put("provedorId", "local");
                out.put("provedorNome", "Motor Analitico Sazonalisei");
                out.put("humorAvatar", "happy");
                return out;
            }
        }

        String promptEfetivo = somenteConsulta
                ? "[MODO SOMENTE CONSULTA E PESQUISA: NAO enfileire operacoes de criacao, edicao ou exclusao na bandeja. Apenas consulte e explique de forma objetiva.] " + mensagem
                : mensagem;
        String sessaoEfetiva = somenteConsulta ? (sessao + "-consulta") : sessao;
        String bruto = agente.processarMensagem(sessaoEfetiva, promptEfetivo);
        if (somenteConsulta) {
            BandejaOperacoesContexto bCons = agente.obterBandeja(sessaoEfetiva);
            if (bCons != null && bCons.temItens()) {
                bCons.fecharJanela();
            }
        }
        return montarRespostaChat(sessaoEfetiva, bruto, false);
    }

    private String tentarResponderFinanceiroLocalmente(String mensagem) {
        String low = mensagem.toLowerCase(Locale.ROOT);
        if (low.contains("cadastr") || low.contains("vendi") || low.contains("comprei")
                || low.contains("registr") || low.contains("atualiz") || low.contains("quitar")
                || low.contains("prepar") || low.contains("lancar") || low.contains("lançar")) {
            return null;
        }
        boolean mencionaEstoque = low.contains("estoque") || low.contains("lote") || low.contains("produto") || low.contains("ovo");
        boolean mencionaSaldoPessoaOuNaoLimite = (!mencionaEstoque) && (
                (low.contains("saldo") && (low.contains("cliente") || low.contains("fornecedor") || low.contains("pessoa")
                        || low.contains("deles") || low.contains("eles") || low.contains("nao o limite") || low.contains("não o limite")
                        || low.contains("aberto") || low.contains("devedor")))
                || (low.contains("saldo") && low.split("\\s+").length <= 8 && !low.contains("caixa"))
        );
        boolean verboDevoAcao = low.matches("(?s).*\\bdevo\\s+(comprar|fazer|pedir|repor|vender|estoque|investir|subir)\\b.*");
        boolean perguntaDivida = low.contains("devendo") || (!verboDevoAcao && low.matches("(?s).*\\b(devo|deve)\\b.*"))
                || low.contains("a pagar") || low.contains("contas a pagar") || low.contains("a receber")
                || low.contains("fiado") || low.contains("inadimpl") || low.contains("pendenc") || low.contains("pendênc")
                || low.contains("ressarcimento") || low.contains("abatimento") || mencionaSaldoPessoaOuNaoLimite;
        boolean perguntaResumoFin = low.contains("resumo financeiro") || low.contains("lucro liquido")
                || low.contains("lucro líquido") || low.contains("saldo do caixa");
        if (!perguntaDivida && !perguntaResumoFin) {
            return null;
        }

        List<Nota> notas = safeList(roteador.notas().listarTodasNotas());
        LocalDate hoje = LocalDate.now();

        boolean pedeQuemEuDevo = (low.contains("eu estou devendo") || low.contains("eu devo") || low.contains("estou devendo")
                || low.contains("quem devo") || low.contains("quem eu devo") || low.contains("quem eu estou devendo")
                || low.contains("a pagar") || low.contains("contas a pagar")
                || (low.contains("saldo") && low.contains("fornecedor") && !low.contains("ressarc")));
        boolean pedeFornecedorMeDeve = (low.contains("fornecedor") && (low.contains("me dev") || low.contains("ressarc") || low.contains("abat")))
                || low.contains("ressarcimento") || low.contains("abatimento");
        boolean pedeQuemMeDeve = low.contains("me devendo") || low.contains("a receber") || low.contains("fiado")
                || low.contains("inadimpl") || mencionaSaldoPessoaOuNaoLimite;

        // 1. Contas a pagar (fornecedores a quem a loja deve em NotaCompra)
        if (pedeQuemEuDevo) {
            Map<String, List<String>> porFornecedor = new LinkedHashMap<>();
            Map<String, BigDecimal> somaPorFornecedor = new LinkedHashMap<>();
            BigDecimal totalGeral = BigDecimal.ZERO;

            for (Nota n : notas) {
                if (!(n instanceof NotaCompra) || n.getPagamentos() == null) continue;
                String fornNome = n.getPessoa() != null ? n.getPessoa().getNome() : "Fornecedor nao informado";
                for (NotaPagamento np : n.getPagamentos()) {
                    if (np.isLiquidado()) continue;
                    if (np instanceof PagamentoParcelado pp && pp.getParcelas() != null && !pp.getParcelas().isEmpty()) {
                        for (ParcelaPagamento parc : pp.getParcelas()) {
                            if (parc.getDataQuitacao() != null) continue;
                            BigDecimal v = BigDecimal.valueOf(nz(parc.getValorTotalParcela()).doubleValue());
                            totalGeral = totalGeral.add(v);
                            somaPorFornecedor.merge(fornNome, v, BigDecimal::add);
                            String venc = parc.getDataVencimento() != null ? " (venc. " + parc.getDataVencimento().format(FMT_DATA_BR)
                                    + (parc.getDataVencimento().isBefore(hoje) ? " - VENCIDA" : "") + ")" : "";
                            porFornecedor.computeIfAbsent(fornNome, k -> new ArrayList<>())
                                    .add("Compra #" + n.getId() + " parc. " + parc.getNumeroParcela() + ": R$ " + formatarMoedaBr(v) + venc);
                        }
                    } else {
                        BigDecimal v = BigDecimal.valueOf(nz(np.getValor()).doubleValue());
                        totalGeral = totalGeral.add(v);
                        somaPorFornecedor.merge(fornNome, v, BigDecimal::add);
                        String venc = "";
                        if (np instanceof PagamentoAPrazo ap && ap.getDataVencimento() != null) {
                            venc = " (venc. " + ap.getDataVencimento().format(FMT_DATA_BR)
                                    + (ap.isVencido(hoje) ? " - VENCIDA" : "") + ")";
                        }
                        porFornecedor.computeIfAbsent(fornNome, k -> new ArrayList<>())
                                .add("Compra #" + n.getId() + ": R$ " + formatarMoedaBr(v) + venc);
                    }
                }
            }

            if (somaPorFornecedor.isEmpty()) {
                return "Contas a Pagar: voce nao possui compras ou parcelas em aberto com fornecedores no momento.";
            }
            StringBuilder sb = new StringBuilder("Fornecedores / Contas que voce esta devendo (Total: R$ " + formatarMoedaBr(totalGeral) + "):\n");
            for (var e : somaPorFornecedor.entrySet()) {
                sb.append("• ").append(e.getKey()).append(": R$ ").append(formatarMoedaBr(e.getValue()))
                  .append(" — ").append(String.join("; ", porFornecedor.getOrDefault(e.getKey(), List.of()))).append("\n");
            }
            sb.append("Voce pode dar baixa direto na aba Financeiro -> Contas em Aberto.");
            return sb.toString().trim();
        }

        // 2. Fornecedores que devem ressarcimento/abatimento por perdas pos-venda validas
        if (pedeFornecedorMeDeve) {
            Map<String, BigDecimal> creditoPorForn = new LinkedHashMap<>();
            Map<String, List<String>> detalhesCredito = new LinkedHashMap<>();
            BigDecimal totalCreditos = BigDecimal.ZERO;

            for (Nota n : notas) {
                if (!(n instanceof NotaPerda np)) continue;
                if (np.getNotaCompraAbatimento() != null || !np.isPerdaDentroDaValidade()) continue;
                Pessoa forn = null;
                if (np.getPessoa() != null && np.getPessoa().isFornecedor()) {
                    forn = np.getPessoa();
                } else if (np.getNotaCompraOrigem() != null && np.getNotaCompraOrigem().getPessoa() != null) {
                    forn = np.getNotaCompraOrigem().getPessoa();
                }
                if (forn == null) continue;
                BigDecimal v = nz(np.getValorCustoPerda());
                if (v.compareTo(BigDecimal.ZERO) <= 0) continue;
                totalCreditos = totalCreditos.add(v);
                creditoPorForn.merge(forn.getNome(), v, BigDecimal::add);
                detalhesCredito.computeIfAbsent(forn.getNome(), k -> new ArrayList<>())
                        .add("Perda #" + np.getId() + " (R$ " + formatarMoedaBr(v) + ")");
            }

            StringBuilder sb = new StringBuilder();
            if (creditoPorForn.isEmpty()) {
                sb.append("Nenhum fornecedor possui ressarcimento ou abatimento de perda pendente no momento.");
            } else {
                sb.append("Fornecedores com ressarcimento/abatimento pendente a seu favor (Total: R$ ")
                  .append(formatarMoedaBr(totalCreditos)).append("):\n");
                for (var e : creditoPorForn.entrySet()) {
                    sb.append("• ").append(e.getKey()).append(": R$ ").append(formatarMoedaBr(e.getValue()))
                      .append(" — ").append(String.join(", ", detalhesCredito.getOrDefault(e.getKey(), List.of()))).append("\n");
                }
            }
            // Se tambem houver contas a receber de clientes, informa rapidamente
            String resumoReceber = resumirContasAReceberTexto(notas);
            if (resumoReceber != null && !low.contains("fornecedor")) {
                sb.append("\n").append(resumoReceber);
            }
            return sb.toString().trim();
        }

        // 3. Contas a receber de clientes
        if (pedeQuemMeDeve) {
            String resumoReceber = resumirContasAReceberTexto(notas);
            return resumoReceber != null
                    ? resumoReceber
                    : "Contas a Receber: nenhum cliente possui vendas no fiado ou parcelas em aberto no momento.";
        }

        // 4. Resumo financeiro completo
        Map<String, Object> fin = handleFinanceiro(null);
        return String.format(Locale.forLanguageTag("pt-BR"),
                "Resumo Financeiro:\n" +
                "• Receita Bruta: R$ %,.2f | CMV: R$ %,.2f | Lucro Liquido: R$ %,.2f (Margem: %.1f%%)\n" +
                "• Caixa: Entradas R$ %,.2f | Saidas R$ %,.2f | Saldo R$ %,.2f\n" +
                "• A Receber (clientes): R$ %,.2f | A Pagar (fornecedores): R$ %,.2f | Ressarcimento elegivel: R$ %,.2f",
                fin.get("receitaBruta"), fin.get("cmvTotal"), fin.get("lucroLiquido"), fin.get("margemPercentual"),
                fin.get("totalEntradasCaixa"), fin.get("totalSaidasCaixa"), fin.get("saldoCaixaLiquido"),
                fin.get("totalReceber"), fin.get("totalPagar"), fin.get("perdasElegiveisAbatimento"));
    }

    private String resumirContasAReceberTexto(List<Nota> notas) {
        Map<String, BigDecimal> porCliente = new LinkedHashMap<>();
        Map<String, List<String>> detalhes = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Nota n : notas) {
            if (!(n instanceof NotaVenda) || n.getPagamentos() == null) continue;
            String cli = n.getPessoa() != null ? n.getPessoa().getNome() : "Consumidor Final";
            for (NotaPagamento np : n.getPagamentos()) {
                if (np.isLiquidado()) continue;
                BigDecimal v = nz(np.getValor());
                total = total.add(v);
                porCliente.merge(cli, v, BigDecimal::add);
                detalhes.computeIfAbsent(cli, k -> new ArrayList<>()).add("Venda #" + n.getId() + ": R$ " + formatarMoedaBr(v));
            }
        }
        if (porCliente.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("Clientes com valores a receber (Total: R$ " + formatarMoedaBr(total) + "):\n");
        for (var e : porCliente.entrySet()) {
            sb.append("• ").append(e.getKey()).append(": R$ ").append(formatarMoedaBr(e.getValue()))
              .append(" — ").append(String.join(", ", detalhes.getOrDefault(e.getKey(), List.of()))).append("\n");
        }
        return sb.toString().trim();
    }

    private String formatarMoedaBr(BigDecimal v) {
        return String.format(Locale.forLanguageTag("pt-BR"), "%,.2f", nz(v).doubleValue());
    }

    private String tentarResponderAnaliseLocalmente(String mensagem) {
        String low = mensagem.toLowerCase(Locale.ROOT);
        if (low.contains("cadastr") || low.contains("vendi") || low.contains("comprei")
                || low.contains("registr") || low.contains("atualiz") || low.contains("prepar")
                || low.contains("devendo") || low.contains("devo") || low.contains("deve")
                || low.contains("pagar") || low.contains("receber") || low.contains("fiado")
                || low.contains("ressarc") || low.contains("abatimento")) {
            return null;
        }
        boolean pedeConsumo = low.contains("padrao de consumo") || low.contains("padrão de consumo")
                || low.contains("padroes de consumo") || low.contains("padrões de consumo")
                || low.contains("consumo dos clientes") || low.contains("baixa, media") || low.contains("baixa, média");
        boolean pedeFornecedor = low.contains("custo beneficio") || low.contains("custo-beneficio") || low.contains("custo-benefício")
                || low.contains("melhor fornecedor") || low.contains("ranking de fornecedor")
                || low.contains("flutuacao de preco") || low.contains("flutuação de preço")
                || low.contains("padrao de fornecimento") || low.contains("padrão de fornecimento")
                || low.contains("qualidade dos fornecedor");
        boolean pedeDiasUteis = low.contains("dias uteis") || low.contains("dias úteis")
                || low.contains("quinto dia") || low.contains("5º dia") || low.contains("fatores externos");
        boolean pedeEventosAnalise = (low.contains("publico alvo") || low.contains("público alvo") || low.contains("público-alvo")
                || low.contains("produtos indicados") || low.contains("mapeamento de eventos"));

        if (pedeFornecedor) return analiseAvancada.gerarResumoFornecimentoParaChat();
        if (pedeConsumo) return analiseAvancada.gerarResumoConsumoParaChat(mensagem);
        if (pedeDiasUteis) return analiseAvancada.gerarResumoFatoresParaChat();
        if (pedeEventosAnalise) return analiseAvancada.gerarResumoEventosParaChat();
        return null;
    }

    @SuppressWarnings("unchecked")
    private String tentarResponderAmbienteLocalmente(String mensagem) {
        String low = mensagem.toLowerCase(Locale.ROOT);
        boolean pedeLocal = low.contains("onde estou") || low.contains("minha localiza") || low.contains("localizacao atual") || low.contains("localização atual");
        boolean pedePrevisao = low.contains("previsao") || low.contains("previsão") || low.contains("temperatura") || low.contains("clima de hoje") || low.contains("vai chover");
        boolean pedeEventos = low.contains("eventos") || low.contains("evento") || low.contains("sympla");
        boolean pedeAlertas = low.contains("quais alertas") || low.contains("alertas de hoje") || low.contains("resumo de hoje");

        if (!pedeLocal && !pedePrevisao && !pedeEventos && !pedeAlertas) {
            return null;
        }
        // Se usuario pediu uma operacao de escrita (comprar, vender, cadastrar), deixa a IA/bandeja processar
        if (low.contains("cadastr") || low.contains("vendi") || low.contains("comprei") || low.contains("registr") || low.contains("atualiz")) {
            return null;
        }

        LocalDate hoje = LocalDate.now();
        Map<String, Object> climaRio = montarContextoClimaRio(hoje);
        Map<String, Object> loc = (Map<String, Object>) climaRio.get("localizacaoAtual");
        Coordenada coord = facadeExterno.obterCoordenada(cidadeLoja, ufLoja);

        StringBuilder sb = new StringBuilder();
        sb.append("Local atual: ").append(loc.get("cidade")).append("/").append(loc.get("uf"))
          .append(" (Bairro ").append(loc.get("bairro")).append(" — lat ").append(loc.get("latitude"))
          .append(", lon ").append(loc.get("longitude")).append(").\n");

        sb.append("Hoje: ").append(climaRio.get("tempMedia")).append("°C (").append(climaRio.get("tituloClima"))
          .append("), chuva ").append(climaRio.get("chuvaMm")).append(" mm • ").append(climaRio.get("rotuloRio")).append(".\n");

        List<Map<String, Object>> prev = (List<Map<String, Object>>) climaRio.get("previsaoDias");
        if (prev != null && !prev.isEmpty()) {
            sb.append("\nPrevisao proximos dias:\n");
            for (Map<String, Object> d : prev) {
                sb.append("• ").append(d.get("diaSemana")).append(" (").append(d.get("data")).append("): ")
                  .append(d.get("tempMin")).append("°C a ").append(d.get("tempMax")).append("°C, ")
                  .append(d.get("condicao")).append(" (").append(d.get("chuvaMm")).append(" mm)\n");
            }
        }

        if (pedeEventos || pedeLocal || pedeAlertas) {
            List<Map<String, Object>> evs = coletarEventosDto(coord);
            sb.append("\nEventos proximos:\n");
            int lim = Math.min(4, evs.size());
            for (int i = 0; i < lim; i++) {
                Map<String, Object> ev = evs.get(i);
                String dist = ev.get("distanciaKm") != null ? " (" + ev.get("distanciaKm") + " km)" : "";
                sb.append("• ").append(ev.get("nome")).append(" — ").append(ev.get("dataHorario"))
                  .append(" em ").append(ev.get("localNome")).append(", ").append(ev.get("bairro")).append(dist).append("\n");
            }
        }

        sb.append("\nOrientacao pratica: ").append(climaRio.get("impactoCurto"));
        return sb.toString().trim();
    }

    private Map<String, Object> handleChatAudio(Map<String, Object> body) {
        String base64 = String.valueOf(body.getOrDefault("base64", ""));
        String mimeType = String.valueOf(body.getOrDefault("mimeType", "audio/webm"));
        String sessao = String.valueOf(body.getOrDefault("sessao", "web-user"));
        if (base64.isBlank()) {
            return Map.of("sucesso", false, "resposta", "Nao recebi o audio gravado. Tente falar novamente.");
        }
        byte[] bytes = Base64.getDecoder().decode(limparBase64(base64));
        String bruto = agente.processarAudio(sessao, bytes, mimeType);
        return montarRespostaChat(sessao, bruto, false);
    }

    private Map<String, Object> handleChatImagem(Map<String, Object> body) {
        String base64 = String.valueOf(body.getOrDefault("base64", ""));
        String mimeType = String.valueOf(body.getOrDefault("mimeType", "image/jpeg"));
        String modo = String.valueOf(body.getOrDefault("modo", "livre"));
        String promptUser = String.valueOf(body.getOrDefault("prompt", "")).trim();
        String sessao = String.valueOf(body.getOrDefault("sessao", "web-user"));
        if (base64.isBlank()) {
            return Map.of("sucesso", false, "resposta", "Escolha ou tire uma foto primeiro.");
        }
        String promptEfetivo = switch (modo) {
            case "nota_compra" -> "Leia esta nota fiscal ou recibo de compra. Extraia fornecedor, cada produto, quantidade, valor unitario de custo e validade (se houver). Prepare os cadastros necessarios e a nota de compra na bandeja e responda em resumo simples.";
            case "cadastrar_produto" -> "Leia este produto/etiqueta/tabela. Extraia nome, unidade de medida e preco de venda. Prepare o cadastro do produto na bandeja e resuma para o comerciante.";
            case "anotacao_venda" -> "Leia esta anotacao ou pedido de venda. Extraia cliente (se citado), produtos e quantidades. Prepare a venda na bandeja e resuma de forma direta.";
            default -> promptUser.isBlank()
                    ? "Analise esta imagem ou documento comercial, extraia os itens e prepare a operacao correspondente na bandeja com resumo direto."
                    : promptUser;
        };
        byte[] bytes = Base64.getDecoder().decode(limparBase64(base64));
        String bruto = agente.processarImagem(sessao, bytes, mimeType, promptEfetivo);
        return montarRespostaChat(sessao, bruto, false);
    }

    private class BandejaHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            configurarCors(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            try {
                String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
                String path = ex.getRequestURI().getPath();
                String sessao = extrairQueryParam(ex.getRequestURI().getRawQuery(), "sessao", "web-user");

                if ("GET".equals(method)) {
                    enviarJson(ex, 200, Map.of("bandeja", serializarBandejaLimpa(sessao)));
                    return;
                }
                if ("POST".equals(method)) {
                    Map<String, Object> body = lerBodyMap(ex);
                    sessao = String.valueOf(body.getOrDefault("sessao", sessao));
                    if (path.endsWith("/confirmar")) {
                        String bruto = agente.processarMensagem(sessao, "SIM");
                        enviarJson(ex, 200, montarRespostaChat(sessao, bruto, true));
                        return;
                    }
                    if (path.endsWith("/limpar")) {
                        String bruto = agente.processarMensagem(sessao, "NAO");
                        enviarJson(ex, 200, montarRespostaChat(sessao, bruto, false));
                        return;
                    }
                }
                if ("DELETE".equals(method)) {
                    String[] parts = path.split("/");
                    String idItem = parts[parts.length - 1];
                    BandejaOperacoesContexto b = agente.obterBandeja(sessao);
                    b.removerItemPorIdOuIndice(idItem);
                    enviarJson(ex, 200, Map.of("sucesso", true, "bandeja", serializarBandejaLimpa(sessao)));
                    return;
                }
                ex.sendResponseHeaders(405, -1);
            } catch (Exception e) {
                enviarJson(ex, 500, Map.of("sucesso", false, "mensagem", traduzirErro(e.getMessage())));
            }
        }
    }

    private Map<String, Object> montarRespostaChat(String sessao, String textoBruto, boolean atualizouDados) {
        String textoLimpo = FormatadorSaidaIA.limparParaChatWeb(textoBruto);
        List<Map<String, Object>> bandeja = serializarBandejaLimpa(sessao);
        ProvedorIA p = agente.getProvedor();
        String low = textoLimpo.toLowerCase(Locale.ROOT);
        boolean ehErro = low.contains("nao consegui") || low.contains("não consegui")
                || low.contains("autenticar") || low.contains("sem conexao") || low.contains("sem conexão");
        String humor = ehErro ? "error"
                : (!bandeja.isEmpty() ? "alert" : "happy");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sucesso", !ehErro);
        out.put("erro", ehErro);
        out.put("resposta", textoLimpo);
        out.put("respostaFala", textoLimpo.replace("*", "").replace("•", ","));
        out.put("bandeja", bandeja);
        out.put("temPendencias", !bandeja.isEmpty());
        out.put("provedorId", agente.getIdProvedorAtivo());
        out.put("provedorAtivo", p != null ? p.getDescricao() : "Modo Manual");
        out.put("provedorNome", p != null ? p.getDescricao() : "Modo Manual");
        if (p instanceof br.com.senac.integracao.ia.ProvedorIAComFailover pf && !pf.getUltimoFailoverInfo().isBlank()) {
            out.put("failoverInfo", pf.getUltimoFailoverInfo());
        }
        out.put("humorAvatar", humor);
        out.put("atualizouDados", atualizouDados || low.contains("executada"));
        return out;
    }

    private List<Map<String, Object>> serializarBandejaLimpa(String sessao) {
        BandejaOperacoesContexto bandeja = agente.obterBandeja(sessao);
        if (bandeja == null || !bandeja.temItens()) {
            return List.of();
        }
        ValidadorLoteBandeja.RelatorioValidacaoLote rel = ValidadorLoteBandeja.validar(bandeja, roteador);
        List<Map<String, Object>> out = new ArrayList<>();
        for (ItemBandeja item : bandeja.getItens()) {
            String conflito = rel != null ? rel.primeiroConflito(item.getIdItem()) : null;
            boolean atencao = item.isPendente() || conflito != null || item.getStatus() == ItemBandeja.StatusItem.FALHA_EXECUCAO;

            Map<String, Object> card = new LinkedHashMap<>();
            card.put("idItem", item.getIdItem());
            card.put("titulo", traduzirTituloRota(item.getRota()));
            card.put("descricao", item.getDescricaoAmigavel());
            card.put("status", atencao ? "atencao" : "pronto");
            card.put("alerta", conflito != null ? conflito
                    : (!item.getCamposFaltantes().isEmpty() ? "Falta informar: " + String.join(", ", item.getCamposFaltantes()) : ""));
            card.put("detalhes", resumirDetalhesHumanos(item.getParametros()));
            out.add(card);
        }
        return out;
    }

    private String traduzirTituloRota(RotaSistema rota) {
        if (rota == null) return "Operacao";
        return switch (rota) {
            case PRODUTO_FISICO_CADASTRAR, PRODUTO_DIGITAL_CADASTRAR -> "Cadastrar Produto";
            case PRODUTO_CATALOGO_ATUALIZAR_PRECO -> "Atualizar Preco";
            case PRODUTO_CATALOGO_EXCLUIR -> "Excluir Produto";
            case PRODUTO_UNIDADE_CADASTRAR -> "Cadastrar Unidade de Medida";
            case PESSOA_SIMPLES_CADASTRAR, PESSOA_CLIENTE_PF_CADASTRAR, PESSOA_CLIENTE_PJ_CADASTRAR -> "Cadastrar Cliente/Fornecedor";
            case NOTA_VENDA_EMITIR_FIFO, NOTA_VENDA_EMITIR_BALCAO_CLIENTE_PADRAO -> "Registrar Venda";
            case NOTA_COMPRA_EMITIR -> "Registrar Compra (Entrada)";
            case NOTA_DEVOLUCAO_REGISTRAR -> "Registrar Devolucao";
            case ESTOQUE_BAIXAR_PERDA_DIRETA -> "Registrar Perda";
            default -> rota.getDescricaoOperacao();
        };
    }

    private List<String> resumirDetalhesHumanos(Map<String, Object> params) {
        if (params == null || params.isEmpty()) return List.of();
        List<String> detalhes = new ArrayList<>();
        Map<String, String> labels = Map.ofEntries(
                Map.entry("nome", "Nome"),
                Map.entry("nomeProduto", "Produto"),
                Map.entry("nomeFornecedor", "Fornecedor"),
                Map.entry("nomeCliente", "Cliente"),
                Map.entry("precoVenda", "Preco Venda"),
                Map.entry("valor", "Valor"),
                Map.entry("quantidade", "Qtd"),
                Map.entry("siglaUm", "Unidade"),
                Map.entry("motivo", "Motivo")
        );
        for (var e : params.entrySet()) {
            if (e.getValue() == null || e.getValue().toString().isBlank()) continue;
            if (e.getValue() instanceof List<?> || e.getValue() instanceof Map<?, ?>) continue;
            String label = labels.get(e.getKey());
            if (label != null) {
                detalhes.add(label + ": " + e.getValue());
            }
            if (detalhes.size() >= 4) break;
        }
        return detalhes;
    }

    // ==================== BANCO DE DADOS & ANALISE AVANCADA ====================

    private Map<String, Object> handleSalvarConfigBanco(Map<String, Object> body) throws IOException {
        String modo = String.valueOf(body.getOrDefault("modo", "auto"));
        String url = String.valueOf(body.getOrDefault("url", ""));
        String usuario = String.valueOf(body.getOrDefault("usuario", ""));
        String senha = String.valueOf(body.getOrDefault("senha", ""));
        Map<String, Object> status = JPAUtil.salvarConfiguracaoEReconectar(modo, url, usuario, senha);
        return Map.of("sucesso", Boolean.TRUE.equals(status.get("conectado")), "status", status);
    }

    private Map<String, Object> handleAnaliseConsumo(HttpExchange ex) {
        String q = ex.getRequestURI().getRawQuery();
        Long idCliente = parseLong(extrairQueryParam(q, "idCliente", ""));
        LocalDate inicio = parseLocalDateOpt(extrairQueryParam(q, "inicio", ""));
        LocalDate fim = parseLocalDateOpt(extrairQueryParam(q, "fim", ""));
        String clima = extrairQueryParam(q, "clima", "TODOS");
        String rio = extrairQueryParam(q, "rio", "TODOS");
        return analiseAvancada.analisarPadroesConsumo(idCliente, inicio, fim, clima, rio);
    }

    private Map<String, Object> handleMapearCliente(Map<String, Object> body) {
        var salvo = analiseAvancada.salvarMapeamentoCliente(body);
        Long idCliente = salvo.getIdPessoa();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sucesso", true);
        out.put("mensagem", "Mapeamento de consumo do cliente salvo no banco.");
        out.put("analise", analiseAvancada.analisarPadroesConsumo(idCliente, null, null));
        return out;
    }

    private Map<String, Object> handleAnaliseFornecimento(HttpExchange ex) {
        String q = ex.getRequestURI().getRawQuery();
        Long idProduto = parseLong(extrairQueryParam(q, "idProduto", ""));
        Long idFornecedor = parseLong(extrairQueryParam(q, "idFornecedor", ""));
        LocalDate inicio = parseLocalDateOpt(extrairQueryParam(q, "inicio", ""));
        LocalDate fim = parseLocalDateOpt(extrairQueryParam(q, "fim", ""));
        String clima = extrairQueryParam(q, "clima", "TODOS");
        String rio = extrairQueryParam(q, "rio", "TODOS");
        return analiseAvancada.analisarPadroesFornecimento(idProduto, idFornecedor, inicio, fim, clima, rio);
    }

    private Map<String, Object> handleAnaliseFatoresExternos(HttpExchange ex) {
        String q = ex.getRequestURI().getRawQuery();
        LocalDate inicio = parseLocalDateOpt(extrairQueryParam(q, "inicio", ""));
        LocalDate fim = parseLocalDateOpt(extrairQueryParam(q, "fim", ""));
        String clima = extrairQueryParam(q, "clima", "TODOS");
        String rio = extrairQueryParam(q, "rio", "TODOS");
        Coordenada coord = facadeExterno.obterCoordenada(cidadeLoja, ufLoja);
        return analiseAvancada.analisarFatoresExternosECalendario(inicio, fim, coord, clima, rio);
    }

    private Map<String, Object> handleAnaliseEventosMapeamento(HttpExchange ex) {
        Coordenada coord = facadeExterno.obterCoordenada(cidadeLoja, ufLoja);
        return analiseAvancada.analisarEMapearEventos(coord);
    }

    private Map<String, Object> handleMapearEvento(Map<String, Object> body) {
        var salvo = analiseAvancada.salvarMapeamentoEvento(body);
        Coordenada coord = facadeExterno.obterCoordenada(cidadeLoja, ufLoja);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sucesso", true);
        out.put("idMapeamento", salvo.getId());
        out.put("mensagem", "Evento mapeado e salvo no banco de dados.");
        out.put("analise", analiseAvancada.analisarEMapearEventos(coord));
        return out;
    }

    private class EventosAnaliseDeleteHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            configurarCors(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            try {
                if (!"DELETE".equalsIgnoreCase(ex.getRequestMethod())) {
                    ex.sendResponseHeaders(405, -1);
                    return;
                }
                String[] parts = ex.getRequestURI().getPath().split("/");
                Long id = parseLong(parts[parts.length - 1]);
                boolean ok = analiseAvancada.deletarMapeamentoEvento(id);
                enviarJson(ex, ok ? 200 : 404, Map.of("sucesso", ok, "mensagem", ok ? "Mapeamento de evento removido." : "Evento nao encontrado."));
            } catch (Exception e) {
                enviarJson(ex, 400, Map.of("sucesso", false, "mensagem", traduzirErro(e.getMessage())));
            }
        }
    }

    private LocalDate parseLocalDateOpt(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return LocalDate.parse(s.trim());
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== CONFIGURACAO & TESTE DE CONEXAO EM TEMPO REAL ====================

    private class ConfigHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            configurarCors(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            try {
                String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
                String path = ex.getRequestURI().getPath();
                if ("GET".equals(method) && path.endsWith("/japiim/modelos")) {
                    JapiimOpenWebUiProvedor japiim = new JapiimOpenWebUiProvedor();
                    List<String> modelos = japiim.listarModelosDisponiveis();
                    enviarJson(ex, 200, Map.of("ok", true, "modelos", modelos));
                    return;
                }
                if ("GET".equals(method)) {
                    enviarJson(ex, 200, obterConfigAtualDto());
                    return;
                }
                if ("POST".equals(method) && path.endsWith("/testar")) {
                    Map<String, Object> body = lerBodyMap(ex);
                    String servico = String.valueOf(body.getOrDefault("servico", "gemini")).toLowerCase(Locale.ROOT);
                    Map<String, Object> res = switch (servico) {
                        case "japiim" -> new JapiimOpenWebUiProvedor().testarConexao();
                        case "antigravity", "agy" -> new br.com.senac.integracao.ia.AntigravityCliProvedor().testarConexao();
                        case "sympla" -> symplaService.testarConexao();
                        default -> new GeminiClientService().testarConexao();
                    };
                    enviarJson(ex, 200, res);
                    return;
                }
                if ("POST".equals(method)) {
                    Map<String, Object> body = lerBodyMap(ex);
                    salvarConfiguracoes(body);
                    enviarJson(ex, 200, Map.of("sucesso", true, "config", obterConfigAtualDto()));
                    return;
                }
                ex.sendResponseHeaders(405, -1);
            } catch (Exception e) {
                enviarJson(ex, 400, Map.of("ok", false, "sucesso", false, "mensagem", traduzirErro(e.getMessage())));
            }
        }
    }

    private Map<String, Object> obterConfigAtualDto() {
        GeminiConfig g = GeminiConfig.getInstancia();
        ConfigIA ia = ConfigIA.getInstancia();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provedor", ia.getProvedor());
        out.put("failover", ia.getProvedoresFailover());
        out.put("geminiConfigurado", g.isConfigurado());
        out.put("geminiChaveMascarada", mascarar(g.getApiKey()));
        out.put("geminiModelo", g.getModel());
        out.put("japiimUrl", ia.getJapiimUrl());
        out.put("japiimModelo", ia.getJapiimModelo());
        out.put("japiimConfigurado", !ia.getJapiimChave().isBlank());
        out.put("japiimChaveMascarada", mascarar(ia.getJapiimChave()));
        out.put("symplaConfigurado", symplaService.isTokenConfigurado());
        out.put("symplaChaveMascarada", symplaService.getTokenMascarado());
        out.put("cidade", cidadeLoja);
        out.put("uf", ufLoja);
        return out;
    }

    private void salvarConfiguracoes(Map<String, Object> body) {
        GeminiConfig g = GeminiConfig.getInstancia();
        ConfigIA ia = ConfigIA.getInstancia();

        if (body.containsKey("provedor")) ia.setProvedor(String.valueOf(body.get("provedor")));
        if (body.containsKey("failover")) ia.setProvedoresFailover(String.valueOf(body.get("failover")));
        if (body.containsKey("japiimUrl")) ia.setJapiimUrl(String.valueOf(body.get("japiimUrl")));
        if (body.containsKey("japiimModelo")) ia.setJapiimModelo(String.valueOf(body.get("japiimModelo")));
        String japiimChave = String.valueOf(body.getOrDefault("japiimChave", "")).trim();
        if (!japiimChave.isBlank() && !japiimChave.startsWith("****")) {
            ia.setJapiimChave(japiimChave);
        }
        ia.salvarEmArquivo();

        String geminiChave = String.valueOf(body.getOrDefault("geminiChave", "")).trim();
        String geminiModelo = String.valueOf(body.getOrDefault("geminiModelo", g.getModel())).trim();
        if (!geminiChave.isBlank() && !geminiChave.startsWith("****")) {
            g.salvarChaveEModeEmArquivo(geminiChave, geminiModelo);
        } else if (!geminiModelo.isBlank()) {
            g.salvarChaveEModeEmArquivo(null, geminiModelo);
        }

        String symplaToken = String.valueOf(body.getOrDefault("symplaToken", "")).trim();
        if (!symplaToken.isBlank() && !symplaToken.startsWith("****")) {
            symplaService.salvarTokenEmArquivo(symplaToken);
        }

        if (body.containsKey("cidade") && !String.valueOf(body.get("cidade")).isBlank()) {
            this.cidadeLoja = String.valueOf(body.get("cidade")).trim();
        }
        if (body.containsKey("uf") && !String.valueOf(body.get("uf")).isBlank()) {
            this.ufLoja = String.valueOf(body.get("uf")).trim().toUpperCase(Locale.ROOT);
        }

        agente.recarregarProvedorIA();
    }

    // ==================== SERVIDOR DE ARQUIVOS ESTATICOS WEB ====================

    private class EstaticoHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(405, -1);
                return;
            }
            String reqPath = ex.getRequestURI().getPath();
            if (reqPath == null || reqPath.equals("/") || reqPath.isBlank()) {
                reqPath = "/index.html";
            }
            if (reqPath.contains("..")) {
                ex.sendResponseHeaders(403, -1);
                return;
            }
            String relativo = reqPath.startsWith("/") ? reqPath.substring(1) : reqPath;
            byte[] bytes = lerRecursoWeb(relativo);
            if (bytes == null) {
                bytes = lerRecursoWeb("index.html");
                relativo = "index.html";
            }
            if (bytes == null) {
                ex.sendResponseHeaders(404, -1);
                return;
            }
            ex.getResponseHeaders().set("Content-Type", contentTypePara(relativo));
            ex.getResponseHeaders().set("Cache-Control", "no-cache");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    private byte[] lerRecursoWeb(String relativo) {
        Path disco = Paths.get("src/main/resources/web", relativo);
        if (Files.exists(disco) && Files.isRegularFile(disco)) {
            try {
                return Files.readAllBytes(disco);
            } catch (IOException ignored) {
            }
        }
        try (InputStream is = getClass().getResourceAsStream("/web/" + relativo)) {
            if (is != null) {
                return is.readAllBytes();
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private String contentTypePara(String arquivo) {
        String low = arquivo.toLowerCase(Locale.ROOT);
        if (low.endsWith(".css")) return "text/css; charset=UTF-8";
        if (low.endsWith(".js")) return "application/javascript; charset=UTF-8";
        if (low.endsWith(".json")) return "application/json; charset=UTF-8";
        if (low.endsWith(".svg")) return "image/svg+xml";
        if (low.endsWith(".png")) return "image/png";
        return "text/html; charset=UTF-8";
    }

    // ==================== AUXILIARES HTTP & JSON ====================

    @FunctionalInterface
    private interface JsonGetAction {
        Map<String, Object> execute(HttpExchange ex) throws Exception;
    }

    @FunctionalInterface
    private interface JsonPostAction {
        Map<String, Object> execute(Map<String, Object> body) throws Exception;
    }

    private class JsonHandler implements HttpHandler {
        private final JsonGetAction action;

        JsonHandler(JsonGetAction action) {
            this.action = action;
        }

        @Override
        public void handle(HttpExchange ex) throws IOException {
            configurarCors(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(405, -1);
                return;
            }
            try {
                enviarJson(ex, 200, action.execute(ex));
            } catch (Exception e) {
                enviarJson(ex, 500, Map.of("sucesso", false, "mensagem", traduzirErro(e.getMessage())));
            }
        }
    }

    private class PostJsonHandler implements HttpHandler {
        private final JsonPostAction action;

        PostJsonHandler(JsonPostAction action) {
            this.action = action;
        }

        @Override
        public void handle(HttpExchange ex) throws IOException {
            configurarCors(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(405, -1);
                return;
            }
            try {
                Map<String, Object> body = lerBodyMap(ex);
                enviarJson(ex, 200, action.execute(body));
            } catch (Exception e) {
                enviarJson(ex, 500, Map.of("sucesso", false, "mensagem", traduzirErro(e.getMessage())));
            }
        }
    }

    private Map<String, Object> lerBodyMap(HttpExchange ex) throws IOException {
        String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (raw.isEmpty()) return new LinkedHashMap<>();
        return om.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
    }

    private void enviarRespostaEndpoint(HttpExchange ex, RespostaEndpoint<Object> resp) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sucesso", resp.sucesso());
        out.put("mensagem", traduzirErro(resp.mensagem()));
        enviarJson(ex, resp.sucesso() ? 200 : 400, out);
    }

    private void enviarJson(HttpExchange ex, int status, Object dados) throws IOException {
        byte[] bytes = om.writeValueAsBytes(dados);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void configurarCors(HttpExchange ex) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
    }

    private String limparBase64(String raw) {
        int idx = raw.indexOf(',');
        return idx >= 0 ? raw.substring(idx + 1).trim() : raw.trim();
    }

    private String extrairQueryParam(String query, String chave, String padrao) {
        if (query == null || query.isBlank()) return padrao;
        for (String par : query.split("&")) {
            String[] kv = par.split("=", 2);
            if (kv.length == 2 && kv[0].equals(chave)) {
                return kv[1];
            }
        }
        return padrao;
    }

    private String mascarar(String s) {
        if (s == null || s.isBlank()) return "";
        if (s.length() <= 6) return "****";
        return "****" + s.substring(s.length() - 6);
    }

    private String traduzirErro(String msg) {
        if (msg == null || msg.isBlank()) return "Nao foi possivel concluir a operacao.";
        return msg.replace("NotaVenda", "Venda")
                .replace("NotaCompra", "Compra")
                .replace("NotaPerda", "Perda")
                .replace("NotaDevolucao", "Devolucao");
    }

    private Long parseLong(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(o.toString().trim());
        } catch (Exception e) {
            return null;
        }
    }

    private BigDecimal nz(BigDecimal v) {
        return v != null ? v : BigDecimal.ZERO;
    }

    private double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private <T> List<T> safeList(List<T> l) {
        return l != null ? l : List.of();
    }

    public String obterIpLocal() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (iface.isLoopback() || !iface.isUp()) continue;
                Enumeration<InetAddress> addresses = iface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && addr.isSiteLocalAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "127.0.0.1";
    }
}
