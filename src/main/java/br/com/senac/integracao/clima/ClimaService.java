package br.com.senac.integracao.clima;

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
import java.time.temporal.ChronoUnit;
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

public class ClimaService implements ProvedorFatorExterno {

    private static final Duration TTL_CACHE_CLIMA_ATUAL = Duration.ofHours(6);
    private static final Duration TTL_CACHE_GERAL = Duration.ofHours(12);
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient httpClient;
    // Cache de 6 horas para o clima/temperatura da data atual por coordenada ("LAT|LON")
    private final Map<String, CacheEntry<String>> cacheClimaAtual6Horas = new ConcurrentHashMap<>();
    private final Map<String, CacheEntry<ClimaDiario>> cacheClimaDiarioAtual6Horas = new ConcurrentHashMap<>();
    // Cache de 12 horas para previsão de hoje + 7 dias e para blocos históricos de 90 dias (L1 + JSON em disco)
    private final Map<String, CacheEntry<Map<LocalDate, ClimaDiario>>> cachePrevisao7Dias = new ConcurrentHashMap<>();
    private final Map<String, CacheEntry<Map<LocalDate, ClimaDiario>>> cacheBlocos90Dias = new ConcurrentHashMap<>();
    private volatile ClimaDiario ultimoClimaValido;

