package br.com.senac.application;

import br.com.senac.integracao.eventos.EventoSympla;
import br.com.senac.integracao.eventos.SymplaService;
import br.com.senac.integracao.facade.ConsultaIntegracaoFacade;
import br.com.senac.integracao.gemini.GeminiConfig;
import br.com.senac.integracao.geolocalizacao.Coordenada;
import br.com.senac.integracao.ia.ConfigIA;
import br.com.senac.integracao.ia.FormatadorSaidaIA;
import br.com.senac.integracao.ia.JapiimOpenWebUiProvedor;
import br.com.senac.integracao.ia.OpenAiCompativelProvedor;
import br.com.senac.integracao.ia.ProvedorIA;
import br.com.senac.integracao.ia.ProvedorIAComFailover;
import br.com.senac.integracao.ia.ProvedorIAFactory;
import br.com.senac.repository.dao.JPAUtil;
import br.com.senac.view.web.SazonaliseiWebServer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;

/**
 * Suite de verificacao das integracoes (Gemini x-goog-api-key, Japiim Open WebUI, Sympla v3),
 * limpeza das respostas da IA e endpoints HTTP do SazonaliseiWebServer.
 */
public class TesteIntegracoesEWebUI {

    private static int testesOk = 0;

    public static void main(String[] args) throws Exception {
        System.out.println("=== INICIANDO TESTE INTEGRACOES E INTERFACE WEB ===");

        testarGeminiConfigSemQueryKey();
        testarJapiimEFailover();
        testarSymplaECalendarioLimpo();
        testarFacadeSemErroFormatacao();
        testarLimpezaChatWeb();
        testarServidorWebHttp();

        System.out.println("=== TODOS OS " + testesOk + " TESTES DE INTEGRACAO E WEB PASSARAM! ===");
        JPAUtil.close();
    }

    private static void testarGeminiConfigSemQueryKey() {
        GeminiConfig cfg = new GeminiConfig();
        cfg.setApiKey("AQ.ChaveTesteUnitario123");
        String url = cfg.getEndpointUrl();
        assertTrue(url.endsWith("/models/gemini-3-flash-preview:generateContent"), "Modelo padrao Gemini invalido: " + url);
        assertTrue(!url.contains("?key="), "Endpoint Gemini nao deve expor ?key= na URL");
        testesOk++;
    }

    private static void testarJapiimEFailover() {
        ConfigIA cfg = new ConfigIA();
        cfg.setProvedor("japiim");
        cfg.setJapiimUrl("https://japiim.com.br");
        cfg.setJapiimChave("sk-teste123456");

        JapiimOpenWebUiProvedor japiim = new JapiimOpenWebUiProvedor(cfg);
        assertTrue("japiim".equals(japiim.getId()), "ID do provedor Japiim incorreto");
        assertTrue(japiim.suportaMidia(), "Japiim deve suportar midia (imagem + audio)");
        assertTrue(japiim.verificarPronto() == null, "Japiim configurado deve retornar verificarPronto() == null");

        OpenAiCompativelProvedor groqSemChave = new OpenAiCompativelProvedor(
                "groq", "https://api.groq.com/openai/v1", "llama", "", 15);
        assertTrue(groqSemChave.verificarPronto() != null, "Provedor remoto sem chave deve falhar no verificarPronto()");

        ProvedorIA prod = ProvedorIAFactory.criar(null);
        assertTrue(prod instanceof ProvedorIAComFailover, "Factory deve retornar cadeia com failover");

        // Simula falha HTTP 403 na IA primaria e valida troca automatica para secundaria
        ProvedorIA primarioFalho = new ProvedorIA() {
            @Override public String getId() { return "gemini"; }
            @Override public String getDescricao() { return "Gemini Stub Falho"; }
            @Override public boolean suportaMidia() { return true; }
            @Override public String verificarPronto() { return null; }
            @Override public RespostaIA conversar(PedidoIA pedido) {
                throw new RuntimeException("HTTP 403 simulated error");
            }
        };
        ProvedorIA secundarioOk = new ProvedorIA() {
            @Override public String getId() { return "japiim"; }
            @Override public String getDescricao() { return "Japiim Stub Ok"; }
            @Override public boolean suportaMidia() { return true; }
            @Override public String verificarPronto() { return null; }
            @Override public RespostaIA conversar(PedidoIA pedido) {
                return new RespostaIA("ok-fallback", List.of());
            }
        };
        ProvedorIAComFailover cadeia = new ProvedorIAComFailover(List.of(primarioFalho, secundarioOk));
        try {
            ProvedorIA.RespostaIA respFallback = cadeia.conversar(new ProvedorIA.PedidoIA("teste", null, null));
            assertTrue("ok-fallback".equals(respFallback.texto()), "Failover deve retornar resposta do provedor reserva");
            assertTrue("japiim".equals(cadeia.getProvedorAtivoAtual().getId()), "Provedor ativo deve alternar automaticamente para japiim");
            assertTrue(!cadeia.getUltimoFailoverInfo().isBlank(), "Deve registrar motivo da troca automatica");
        } catch (Exception e) {
            throw new AssertionError("Failover automatico falhou: " + e.getMessage(), e);
        }
        testesOk++;
    }

