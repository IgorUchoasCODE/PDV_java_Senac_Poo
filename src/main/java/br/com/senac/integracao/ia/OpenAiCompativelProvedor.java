package br.com.senac.integracao.ia;

import br.com.senac.integracao.gemini.GeminiToolRegistry;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;

/**
 * Adaptador para qualquer servidor compatível com a API OpenAI (/chat/completions):
 * Ollama, LM Studio, llama.cpp, vLLM, OpenAI, etc. Permite rodar uma IA local na sua rede, sem API do Google.
 * Aponte ia.openai.url para o servidor (ex: http://192.168.0.10:11434/v1).
 */
public class OpenAiCompativelProvedor implements ProvedorIA {

    private final ConfigIA cfg = ConfigIA.getInstancia();
    private final String idCustom;
    private final String urlCustom;
    private final String modeloCustom;
    private final String chaveCustom;
    private final Integer timeoutCustom;
    private final ObjectMapper om = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    public OpenAiCompativelProvedor() {
        this(null, null, null, null, null);
    }

    public OpenAiCompativelProvedor(String idCustom, String urlCustom, String modeloCustom, String chaveCustom, Integer timeoutCustom) {
        this.idCustom = idCustom;
        this.urlCustom = urlCustom;
        this.modeloCustom = modeloCustom;
        this.chaveCustom = chaveCustom;
        this.timeoutCustom = timeoutCustom;
    }

