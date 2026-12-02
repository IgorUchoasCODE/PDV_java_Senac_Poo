package br.com.senac.integracao.rios;

import br.com.senac.integracao.cache.CacheDiscoJsonFatores;
import br.com.senac.integracao.cache.CacheEntry;
import br.com.senac.integracao.geolocalizacao.Coordenada;
import br.com.senac.interfaces.ProvedorFatorExterno;
import br.com.senac.repository.modal.nota.VinculoFatorExternoNota;
import com.fasterxml.jackson.core.type.TypeReference;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class NivelRioService implements ProvedorFatorExterno {

    private static final Duration TTL_CACHE_RIO_ATUAL = Duration.ofHours(12);
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient httpClient;
    // Cache de 12 horas (L1 + JSON em disco) para hoje + 7 dias à frente e blocos históricos de 90 dias
    private final Map<String, CacheEntry<String>> cacheRioAtual6Horas = new ConcurrentHashMap<>();
    private final Map<String, CacheEntry<NivelRioDiario>> cacheRioDiarioAtual6Horas = new ConcurrentHashMap<>();
    private final Map<String, CacheEntry<Map<LocalDate, NivelRioDiario>>> cachePrevisao7Dias = new ConcurrentHashMap<>();
    private final Map<String, CacheEntry<Map<LocalDate, NivelRioDiario>>> cacheBlocos90Dias = new ConcurrentHashMap<>();
    private volatile NivelRioDiario ultimoNivelValido;

    public NivelRioService() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(HTTP_TIMEOUT)
                .build();
    }

    /**
     * Consulta os dados hidrológicos / vazão e nível dos rios atuais e previsão de 7 dias
     * a partir das coordenadas informadas, mantendo Cache de 12 Horas.
     */
    public String consultarNivelRioPorCoordenada(Coordenada coordenada) {
        String chaveRegiao = String.format(Locale.US, "%.2f|%.2f", coordenada.latitude(), coordenada.longitude());
        CacheEntry<String> emCache = cacheRioAtual6Horas.get(chaveRegiao);
        if (emCache != null && emCache.isValido()) {
            return emCache.dados();
        }

        String url = String.format(Locale.US,
                "https://flood-api.open-meteo.com/v1/flood?latitude=%.6f&longitude=%.6f&daily=river_discharge&forecast_days=8",
                coordenada.latitude(), coordenada.longitude());

        String corpo = executarGet(url);
        if (corpo != null && corpo.contains("\"daily\"")) {
            cacheRioAtual6Horas.put(chaveRegiao, CacheEntry.criarComTtl(corpo, TTL_CACHE_RIO_ATUAL));
            return corpo;
        }
        String erro = "Erro ao consultar API de Nível dos Rios (Open-Meteo Flood indisponível)";
        cacheRioAtual6Horas.put(chaveRegiao, CacheEntry.criarComTtl(erro, TTL_CACHE_RIO_ATUAL));
        return erro;
    }

    /**
     * Retorna o record NivelRioDiario de hoje utilizando o Cache de 12 Horas (L1 + JSON em disco).
     */
    public NivelRioDiario obterNivelRioAtualComCache6h(Coordenada coordenada) {
        LocalDate hoje = LocalDate.now();
        Map<LocalDate, NivelRioDiario> prev = obterMapaPrevisao7DiasComCache12h(coordenada);
        return prev.getOrDefault(hoje, criarNivelFallback(hoje));
    }

    public Map<LocalDate, NivelRioDiario> obterMapaPrevisao7DiasComCache12h(Coordenada coordenada) {
        LocalDate hoje = LocalDate.now();
        String chave = hoje + "|" + String.format(Locale.US, "%.2f|%.2f", coordenada.latitude(), coordenada.longitude());
        CacheEntry<Map<LocalDate, NivelRioDiario>> emMem = cachePrevisao7Dias.get(chave);
        if (emMem != null && emMem.isValido()) {
            return emMem.dados();
        }
        Optional<CacheEntry<Map<LocalDate, NivelRioDiario>>> emDisco = CacheDiscoJsonFatores.lerSeValido(
                "rio_prev7d", chave, new TypeReference<Map<LocalDate, NivelRioDiario>>() {});
        if (emDisco.isPresent()) {
            cachePrevisao7Dias.put(chave, emDisco.get());
            return emDisco.get().dados();
        }

        Map<LocalDate, NivelRioDiario> mapa = new LinkedHashMap<>();
        String json = consultarNivelRioPorCoordenada(coordenada);
        boolean fallback = true;
        if (json.contains("\"daily\"")) {
            int idxDaily = json.indexOf("\"daily\":");
            String blocoDaily = idxDaily >= 0 ? json.substring(idxDaily) : json;
            String[] datas = extrairArrayString(blocoDaily, "time");
            double[] vazoes = extrairArrayDouble(blocoDaily, "river_discharge");
            for (int i = 0; i < datas.length; i++) {
                try {
                    LocalDate d = LocalDate.parse(datas[i].trim());
                    double v = obterValorSeguro(vazoes, i);
                    mapa.put(d, new NivelRioDiario(d, v, v, v, v));
                } catch (Exception ignored) {
                }
            }
            if (!mapa.isEmpty()) {
                fallback = false;
                mapa.values().stream().findFirst().ifPresent(n -> ultimoNivelValido = n);
            }
        }
        if (fallback) {
            for (int i = 0; i <= 7; i++) {
                LocalDate d = hoje.plusDays(i);
                mapa.put(d, criarNivelFallback(d));
            }
        }
        Map<LocalDate, NivelRioDiario> imutavel = Collections.unmodifiableMap(mapa);
        CacheEntry<Map<LocalDate, NivelRioDiario>> salvo = CacheDiscoJsonFatores.salvar(
                "rio_prev7d", chave, imutavel, TTL_CACHE_RIO_ATUAL, fallback);
        cachePrevisao7Dias.put(chave, salvo);
        return imutavel;
    }

    private String executarGet(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(HTTP_TIMEOUT)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return response.body();
            }
            System.err.println("[NivelRioService] HTTP " + response.statusCode() + " ao consultar: " + url);
        } catch (Exception e) {
            System.err.println("[NivelRioService] Falha de rede (" + e.getMessage() + ") ao consultar: " + url);
        }
        return null;
    }

    private NivelRioDiario criarNivelFallback(LocalDate data) {
        if (ultimoNivelValido != null) {
            return new NivelRioDiario(data, ultimoNivelValido.vazaoM3s(), ultimoNivelValido.vazaoMediaM3s(),
                    ultimoNivelValido.vazaoMaxM3s(), ultimoNivelValido.vazaoMinM3s());
        }
        return new NivelRioDiario(data, 0.0, 0.0, 0.0, 0.0);
    }

    /**
     * Caso a data de consulta seja inferior a hoje (data passada), busca em blocos de 90 dias
     * validando primeiro o cache JSON de 12 horas antes de consultar a API.
     */
    public List<NivelRioDiario> consultarNivelRioDoMesSeDataPassada(LocalDate dataConsulta, Coordenada coordenada) {
        LocalDate hoje = LocalDate.now();
        if (!dataConsulta.isBefore(hoje)) {
            System.out.println("[NivelRioService] A data informada (" + dataConsulta + ") não é inferior a hoje. Use consultarNivelRioPorCoordenada().");
            return Collections.emptyList();
        }
        Map<LocalDate, NivelRioDiario> mapaBloco = carregarOuObterCacheBloco90Dias(dataConsulta, coordenada);
        YearMonth alvo = YearMonth.from(dataConsulta);
        List<NivelRioDiario> doMes = new ArrayList<>();
        for (Map.Entry<LocalDate, NivelRioDiario> e : mapaBloco.entrySet()) {
            if (YearMonth.from(e.getKey()).equals(alvo)) {
                doMes.add(e.getValue());
            }
        }
        return doMes;
    }

    /**
     * Retorna o nível/vazão do rio de uma data específica aproveitando o cache em blocos de 90 dias (TTL 12h em JSON).
     */
    public Optional<NivelRioDiario> consultarNivelRioPorData(LocalDate dataConsulta, Coordenada coordenada) {
        LocalDate hoje = LocalDate.now();
        if (!dataConsulta.isBefore(hoje) && !dataConsulta.isAfter(hoje.plusDays(7))) {
            return Optional.ofNullable(obterMapaPrevisao7DiasComCache12h(coordenada).get(dataConsulta));
        }
        if (dataConsulta.isAfter(hoje.plusDays(7))) {
            return Optional.empty();
        }
        Map<LocalDate, NivelRioDiario> mapaBloco = carregarOuObterCacheBloco90Dias(dataConsulta, coordenada);
        return Optional.ofNullable(mapaBloco.get(dataConsulta));
    }

    private Map<LocalDate, NivelRioDiario> carregarOuObterCacheBloco90Dias(LocalDate dataConsulta, Coordenada coordenada) {
        long idxBloco = Math.floorDiv(dataConsulta.toEpochDay(), 90L);
        LocalDate inicioBloco = LocalDate.ofEpochDay(idxBloco * 90L);
        LocalDate fimBloco = inicioBloco.plusDays(89);
        LocalDate ontem = LocalDate.now().minusDays(1);
        if (fimBloco.isAfter(ontem)) {
            fimBloco = ontem;
        }
        if (inicioBloco.isAfter(fimBloco)) {
            return Collections.emptyMap();
        }

        String chaveCache = String.format(Locale.US, "%s_%s|%.3f|%.3f",
                inicioBloco, fimBloco, coordenada.latitude(), coordenada.longitude());

        CacheEntry<Map<LocalDate, NivelRioDiario>> emMem = cacheBlocos90Dias.get(chaveCache);
        if (emMem != null && emMem.isValido()) {
            return emMem.dados();
        }
        Optional<CacheEntry<Map<LocalDate, NivelRioDiario>>> emDisco = CacheDiscoJsonFatores.lerSeValido(
                "rio_hist90d", chaveCache, new TypeReference<Map<LocalDate, NivelRioDiario>>() {});
        if (emDisco.isPresent()) {
            cacheBlocos90Dias.put(chaveCache, emDisco.get());
            return emDisco.get().dados();
        }

        Map<LocalDate, NivelRioDiario> obtido = requisitarNivelRioPeriodoNaApi(inicioBloco, fimBloco, coordenada);
        Map<LocalDate, NivelRioDiario> imutavel = Collections.unmodifiableMap(obtido);
        CacheEntry<Map<LocalDate, NivelRioDiario>> salvo = CacheDiscoJsonFatores.salvar(
                "rio_hist90d", chaveCache, imutavel, TTL_CACHE_RIO_ATUAL, obtido.isEmpty());
        cacheBlocos90Dias.put(chaveCache, salvo);
        return imutavel;
    }

    private Map<LocalDate, NivelRioDiario> requisitarNivelRioPeriodoNaApi(LocalDate inicioPeriodo, LocalDate fimPeriodo, Coordenada coordenada) {
        Map<LocalDate, NivelRioDiario> resultado = new LinkedHashMap<>();
        LocalDate hoje = LocalDate.now();
        if (fimPeriodo.isAfter(hoje.minusDays(1))) {
            fimPeriodo = hoje.minusDays(1);
        }
        if (inicioPeriodo.isAfter(fimPeriodo)) {
            return resultado;
        }

        String urlCompleta = String.format(Locale.US,
                "https://flood-api.open-meteo.com/v1/flood?latitude=%.6f&longitude=%.6f&start_date=%s&end_date=%s&daily=river_discharge,river_discharge_mean,river_discharge_max,river_discharge_min",
                coordenada.latitude(), coordenada.longitude(), inicioPeriodo, fimPeriodo);

        String json = executarGet(urlCompleta);
        if (json == null || !json.contains("\"daily\":")) {
            // Redundância: consulta simplificada apenas com river_discharge
            String urlSimples = String.format(Locale.US,
                    "https://flood-api.open-meteo.com/v1/flood?latitude=%.6f&longitude=%.6f&start_date=%s&end_date=%s&daily=river_discharge",
                    coordenada.latitude(), coordenada.longitude(), inicioPeriodo, fimPeriodo);
            json = executarGet(urlSimples);
        }

        if (json != null && json.contains("\"daily\":")) {
            int idxDaily = json.indexOf("\"daily\":");
            String blocoDaily = json.substring(idxDaily);
            String[] datas = extrairArrayString(blocoDaily, "time");
            double[] vazao = extrairArrayDouble(blocoDaily, "river_discharge");
            double[] vazaoMedia = extrairArrayDouble(blocoDaily, "river_discharge_mean");
            double[] vazaoMax = extrairArrayDouble(blocoDaily, "river_discharge_max");
            double[] vazaoMin = extrairArrayDouble(blocoDaily, "river_discharge_min");

            for (int i = 0; i < datas.length; i++) {
                try {
                    LocalDate data = LocalDate.parse(datas[i].trim());
                    double v = obterValorSeguro(vazao, i);
                    double vMed = vazaoMedia.length > 0 ? obterValorSeguro(vazaoMedia, i) : v;
                    double vMax = vazaoMax.length > 0 ? obterValorSeguro(vazaoMax, i) : v;
                    double vMin = vazaoMin.length > 0 ? obterValorSeguro(vazaoMin, i) : v;
                    resultado.put(data, new NivelRioDiario(data, v, vMed, vMax, vMin));
                } catch (Exception ignored) {
                }
            }
        }
        if (!resultado.isEmpty()) {
            resultado.values().stream().findFirst().ifPresent(n -> ultimoNivelValido = n);
        }
        return resultado;
    }

    private String[] extrairArrayString(String json, String campo) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(campo) + "\"\\s*:\\s*\\[([^\\]]*)\\]").matcher(json);
        if (!m.find() || m.group(1).isBlank()) {
            return new String[0];
        }
        return m.group(1).replace("\"", "").split("\\s*,\\s*");
    }

    private double[] extrairArrayDouble(String json, String campo) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(campo) + "\"\\s*:\\s*\\[([^\\]]*)\\]").matcher(json);
        if (!m.find() || m.group(1).isBlank()) {
            return new double[0];
        }
        String[] partes = m.group(1).split("\\s*,\\s*");
        double[] valores = new double[partes.length];
        for (int i = 0; i < partes.length; i++) {
            try {
                valores[i] = ("null".equalsIgnoreCase(partes[i])) ? 0.0 : Double.parseDouble(partes[i]);
            } catch (NumberFormatException e) {
                valores[i] = 0.0;
            }
        }
        return valores;
    }

    private double obterValorSeguro(double[] arr, int idx) {
        return (idx >= 0 && idx < arr.length) ? arr[idx] : 0.0;
    }

    @Override
    public void enriquecerVinculo(LocalDate data, Coordenada coordenada, VinculoFatorExternoNota vinculo) {
        LocalDate hoje = LocalDate.now();
        if (!data.isBefore(hoje) && !data.isAfter(hoje.plusDays(7))) {
            NivelRioDiario prev = obterMapaPrevisao7DiasComCache12h(coordenada)
                    .getOrDefault(data, criarNivelFallback(data));
            vinculo.setNivelRioRegistrado(prev);
        } else if (data.isBefore(hoje)) {
            NivelRioDiario nivel = consultarNivelRioPorData(data, coordenada).orElseGet(() -> criarNivelFallback(data));
            vinculo.setNivelRioRegistrado(nivel);
        } else {
            vinculo.setNivelRioRegistrado(criarNivelFallback(data));
        }
    }

    @Override
    public void limparCacheExpirado() {
        cacheRioAtual6Horas.entrySet().removeIf(e -> !e.getValue().isValido());
        cacheRioDiarioAtual6Horas.entrySet().removeIf(e -> !e.getValue().isValido());
        cachePrevisao7Dias.entrySet().removeIf(e -> !e.getValue().isValido());
        cacheBlocos90Dias.entrySet().removeIf(e -> !e.getValue().isValido());
    }


    @Override
    public String extrairDetalheVinculo(VinculoFatorExternoNota vinculo) {
        if (vinculo == null || vinculo.getNivelRioRegistrado() == null) return "N/A";
        NivelRioDiario r = vinculo.getNivelRioRegistrado();
        return String.format(Locale.US, "Vazão: %.2f m³/s (Média: %.2f, Máx: %.2f, Mín: %.2f m³/s)",
                r.vazaoM3s(), r.vazaoMediaM3s(), r.vazaoMaxM3s(), r.vazaoMinM3s());
    }
}