    public ClimaService() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(HTTP_TIMEOUT)
                .build();
    }

    /**
     * Consulta o clima em tempo real com Cache de 6 Horas por região para economizar requisições na API.
     */
    public String buscarClimaAtual(Coordenada coordenada) {
        String chaveRegiao = String.format(Locale.US, "%.2f|%.2f", coordenada.latitude(), coordenada.longitude());
        CacheEntry<String> emCache = cacheClimaAtual6Horas.get(chaveRegiao);
        if (emCache != null && emCache.isValido()) {
            return emCache.dados();
        }

        String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.6f&longitude=%.6f&current=temperature_2m,relative_humidity_2m,precipitation,wind_speed_10m&timezone=auto",
                coordenada.latitude(), coordenada.longitude());

        String corpo = executarGet(url);
        if (corpo != null && corpo.contains("\"current\"")) {
            cacheClimaAtual6Horas.put(chaveRegiao, CacheEntry.criarComTtl(corpo, TTL_CACHE_CLIMA_ATUAL));
            return corpo;
        }
        // Fallback secundário: wttr.in JSON
        String urlWttr = String.format(Locale.US, "https://wttr.in/%.4f,%.4f?format=j1",
                coordenada.latitude(), coordenada.longitude());
        String corpoWttr = executarGet(urlWttr);
        if (corpoWttr != null && corpoWttr.contains("\"current_condition\"")) {
            cacheClimaAtual6Horas.put(chaveRegiao, CacheEntry.criarComTtl(corpoWttr, TTL_CACHE_CLIMA_ATUAL));
            return corpoWttr;
        }
        String erro = "Erro ao consultar APIs Climáticas (Open-Meteo e wttr.in indisponíveis)";
        cacheClimaAtual6Horas.put(chaveRegiao, CacheEntry.criarComTtl(erro, TTL_CACHE_CLIMA_ATUAL));
        return erro;
    }

    /**
     * Retorna o record ClimaDiario consolidado de hoje utilizando Cache de 6 Horas (memória L1 + JSON L2).
     */
    public ClimaDiario obterClimaDiarioAtualComCache6h(Coordenada coordenada) {
        String chaveRegiao = LocalDate.now() + "|" + String.format(Locale.US, "%.2f|%.2f", coordenada.latitude(), coordenada.longitude());
        CacheEntry<ClimaDiario> emCache = cacheClimaDiarioAtual6Horas.get(chaveRegiao);
        if (emCache != null && emCache.isValido()) {
            return emCache.dados();
        }
        Optional<CacheEntry<ClimaDiario>> emDisco = CacheDiscoJsonFatores.lerSeValido(
                "clima_hoje", chaveRegiao, new TypeReference<ClimaDiario>() {});
        if (emDisco.isPresent()) {
            ultimoClimaValido = emDisco.get().dados();
            cacheClimaDiarioAtual6Horas.put(chaveRegiao, emDisco.get());
            return emDisco.get().dados();
        }

        String json = buscarClimaAtual(coordenada);
        ClimaDiario registro;
        boolean fallback = false;
        if (json.contains("\"current\"")) {
            double temp = extrairValorCurrent(json, "temperature_2m");
            double chuva = extrairValorCurrent(json, "precipitation");
            double vento = extrairValorCurrent(json, "wind_speed_10m");
            registro = new ClimaDiario(LocalDate.now(), temp, temp, temp, chuva, vento);
        } else if (json.contains("\"current_condition\"")) {
            double temp = extrairValorRegex(json, "\"temp_C\"\\s*:\\s*\"?(-?[0-9]+(?:\\.[0-9]+)?)\"?");
            double chuva = extrairValorRegex(json, "\"precipMM\"\\s*:\\s*\"?(-?[0-9]+(?:\\.[0-9]+)?)\"?");
            double vento = extrairValorRegex(json, "\"windspeedKmph\"\\s*:\\s*\"?(-?[0-9]+(?:\\.[0-9]+)?)\"?");
            registro = new ClimaDiario(LocalDate.now(), temp, temp, temp, chuva, vento);
        } else {
            fallback = true;
            registro = criarClimaFallback(LocalDate.now());
        }
        ultimoClimaValido = registro;
        CacheEntry<ClimaDiario> salvo = CacheDiscoJsonFatores.salvar(
                "clima_hoje", chaveRegiao, registro, TTL_CACHE_CLIMA_ATUAL, fallback);
        cacheClimaDiarioAtual6Horas.put(chaveRegiao, salvo);
        return registro;
    }

    /**
     * Consulta a previsão diária dos próximos dias (hoje + até 7 dias à frente) via Open-Meteo
     * validando primeiro o cache JSON de 12 horas e salvando fallback sazonal caso offline.
     */
    public List<ClimaDiario> buscarPrevisaoProximosDiasComCache6h(Coordenada coordenada, int dias) {
        int horizonte = Math.max(1, Math.min(7, dias));
        Map<LocalDate, ClimaDiario> mapa = obterMapaPrevisao7DiasComCache12h(coordenada);
        LocalDate hoje = LocalDate.now();
        List<ClimaDiario> resultado = new ArrayList<>();
        for (int i = 0; i < horizonte; i++) {
            LocalDate d = hoje.plusDays(i);
            resultado.add(mapa.getOrDefault(d, criarClimaFallback(d)));
        }
        return resultado;
    }

    public Map<LocalDate, ClimaDiario> obterMapaPrevisao7DiasComCache12h(Coordenada coordenada) {
        LocalDate hoje = LocalDate.now();
        String chave = hoje + "|" + String.format(Locale.US, "%.2f|%.2f", coordenada.latitude(), coordenada.longitude());
        CacheEntry<Map<LocalDate, ClimaDiario>> emMem = cachePrevisao7Dias.get(chave);
        if (emMem != null && emMem.isValido()) {
            return emMem.dados();
        }
        Optional<CacheEntry<Map<LocalDate, ClimaDiario>>> emDisco = CacheDiscoJsonFatores.lerSeValido(
                "clima_prev7d", chave, new TypeReference<Map<LocalDate, ClimaDiario>>() {});
        if (emDisco.isPresent()) {
            cachePrevisao7Dias.put(chave, emDisco.get());
            return emDisco.get().dados();
        }

        Map<LocalDate, ClimaDiario> mapa = new LinkedHashMap<>();
        String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.6f&longitude=%.6f&daily=temperature_2m_max,temperature_2m_min,temperature_2m_mean,precipitation_sum,wind_speed_10m_max&forecast_days=8&timezone=auto",
                coordenada.latitude(), coordenada.longitude());
        String json = executarGet(url);
        if (json != null && json.contains("\"daily\":")) {
            preencherDeOpenMeteo(json, mapa);
        }

        boolean fallback = mapa.isEmpty();
        if (fallback) {
            ClimaDiario base = ultimoClimaValido != null ? ultimoClimaValido : criarClimaFallback(hoje);
            for (int i = 0; i <= 7; i++) {
                LocalDate d = hoje.plusDays(i);
                double varTemp = ((d.getDayOfYear() + i) % 3 == 0) ? -1.8 : (((i % 2) == 0) ? 0.9 : 0.2);
                double chuvaSim = ((d.getDayOfYear() + i) % 4 == 1) ? 14.5 : (((d.getDayOfYear() + i) % 3 == 0) ? 4.2 : 0.5);
                double tempMed = Math.round((base.temperaturaMedia() + varTemp) * 10.0) / 10.0;
                mapa.put(d, new ClimaDiario(d, tempMed + 3.0, tempMed - 3.5, tempMed, chuvaSim, 11.0));
            }
        }
        Map<LocalDate, ClimaDiario> imutavel = Collections.unmodifiableMap(mapa);
        CacheEntry<Map<LocalDate, ClimaDiario>> salvo = CacheDiscoJsonFatores.salvar(
                "clima_prev7d", chave, imutavel, TTL_CACHE_GERAL, fallback);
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
            System.err.println("[ClimaService] HTTP " + response.statusCode() + " ao consultar: " + url);
        } catch (Exception e) {
            System.err.println("[ClimaService] Falha de rede (" + e.getMessage() + ") ao consultar: " + url);
        }
        return null;
    }

    private double extrairValorRegex(String json, String regex) {
        Matcher m = Pattern.compile(regex).matcher(json);
        return m.find() ? Double.parseDouble(m.group(1)) : 0.0;
    }

    private ClimaDiario criarClimaFallback(LocalDate data) {
        if (ultimoClimaValido != null) {
            return new ClimaDiario(data, ultimoClimaValido.temperaturaMax(), ultimoClimaValido.temperaturaMin(),
                    ultimoClimaValido.temperaturaMedia(), ultimoClimaValido.precipitacaoMm(), ultimoClimaValido.ventoMaxKmh());
        }
        return new ClimaDiario(data, 30.0, 23.0, 26.5, 0.0, 10.0);
    }

    private double extrairValorCurrent(String json, String campo) {
        int idxCurrent = json.indexOf("\"current\":");
        if (idxCurrent == -1) return 0.0;
        Matcher m = Pattern.compile("\"" + Pattern.quote(campo) + "\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?)")
                .matcher(json.substring(idxCurrent));
        return m.find() ? Double.parseDouble(m.group(1)) : 0.0;
    }

    /**
     * Caso a data de consulta seja inferior a hoje (data passada), busca em blocos de 90 dias
     * validando primeiro o cache JSON de 12 horas antes de acionar a API.
     */
    public List<ClimaDiario> buscarClimaDoMesSeDataPassada(LocalDate dataConsulta, Coordenada coordenada) {
        LocalDate hoje = LocalDate.now();
        if (!dataConsulta.isBefore(hoje)) {
            System.out.println("[ClimaService] A data informada (" + dataConsulta + ") não é inferior a hoje. Use buscarClimaAtual().");
            return Collections.emptyList();
        }
        Map<LocalDate, ClimaDiario> mapaBloco = carregarOuObterCacheBloco90Dias(dataConsulta, coordenada);
        YearMonth alvo = YearMonth.from(dataConsulta);
        List<ClimaDiario> doMes = new ArrayList<>();
        for (Map.Entry<LocalDate, ClimaDiario> e : mapaBloco.entrySet()) {
            if (YearMonth.from(e.getKey()).equals(alvo)) {
                doMes.add(e.getValue());
            }
        }
        return doMes;
    }

    /**
     * Consulta o clima de uma data específica reutilizando o cache em blocos de 90 dias (TTL 12h em JSON).
     */
    public Optional<ClimaDiario> buscarClimaPorData(LocalDate dataConsulta, Coordenada coordenada) {
        LocalDate hoje = LocalDate.now();
        if (dataConsulta.equals(hoje)) {
            return Optional.of(obterClimaDiarioAtualComCache6h(coordenada));
        }
        if (dataConsulta.isAfter(hoje) && !dataConsulta.isAfter(hoje.plusDays(7))) {
            return Optional.ofNullable(obterMapaPrevisao7DiasComCache12h(coordenada).get(dataConsulta));
        }
        if (dataConsulta.isAfter(hoje.plusDays(7))) {
            return Optional.empty();
        }
        Map<LocalDate, ClimaDiario> mapaBloco = carregarOuObterCacheBloco90Dias(dataConsulta, coordenada);
        return Optional.ofNullable(mapaBloco.get(dataConsulta));
    }

    private Map<LocalDate, ClimaDiario> carregarOuObterCacheBloco90Dias(LocalDate dataConsulta, Coordenada coordenada) {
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

        CacheEntry<Map<LocalDate, ClimaDiario>> emMem = cacheBlocos90Dias.get(chaveCache);
        if (emMem != null && emMem.isValido()) {
            return emMem.dados();
        }
        Optional<CacheEntry<Map<LocalDate, ClimaDiario>>> emDisco = CacheDiscoJsonFatores.lerSeValido(
                "clima_hist90d", chaveCache, new TypeReference<Map<LocalDate, ClimaDiario>>() {});
        if (emDisco.isPresent()) {
            cacheBlocos90Dias.put(chaveCache, emDisco.get());
            return emDisco.get().dados();
        }

        Map<LocalDate, ClimaDiario> obtido = requisitarClimaPeriodoNaApi(inicioBloco, fimBloco, coordenada);
        Map<LocalDate, ClimaDiario> imutavel = Collections.unmodifiableMap(obtido);
        CacheEntry<Map<LocalDate, ClimaDiario>> salvo = CacheDiscoJsonFatores.salvar(
                "clima_hist90d", chaveCache, imutavel, TTL_CACHE_GERAL, obtido.isEmpty());
        cacheBlocos90Dias.put(chaveCache, salvo);
        return imutavel;
    }

    private Map<LocalDate, ClimaDiario> requisitarClimaPeriodoNaApi(LocalDate inicioPeriodo, LocalDate fimPeriodo, Coordenada coordenada) {
        Map<LocalDate, ClimaDiario> resultado = new LinkedHashMap<>();
        LocalDate hoje = LocalDate.now();
        if (fimPeriodo.isAfter(hoje.minusDays(1))) {
            fimPeriodo = hoje.minusDays(1);
        }
        if (inicioPeriodo.isAfter(fimPeriodo)) {
            return resultado;
        }

        // 1. Provedor primário: Open-Meteo (archive-api ou forecast)
        long diasAtras = ChronoUnit.DAYS.between(inicioPeriodo, hoje);
        String baseEndpoint = (diasAtras > 60)
                ? "https://archive-api.open-meteo.com/v1/archive"
                : "https://api.open-meteo.com/v1/forecast";

        String urlOpenMeteo = String.format(Locale.US,
                "%s?latitude=%.6f&longitude=%.6f&start_date=%s&end_date=%s&daily=temperature_2m_max,temperature_2m_min,temperature_2m_mean,precipitation_sum,wind_speed_10m_max&timezone=auto",
                baseEndpoint,
                coordenada.latitude(),
                coordenada.longitude(),
                inicioPeriodo,
                fimPeriodo);

        String json = executarGet(urlOpenMeteo);
        if (json != null && json.contains("\"daily\":")) {
            preencherDeOpenMeteo(json, resultado);
        }

        // 2. Redundância secundária: NASA POWER API (histórico diário global)
        if (resultado.isEmpty()) {
            System.err.println("[ClimaService] Open-Meteo sem dados para " + inicioPeriodo + ".." + fimPeriodo + ". Acionando fallback NASA POWER...");
            consultarNasaPowerMensal(inicioPeriodo, fimPeriodo, coordenada, resultado);
        }

        if (!resultado.isEmpty()) {
            resultado.values().stream().findFirst().ifPresent(c -> ultimoClimaValido = c);
        }
        return resultado;
    }

    private void preencherDeOpenMeteo(String json, Map<LocalDate, ClimaDiario> resultadoMes) {
        int idxDaily = json.indexOf("\"daily\":");
        if (idxDaily == -1) return;
        String blocoDaily = json.substring(idxDaily);
        String[] datas = extrairArrayString(blocoDaily, "time");
        double[] tempMax = extrairArrayDouble(blocoDaily, "temperature_2m_max");
        double[] tempMin = extrairArrayDouble(blocoDaily, "temperature_2m_min");
        double[] tempMean = extrairArrayDouble(blocoDaily, "temperature_2m_mean");
        double[] precip = extrairArrayDouble(blocoDaily, "precipitation_sum");
        double[] vento = extrairArrayDouble(blocoDaily, "wind_speed_10m_max");

        for (int i = 0; i < datas.length; i++) {
            try {
                LocalDate data = LocalDate.parse(datas[i].trim());
                resultadoMes.put(data, new ClimaDiario(
                        data,
                        obterValorSeguro(tempMax, i),
                        obterValorSeguro(tempMin, i),
                        obterValorSeguro(tempMean, i),
                        obterValorSeguro(precip, i),
                        obterValorSeguro(vento, i)
                ));
            } catch (Exception ignored) {
            }
        }
    }

    private void consultarNasaPowerMensal(LocalDate inicio, LocalDate fim, Coordenada coordenada, Map<LocalDate, ClimaDiario> destino) {
        String start = inicio.toString().replace("-", "");
        String end = fim.toString().replace("-", "");
        String urlNasa = String.format(Locale.US,
                "https://power.larc.nasa.gov/api/temporal/daily/point?parameters=T2M,T2M_MAX,T2M_MIN,PRECTOTCORR,WS10M&community=RE&longitude=%.4f&latitude=%.4f&start=%s&end=%s&format=JSON",
                coordenada.longitude(), coordenada.latitude(), start, end);
        String json = executarGet(urlNasa);
        if (json == null || !json.contains("\"parameter\"")) return;

        Map<String, Double> tMean = extrairMapaNasa(json, "T2M");
        Map<String, Double> tMax = extrairMapaNasa(json, "T2M_MAX");
        Map<String, Double> tMin = extrairMapaNasa(json, "T2M_MIN");
        Map<String, Double> precip = extrairMapaNasa(json, "PRECTOTCORR");
        Map<String, Double> vento = extrairMapaNasa(json, "WS10M");

        for (String yyyymmdd : tMean.keySet()) {
            try {
                LocalDate data = LocalDate.of(
                        Integer.parseInt(yyyymmdd.substring(0, 4)),
                        Integer.parseInt(yyyymmdd.substring(4, 6)),
                        Integer.parseInt(yyyymmdd.substring(6, 8)));
                double media = tMean.getOrDefault(yyyymmdd, 26.0);
                double max = tMax.getOrDefault(yyyymmdd, media);
                double min = tMin.getOrDefault(yyyymmdd, media);
                double chuva = Math.max(0.0, precip.getOrDefault(yyyymmdd, 0.0));
                double windKmh = Math.max(0.0, vento.getOrDefault(yyyymmdd, 0.0) * 3.6);
                if (media > -900) {
                    destino.put(data, new ClimaDiario(data, max, min, media, chuva, windKmh));
                }
            } catch (Exception ignored) {
            }
        }
    }

    private Map<String, Double> extrairMapaNasa(String json, String parametro) {
        Map<String, Double> mapa = new LinkedHashMap<>();
        Matcher bloco = Pattern.compile("\"" + Pattern.quote(parametro) + "\"\\s*:\\s*\\{([^}]*)\\}").matcher(json);
        if (!bloco.find()) return mapa;
        Matcher par = Pattern.compile("\"(\\d{8})\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?)").matcher(bloco.group(1));
        while (par.find()) {
            try {
                double val = Double.parseDouble(par.group(2));
                if (val > -900) {
                    mapa.put(par.group(1), val);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return mapa;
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
        if (data.equals(hoje)) {
            vinculo.setClimaRegistrado(obterClimaDiarioAtualComCache6h(coordenada));
        } else if (data.isAfter(hoje) && !data.isAfter(hoje.plusDays(7))) {
            ClimaDiario prev = obterMapaPrevisao7DiasComCache12h(coordenada)
                    .getOrDefault(data, criarClimaFallback(data));
            vinculo.setClimaRegistrado(prev);
        } else if (data.isBefore(hoje)) {
            ClimaDiario clima = buscarClimaPorData(data, coordenada).orElseGet(() -> criarClimaFallback(data));
            vinculo.setClimaRegistrado(clima);
        } else {
            vinculo.setClimaRegistrado(criarClimaFallback(data));
        }
    }

    @Override
    public void limparCacheExpirado() {
        cacheClimaAtual6Horas.entrySet().removeIf(e -> !e.getValue().isValido());
        cacheClimaDiarioAtual6Horas.entrySet().removeIf(e -> !e.getValue().isValido());
        cachePrevisao7Dias.entrySet().removeIf(e -> !e.getValue().isValido());
        cacheBlocos90Dias.entrySet().removeIf(e -> !e.getValue().isValido());
    }

    @Override
    public String extrairDetalheVinculo(VinculoFatorExternoNota vinculo) {
        if (vinculo == null || vinculo.getClimaRegistrado() == null) return "N/A";
        ClimaDiario c = vinculo.getClimaRegistrado();
        return String.format(Locale.US, "Temp Média: %.1f°C (Máx %.1f°C / Mín %.1f°C), Chuva: %.1f mm, Vento: %.1f km/h",
                c.temperaturaMedia(), c.temperaturaMax(), c.temperaturaMin(), c.precipitacaoMm(), c.ventoMaxKmh());
    }
}
