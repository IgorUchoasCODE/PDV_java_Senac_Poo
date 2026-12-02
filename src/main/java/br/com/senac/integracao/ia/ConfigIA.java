package br.com.senac.integracao.ia;

import java.io.File;
import java.io.FileInputStream;
import java.util.Properties;

/**
 * Configuração de qual IA está ativa e das APIs gratuitas disponíveis. Arquivo: config/ia.properties
 */
public class ConfigIA {

    private String provedor = "gemini";
    private String provedoresFailover = "gemini,japiim";

    // Provedor Japiim (Bemol - Open WebUI)
    private String japiimUrl = "https://japiim.com.br";
    private String japiimModelo = "";
    private String japiimChave = "";
    private int japiimTimeoutSegundos = 60;

    // Provedor Local / OpenAI compatível
    private String openaiUrl = "http://localhost:11434/v1";
    private String openaiModelo = "llama3.1";
    private String openaiChave = "";
    private int openaiTimeoutSegundos = 120;
    private String openai2Url = "";
    private String openai2Modelo = "";
    private String openai2Chave = "";

    // Provedores Gratuitos de Nuvem
    private String groqChave = "";
    private String groqModelo = "llama-3.3-70b-versatile";

    private String openrouterChave = "";
    private String openrouterModelo = "meta-llama/llama-3.3-70b-instruct:free";

    private String cerebrasChave = "";
    private String cerebrasModelo = "llama3.1-8b";

    private String mistralChave = "";
    private String mistralModelo = "mistral-small-latest";

    private static ConfigIA instancia;

    public static synchronized ConfigIA getInstancia() {
        if (instancia == null) {
            instancia = new ConfigIA();
            instancia.carregar();
        }
        return instancia;
    }

    public synchronized void carregar() {
        Properties p = new Properties();
        File f = new File("config/ia.properties");
        if (f.exists()) {
            try (FileInputStream in = new FileInputStream(f)) {
                p.load(in);
            } catch (Exception ignored) {
            }
        }
        provedor = valor(p, "ia.provedor", provedor);
        provedoresFailover = valor(p, "ia.provedores.failover", provedoresFailover);

        japiimUrl = valor(p, "ia.japiim.url", japiimUrl);
        japiimModelo = valor(p, "ia.japiim.modelo", japiimModelo);
        japiimChave = valor(p, "ia.japiim.chave", japiimChave);
        try {
            japiimTimeoutSegundos = Integer.parseInt(valor(p, "ia.japiim.timeout.segundos", String.valueOf(japiimTimeoutSegundos)));
        } catch (NumberFormatException ignored) {
        }

        openaiUrl = valor(p, "ia.openai.url", openaiUrl);
        openaiModelo = valor(p, "ia.openai.modelo", openaiModelo);
        openaiChave = valor(p, "ia.openai.chave", openaiChave);
        openai2Url = valor(p, "ia.openai2.url", openai2Url);
        openai2Modelo = valor(p, "ia.openai2.modelo", openai2Modelo);
        openai2Chave = valor(p, "ia.openai2.chave", openai2Chave);

        groqChave = valor(p, "ia.groq.chave", groqChave);
        groqModelo = valor(p, "ia.groq.modelo", groqModelo);

        openrouterChave = valor(p, "ia.openrouter.chave", openrouterChave);
        openrouterModelo = valor(p, "ia.openrouter.modelo", openrouterModelo);

        cerebrasChave = valor(p, "ia.cerebras.chave", cerebrasChave);
        cerebrasModelo = valor(p, "ia.cerebras.modelo", cerebrasModelo);

        mistralChave = valor(p, "ia.mistral.chave", mistralChave);
        mistralModelo = valor(p, "ia.mistral.modelo", mistralModelo);

        try {
            openaiTimeoutSegundos = Integer.parseInt(valor(p, "ia.openai.timeout.segundos", String.valueOf(openaiTimeoutSegundos)));
        } catch (NumberFormatException ignored) {
        }
        String env = System.getenv("IA_PROVEDOR");
        if (env != null && !env.isBlank()) {
            provedor = env.trim();
        }
        String envFailover = System.getenv("IA_FAILOVER");
        if (envFailover != null && !envFailover.isBlank()) {
            provedoresFailover = envFailover.trim();
        }
        String envJapiimUrl = System.getenv("JAPIIM_BASE_URL");
        if (envJapiimUrl != null && !envJapiimUrl.isBlank()) {
            japiimUrl = envJapiimUrl.trim();
        }
        String envJapiimModelo = System.getenv("JAPIIM_MODEL");
        if (envJapiimModelo != null && !envJapiimModelo.isBlank()) {
            japiimModelo = envJapiimModelo.trim();
        }
        String envJapiimChave = System.getenv("JAPIIM_API_KEY");
        if (envJapiimChave != null && !envJapiimChave.isBlank()) {
            japiimChave = envJapiimChave.trim();
        }
    }

    private String valor(Properties p, String chave, String padrao) {
        String v = p.getProperty(chave);
        return v != null && !v.isBlank() ? v.trim() : padrao;
    }

    public String getProvedor() {
        return provedor;
    }

    public void setProvedor(String provedor) {
        this.provedor = provedor;
    }

    public String getOpenaiUrl() {
        return openaiUrl.endsWith("/") ? openaiUrl.substring(0, openaiUrl.length() - 1) : openaiUrl;
    }

    public String getOpenaiModelo() {
        return openaiModelo;
    }

    public String getOpenaiChave() {
        return openaiChave;
    }

    public int getOpenaiTimeoutSegundos() {
        return openaiTimeoutSegundos;
    }

    public String getProvedoresFailover() {
        return provedoresFailover;
    }

