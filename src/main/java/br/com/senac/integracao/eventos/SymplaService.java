package br.com.senac.integracao.eventos;

import br.com.senac.integracao.cache.CacheDiscoJsonFatores;
import br.com.senac.integracao.cache.CacheEntry;
import br.com.senac.integracao.geolocalizacao.Coordenada;
import br.com.senac.interfaces.ProvedorFatorExterno;
import br.com.senac.repository.modal.nota.VinculoFatorExternoNota;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SymplaService implements ProvedorFatorExterno {

    private static final String SYMPLA_API_BASE_URL = "https://api.sympla.com.br/public/v3";
    private static final String TOKEN_MOCK_DEFAULT = "MOCK_DEFAULT_SYMPLA_TOKEN";
    private static final Duration TTL_CACHE_REAL = Duration.ofHours(12);
    private static final Duration TTL_CACHE_FALLBACK = Duration.ofHours(12);
    private static final DateTimeFormatter FMT_BR = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private volatile String chaveAcessoSympla;
    private volatile boolean modoSemToken;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, CacheEntry<List<EventoSympla>>> cacheEventos = new ConcurrentHashMap<>();

    public SymplaService() {
        recarregarConfiguracao();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public SymplaService(String chaveAcessoSympla) {
        aplicarToken(chaveAcessoSympla);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public synchronized void recarregarConfiguracao() {
        String tokenEnv = System.getenv("SYMPLA_TOKEN");
        if (tokenEnv != null && !tokenEnv.isBlank()) {
            aplicarToken(tokenEnv);
            return;
        }
        String tokenJvm = System.getProperty("SYMPLA_TOKEN");
        if (tokenJvm != null && !tokenJvm.isBlank()) {
            aplicarToken(tokenJvm);
            return;
        }
        Properties props = carregarPropriedadesComFallback();
        String tokenProp = props.getProperty("sympla.token", TOKEN_MOCK_DEFAULT).trim();
        boolean flagMock = Boolean.parseBoolean(props.getProperty("sympla.modo.mock", "false"));
        if (flagMock || TOKEN_MOCK_DEFAULT.equals(tokenProp) || tokenProp.isBlank()) {
            aplicarToken(TOKEN_MOCK_DEFAULT);
        } else {
            aplicarToken(tokenProp);
        }
    }

    private void aplicarToken(String token) {
        this.chaveAcessoSympla = (token == null || token.isBlank()) ? TOKEN_MOCK_DEFAULT : token.trim();
        this.modoSemToken = TOKEN_MOCK_DEFAULT.equals(this.chaveAcessoSympla) || this.chaveAcessoSympla.isBlank();
    }

    public boolean isTokenConfigurado() {
        return !modoSemToken;
    }

    public String getTokenMascarado() {
        if (modoSemToken || chaveAcessoSympla == null || chaveAcessoSympla.length() < 8) {
            return "";
        }
        return "****" + chaveAcessoSympla.substring(chaveAcessoSympla.length() - 6);
    }

    private static Properties carregarPropriedadesComFallback() {
        Properties props = new Properties();
        List<Path> candidatos = List.of(
                Paths.get("config/sympla-secret.properties"),
                Paths.get("src/main/resources/sympla-secret.properties"),
                Paths.get("src/main/resources/sympla-default.properties")
        );
        for (Path p : candidatos) {
            if (Files.exists(p)) {
                try (InputStream in = Files.newInputStream(p)) {
                    props.load(in);
                    if (!props.isEmpty()) {
                        return props;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        try (InputStream in = SymplaService.class.getResourceAsStream("/sympla-default.properties")) {
            if (in != null) {
                props.load(in);
            }
        } catch (Exception ignored) {
        }
        return props;
    }

    public synchronized void salvarTokenEmArquivo(String novoToken) {
        if (novoToken == null || novoToken.isBlank()) {
            return;
        }
        aplicarToken(novoToken);
        cacheEventos.clear();
        try {
            File dir = new File("config");
            if (!dir.exists()) dir.mkdirs();
            Properties props = new Properties();
            props.setProperty("sympla.token", this.chaveAcessoSympla);
            props.setProperty("sympla.modo.mock", "false");
            try (FileOutputStream out = new FileOutputStream(new File(dir, "sympla-secret.properties"))) {
                props.store(out, "Token local API Sympla Sazonalisei (protegido pelo .gitignore)");
            }
        } catch (Exception e) {
            System.err.println("Aviso: falha ao salvar config/sympla-secret.properties: " + e.getMessage());
        }
    }

    /**
     * Busca eventos na cidade/UF (catalogo publico + conta autenticada s_token + calendario sazonal de Manaus/AM).
     */
    public List<EventoSympla> buscarEventosPublicosPorLocalizacao(Coordenada coordenada) {
        Coordenada coord = coordenada != null ? coordenada : new Coordenada(-3.1190, -60.0217, 10.0, "Manaus", "AM", "Centro", "");
        String slugCidade = normalizarSlug(coord.cidade().isBlank() ? "manaus" : coord.cidade());
        String slugUf = normalizarSlug(coord.uf().isBlank() ? "am" : coord.uf());
        String chaveCache = slugCidade + "-" + slugUf;

        CacheEntry<List<EventoSympla>> emCache = cacheEventos.get(chaveCache);
        if (emCache != null && emCache.isValido()) {
            return emCache.dados();
        }
        Optional<CacheEntry<List<EventoSympla>>> emDisco = CacheDiscoJsonFatores.lerSeValido(
                "eventos_sympla", chaveCache, new TypeReference<List<EventoSympla>>() {});
        if (emDisco.isPresent()) {
            cacheEventos.put(chaveCache, emDisco.get());
            return emDisco.get().dados();
        }

        List<EventoSympla> eventos = new ArrayList<>();
        boolean obteveDadosReais = false;

        // 1. Eventos da conta do organizador via API oficial v3 (s_token)
        if (!modoSemToken) {
            try {
                List<EventoSympla> daConta = listarEventosPrivadosDaConta(coord);
                if (!daConta.isEmpty()) {
                    eventos.addAll(daConta);
                    obteveDadosReais = true;
                }
            } catch (Exception ignored) {
            }
        }

        // 2. Catalogo publico da cidade
        String urlCatalogo = "https://www.sympla.com.br/eventos/" + chaveCache;
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(urlCatalogo))
                    .timeout(Duration.ofSeconds(8))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .header("Accept", "text/html,application/xhtml+xml")
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                String conteudo = response.body().replace("\\\"", "\"");
                Pattern padraoBlocoEvento = Pattern.compile(
                        "\"url\":\"(https://www\\.sympla\\.com\\.br/evento/[^\"]+)\"," +
                        "\"start_date_formats\":\\{\"pt\":\"([^\"]+)\".*?" +
                        "\"name\":\"([^\"]+)\",\"company\":\"sympla\"," +
                        "\"location\":\\{(.*?)\\},\"id\":(\\d+)"
                );

                Matcher matcher = padraoBlocoEvento.matcher(conteudo);
                while (matcher.find()) {
                    String urlEvento = matcher.group(1);
                    String dataPt = matcher.group(2);
                    String nomeEvento = matcher.group(3);
                    String blocoLocation = matcher.group(4);
                    long idEvento = Long.parseLong(matcher.group(5));

                    if (eventos.stream().anyMatch(ev -> ev.id() == idEvento)) {
                        continue;
                    }

                    String localNome = extrairString(blocoLocation, "name");
                    String bairro = extrairString(blocoLocation, "neighborhood");
                    String cidade = extrairString(blocoLocation, "city");
                    String uf = extrairString(blocoLocation, "state");
                    double latEvento = extrairDouble(blocoLocation, "lat");
                    double lonEvento = extrairDouble(blocoLocation, "lon");

                    double distanciaKm = -1;
                    if (!Double.isNaN(latEvento) && !Double.isNaN(lonEvento) && latEvento != 0.0 && lonEvento != 0.0) {
                        distanciaKm = coord.calcularDistanciaKm(latEvento, lonEvento);
                    }

                    eventos.add(new EventoSympla(
                            idEvento,
                            nomeEvento,
                            dataPt,
                            localNome.isBlank() ? "Local a definir" : localNome,
                            bairro.isBlank() ? "Centro" : bairro,
                            (cidade.isBlank() ? coord.cidade() : cidade) + "/" + (uf.isBlank() ? coord.uf() : uf),
                            distanciaKm,
                            urlEvento
                    ));
                    obteveDadosReais = true;
                }
            }
        } catch (Exception e) {
            System.err.println("Aviso Sympla catalogo publico: " + e.getMessage());
        }

        // 3. Complementa com o Calendario Sazonal Regional de Manaus/AM se vazio
        if (eventos.isEmpty()) {
            eventos.addAll(obterCalendarioRegionalAmazonas(coord));
        }

        List<EventoSympla> resultadoFinal = Collections.unmodifiableList(eventos);
        CacheEntry<List<EventoSympla>> salvo = CacheDiscoJsonFatores.salvar(
                "eventos_sympla",
                chaveCache,
                resultadoFinal,
                obteveDadosReais ? TTL_CACHE_REAL : TTL_CACHE_FALLBACK,
                !obteveDadosReais
        );
        cacheEventos.put(chaveCache, salvo);
        return resultadoFinal;
    }

    /**
     * Lista os eventos da conta do organizador via API v3 do Sympla com parse real Jackson e paginacao.
     */
    public List<EventoSympla> listarEventosPrivadosDaConta(Coordenada coordenada) {
        if (modoSemToken) {
            return List.of();
        }
        Coordenada coord = coordenada != null ? coordenada : new Coordenada(-3.1190, -60.0217, 10.0, "Manaus", "AM", "Centro", "");
        List<EventoSympla> lista = new ArrayList<>();
        int pagina = 1;
        boolean temProxima = true;

        while (temProxima && pagina <= 3) {
            String url = SYMPLA_API_BASE_URL + "/events?page=" + pagina + "&page_size=20";
            HttpResultado res = executarRequisicaoHttp(url);
            if (!res.ok()) {
                break;
            }
            try {
                JsonNode root = objectMapper.readTree(res.body());
                JsonNode data = root.path("data");
                if (data.isArray()) {
                    for (JsonNode ev : data) {
                        long id = ev.path("id").asLong(0L);
                        String nome = ev.path("name").asText("Evento Sympla");
                        String dataIni = ev.path("start_date").asText("");
                        String urlEv = ev.path("url").asText("https://www.sympla.com.br");
                        JsonNode addr = ev.path("address");
                        String localNome = addr.path("name").asText("Local do Evento");
                        String bairro = addr.path("neighborhood").asText("Centro");
                        String cid = addr.path("city").asText(coord.cidade());
                        String uf = addr.path("state").asText(coord.uf());
                        lista.add(new EventoSympla(
                                id,
                                nome,
                                formatarDataSympla(dataIni),
                                localNome.isBlank() ? "Local a definir" : localNome,
                                bairro.isBlank() ? "Centro" : bairro,
                                (cid.isBlank() ? coord.cidade() : cid) + "/" + (uf.isBlank() ? coord.uf() : uf),
                                -1,
                                urlEv
                        ));
                    }
                }
                temProxima = root.path("pagination").path("has_next").asBoolean(false);
            } catch (Exception e) {
                break;
            }
            pagina++;
        }
        return lista;
    }

    /**
     * Lista os eventos privados/organizador via s_token, com fallback para o Calendario Sazonal Regional AM.
     */
    public List<EventoSympla> listarEventosPrivadosOuDefault(Coordenada coordenada) {
        List<EventoSympla> daConta = listarEventosPrivadosDaConta(coordenada);
        if (!daConta.isEmpty()) {
            return daConta;
        }
        return obterCalendarioRegionalAmazonas(coordenada);
    }

    /**
     * Lista o JSON bruto dos eventos criados na conta de organizador do Sympla (via s_token).
     */
    public String listarEventosDaMinhaContaSympla() {
        if (modoSemToken) {
            return "{\"modo\":\"SEM_TOKEN\",\"mensagem\":\"Token Sympla nao configurado em config/sympla-secret.properties\"}";
        }
        HttpResultado res = executarRequisicaoHttp(SYMPLA_API_BASE_URL + "/events");
        return res.ok() ? res.body() : "{\"erro\":true,\"status\":" + res.status() + ",\"mensagem\":\"" + escaparJson(res.erro()) + "\"}";
    }

    /**
     * Testa a autenticacao e conectividade do s_token na API v3 do Sympla.
     */
    public Map<String, Object> testarConexao() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (modoSemToken) {
            out.put("ok", false);
            out.put("statusHttp", 0);
            out.put("totalEventosConta", 0);
            out.put("mensagem", "Token Sympla nao configurado.");
            return out;
        }
        HttpResultado res = executarRequisicaoHttp(SYMPLA_API_BASE_URL + "/events?page_size=1");
        if (!res.ok()) {
            out.put("ok", false);
            out.put("statusHttp", res.status());
            out.put("totalEventosConta", 0);
            out.put("mensagem", res.erro());
            return out;
        }
        int total = 0;
        try {
            JsonNode root = objectMapper.readTree(res.body());
            total = root.path("pagination").path("quantity").asInt(root.path("data").size());
        } catch (Exception ignored) {
        }
        out.put("ok", true);
        out.put("statusHttp", res.status());
        out.put("totalEventosConta", total);
        out.put("mensagem", "Conectado a API Sympla v3 (" + total + " evento(s) na conta).");
        return out;
    }

    /**
     * Calendario Sazonal Regional de Manaus/AM (baseado nos ciclos comerciais e culturais da regiao).
     */
    public List<EventoSympla> obterCalendarioRegionalAmazonas(Coordenada coordenada) {
        Coordenada coord = coordenada != null ? coordenada : new Coordenada(-3.1190, -60.0217, 10.0, "Manaus", "AM", "Centro", "");
        String cidade = coord.cidade().isBlank() ? "Manaus" : coord.cidade();
        String uf = coord.uf().isBlank() ? "AM" : coord.uf();
        String cidadeUf = cidade + "/" + uf;
        int ano = LocalDate.now().getYear();

        List<EventoSympla> regionais = new ArrayList<>();
        regionais.add(new EventoSympla(
                700001L,
                "Janela da Cheia do Rio Negro (Antecipacao de Estoque)",
                "Abr a Jun / " + ano,
                "Porto de Manaus / Distrito",
                "Centro",
                cidadeUf,
                coord.calcularDistanciaKm(-3.1390, -60.0250),
                "https://www.sympla.com.br/eventos/manaus-am"
        ));
        regionais.add(new EventoSympla(
                700002L,
                "Festival de Parintins & Temporada Junina (Alta em Bebidas e Gelo)",
                "26/06/" + ano + " a 28/06/" + ano,
                "Sambodromo / Arena da Amazonia",
                "Flores",
                cidadeUf,
                coord.calcularDistanciaKm(-3.0831, -60.0281),
                "https://www.sympla.com.br/eventos/manaus-am"
        ));
        regionais.add(new EventoSympla(
                700003L,
                "Periodo de Vazante / Alerta Taxa Seca (Frete Fluvial Elevado)",
                "Ago a Out / " + ano,
                "Manaus e Interior AM",
                "Zona Sul",
                cidadeUf,
                coord.calcularDistanciaKm(-3.1303, -60.0234),
                "https://www.sympla.com.br/eventos/manaus-am"
        ));
        regionais.add(new EventoSympla(
                700004L,
                "Boi Manaus & Aniversario da Cidade (Pico de Fluxo Noturno)",
                "23/10/" + ano + " a 25/10/" + ano,
                "Ponta Negra / Centro",
                "Ponta Negra",
                cidadeUf,
                coord.calcularDistanciaKm(-3.0694, -60.1022),
                "https://www.sympla.com.br/eventos/manaus-am"
        ));
        regionais.add(new EventoSympla(
                700005L,
                "Ciclo Natal, 13o e PLR do PIM (Maior Liquidez do Ano)",
                "20/11/" + ano + " a 31/12/" + ano,
                "Comercio de Manaus e Bairros",
                "Centro",
                cidadeUf,
                coord.calcularDistanciaKm(-3.1303, -60.0234),
                "https://www.sympla.com.br/eventos/manaus-am"
        ));
        return regionais;
    }

    /**
     * Mantido por retrocompatibilidade; delega para o Calendario Sazonal Regional de Manaus/AM (sem rotulos mock).
     */
    @Deprecated
    public List<EventoSympla> obterEventosMocadosDefault(Coordenada coordenada) {
        return obterCalendarioRegionalAmazonas(coordenada);
    }

    private record HttpResultado(boolean ok, int status, String body, String erro) {}

    private HttpResultado executarRequisicaoHttp(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(12))
                    .header("s_token", chaveAcessoSympla)
                    .header("Accept", "application/json")
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return new HttpResultado(true, status, response.body(), "");
            }
            if (status == 401 || status == 403) {
                return new HttpResultado(false, status, response.body(), "Token Sympla (s_token) recusado ou sem permissao (HTTP " + status + ").");
            }
            return new HttpResultado(false, status, response.body(), "API Sympla retornou HTTP " + status);
        } catch (Exception e) {
            return new HttpResultado(false, 0, "", "Falha de comunicacao com Sympla: " + e.getMessage());
        }
    }

    private String formatarDataSympla(String dataIso) {
        if (dataIso == null || dataIso.isBlank()) {
            return LocalDate.now().format(FMT_BR);
        }
        try {
            String apenasData = dataIso.length() >= 10 ? dataIso.substring(0, 10) : dataIso;
            LocalDate ld = LocalDate.parse(apenasData);
            String hora = dataIso.length() >= 16 ? " " + dataIso.substring(11, 16) : "";
            return ld.format(FMT_BR) + hora;
        } catch (Exception e) {
            return dataIso;
        }
    }

    private String escaparJson(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private String normalizarSlug(String texto) {
        String semAcento = Normalizer.normalize(texto, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        return semAcento.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", "-");
    }

    private String extrairString(String json, String chave) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(chave) + "\":\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : "";
    }

    private double extrairDouble(String json, String chave) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(chave) + "\":(-?[0-9]+(?:\\.[0-9]+)?)").matcher(json);
        return m.find() ? Double.parseDouble(m.group(1)) : Double.NaN;
    }

    @Override
    public void enriquecerVinculo(LocalDate data, Coordenada coordenada, VinculoFatorExternoNota vinculo) {
        vinculo.registrarEventosSympla(buscarEventosPublicosPorLocalizacao(coordenada));
    }

    @Override
    public void limparCacheExpirado() {
        cacheEventos.entrySet().removeIf(e -> !e.getValue().isValido());
    }

    @Override
    public String extrairDetalheVinculo(VinculoFatorExternoNota vinculo) {
        if (vinculo == null) return "N/A";
        return String.format("Eventos Sympla/Ativos: %d | Resumo: %s",
                vinculo.getTotalEventosAtivos(), vinculo.getResumoEventosJson());
    }
}
