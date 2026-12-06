package br.com.senac.integracao.ia;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Adaptador provisório que expõe a CLI do Antigravity ({@code agy}) como um {@link ProvedorIA}
 * para uso transparente no ChatBot (Web, JavaFX e Terminal) como se fosse uma API REST.
 */
public class AntigravityCliProvedor implements ProvedorIA {

    private static final int TIMEOUT_CONVERSA_SEGUNDOS = 90;
    private static final int TIMEOUT_CHECK_SEGUNDOS = 8;
    private static final long CACHE_PRONTO_MS = 60_000L;

    private final ObjectMapper om = new ObjectMapper();
    private volatile String erroProntoCache;
    private volatile long ultimoCheckMs;

    @Override
    public String getId() {
        return "antigravity";
    }

    @Override
    public String getDescricao() {
        return "Antigravity CLI (agy)";
    }

    @Override
    public boolean suportaMidia() {
        return true;
    }

    @Override
    public String verificarPronto() {
        long agora = System.currentTimeMillis();
        if (agora - ultimoCheckMs < CACHE_PRONTO_MS) {
            return erroProntoCache;
        }
        String erro = checarExecutavelAgy();
        erroProntoCache = erro;
        ultimoCheckMs = agora;
        return erro;
    }

    private String checarExecutavelAgy() {
        try {
            ProcessBuilder pb = new ProcessBuilder("agy", "--help");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            boolean terminou = p.waitFor(TIMEOUT_CHECK_SEGUNDOS, TimeUnit.SECONDS);
            if (!terminou) {
                p.destroyForcibly();
                return "CLI 'agy' demorou para responder.";
            }
            return p.exitValue() == 0 ? null : "CLI 'agy' retornou código " + p.exitValue() + ".";
        } catch (Exception e) {
            return "CLI 'agy' não encontrada no PATH: " + e.getMessage();
        }
    }

    @Override
    public RespostaIA conversar(PedidoIA pedido) throws Exception {
        String erro = verificarPronto();
        if (erro != null) {
            throw new IOException(erro);
        }

        Path tempImg = null;
        try {
            if (pedido.anexo() != null && pedido.anexo().length > 0
                    && pedido.mimeType() != null && pedido.mimeType().startsWith("image/")) {
                String ext = pedido.mimeType().contains("png") ? ".png"
                        : (pedido.mimeType().contains("webp") ? ".webp" : ".jpg");
                Path dir = Files.isDirectory(Path.of("target")) ? Path.of("target") : Path.of(System.getProperty("java.io.tmpdir"));
                tempImg = Files.createTempFile(dir, "agy_nota_", ext);
                Files.write(tempImg, pedido.anexo());
            }
            String prompt = montarPrompt(pedido, tempImg);
            String saida = executarAgy(prompt, TIMEOUT_CONVERSA_SEGUNDOS);
            String textoResposta = extrairRespostaJsonAgy(saida);
            return InterpretadorRespostaIA.interpretar(textoResposta);
        } finally {
            if (tempImg != null) {
                try {
                    Files.deleteIfExists(tempImg);
                } catch (IOException ignored) {
                }
            }
        }
    }

    /** Testa a chamada real à CLI para exibição na tela de configurações Web. */
    public Map<String, Object> testarConexao() {
        Map<String, Object> out = new LinkedHashMap<>();
        String erro = checarExecutavelAgy();
        if (erro != null) {
            out.put("ok", false);
            out.put("mensagem", erro);
            return out;
        }
        try {
            String saida = executarAgy("Responda apenas: OK", 30);
            String texto = extrairRespostaJsonAgy(saida);
            out.put("ok", true);
            out.put("mensagem", "Antigravity CLI operacional: " + texto.trim());
        } catch (Exception e) {
            out.put("ok", false);
            out.put("mensagem", "Falha ao consultar Antigravity CLI: " + e.getMessage());
        }
        return out;
    }

