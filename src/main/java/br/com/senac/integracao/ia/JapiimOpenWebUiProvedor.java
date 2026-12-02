package br.com.senac.integracao.ia;

import br.com.senac.integracao.gemini.GeminiToolRegistry;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * Adaptador oficial para a plataforma Japiim (Bemol) baseada em Open WebUI.
 *
 * <p>Implementa os contratos documentados do Open WebUI:
 * <ul>
 *   <li>{@code GET {baseUrl}/api/models} — descoberta dinamica de modelos</li>
 *   <li>{@code POST {baseUrl}/api/chat/completions} — chat, tool calling e visao multimodal ({@code image_url})</li>
 *   <li>{@code POST {baseUrl}/api/v1/audio/transcriptions} — transcricao de audio ({@code multipart/form-data})</li>
 * </ul>
 */
public class JapiimOpenWebUiProvedor implements ProvedorIA {

    private final ConfigIA cfg;
    private final ObjectMapper om = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private volatile List<String> modelosEmCache = List.of();
    private volatile String modeloResolvidoEmCache = "";

    public JapiimOpenWebUiProvedor() {
        this(ConfigIA.getInstancia());
    }

    public JapiimOpenWebUiProvedor(ConfigIA cfg) {
        this.cfg = cfg;
    }

    @Override
    public String getId() {
        return "japiim";
    }

    @Override
    public String getDescricao() {
        String mod = modeloConfiguradoOuCache();
        return "Japiim Bemol / Open WebUI (" + (mod.isBlank() ? "auto" : mod) + ")";
    }

    @Override
    public boolean suportaMidia() {
        return true;
    }

    @Override
    public String verificarPronto() {
        if (cfg.getJapiimUrl().isBlank()) {
            return "URL do Japiim Open WebUI nao configurada.";
        }
        if (cfg.getJapiimChave().isBlank()) {
            return "Chave API do Japiim (sk-...) nao configurada. Informe em Ajustes -> Japiim.";
        }
        return null;
    }

