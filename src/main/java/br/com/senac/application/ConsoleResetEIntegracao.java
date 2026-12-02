package br.com.senac.application;

import br.com.senac.integracao.csv.ImportadorCsvService;
import br.com.senac.integracao.csv.ResultadoImportacaoCsv;
import br.com.senac.integracao.csv.TipoImportacaoCsv;
import br.com.senac.repository.dao.JPAUtil;
import br.com.senac.service.InicializadorSistemaService;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Scanner;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Console interativo de terminal para confirmar a limpeza dos dados do banco
 * (preservando os dados fundamentais) e escolher a integração a executar.
 */
public class ConsoleResetEIntegracao {

    private static final String RESET = "\u001B[0m";
    private static final String CIANO = "\u001B[36m";
    private static final String VERDE = "\u001B[32m";
    private static final String AMARELO = "\u001B[33m";
    private static final String VERMELHO = "\u001B[31m";
    private static final String CINZA = "\u001B[90m";
    private static final String NEGRITO = "\u001B[1m";
    private static final DateTimeFormatter FMT_HORA = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    public static void main(String[] args) {
        habilitarLogsDetalhados();

        System.out.println(CIANO + "================================================================================" + RESET);
        System.out.println(NEGRITO + CIANO + "   ⚙️  SAZONALISEI — CONSOLE DE LIMPEZA E INTEGRAÇÃO DE DADOS" + RESET);
        System.out.println(CIANO + "================================================================================" + RESET);
        logInfo("Console iniciado. Logs técnicos (Hibernate, HikariCP e etapas) habilitados.");

        boolean bancoAcessado = false;
        try (Scanner scanner = new Scanner(System.in, StandardCharsets.UTF_8)) {
            System.out.println("\n" + NEGRITO + AMARELO + "MENU PRINCIPAL:" + RESET);
            System.out.println("  [1] Apagar dados (mantém apenas os dados fundamentais)");
            System.out.println("  [2] Apagar dados e integrar (escolher integração ou sair)");
            System.out.println("  [3] Apenas integrar dados (sem apagar o banco)");
            System.out.println("  [4] Analisar/Validar CSV real (dry-run sem alterar o banco)");
            System.out.println("  [0] Sair");
            System.out.print(NEGRITO + "\nEscolha uma opção [0-4]: " + RESET);

            String opcao = scanner.nextLine().trim();
            logInfo("Opção selecionada no menu principal: '" + opcao + "'");

            switch (opcao) {
                case "1" -> bancoAcessado = confirmarEApagarDados(scanner);
                case "2" -> {
                    if (confirmarEApagarDados(scanner)) {
                        bancoAcessado = true;
                        escolherEExecutarIntegracao(scanner);
                    }
                }
                case "3" -> {
                    bancoAcessado = true;
                    escolherEExecutarIntegracao(scanner);
                }
                case "4" -> rodarAnaliseCsvDryRun(scanner);
                case "0", "" -> logInfo("Encerrando console a pedido do usuário.");
                default -> System.out.println(VERMELHO + "❌ Opção inválida: " + opcao + RESET);
            }
        } catch (Exception e) {
            logErro("Falha não tratada durante a execução do console: " + e.getMessage());
            e.printStackTrace();
        } finally {
            if (bancoAcessado) {
                logInfo("Fechando pool de conexões JPAUtil...");
                JPAUtil.close();
            }
        }
    }

    private static void exibirBancoAtivo() {
        Map<String, Object> status = JPAUtil.getStatusConexaoBanco();
        Object motor = status.getOrDefault("motorNome", "Desconhecido");
        Object url = status.getOrDefault("urlAtiva", "");
        Object aviso = status.getOrDefault("aviso", "");
        logInfo(CIANO + "Banco ativo: " + motor + " (" + url + ")" + RESET);
        if (aviso != null && !aviso.toString().isBlank()) {
            System.out.println(AMARELO + "⚠️  Aviso banco: " + aviso + RESET);
        }
    }