    private String montarPrompt(PedidoIA pedido, Path tempImg) {
        StringBuilder sb = new StringBuilder();
        sb.append("Você está atuando como backend de API do ChatBot do PDV Sazonalisei.\n");
        if (tempImg != null) {
            sb.append("O usuário enviou uma imagem salva em: ").append(tempImg.toAbsolutePath()).append("\n")
              .append("REGRAS ESTRITAS: Use APENAS a ferramenta view_file para ler essa imagem, ")
              .append("NÃO execute comandos nem edite arquivos. Depois de ler a imagem, responda ")
              .append("SOMENTE com o JSON no formato abaixo.\n\n");
        } else {
            sb.append("REGRAS ESTRITAS: NÃO execute comandos, NÃO leia nem edite arquivos do workspace, ")
              .append("NÃO use ferramentas locais. Apenas interprete o pedido do usuário e responda ")
              .append("SOMENTE com o JSON no formato abaixo.\n\n");
        }
        sb.append(ManualInstrucoesIA.gerarResumoCompactoParaJson())
          .append("\n");

        if (pedido.historico() != null && !pedido.historico().isEmpty()) {
            sb.append("Histórico recente:\n");
            int inicio = Math.max(0, pedido.historico().size() - 6);
            for (int i = inicio; i < pedido.historico().size(); i++) {
                Map<String, Object> h = pedido.historico().get(i);
                String role = String.valueOf(h.getOrDefault("role", "user"));
                Object parts = h.get("parts");
                if (parts instanceof List<?> list && !list.isEmpty()
                        && list.get(0) instanceof Map<?, ?> m && m.containsKey("text")) {
                    sb.append("- ").append(role).append(": ").append(m.get("text")).append("\n");
                }
            }
            sb.append("\n");
        }

        sb.append("Pedido atual do usuário:\n").append(pedido.mensagem());
        return sb.toString();
    }

    private String executarAgy(String prompt, int timeoutSegundos) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("agy");
        cmd.add("--input-format");
        cmd.add("stream-json");
        cmd.add("--output-format");
        cmd.add("stream-json");
        cmd.add("--disable-slash-commands");

        Map<String, Object> part = Map.of("type", "text", "text", prompt);
        Map<String, Object> message = Map.of("role", "user", "content", List.of(part));
        Map<String, Object> payload = Map.of("event", "user", "message", message);
        String linhaEntrada = om.writeValueAsString(payload) + "\n";

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        try (var out = p.getOutputStream()) {
            out.write(linhaEntrada.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        String saida = lerTudoUtf8(p.getInputStream());
        boolean terminou = p.waitFor(timeoutSegundos, TimeUnit.SECONDS);
        if (!terminou) {
            p.destroyForcibly();
            throw new IOException("Timeout (" + timeoutSegundos + "s) aguardando resposta do Antigravity CLI.");
        }
        if (p.exitValue() != 0 && saida.isBlank()) {
            throw new IOException("Antigravity CLI encerrou com código " + p.exitValue());
        }
        return saida;
    }

    private String extrairRespostaJsonAgy(String saida) throws IOException {
        if (saida == null || saida.isBlank()) {
            throw new IOException("Antigravity CLI retornou saída vazia.");
        }
        String[] linhas = saida.split("\\R");
        for (int i = linhas.length - 1; i >= 0; i--) {
            String linha = linhas[i].trim();
            if (!linha.startsWith("{")) {
                continue;
            }
            try {
                JsonNode root = om.readTree(linha);
                JsonNode alvo = root.has("result") && root.get("result").isObject() ? root.get("result") : root;
                if (alvo.has("status") || alvo.has("response")) {
                    String status = alvo.path("status").asText("");
                    if ("ERROR".equalsIgnoreCase(status)) {
                        throw new IOException(alvo.path("error").asText("Erro desconhecido na CLI agy."));
                    }
                    String resp = alvo.path("response").asText("");
                    if (!resp.isBlank()) {
                        return resp.trim();
                    }
                }
            } catch (IOException e) {
                throw e;
            } catch (Exception ignored) {
            }
        }
        return saida.trim();
    }

    private static String lerTudoUtf8(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int lidos;
        while ((lidos = in.read(buf)) != -1) {
            baos.write(buf, 0, lidos);
        }
        return baos.toString(StandardCharsets.UTF_8);
    }
}