    private String baseUrlLimpa() {
        String u = cfg.getJapiimUrl();
        if (u.endsWith("/api/chat/completions")) {
            u = u.substring(0, u.length() - "/api/chat/completions".length());
        } else if (u.endsWith("/api")) {
            u = u.substring(0, u.length() - "/api".length());
        } else if (u.endsWith("/v1")) {
            u = u.substring(0, u.length() - "/v1".length());
        }
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    private String endpointChatCompletions() {
        String raw = cfg.getJapiimUrl();
        if (raw.endsWith("/chat/completions")) {
            return raw;
        }
        return baseUrlLimpa() + "/api/chat/completions";
    }

    private String modeloConfiguradoOuCache() {
        if (!cfg.getJapiimModelo().isBlank()) {
            return cfg.getJapiimModelo();
        }
        return modeloResolvidoEmCache != null ? modeloResolvidoEmCache : "";
    }

    /**
     * Consulta {@code GET {baseUrl}/api/models} do Open WebUI para listar os modelos liberados para a chave.
     */
    public List<String> listarModelosDisponiveis() throws IOException, InterruptedException {
        String pronto = verificarPronto();
        if (pronto != null) {
            throw new IllegalStateException(pronto);
        }
        List<String> candidatosUrl = List.of(
                baseUrlLimpa() + "/api/models",
                baseUrlLimpa() + "/v1/models",
                baseUrlLimpa() + "/openai/models"
        );
        IOException ultimoErro = null;
        for (String url : candidatosUrl) {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Authorization", "Bearer " + cfg.getJapiimChave())
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();

            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 401 || resp.statusCode() == 403) {
                throw new IOException("Chave do Japiim recusada (HTTP " + resp.statusCode() + "). Verifique o token sk-...");
            }
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                JsonNode root = om.readTree(resp.body());
                List<String> ids = new ArrayList<>();
                JsonNode array = root.has("data") && root.get("data").isArray() ? root.get("data") : root;
                if (array.isArray()) {
                    for (JsonNode item : array) {
                        String id = item.path("id").asText("");
                        if (id.isBlank()) {
                            id = item.path("name").asText("");
                        }
                        if (!id.isBlank()) {
                            ids.add(id);
                        }
                    }
                }
                if (!ids.isEmpty()) {
                    this.modelosEmCache = Collections.unmodifiableList(ids);
                    return this.modelosEmCache;
                }
            } else {
                ultimoErro = new IOException("HTTP " + resp.statusCode() + " em " + url);
            }
        }
        if (ultimoErro != null) {
            throw ultimoErro;
        }
        return List.of();
    }

    private String resolverModeloEfetivo() throws IOException, InterruptedException {
        if (!cfg.getJapiimModelo().isBlank()) {
            return cfg.getJapiimModelo();
        }
        if (modeloResolvidoEmCache != null && !modeloResolvidoEmCache.isBlank()) {
            return modeloResolvidoEmCache;
        }
        List<String> disponiveis = listarModelosDisponiveis();
        if (disponiveis.isEmpty()) {
            throw new IOException("Nenhum modelo disponivel retornado pelo Japiim (/api/models).");
        }
        String escolhido = escolherMelhorModelo(disponiveis);
        this.modeloResolvidoEmCache = escolhido;
        return escolhido;
    }

    private String escolherMelhorModelo(List<String> modelos) {
        List<String> preferencias = List.of("gemini-2.5-flash", "gpt-4o-mini", "gpt-4o", "flash", "mini", "llama");
        for (String pref : preferencias) {
            for (String m : modelos) {
                if (m.toLowerCase(Locale.ROOT).contains(pref)) {
                    return m;
                }
            }
        }
        return modelos.get(0);
    }

    /**
     * Transcreve audio via Open WebUI {@code POST /api/v1/audio/transcriptions}.
     */
    public String transcreverAudio(byte[] audioBytes, String mimeType) throws IOException, InterruptedException {
        String boundary = "----SazonaliseiBoundary" + UUID.randomUUID().toString().replace("-", "");
        String ext = extensaoPorMime(mimeType);
        String ct = (mimeType != null && !mimeType.isBlank()) ? mimeType : "audio/webm";

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        escreverParteArquivo(baos, boundary, "file", "comando_voz." + ext, ct, audioBytes);
        escreverParteTexto(baos, boundary, "language", "pt");
        baos.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrlLimpa() + "/api/v1/audio/transcriptions"))
                .header("Authorization", "Bearer " + cfg.getJapiimChave())
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .timeout(Duration.ofSeconds(Math.max(20, cfg.getJapiimTimeoutSegundos())))
                .POST(HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()))
                .build();

        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("Transcricao de audio Japiim retornou HTTP " + resp.statusCode() + ": " + resp.body());
        }
        JsonNode root = om.readTree(resp.body());
        String texto = root.path("text").asText("");
        if (texto.isBlank()) {
            throw new IOException("Transcricao de audio vazia retornada pelo Japiim.");
        }
        return texto.trim();
    }

    @Override
    public RespostaIA conversar(PedidoIA pedido) throws Exception {
        String pronto = verificarPronto();
        if (pronto != null) {
            throw new IllegalStateException(pronto);
        }

        String mensagemUsuario = pedido.mensagem() != null ? pedido.mensagem() : "";
        byte[] imagemAnexo = null;
        String mimeImagem = null;

        if (pedido.anexo() != null && pedido.anexo().length > 0) {
            String mime = pedido.mimeType() != null ? pedido.mimeType().toLowerCase(Locale.ROOT) : "";
            if (mime.startsWith("audio/")) {
                String transcrito = transcreverAudio(pedido.anexo(), mime);
                mensagemUsuario = mensagemUsuario + "\n\n[Fala transcrita do comerciante]: " + transcrito;
            } else {
                imagemAnexo = pedido.anexo();
                mimeImagem = mime.isBlank() ? "image/jpeg" : pedido.mimeType();
            }
        }

        String modelo = resolverModeloEfetivo();

        try {
            return enviarChatCompletions(modelo, mensagemUsuario, imagemAnexo, mimeImagem, pedido.historico(), true);
        } catch (IOException ex) {
            String msgErro = ex.getMessage() != null ? ex.getMessage() : "";
            boolean erroAuth = msgErro.contains("HTTP 401") || msgErro.contains("HTTP 403");
            if (!erroAuth) {
                return enviarChatCompletions(modelo, mensagemUsuario, imagemAnexo, mimeImagem, pedido.historico(), false);
            }
            throw ex;
        }
    }

    @SuppressWarnings("unchecked")
    private RespostaIA enviarChatCompletions(
            String modelo,
            String mensagemUsuario,
            byte[] imagemAnexo,
            String mimeImagem,
            List<Map<String, Object>> historico,
            boolean incluirTools) throws IOException, InterruptedException {

        Map<String, Object> sys = GeminiToolRegistry.gerarSystemInstruction();
        String textoSistema = String.valueOf(((Map<String, Object>) ((List<?>) sys.get("parts")).get(0)).get("text"));
        if (!incluirTools) {
            textoSistema = textoSistema + "\n\n" + ManualInstrucoesIA.gerarResumoCompactoParaJson();
        }

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", textoSistema));

        if (historico != null && !historico.isEmpty()) {
            for (Map<String, Object> h : historico) {
                String role = String.valueOf(h.get("role"));
                if ("model".equals(role)) role = "assistant";
                Object parts = h.get("parts");
                if (parts instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> m && m.containsKey("text")) {
                    messages.add(Map.of("role", role, "content", String.valueOf(m.get("text"))));
                }
            }
        }

        if (imagemAnexo != null) {
            String dataUrl = "data:" + mimeImagem + ";base64," + Base64.getEncoder().encodeToString(imagemAnexo);
            List<Map<String, Object>> conteudoMulti = new ArrayList<>();
            conteudoMulti.add(Map.of("type", "text", "text", mensagemUsuario));
            conteudoMulti.add(Map.of("type", "image_url", "image_url", Map.of("url", dataUrl)));
            messages.add(Map.of("role", "user", "content", conteudoMulti));
        } else {
            messages.add(Map.of("role", "user", "content", mensagemUsuario));
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", modelo);
        body.put("temperature", 0.2);
        body.put("messages", messages);

        if (incluirTools) {
            List<Map<String, Object>> tools = new ArrayList<>();
            for (Map<String, Object> f : GeminiToolRegistry.gerarDeclaracoesTodasTools()) {
                Map<String, Object> fn = new LinkedHashMap<>();
                fn.put("name", f.get("name"));
                fn.put("description", f.get("description"));
                fn.put("parameters", tiposMinusculos(f.get("parameters")));
                Map<String, Object> tool = new LinkedHashMap<>();
                tool.put("type", "function");
                tool.put("function", fn);
                tools.add(tool);
            }
            body.put("tools", tools);
        }

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(endpointChatCompletions()))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + cfg.getJapiimChave())
                .timeout(Duration.ofSeconds(Math.max(15, cfg.getJapiimTimeoutSegundos())))
                .POST(HttpRequest.BodyPublishers.ofString(om.writeValueAsString(body)))
                .build();

        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("Erro do Japiim Open WebUI (HTTP " + resp.statusCode() + "): " + resp.body());
        }

        JsonNode msg = om.readTree(resp.body()).path("choices").path(0).path("message");
        String texto = msg.path("content").asText("");
        List<ChamadaFerramenta> chamadas = new ArrayList<>();

        for (JsonNode tc : msg.path("tool_calls")) {
            JsonNode fn = tc.path("function");
            JsonNode args = fn.path("arguments");
            if (args.isTextual()) {
                String txt = args.asText().trim();
                args = txt.isEmpty() ? om.createObjectNode() : om.readTree(txt);
            }
            Map<String, Object> params = om.convertValue(args, new TypeReference<LinkedHashMap<String, Object>>() {});
            chamadas.add(new ChamadaFerramenta(fn.path("name").asText(), params));
        }

        if (chamadas.isEmpty() && texto.contains("\"acoes\"")) {
            try {
                return InterpretadorRespostaIA.interpretar(texto);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return new RespostaIA(texto, chamadas);
    }

    /**
     * Testa conectividade e lista modelos disponiveis no Japiim Open WebUI.
     */
    public Map<String, Object> testarConexao() {
        Map<String, Object> res = new LinkedHashMap<>();
        long inicio = System.currentTimeMillis();
        String pronto = verificarPronto();
        if (pronto != null) {
            res.put("ok", false);
            res.put("mensagem", pronto);
            res.put("modelos", List.of());
            res.put("latenciaMs", 0L);
            return res;
        }
        try {
            List<String> modelos = listarModelosDisponiveis();
            String selecionado = !cfg.getJapiimModelo().isBlank()
                    ? cfg.getJapiimModelo()
                    : (modelos.isEmpty() ? "" : escolherMelhorModelo(modelos));
            if (!selecionado.isBlank()) {
                this.modeloResolvidoEmCache = selecionado;
            }
            res.put("ok", true);
            res.put("modelos", modelos);
            res.put("modeloSelecionado", selecionado);
            res.put("mensagem", "Conectado ao Japiim Open WebUI (" + modelos.size() + " modelo(s) disponiveis)");
            res.put("latenciaMs", System.currentTimeMillis() - inicio);
        } catch (Exception e) {
            res.put("ok", false);
            res.put("modelos", List.of());
            res.put("mensagem", e.getMessage());
            res.put("latenciaMs", System.currentTimeMillis() - inicio);
        }
        return res;
    }

    private Object tiposMinusculos(Object o) {
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> r = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String k = String.valueOf(e.getKey());
                if ("type".equals(k) && e.getValue() instanceof String s) {
                    r.put(k, s.toLowerCase(Locale.ROOT));
                } else {
                    r.put(k, tiposMinusculos(e.getValue()));
                }
            }
            return r;
        }
        if (o instanceof List<?> l) {
            List<Object> r = new ArrayList<>();
            for (Object x : l) r.add(tiposMinusculos(x));
            return r;
        }
        return o;
    }

    private String extensaoPorMime(String mime) {
        if (mime == null) return "webm";
        String m = mime.toLowerCase(Locale.ROOT);
        if (m.contains("wav")) return "wav";
        if (m.contains("mp3") || m.contains("mpeg")) return "mp3";
        if (m.contains("ogg")) return "ogg";
        if (m.contains("mp4") || m.contains("m4a")) return "m4a";
        return "webm";
    }

    private void escreverParteTexto(ByteArrayOutputStream out, String boundary, String nome, String valor) throws IOException {
        String header = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + nome + "\"\r\n\r\n"
                + valor + "\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
    }

    private void escreverParteArquivo(ByteArrayOutputStream out, String boundary, String nomeCampo, String filename, String contentType, byte[] dados) throws IOException {
        String header = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + nomeCampo + "\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(dados);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }
}