    private static void testarSymplaECalendarioLimpo() {
        SymplaService sympla = new SymplaService("MOCK_DEFAULT_SYMPLA_TOKEN");
        Coordenada manaus = new Coordenada(-3.1190, -60.0217, 10.0, "Manaus", "AM", "Centro", "");
        List<EventoSympla> eventos = sympla.obterCalendarioRegionalAmazonas(manaus);
        assertTrue(!eventos.isEmpty(), "Calendario regional AM nao pode ser vazio");
        for (EventoSympla ev : eventos) {
            assertTrue(!ev.nome().contains("[MOCK DEFAULT]"), "Nao deve haver rotulo [MOCK DEFAULT]: " + ev.nome());
        }
        assertTrue(!Files.exists(Paths.get("src/main/resources/sympla-secret.properties")),
                "SymplaService nao deve criar sympla-secret.properties dentro de src/main/resources/");
        testesOk++;
    }

    private static void testarFacadeSemErroFormatacao() {
        ConsultaIntegracaoFacade facade = new ConsultaIntegracaoFacade();
        String clima = facade.consultarClima(LocalDate.now(), "Manaus", "AM");
        String rio = facade.consultarNivelRio(LocalDate.now(), "Manaus", "AM");
        assertTrue(clima != null && !clima.contains("%s") && !clima.contains("%.1f"), "Clima mal formatado: " + clima);
        assertTrue(rio != null && !rio.contains("%s") && !rio.contains("%.2f"), "Rio mal formatado: " + rio);
        testesOk++;
    }

    private static void testarLimpezaChatWeb() {
        String sujo = "BANDEJA DE CONTEXTO ATIVA (1 instrucao)\n"
                + "Preparei NotaVenda (NOTA_VENDA_EMITIR_FIFO) hoje.\n"
                + "[BOTAO_CONFIRMAR:SIM] [BOTAO_CANCELAR:NAO]";
        String limpo = FormatadorSaidaIA.limparParaChatWeb(sujo);
        assertTrue(!limpo.contains("BANDEJA DE CONTEXTO ATIVA"), "Cabecalho interno vazou");
        assertTrue(!limpo.contains("NOTA_VENDA_EMITIR_FIFO"), "Enum interno vazou");
        assertTrue(!limpo.contains("[BOTAO_CONFIRMAR"), "Tag de terminal vazou");
        assertTrue(limpo.contains("Venda"), "Deveria traduzir NotaVenda para Venda");
        testesOk++;
    }

    private static void testarServidorWebHttp() throws Exception {
        SazonaliseiWebServer web = new SazonaliseiWebServer(0);
        web.garantirDadosBasicosInicializados();
        web.iniciar();
        try {
            int porta = web.getPortaAtiva();
            assertTrue(porta > 0, "Porta ativa invalida");
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            List<String> rotasGet = List.of(
                    "/", "/styles.css", "/icons.js", "/app.js", "/chat.js", "/analise.js", "/media.js", "/charts.js",
                    "/api/resumo-inicial", "/api/dashboard", "/api/produtos", "/api/unidades", "/api/estoque",
                    "/api/pessoas", "/api/financeiro", "/api/sazonalidade", "/api/config", "/api/bandeja",
                    "/api/banco/status", "/api/analise/consumo", "/api/analise/fornecimento",
                    "/api/analise/fatores-externos", "/api/analise/eventos-mapeamento"
            );
            for (String rota : rotasGet) {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + porta + rota))
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build();
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
                assertTrue(resp.statusCode() == 200, "Rota " + rota + " retornou HTTP " + resp.statusCode());
                assertTrue(resp.body() != null && !resp.body().isBlank(), "Rota " + rota + " retornou corpo vazio");
            }
            testesOk++;