    private String urlEfetiva() {
        String u = urlCustom != null && !urlCustom.isBlank() ? urlCustom.trim() : cfg.getOpenaiUrl();
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    private String modeloEfetivo() {
        return modeloCustom != null && !modeloCustom.isBlank() ? modeloCustom.trim() : cfg.getOpenaiModelo();
    }

    private String chaveEfetiva() {
        return chaveCustom != null ? chaveCustom.trim() : cfg.getOpenaiChave();
    }

    private int timeoutEfetivo() {
        return timeoutCustom != null && timeoutCustom > 0 ? timeoutCustom : cfg.getOpenaiTimeoutSegundos();
    }

    @Override
    public String getId() {
        return idCustom != null && !idCustom.isBlank() ? idCustom : "openai";
    }

    @Override
    public String getDescricao() {
        return "IA compatível OpenAI (" + modeloEfetivo() + " em " + urlEfetiva() + ")";
    }

    @Override
    public boolean suportaMidia() {
        String u = urlEfetiva().toLowerCase(Locale.ROOT);
        String m = modeloEfetivo().toLowerCase(Locale.ROOT);
        return u.contains("openai.com") || u.contains("openrouter.ai")
                || m.contains("gpt-4o") || m.contains("gpt-4.1") || m.contains("gpt-5")
                || m.contains("vision") || m.contains("gemini") || m.contains("llava");
    }

    @Override
    public String verificarPronto() {
        String url = urlEfetiva();
        if (url == null || url.isBlank()) {
            return "URL do provedor OpenAI-compativel (" + getId() + ") nao configurada.";
        }
        boolean local = url.contains("localhost") || url.contains("127.0.0.1");
        if (!local && chaveEfetiva().isBlank()) {
            return "Chave API do provedor " + getId() + " nao configurada.";
        }
        return null;
    }

    private String endpointChatCompletions() {
        String base = urlEfetiva();
        if (base.endsWith("/chat/completions")) {
            return base;
        }
        return base + "/chat/completions";
    }

    @Override
    @SuppressWarnings("unchecked")
    public RespostaIA conversar(PedidoIA pedido) throws Exception {
        Map<String, Object> sys = GeminiToolRegistry.gerarSystemInstruction();
        String textoSistema = String.valueOf(((Map<String, Object>) ((List<?>) sys.get("parts")).get(0)).get("text"));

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

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", textoSistema));
        if (pedido.historico() != null && !pedido.historico().isEmpty()) {
            for (Map<String, Object> h : pedido.historico()) {
                String role = String.valueOf(h.get("role"));
                if ("model".equals(role)) role = "assistant";
                Object parts = h.get("parts");
                if (parts instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> m && m.containsKey("text")) {
                    messages.add(Map.of("role", role, "content", String.valueOf(m.get("text"))));
                }
            }
        }
        String mensagemUsuario = pedido.mensagem();
        if (pedido.anexo() != null && pedido.anexo().length > 0
                && pedido.mimeType() != null && pedido.mimeType().startsWith("audio/")) {
            String transcricao = transcreverAudioOpenAi(pedido.anexo(), pedido.mimeType());
            mensagemUsuario = (mensagemUsuario != null ? mensagemUsuario + "\n" : "")
                    + "Transcrição do áudio do usuário: \"" + transcricao + "\"";
        }

        if (pedido.anexo() != null && pedido.anexo().length > 0
                && pedido.mimeType() != null && pedido.mimeType().startsWith("image/")) {
            String b64 = Base64.getEncoder().encodeToString(pedido.anexo());
            String dataUri = "data:" + pedido.mimeType() + ";base64," + b64;
            List<Map<String, Object>> contentParts = List.of(
                    Map.of("type", "text", "text", mensagemUsuario),
                    Map.of("type", "image_url", "image_url", Map.of("url", dataUri))
            );
            messages.add(Map.of("role", "user", "content", contentParts));
        } else {
            messages.add(Map.of("role", "user", "content", mensagemUsuario));
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", modeloEfetivo());
        body.put("temperature", 0.2);
        body.put("messages", messages);
        body.put("tools", tools);

        HttpRequest.Builder rb = HttpRequest.newBuilder()
                .uri(URI.create(endpointChatCompletions()))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(timeoutEfetivo()))
                .POST(HttpRequest.BodyPublishers.ofString(om.writeValueAsString(body)));
        if (!chaveEfetiva().isBlank()) {
            rb.header("Authorization", "Bearer " + chaveEfetiva());
        }

        HttpResponse<String> resp = http.send(rb.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IOException("Erro do provedor OpenAI-compatível (HTTP " + resp.statusCode() + "): " + resp.body());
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
            Map<String, Object> params = om.convertValue(args, new TypeReference<LinkedHashMap<String, Object>>() {
            });
            chamadas.add(new ChamadaFerramenta(fn.path("name").asText(), params));
        }

        // Modelos locais pequenos às vezes respondem no formato do manual em vez de usar tool_calls.
        if (chamadas.isEmpty() && texto.contains("\"acoes\"")) {
            try {
                return InterpretadorRespostaIA.interpretar(texto);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return new RespostaIA(texto, chamadas);
    }

    private String endpointTranscricao() {
        String base = urlEfetiva();
        if (base.endsWith("/chat/completions")) {
            base = base.substring(0, base.length() - "/chat/completions".length());
        }
        return base + "/audio/transcriptions";
    }

    private String transcreverAudioOpenAi(byte[] audioBytes, String mimeType) throws Exception {
        String ext = mimeType.contains("mp4") || mimeType.contains("m4a") ? "m4a"
                : (mimeType.contains("ogg") ? "ogg" : (mimeType.contains("wav") ? "wav" : "webm"));
        String boundary = "----SazonaliseiBoundary" + System.currentTimeMillis();
        var baos = new java.io.ByteArrayOutputStream();
        String partHeader = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"model\"\r\n\r\nwhisper-1\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"language\"\r\n\r\npt\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"audio." + ext + "\"\r\n"
                + "Content-Type: " + mimeType + "\r\n\r\n";
        baos.write(partHeader.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        baos.write(audioBytes);
        baos.write(("\r\n--" + boundary + "--\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        HttpRequest.Builder rb = HttpRequest.newBuilder()
                .uri(URI.create(endpointTranscricao()))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .timeout(Duration.ofSeconds(timeoutEfetivo()))
                .POST(HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()));
        if (!chaveEfetiva().isBlank()) {
            rb.header("Authorization", "Bearer " + chaveEfetiva());
        }
        HttpResponse<String> resp = http.send(rb.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IOException("Erro ao transcrever áudio (HTTP " + resp.statusCode() + "): " + resp.body());
        }
        String texto = om.readTree(resp.body()).path("text").asText("").trim();
        if (texto.isBlank()) {
            throw new IOException("Não foi possível entender o áudio gravado.");
        }
        return texto;
    }

    /** O JSON Schema da API OpenAI usa tipos em minúsculo ("object"), o do Gemini em maiúsculo. */
    private Object tiposMinusculos(Object o) {
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> r = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String k = String.valueOf(e.getKey());
                if (k.equals("type") && e.getValue() instanceof String s) {
                    r.put(k, s.toLowerCase());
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
}