    private static boolean detectarLayoutClientesPagamentos(Path csvPath) {
        try (var reader = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8)) {
            String primeira = reader.readLine();
            if (primeira == null) return false;
            String cabecalho = primeira.replace("\uFEFF", "").trim().toLowerCase(Locale.ROOT);
            return cabecalho.startsWith("atacado;cliente;produto")
                    || (cabecalho.contains("atacado") && cabecalho.contains("cliente") && cabecalho.contains("lucro"));
        } catch (Exception e) {
            return false;
        }
    }

    private static void habilitarLogsDetalhados() {
        Logger.getLogger("").setLevel(Level.INFO);
        Logger.getLogger("org.hibernate").setLevel(Level.INFO);
        Logger.getLogger("com.zaxxer.hikari").setLevel(Level.INFO);
        Logger.getLogger("br.com.senac").setLevel(Level.INFO);
    }

    private static void logInfo(String mensagem) {
        System.out.println(CINZA + "[LOG " + LocalTime.now().format(FMT_HORA) + "] " + RESET + mensagem);
    }

    private static void logErro(String mensagem) {
        System.err.println(VERMELHO + "[LOG " + LocalTime.now().format(FMT_HORA) + "][ERRO] " + mensagem + RESET);
    }

    private static boolean confirmarEApagarDados(Scanner scanner) {
        System.out.println(VERMELHO + "\n⚠️  ATENÇÃO: Esta ação apagará os registros do banco e manterá apenas os dados fundamentais!" + RESET);
        System.out.print("Digite " + NEGRITO + "CONFIRMAR" + RESET + " para prosseguir (ou qualquer outra coisa para sair): ");
        String confirmacao = scanner.nextLine().trim();

        if (!"CONFIRMAR".equalsIgnoreCase(confirmacao)) {
            logInfo("Reset cancelado pelo usuário (entrada='" + confirmacao + "'). Nenhuma alteração foi feita no banco.");
            return false;
        }

        long inicio = System.currentTimeMillis();
        exibirBancoAtivo();
        logInfo("Iniciando InicializadorSistemaService.resetarBancoParaDadosFundamentais...");
        InicializadorSistemaService inicializador = new InicializadorSistemaService();
        inicializador.resetarBancoParaDadosFundamentais(InicializadorSistemaService.TOKEN_CONFIRMACAO_RESET);
        long duracaoMs = System.currentTimeMillis() - inicio;
        logInfo(VERDE + "Reset concluído em " + duracaoMs + " ms. Banco pronto apenas com os dados fundamentais." + RESET);
        return true;
    }

    private static void escolherEExecutarIntegracao(Scanner scanner) throws Exception {
        System.out.println("\n" + NEGRITO + CIANO + "ESCOLHA A INTEGRAÇÃO:" + RESET);
        System.out.println("  [1] IntegrarDadosReais18M (arquivo padrão: docs/testesDadosReais18M.csv)");
        System.out.println("  [2] IntegrarDadosReais18M (informar caminho de CSV personalizado)");
        System.out.println("  [3] ImportadorCsvService genérico (escolher tipo de importação + arquivo CSV)");
        System.out.println("  [4] IntegrarDadosReaisClientesPagamentos (entradas, clientes cadastrados, cliente padrão e pagamentos)");
        System.out.println("  [0] Sair");
        System.out.print(NEGRITO + "\nEscolha uma opção [0-4]: " + RESET);

        String opcao = scanner.nextLine().trim();
        logInfo("Opção selecionada no menu de integração: '" + opcao + "'");

        switch (opcao) {
            case "1" -> rodarIntegracao18M(scanner, Paths.get("docs", "testesDadosReais18M.csv"));
            case "2" -> {
                System.out.print("Informe o caminho do arquivo CSV: ");
                String caminho = scanner.nextLine().trim().replace("\"", "");
                rodarIntegracao18M(scanner, Paths.get(caminho));
            }
            case "3" -> rodarImportadorCsvGenerico(scanner);
            case "4" -> {
                System.out.print("Informe o caminho do arquivo CSV (Enter para padrão OneDrive/Documentos/testesDadosReais18M--1.csv): ");
                String caminho = scanner.nextLine().trim().replace("\"", "");
                Path pathCsv = caminho.isEmpty()
                        ? Paths.get(System.getProperty("user.home"), "OneDrive", "Documentos", "testesDadosReais18M--1.csv")
                        : Paths.get(caminho);
                rodarIntegracaoClientesPagamentos(scanner, pathCsv);
            }
            case "0", "" -> logInfo("Encerrando console sem executar integração.");
            default -> System.out.println(VERMELHO + "❌ Opção inválida: " + opcao + RESET);
        }
    }

    private static void rodarIntegracao18M(Scanner scanner, Path csvPath) throws Exception {
        Path absoluto = csvPath.toAbsolutePath().normalize();
        logInfo("Verificando arquivo CSV para IntegrarDadosReais18M: " + absoluto);
        if (!Files.exists(absoluto)) {
            logErro("Arquivo CSV não encontrado: " + absoluto);
            return;
        }
        if (detectarLayoutClientesPagamentos(absoluto)) {
            System.out.println(AMARELO + "⚠️  Detectado cabeçalho do formato 'atacado;cliente;produto;...' (18M--1)." + RESET);
            System.out.print("Redirecionar automaticamente para IntegrarDadosReaisClientesPagamentos [4]? [S/n]: ");
            String resp = scanner.nextLine().trim();
            if (resp.isEmpty() || resp.equalsIgnoreCase("s") || resp.equalsIgnoreCase("sim")) {
                rodarIntegracaoClientesPagamentos(scanner, absoluto);
                return;
            }
        }
        exibirBancoAtivo();
        long tamanhoBytes = Files.size(absoluto);
        long linhas;
        try (var stream = Files.lines(absoluto, StandardCharsets.UTF_8)) {
            linhas = stream.count();
        }
        logInfo(String.format("Arquivo localizado (%d bytes, %d linhas). Executando IntegrarDadosReais18M...", tamanhoBytes, linhas));

        long inicio = System.currentTimeMillis();
        IntegrarDadosReais18M script = new IntegrarDadosReais18M();
        IntegrarDadosReais18M.ResumoIntegracao18M resumo = script.executarIntegracao(absoluto, false);
        long duracaoMs = System.currentTimeMillis() - inicio;

        logInfo("IntegrarDadosReais18M finalizado em " + duracaoMs + " ms.");
        System.out.println(VERDE + "\n" + resumo.formatar() + RESET);
    }

    private static boolean perguntarAjusteCondicionalLimites(Scanner scanner) {
        System.out.print("Ativar condicional de ajuste de limites/arredondamento para agregar 100% dos dados? [S/n]: ");
        String resp = scanner.nextLine().trim();
        boolean ativo = resp.isEmpty() || resp.equalsIgnoreCase("s") || resp.equalsIgnoreCase("sim") || resp.equalsIgnoreCase("y");
        logInfo("Condicional de ajuste de limites 100%: " + (ativo ? "ATIVO" : "DESATIVADO (modo estrito)"));
        return ativo;
    }

    private static void rodarIntegracaoClientesPagamentos(Scanner scanner, Path csvPath) throws Exception {
        Path absoluto = csvPath.toAbsolutePath().normalize();
        logInfo("Verificando arquivo CSV para IntegrarDadosReaisClientesPagamentos: " + absoluto);
        if (!Files.exists(absoluto)) {
            logErro("Arquivo CSV não encontrado: " + absoluto);
            return;
        }
        boolean ajustarLimites = perguntarAjusteCondicionalLimites(scanner);
        long tamanhoBytes = Files.size(absoluto);
        long linhas;
        try (var stream = Files.lines(absoluto, StandardCharsets.UTF_8)) {
            linhas = stream.count();
        }
        exibirBancoAtivo();
        logInfo(String.format("Arquivo localizado (%d bytes, %d linhas).", tamanhoBytes, linhas));

        IntegrarDadosReaisClientesPagamentos script = new IntegrarDadosReaisClientesPagamentos();
        IntegrarDadosReaisClientesPagamentos.DiagnosticoCsv diag = script.analisarCsvSemGravar(absoluto, ajustarLimites);
        System.out.println(CIANO + "\n" + diag.formatar() + RESET);

        long inicio = System.currentTimeMillis();
        IntegrarDadosReaisClientesPagamentos.ResumoInjecao resumo = script.executar(absoluto, false, ajustarLimites);
        long duracaoMs = System.currentTimeMillis() - inicio;

        logInfo("IntegrarDadosReaisClientesPagamentos finalizado em " + duracaoMs + " ms.");
        System.out.println(VERDE + "\n" + resumo.formatar() + RESET);
    }

    private static void rodarAnaliseCsvDryRun(Scanner scanner) throws Exception {
        System.out.print("Informe o caminho do arquivo CSV (Enter para padrão OneDrive/Documentos/testesDadosReais18M--1.csv): ");
        String caminho = scanner.nextLine().trim().replace("\"", "");
        Path csvPath = caminho.isEmpty()
                ? Paths.get(System.getProperty("user.home"), "OneDrive", "Documentos", "testesDadosReais18M--1.csv")
                : Paths.get(caminho);

        Path absoluto = csvPath.toAbsolutePath().normalize();
        logInfo("Executando diagnóstico dry-run (sem alterar o banco) em: " + absoluto);
        if (!Files.exists(absoluto)) {
            logErro("Arquivo CSV não encontrado: " + absoluto);
            return;
        }
        boolean ajustarLimites = perguntarAjusteCondicionalLimites(scanner);
        long tamanhoBytes = Files.size(absoluto);
        long linhas;
        try (var stream = Files.lines(absoluto, StandardCharsets.UTF_8)) {
            linhas = stream.count();
        }
        exibirBancoAtivo();
        logInfo(String.format("Arquivo localizado (%d bytes, %d linhas).", tamanhoBytes, linhas));

        IntegrarDadosReaisClientesPagamentos script = new IntegrarDadosReaisClientesPagamentos();
        IntegrarDadosReaisClientesPagamentos.DiagnosticoCsv diag = script.analisarCsvSemGravar(absoluto, ajustarLimites);
        System.out.println(VERDE + "\n" + diag.formatar() + RESET);
    }

    private static void rodarImportadorCsvGenerico(Scanner scanner) throws Exception {
        TipoImportacaoCsv[] tipos = TipoImportacaoCsv.values();
        System.out.println("\n" + NEGRITO + "Tipos de importação disponíveis:" + RESET);
        for (int i = 0; i < tipos.length; i++) {
            System.out.printf("  [%d] %-20s — %s%n", i + 1, tipos[i].name(), tipos[i].getDescricaoColunas());
        }
        System.out.print(NEGRITO + "\nEscolha o tipo [1-" + tipos.length + "]: " + RESET);
        int idx;
        try {
            idx = Integer.parseInt(scanner.nextLine().trim()) - 1;
        } catch (NumberFormatException e) {
            logErro("Número inválido informado para tipo de importação.");
            return;
        }
        if (idx < 0 || idx >= tipos.length) {
            logErro("Opção fora do intervalo: " + (idx + 1));
            return;
        }

        System.out.print("Informe o caminho do arquivo CSV: ");
        Path csvPath = Paths.get(scanner.nextLine().trim().replace("\"", "")).toAbsolutePath().normalize();
        logInfo("Verificando arquivo CSV para ImportadorCsvService (" + tipos[idx].name() + "): " + csvPath);
        if (!Files.exists(csvPath)) {
            logErro("Arquivo CSV não encontrado: " + csvPath);
            return;
        }
        if (detectarLayoutClientesPagamentos(csvPath)) {
            System.out.println(AMARELO + "⚠️  Este CSV usa o layout consolidado 'atacado;cliente;produto;...' incompatível com ImportadorCsvService." + RESET);
            System.out.print("Redirecionar automaticamente para IntegrarDadosReaisClientesPagamentos [4]? [S/n]: ");
            String resp = scanner.nextLine().trim();
            if (resp.isEmpty() || resp.equalsIgnoreCase("s") || resp.equalsIgnoreCase("sim")) {
                rodarIntegracaoClientesPagamentos(scanner, csvPath);
                return;
            }
        }
        exibirBancoAtivo();

        long tamanhoBytes = Files.size(csvPath);
        long linhas;
        try (var stream = Files.lines(csvPath, StandardCharsets.UTF_8)) {
            linhas = stream.count();
        }
        logInfo(String.format("Arquivo localizado (%d bytes, %d linhas). Executando ImportadorCsvService (%s)...",
                tamanhoBytes, linhas, tipos[idx].name()));

        long inicio = System.currentTimeMillis();
        ImportadorCsvService importador = new ImportadorCsvService();
        ResultadoImportacaoCsv resultado = importador.importar(csvPath, tipos[idx]);
        long duracaoMs = System.currentTimeMillis() - inicio;

        logInfo("ImportadorCsvService finalizado em " + duracaoMs + " ms.");
        System.out.println(VERDE + "\n" + resultado.formatarResumo() + RESET);
        if (!resultado.semErros()) {
            logErro("Foram registrados " + resultado.erros().size() + " erro(s) durante a importação:");
            resultado.erros().forEach(err -> logErro("  " + err));
        }
    }
}