            testarFluxosProdutosImagensVinculosEChat(http, porta);
        } finally {
            web.parar();
        }
    }

    private static void testarFluxosProdutosImagensVinculosEChat(HttpClient http, int porta) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        String base = "http://127.0.0.1:" + porta;

        // 1. Criar unidade FD se nao existir + criar produto com configuracoes fisicas e buscar por sigla >oba
        postJson(http, base + "/api/unidades", "{\"sigla\":\"FD\",\"nome\":\"Fardo\",\"base\":true}");
        String nomeUnicoOba = "Ovos Brancos Agricolas " + (System.currentTimeMillis() % 100000);
        HttpResponse<String> respProd = postJson(http, base + "/api/produtos",
                "{\"nome\":\"" + nomeUnicoOba + "\",\"precoVenda\":22.50,\"siglaUm\":\"FD\","
                        + "\"descricao\":\"Teste sigla\",\"alturaCm\":12,\"larguraCm\":25,\"comprimentoCm\":30,"
                        + "\"pesoBrutoKg\":1.9,\"pesoLiquidoKg\":1.8}");
        assertTrue(respProd.statusCode() == 200 || respProd.statusCode() == 201,
                "POST /api/produtos falhou: HTTP " + respProd.statusCode() + " -> " + respProd.body());
        JsonNode created = mapper.readTree(respProd.body());
        long idProd = created.path("id").asLong(0);
        assertTrue(idProd > 0, "POST /api/produtos deve retornar id > 0");

        HttpResponse<String> buscaSigla = http.send(HttpRequest.newBuilder()
                        .uri(URI.create(base + "/api/produtos?q=%3Eoba"))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(buscaSigla.statusCode() == 200 && buscaSigla.body().contains("Ovos Brancos"),
                "Busca por sigla >oba nao retornou produto: " + buscaSigla.body());

        // 2. Upload, listagem, leitura binaria e exclusao de imagem do produto
        String png1x1 = "data:image/png;base64," + Base64.getEncoder().encodeToString(new byte[]{
                (byte) 137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82,
                0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0, 31, 21, (byte) 196, (byte) 137,
                0, 0, 0, 10, 73, 68, 65, 84, 120, (byte) 156, 99, 0, 1, 0, 0, 5, 0, 1, 13, 10, 45, (byte) 180,
                0, 0, 0, 0, 73, 69, 78, 68, (byte) 174, 66, 96, (byte) 130
        });
        HttpResponse<String> upImg = postJson(http, base + "/api/produtos/" + idProd + "/imagens",
                "{\"nomeOriginal\":\"ovo.png\",\"base64\":\"" + png1x1 + "\",\"isPrincipal\":true}");
        assertTrue(upImg.statusCode() == 200 || upImg.statusCode() == 201,
                "POST imagem falhou: HTTP " + upImg.statusCode() + " -> " + upImg.body());
        long idImg = mapper.readTree(upImg.body()).path("imagem").path("id").asLong(0);
        assertTrue(idImg > 0, "Upload deve retornar imagem.id");

        HttpResponse<String> listImg = http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/produtos/" + idProd + "/imagens")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(listImg.statusCode() == 200 && listImg.body().contains("ovo.png"), "Listagem de imagens falhou");

        HttpResponse<byte[]> rawImg = http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/imagens/arquivo/" + idImg)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertTrue(rawImg.statusCode() == 200 && rawImg.body().length > 10, "Download binario da imagem falhou");

        HttpResponse<String> delImg = http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/produtos/" + idProd + "/imagens/" + idImg)).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(delImg.statusCode() == 200, "Exclusao de imagem falhou: HTTP " + delImg.statusCode());

        // 3. Compra -> Venda -> Vinculos (sem LazyInitializationException e com cadeiaCompleta em 5 etapas)
        HttpResponse<String> pessoasRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/pessoas")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode pessoas = mapper.readTree(pessoasRes.body()).path("pessoas");
        long idFornecedor = 0;
        for (JsonNode p : pessoas) {
            if (p.path("fornecedor").asBoolean(false)) {
                idFornecedor = p.path("id").asLong();
                break;
            }
        }
        assertTrue(idFornecedor > 0, "Deve haver pelo menos 1 fornecedor basico");

        HttpResponse<String> compraRes = postJson(http, base + "/api/notas/compra",
                "{\"idFornecedor\":" + idFornecedor + ",\"itens\":[{\"idProduto\":" + idProd + ",\"quantidade\":5,\"valor\":12.0}]}");
        assertTrue(compraRes.statusCode() == 200, "Compra falhou: " + compraRes.body());
        JsonNode compraJson = mapper.readTree(compraRes.body());
        long idCompra = compraJson.path("dados").path("id").asLong(compraJson.path("id").asLong(0));
        if (idCompra <= 0) {
            HttpResponse<String> notasRes = http.send(HttpRequest.newBuilder()
                    .uri(URI.create(base + "/api/notas")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            for (JsonNode n : mapper.readTree(notasRes.body()).path("notas")) {
                if ("Compra".equalsIgnoreCase(n.path("tipo").asText(""))) {
                    long cand = n.path("id").asLong(0);
                    if (cand > idCompra) idCompra = cand;
                }
            }
        }
        assertTrue(idCompra > 0, "Nao foi possivel resolver idCompra apos compra: " + compraRes.body());

        HttpResponse<String> vendaRes = postJson(http, base + "/api/notas/venda",
                "{\"itens\":[{\"idProduto\":" + idProd + ",\"quantidade\":2}],\"pagamentos\":[{\"codigoForma\":\"PIX\",\"valor\":45.0}]}");
        assertTrue(vendaRes.statusCode() == 200, "Venda falhou: " + vendaRes.body());

        HttpResponse<String> vincRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/notas/" + idCompra + "/vinculos")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(vincRes.statusCode() == 200, "GET /vinculos da compra falhou: HTTP " + vincRes.statusCode() + " -> " + vincRes.body());
        JsonNode vincJson = mapper.readTree(vincRes.body());
        JsonNode cad = vincJson.path("cadeiaCompleta");
        assertTrue(!cad.isMissingNode() && cad.has("notasOrigem") && cad.has("notasVenda")
                        && cad.has("notasDevolucao") && cad.has("notasPerda")
                        && cad.has("notasRessarcimento") && cad.has("itensRessarcimento"),
                "cadeiaCompleta incompleta em /vinculos: " + vincRes.body());
        assertTrue(cad.path("notasVenda").size() >= 1, "Compra deveria estar vinculada a nota de venda gerada");

        // 4. Perguntas financeiras no chat nao devem cair no ranking de fornecedores
        HttpResponse<String> chatDevendo = postJson(http, base + "/api/chat/texto",
                "{\"mensagem\":\"quem eu estou devendo?\",\"sessao\":\"teste-fin\"}");
        assertTrue(chatDevendo.statusCode() == 200, "Chat devendo falhou");
        String respDev = mapper.readTree(chatDevendo.body()).path("resposta").asText("");
        assertTrue(!respDev.contains("Melhor fornecedor custo-benefício"),
                "Pergunta de divida caiu no ranking de fornecedores: " + respDev);

        HttpResponse<String> chatFornDeve = postJson(http, base + "/api/chat/texto",
                "{\"mensagem\":\"quais fornecedores esta me devendo?\",\"sessao\":\"teste-fin\"}");
        assertTrue(chatFornDeve.statusCode() == 200, "Chat ressarcimento falhou");
        String respFornDeve = mapper.readTree(chatFornDeve.body()).path("resposta").asText("");
        assertTrue(!respFornDeve.contains("Melhor fornecedor custo-benefício")
                        && respFornDeve.toLowerCase().contains("fornecedor"),
                "Pergunta de ressarcimento deveria responder sobre debitos/ressarcimento: " + respFornDeve);

        // 5. Durabilidade do produto + validade de lote + PDV voz sem auto-confirmar + historico pessoa + filtros data/clima/rio
        HttpResponse<String> editDurRes = postJson(http, base + "/api/produtos/" + idProd + "/editar",
                "{\"durabilidadeDias\":15,\"atualizarLotes\":true}");
        assertTrue(editDurRes.statusCode() == 200, "Editar durabilidade falhou: " + editDurRes.body());

        HttpResponse<String> prodAposEditRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/produtos")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode prodEditJson = mapper.readTree(prodAposEditRes.body()).path("produtos");
        JsonNode prodAlvo = null;
        for (JsonNode p : prodEditJson) {
            if (p.path("id").asLong() == idProd) {
                prodAlvo = p;
                break;
            }
        }
        assertTrue(prodAlvo != null && prodAlvo.path("durabilidadeDias").asInt(0) == 15,
                "durabilidadeDias deveria ser 15 apos edicao: " + prodAposEditRes.body());
        assertTrue(prodAlvo.path("lotesAtivos").size() >= 1
                        && !prodAlvo.path("lotesAtivos").get(0).path("validadeIso").asText("").isBlank(),
                "Lote ativo deveria ter validadeIso calculada apos atualizarLotes=true: " + prodAlvo);
        long idLoteAlvo = prodAlvo.path("lotesAtivos").get(0).path("idLote").asLong(0);
        assertTrue(idLoteAlvo > 0, "idLote deveria ser > 0");

        HttpResponse<String> loteValRes = postJson(http, base + "/api/lotes/" + idLoteAlvo + "/validade",
                "{\"dataValidade\":\"2030-12-31\"}");
        assertTrue(loteValRes.statusCode() == 200, "POST /api/lotes/{id}/validade falhou: " + loteValRes.body());

        // PDV voz staging sem criar nova venda automaticamente
        int qtdNotasAntesVoz = mapper.readTree(http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/notas")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body()).path("notas").size();

        HttpResponse<String> pdvVozRes = postJson(http, base + "/api/pdv/interpretar-voz",
                "{\"texto\":\"vendi 2 ovos brancos no pix\"}");
        assertTrue(pdvVozRes.statusCode() == 200, "POST /api/pdv/interpretar-voz falhou: " + pdvVozRes.body());
        JsonNode pdvVozJson = mapper.readTree(pdvVozRes.body());
        assertTrue(pdvVozJson.path("sucesso").asBoolean(false), "PDV voz deveria retornar sucesso=true: " + pdvVozRes.body());
        assertTrue(!pdvVozJson.path("confirmadoAutomaticamente").asBoolean(true),
                "PDV voz NUNCA deve confirmar automaticamente a venda");
        assertTrue("PIX".equalsIgnoreCase(pdvVozJson.path("formaPagamento").asText("")),
                "PDV voz deveria detectar PIX: " + pdvVozRes.body());
        assertTrue(pdvVozJson.path("itens").size() >= 1,
                "PDV voz deveria localizar ao menos 1 item no estoque: " + pdvVozRes.body());

        int qtdNotasDepoisVoz = mapper.readTree(http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/notas")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body()).path("notas").size();
        assertTrue(qtdNotasDepoisVoz == qtdNotasAntesVoz,
                "PDV voz nao pode gravar nota no banco antes da confirmacao manual!");

        // Historico da pessoa deve retornar id > 0 e tipo amigavel (nunca undefined)
        HttpResponse<String> histFornRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/pessoas/" + idFornecedor + "/historico")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(histFornRes.statusCode() == 200, "Historico fornecedor falhou: " + histFornRes.body());
        JsonNode histNotas = mapper.readTree(histFornRes.body()).path("notas");
        assertTrue(histNotas.size() >= 1, "Historico do fornecedor deve ter ao menos a compra criada");
        assertTrue(histNotas.get(0).path("id").asLong(0) > 0
                        && !histNotas.get(0).path("tipo").asText("").isBlank(),
                "Historico da pessoa deve trazer id > 0 e tipo preenchido: " + histFornRes.body());

        // Dashboard e analise avancada ancorados em ultimaData + filtros clima/rio
        HttpResponse<String> dashRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/dashboard?periodo=30d&clima=TODOS&rio=TODOS")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(dashRes.statusCode() == 200, "GET /api/dashboard falhou: " + dashRes.body());
        JsonNode dashJson = mapper.readTree(dashRes.body());
        String ultimaData = dashJson.path("metaPeriodo").path("ultimaData").asText("");
        JsonNode serie = dashJson.path("serieDiaria");
        assertTrue(!ultimaData.isBlank() && serie.size() >= 1, "Dashboard deve retornar metaPeriodo.ultimaData e serieDiaria");
        assertTrue(ultimaData.equals(serie.get(serie.size() - 1).path("iso").asText("")),
                "Ultimo ponto da serieDiaria deve corresponder a metaPeriodo.ultimaData (" + ultimaData + ")");

        HttpResponse<String> consRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/analise/consumo?clima=TODOS&rio=TODOS")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(consRes.statusCode() == 200 && mapper.readTree(consRes.body()).has("metaPeriodo"),
                "GET /api/analise/consumo deve retornar metaPeriodo");

        HttpResponse<String> fornAnRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/analise/fornecimento?clima=TODOS&rio=TODOS")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(fornAnRes.statusCode() == 200 && mapper.readTree(fornAnRes.body()).has("metaPeriodo"),
                "GET /api/analise/fornecimento deve retornar metaPeriodo");

        testesOk++;
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, String json) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FALHA: " + msg);
        }
    }
}
