package br.com.senac.integracao.gemini;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;

/**
 * Cliente HTTP para a API Google Gemini 3.8 Flash.
 * Suporta:
 * 1. Text Generation e Multi-turn Chat
 * 2. Function Calling / Tool Calling com as rotas do RotaSistema
 * 3. Entrada Multimodal (Áudio de microfone / Voz e Documentos/Imagens)
 */
public class GeminiClientService {

    private final GeminiConfig config;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private volatile String modeloAtivoFixado = null;
    private volatile Boolean usarVertexExpressFixado = null;

    public GeminiClientService() {
        this(GeminiConfig.getInstancia());
    }

    public GeminiClientService(GeminiConfig config) {
        this.config = config;
        // HttpClient nativo do Java 21 com o executor padrão (sem Virtual Threads)
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();

        this.objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    /**
     * Envia uma mensagem de texto simples para o Gemini e retorna a resposta de texto gerada.
     */
    public String conversarTexto(String mensagemUsuario) throws IOException, InterruptedException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("contents", criarConteudoUsuario(mensagemUsuario));
        payload.put("generationConfig", criarGenerationConfig());

        JsonNode root = executarRequisicaoGemini(payload);
        return extrairTextoResposta(root);
    }

    /**
     * Envia uma mensagem acompanhada de todas as 60 Tools do sistema e do System Instruction.
     * Devolve a resposta estruturada contendo texto explicativo ou a lista de chamadas de ferramentas solicitadas.
     */
    public RespostaGemini conversarComTools(String mensagemUsuario, List<Map<String, Object>> historicoOpcional) throws IOException, InterruptedException {
        Map<String, Object> payload = montarPayloadComTools(mensagemUsuario, historicoOpcional, true);
        try {
            JsonNode root = executarRequisicaoGemini(payload);
            return interpretarResposta(root);
        } catch (IOException ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("HTTP 400")) {
                Map<String, Object> payloadCompacto = montarPayloadComTools(mensagemUsuario, historicoOpcional, false);
                JsonNode root = executarRequisicaoGemini(payloadCompacto);
                RespostaGemini resp = interpretarResposta(root);
                if (!resp.temChamadasTools() && resp.getTexto() != null && resp.getTexto().contains("\"acoes\"")) {
                    try {
                        var interp = br.com.senac.integracao.ia.InterpretadorRespostaIA.interpretar(resp.getTexto());
                        RespostaGemini convertido = new RespostaGemini();
                        convertido.setTexto(interp.texto());
                        for (var c : interp.chamadas()) {
                            convertido.adicionarChamadaTool(new ChamadaToolIA(c.rota(), c.parametros()));
                        }
                        return convertido;
                    } catch (IllegalArgumentException ignored) {
                    }
                }
                return resp;
            }
            throw ex;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> montarPayloadComTools(
            String mensagemUsuario,
            List<Map<String, Object>> historicoOpcional,
            boolean incluirTools) {
        Map<String, Object> payload = new LinkedHashMap<>();
        Map<String, Object> sys = GeminiToolRegistry.gerarSystemInstruction();
        if (!incluirTools && sys.get("parts") instanceof List<?> parts && !parts.isEmpty()
                && parts.get(0) instanceof Map<?, ?> m) {
            String txtBase = String.valueOf(m.get("text"));
            String txtCompacto = txtBase + "\n\n" + br.com.senac.integracao.ia.ManualInstrucoesIA.gerarResumoCompactoParaJson();
            sys = Map.of("parts", List.of(Map.of("text", txtCompacto)));
        }
        payload.put("systemInstruction", sys);
        if (incluirTools) {
            payload.put("tools", GeminiToolRegistry.gerarToolsWrapper());
        }

        List<Map<String, Object>> contents = new ArrayList<>();
        if (historicoOpcional != null && !historicoOpcional.isEmpty()) {
            contents.addAll(historicoOpcional);
        }
        contents.addAll(criarConteudoUsuario(mensagemUsuario));
        payload.put("contents", contents);
        payload.put("generationConfig", criarGenerationConfig());
        return payload;
    }

    /**
     * Envia arquivo binário (áudio de voz, foto de nota ou PDF de fatura) com prompt multimodal.
     */
    public RespostaGemini conversarMultimodal(String prompt, byte[] arquivoBytes, String mimeType) throws IOException, InterruptedException {
        Map<String, Object> payload = montarPayloadMultimodal(prompt, arquivoBytes, mimeType, true);
        try {
            JsonNode root = executarRequisicaoGemini(payload);
            return interpretarResposta(root);
        } catch (IOException ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("HTTP 400")) {
                Map<String, Object> payloadCompacto = montarPayloadMultimodal(prompt, arquivoBytes, mimeType, false);
                JsonNode root = executarRequisicaoGemini(payloadCompacto);
                RespostaGemini resp = interpretarResposta(root);
                if (!resp.temChamadasTools() && resp.getTexto() != null && resp.getTexto().contains("\"acoes\"")) {
                    try {
                        var interp = br.com.senac.integracao.ia.InterpretadorRespostaIA.interpretar(resp.getTexto());
                        RespostaGemini convertido = new RespostaGemini();
                        convertido.setTexto(interp.texto());
                        for (var c : interp.chamadas()) {
                            convertido.adicionarChamadaTool(new ChamadaToolIA(c.rota(), c.parametros()));
                        }
                        return convertido;
                    } catch (IllegalArgumentException ignored) {
                    }
                }
                return resp;
            }
            throw ex;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> montarPayloadMultimodal(String prompt, byte[] arquivoBytes, String mimeType, boolean incluirTools) {
        Map<String, Object> payload = new LinkedHashMap<>();
        Map<String, Object> sys = GeminiToolRegistry.gerarSystemInstruction();
        if (!incluirTools && sys.get("parts") instanceof List<?> parts && !parts.isEmpty()
                && parts.get(0) instanceof Map<?, ?> m) {
            String txtBase = String.valueOf(m.get("text"));
            String txtCompacto = txtBase + "\n\n" + br.com.senac.integracao.ia.ManualInstrucoesIA.gerarResumoCompactoParaJson();
            sys = Map.of("parts", List.of(Map.of("text", txtCompacto)));
        }
        payload.put("systemInstruction", sys);
        if (incluirTools) {
            payload.put("tools", GeminiToolRegistry.gerarToolsWrapper());
        }

        Map<String, Object> inlineData = new LinkedHashMap<>();
        inlineData.put("mimeType", mimeType);
        inlineData.put("data", Base64.getEncoder().encodeToString(arquivoBytes));

        Map<String, Object> partData = new LinkedHashMap<>();
        partData.put("inlineData", inlineData);

        Map<String, Object> partText = new LinkedHashMap<>();
        partText.put("text", prompt);

        Map<String, Object> content = new LinkedHashMap<>();
        content.put("role", "user");
        content.put("parts", Arrays.asList(partText, partData));

        payload.put("contents", Collections.singletonList(content));
        payload.put("generationConfig", criarGenerationConfig());
        return payload;
    }

    private JsonNode executarRequisicaoGemini(Map<String, Object> payloadMap) throws IOException, InterruptedException {
        String jsonBody = objectMapper.writeValueAsString(payloadMap);

        List<String> modelosParaTentar = new ArrayList<>();
        if (modeloAtivoFixado != null) {
            modelosParaTentar.add(modeloAtivoFixado);
        }
        String modeloConfig = config.getModel();
        if (modeloConfig != null && !modelosParaTentar.contains(modeloConfig)) {
            modelosParaTentar.add(modeloConfig);
        }
        for (String fb : Arrays.asList(
                "gemini-3-flash-preview",
                "gemini-3.1-flash-lite-preview",
                "gemini-3.8-flash",
                "gemini-3.5-flash-lite",
                "gemini-flash-latest",
                "gemini-flash-lite-latest"
        )) {
            if (!modelosParaTentar.contains(fb)) {
                modelosParaTentar.add(fb);
            }
        }

        List<Boolean> modosEndpoint = Boolean.TRUE.equals(usarVertexExpressFixado)
                ? List.of(true)
                : (Boolean.FALSE.equals(usarVertexExpressFixado) ? List.of(false) : List.of(false, true));

        Duration timeoutEfetivo = Duration.ofSeconds(Math.max(15, config.getTimeoutSeconds()));
        String primeiroErroNaoAuth = "";
        String ultimoErro = "";
        for (boolean usarVertex : modosEndpoint) {
            for (String modeloAtual : modelosParaTentar) {
                String endpointUrl = usarVertex
                        ? config.getVertexExpressEndpointUrl(modeloAtual)
                        : config.getEndpointUrl(modeloAtual);

                try {
                    HttpRequest request = HttpRequest.newBuilder()
                            .uri(URI.create(endpointUrl))
                            .header("Content-Type", "application/json")
                            .header("x-goog-api-key", config.getApiKey())
                            .timeout(timeoutEfetivo)
                            .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                            .build();

                    HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

                    if (response.statusCode() == 200) {
                        this.modeloAtivoFixado = modeloAtual;
                        this.usarVertexExpressFixado = usarVertex;
                        return objectMapper.readTree(response.body());
                    }

                    if (response.statusCode() == 401 || response.statusCode() == 403) {
                        String errAuth = "HTTP " + response.statusCode() + " (" + (usarVertex ? "Vertex" : "AI Studio")
                                + "): " + resumirCorpoErro(response.body());
                        if (primeiroErroNaoAuth.isBlank()) {
                            ultimoErro = errAuth;
                        }
                        if (!usarVertex && Boolean.FALSE.equals(usarVertexExpressFixado)) {
                            throw new IOException("Autenticação Gemini recusada (" + errAuth + ")");
                        }
                        break;
                    }

                    if (response.statusCode() == 503 || response.statusCode() == 429 || response.statusCode() == 404) {
                        ultimoErro = "HTTP " + response.statusCode() + " (" + modeloAtual + "): " + resumirCorpoErro(response.body());
                        if (primeiroErroNaoAuth.isBlank()) {
                            primeiroErroNaoAuth = ultimoErro;
                        }
                        continue;
                    }

                    throw new IOException("Erro da API Gemini (HTTP " + response.statusCode() + "): " + resumirCorpoErro(response.body()));

                } catch (IOException e) {
                    if (e.getMessage() != null && e.getMessage().contains("HTTP 400")) {
                        throw e;
                    }
                    ultimoErro = e.getMessage();
                }
            }
        }

        String motivo = !primeiroErroNaoAuth.isBlank() ? primeiroErroNaoAuth : ultimoErro;
        throw new IOException("Não foi possível obter resposta da API Gemini. Último erro: " + motivo);
    }

    private String resumirCorpoErro(String body) {
        if (body == null || body.isBlank()) return "sem detalhes";
        String limpo = body.replaceAll("\\s+", " ").trim();
        return limpo.length() > 220 ? limpo.substring(0, 220) + "..." : limpo;
    }

    /**
     * Executa um teste rápido de conectividade e autenticação com a API Gemini usando header x-goog-api-key.
     */
    public Map<String, Object> testarConexao() {
        Map<String, Object> res = new LinkedHashMap<>();
        long inicio = System.currentTimeMillis();
        if (!config.isConfigurado()) {
            res.put("ok", false);
            res.put("modelo", config.getModel());
            res.put("mensagem", "Chave de API do Gemini não configurada.");
            res.put("latenciaMs", 0L);
            return res;
        }
        try {
            String resp = conversarTexto("Responda apenas: OK");
            long lat = System.currentTimeMillis() - inicio;
            res.put("ok", true);
            res.put("modelo", modeloAtivoFixado != null ? modeloAtivoFixado : config.getModel());
            res.put("mensagem", "Conectado ao Gemini (" + (resp != null ? resp.trim() : "OK") + ")");
            res.put("latenciaMs", lat);
        } catch (Exception e) {
            long lat = System.currentTimeMillis() - inicio;
            res.put("ok", false);
            res.put("modelo", config.getModel());
            res.put("mensagem", e.getMessage());
            res.put("latenciaMs", lat);
        }
        return res;
    }

    private List<Map<String, Object>> criarConteudoUsuario(String texto) {
        Map<String, Object> textPart = new HashMap<>();
        textPart.put("text", texto);

        Map<String, Object> content = new HashMap<>();
        content.put("role", "user");
        content.put("parts", Collections.singletonList(textPart));

        return Collections.singletonList(content);
    }

    private Map<String, Object> criarGenerationConfig() {
        Map<String, Object> configMap = new HashMap<>();
        configMap.put("temperature", config.getTemperature());
        configMap.put("maxOutputTokens", config.getMaxOutputTokens());
        return configMap;
    }

    private String extrairTextoResposta(JsonNode root) {
        JsonNode candidates = root.path("candidates");
        if (candidates.isArray() && !candidates.isEmpty()) {
            JsonNode parts = candidates.get(0).path("content").path("parts");
            if (parts.isArray()) {
                StringBuilder sb = new StringBuilder();
                for (JsonNode part : parts) {
                    if (part.has("text")) {
                        sb.append(part.get("text").asText());
                    }
                }
                return sb.toString();
            }
        }
        return "";
    }

    private RespostaGemini interpretarResposta(JsonNode root) {
        RespostaGemini resp = new RespostaGemini();
        JsonNode candidates = root.path("candidates");

        if (candidates.isArray() && !candidates.isEmpty()) {
            JsonNode parts = candidates.get(0).path("content").path("parts");
            if (parts.isArray()) {
                StringBuilder texto = new StringBuilder();
                for (JsonNode p : parts) {
                    if (p.has("text")) {
                        texto.append(p.get("text").asText());
                    }
                    if (p.has("functionCall")) {
                        JsonNode fc = p.get("functionCall");
                        String name = fc.path("name").asText();
                        Map<String, Object> args = new LinkedHashMap<>();
                        if (fc.has("args")) {
                            args = objectMapper.convertValue(fc.get("args"), Map.class);
                        }
                        resp.adicionarChamadaTool(new ChamadaToolIA(name, args));
                    }
                }
                resp.setTexto(texto.toString());
            }
        }

        return resp;
    }

    // ==================== ESTRUTURAS AUXILIARES DE RESPOSTA ====================

    public static class RespostaGemini {
        private String texto = "";
        private final List<ChamadaToolIA> chamadasTools = new ArrayList<>();

        public boolean temChamadasTools() {
            return !chamadasTools.isEmpty();
        }

        public void adicionarChamadaTool(ChamadaToolIA chamada) {
            this.chamadasTools.add(chamada);
        }

        public String getTexto() {
            return texto;
        }

        public void setTexto(String texto) {
            this.texto = texto;
        }

        public List<ChamadaToolIA> getChamadasTools() {
            return chamadasTools;
        }

        @Override
        public String toString() {
            return "RespostaGemini{" +
                    "texto='" + texto + '\'' +
                    ", chamadasTools=" + chamadasTools +
                    '}';
        }
    }

    public record ChamadaToolIA(String nomeFuncao, Map<String, Object> parametros) {
    }
}
