package br.com.senac.integracao.cache;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Cache persistente em arquivos JSON dentro de uma pasta dedicada ({@code storage/cache_fatores_externos/}).
 *
 * <p>Regra estrita de consulta:
 * <ol>
 *     <li>Lê o arquivo JSON correspondente e valida {@code expiraEm} antes de qualquer requisição externa.</li>
 *     <li>Só permite nova chamada de API quando o arquivo não existe, está corrompido ou expirou.</li>
 *     <li>Grava de forma atômica (.tmp -&gt; move) e nunca propaga erro de I/O para não bloquear o registro principal.</li>
 * </ol>
 */
public final class CacheDiscoJsonFatores {

    private static final String DIR_PADRAO = "storage/cache_fatores_externos";

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(SerializationFeature.INDENT_OUTPUT)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private CacheDiscoJsonFatores() {
    }

    public record EnvelopeCacheJson(
            String categoria,
            String chave,
            Instant salvoEm,
            Instant expiraEm,
            long ttlHoras,
            boolean origemFallback,
            JsonNode dados
    ) {
    }

    /**
     * Resolve o diretório ativo de cache (permite isolamento via {@code -DSAZONALISEI_CACHE_DIR=...}).
     */
    public static Path obterDiretorioCache() {
        String custom = System.getProperty("SAZONALISEI_CACHE_DIR");
        if (custom == null || custom.isBlank()) {
            custom = System.getenv("SAZONALISEI_CACHE_DIR");
        }
        return (custom != null && !custom.isBlank())
                ? Paths.get(custom.trim())
                : Paths.get(DIR_PADRAO);
    }

    /**
     * Primeiro consulta a validade do cache em disco: só retorna presente se o JSON existir,
     * estiver íntegro e {@code Instant.now().isBefore(expiraEm)}.
     */
    public static <T> Optional<CacheEntry<T>> lerSeValido(String categoria, String chave, TypeReference<T> tipoDados) {
        return lerInterno(categoria, chave, tipoDados, true);
    }

    /**
     * Lê o valor armazenado mesmo que já tenha expirado (útil como último fallback quando a API falhar).
     */
    public static <T> Optional<T> lerMesmoExpirado(String categoria, String chave, TypeReference<T> tipoDados) {
        return lerInterno(categoria, chave, tipoDados, false).map(CacheEntry::dados);
    }

    private static <T> Optional<CacheEntry<T>> lerInterno(
            String categoria,
            String chave,
            TypeReference<T> tipoDados,
            boolean exigirValidade
    ) {
        Path arquivo = resolverArquivo(categoria, chave);
        if (!Files.exists(arquivo)) {
            return Optional.empty();
        }
        try {
            EnvelopeCacheJson env = MAPPER.readValue(arquivo.toFile(), EnvelopeCacheJson.class);
            if (env == null || env.expiraEm() == null || env.dados() == null) {
                return Optional.empty();
            }
            if (exigirValidade && !Instant.now().isBefore(env.expiraEm())) {
                return Optional.empty();
            }
            T dados = MAPPER.convertValue(env.dados(), tipoDados);
            if (dados == null) {
                return Optional.empty();
            }
            return Optional.of(new CacheEntry<>(dados, env.expiraEm()));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /**
     * Persiste os dados no arquivo JSON correspondente com TTL explícito e retorna o {@link CacheEntry}.
     */
    public static <T> CacheEntry<T> salvar(
            String categoria,
            String chave,
            T dados,
            Duration ttl,
            boolean origemFallback
    ) {
        Instant agora = Instant.now();
        Instant expira = agora.plus(ttl != null ? ttl : Duration.ofHours(12));
        long horas = ttl != null ? ttl.toHours() : 12L;

        Path arquivo = resolverArquivo(categoria, chave);
        try {
            Path dir = arquivo.getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }
            JsonNode dadosNode = MAPPER.valueToTree(dados);
            EnvelopeCacheJson env = new EnvelopeCacheJson(
                    categoria, chave, agora, expira, horas, origemFallback, dadosNode
            );
            String json = MAPPER.writeValueAsString(env);
            Path tmp = dir.resolve(arquivo.getFileName().toString() + ".tmp");
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, arquivo, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp, arquivo, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception ignored) {
            // Prioridade absoluta é o registro operacional: falha de I/O no cache não deve abortar o fluxo.
        }
        return new CacheEntry<>(dados, expira);
    }

    public static Path resolverArquivo(String categoria, String chave) {
        String cat = sanitizar(categoria);
        String ch = sanitizar(chave);
        return obterDiretorioCache().resolve(cat + "_" + ch + ".json");
    }

    private static String sanitizar(String texto) {
        if (texto == null || texto.isBlank()) {
            return "padrao";
        }
        return texto.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