    public void setProvedoresFailover(String provedoresFailover) {
        this.provedoresFailover = provedoresFailover;
    }

    public String getOpenai2Url() {
        return openai2Url.endsWith("/") ? openai2Url.substring(0, openai2Url.length() - 1) : openai2Url;
    }

    public String getOpenai2Modelo() {
        return openai2Modelo;
    }

    public String getOpenai2Chave() {
        return openai2Chave;
    }

    public String getGroqChave() {
        return groqChave;
    }

    public String getGroqModelo() {
        return groqModelo;
    }

    public String getOpenrouterChave() {
        return openrouterChave;
    }

    public String getOpenrouterModelo() {
        return openrouterModelo;
    }

    public String getCerebrasChave() {
        return cerebrasChave;
    }

    public String getCerebrasModelo() {
        return cerebrasModelo;
    }

    public String getMistralChave() {
        return mistralChave;
    }

    public String getMistralModelo() {
        return mistralModelo;
    }

    public void setOpenaiUrl(String openaiUrl) {
        if (openaiUrl != null) this.openaiUrl = openaiUrl.trim();
    }

    public void setOpenaiModelo(String openaiModelo) {
        if (openaiModelo != null && !openaiModelo.isBlank()) this.openaiModelo = openaiModelo.trim();
    }

    public void setOpenaiChave(String openaiChave) {
        if (openaiChave != null) this.openaiChave = openaiChave.trim();
    }

    public void setGroqChave(String groqChave) {
        if (groqChave != null) this.groqChave = groqChave.trim();
    }

    public void setGroqModelo(String groqModelo) {
        if (groqModelo != null && !groqModelo.isBlank()) this.groqModelo = groqModelo.trim();
    }

    public void setOpenrouterChave(String openrouterChave) {
        if (openrouterChave != null) this.openrouterChave = openrouterChave.trim();
    }

    public void setOpenrouterModelo(String openrouterModelo) {
        if (openrouterModelo != null && !openrouterModelo.isBlank()) this.openrouterModelo = openrouterModelo.trim();
    }

    public void setCerebrasChave(String cerebrasChave) {
        if (cerebrasChave != null) this.cerebrasChave = cerebrasChave.trim();
    }

    public void setMistralChave(String mistralChave) {
        if (mistralChave != null) this.mistralChave = mistralChave.trim();
    }

    public String getJapiimUrl() {
        String u = japiimUrl != null ? japiimUrl.trim() : "https://japiim.com.br";
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    public void setJapiimUrl(String japiimUrl) {
        if (japiimUrl != null && !japiimUrl.isBlank()) this.japiimUrl = japiimUrl.trim();
    }

    public String getJapiimModelo() {
        return japiimModelo != null ? japiimModelo : "";
    }

    public void setJapiimModelo(String japiimModelo) {
        this.japiimModelo = japiimModelo != null ? japiimModelo.trim() : "";
    }

    public String getJapiimChave() {
        return japiimChave != null ? japiimChave : "";
    }

    public void setJapiimChave(String japiimChave) {
        if (japiimChave != null) this.japiimChave = japiimChave.trim();
    }

    public int getJapiimTimeoutSegundos() {
        return japiimTimeoutSegundos;
    }

    public void setJapiimTimeoutSegundos(int japiimTimeoutSegundos) {
        if (japiimTimeoutSegundos > 0) this.japiimTimeoutSegundos = japiimTimeoutSegundos;
    }

    public synchronized void salvarEmArquivo() {
        try {
            File dir = new File("config");
            if (!dir.exists()) dir.mkdirs();
            Properties p = new Properties();
            File f = new File("config/ia.properties");
            if (f.exists()) {
                try (FileInputStream in = new FileInputStream(f)) {
                    p.load(in);
                }
            }
            p.setProperty("ia.provedor", provedor != null ? provedor : "gemini");
            p.setProperty("ia.provedores.failover", provedoresFailover != null ? provedoresFailover : "gemini,japiim");
            p.setProperty("ia.japiim.url", getJapiimUrl());
            p.setProperty("ia.japiim.modelo", getJapiimModelo());
            p.setProperty("ia.japiim.chave", getJapiimChave());
            p.setProperty("ia.japiim.timeout.segundos", String.valueOf(japiimTimeoutSegundos));
            p.setProperty("ia.openai.url", openaiUrl != null ? openaiUrl : "");
            p.setProperty("ia.openai.modelo", openaiModelo != null ? openaiModelo : "");
            p.setProperty("ia.openai.chave", openaiChave != null ? openaiChave : "");
            p.setProperty("ia.openai2.url", openai2Url != null ? openai2Url : "");
            p.setProperty("ia.openai2.modelo", openai2Modelo != null ? openai2Modelo : "");
            p.setProperty("ia.openai2.chave", openai2Chave != null ? openai2Chave : "");
            p.setProperty("ia.groq.chave", groqChave != null ? groqChave : "");
            p.setProperty("ia.groq.modelo", groqModelo != null ? groqModelo : "");
            p.setProperty("ia.openrouter.chave", openrouterChave != null ? openrouterChave : "");
            p.setProperty("ia.openrouter.modelo", openrouterModelo != null ? openrouterModelo : "");
            p.setProperty("ia.cerebras.chave", cerebrasChave != null ? cerebrasChave : "");
            p.setProperty("ia.cerebras.modelo", cerebrasModelo != null ? cerebrasModelo : "");
            p.setProperty("ia.mistral.chave", mistralChave != null ? mistralChave : "");
            p.setProperty("ia.mistral.modelo", mistralModelo != null ? mistralModelo : "");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                p.store(out, "Configuracoes Provedores IA Sazonalisei ERP");
            }
        } catch (Exception ignored) {
        }
    }
}
