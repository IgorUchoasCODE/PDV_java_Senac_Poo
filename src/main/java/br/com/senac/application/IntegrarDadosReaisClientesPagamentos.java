package br.com.senac.application;

import br.com.senac.controller.RespostaEndpoint;
import br.com.senac.controller.RotaSistema;
import br.com.senac.controller.RoteadorController;
import br.com.senac.integracao.csv.LeitorCsv;
import br.com.senac.integracao.csv.LeitorCsv.TabelaCsv;
import br.com.senac.interfaces.MoedaContabilBacen;
import br.com.senac.repository.dao.JPAUtil;
import br.com.senac.repository.modal.nota.Item;
import br.com.senac.repository.modal.nota.NotaCompra;
import br.com.senac.repository.modal.nota.NotaVenda;
import br.com.senac.repository.modal.pagamento.NotaPagamento;
import br.com.senac.repository.modal.pessoa.Pessoa;
import br.com.senac.repository.modal.produto.Produto;
import br.com.senac.service.EstoqueManage;
import br.com.senac.service.InicializadorSistemaService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityTransaction;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Year;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;

/**
 * Script dedicado para injeção do CSV real ({@code testesDadosReais18M--1.csv}) com suporte a:
 * <ul>
 *   <li><b>Entradas ({@code entrada})</b>: agrupadas por <b>Fornecedor + Data</b> em uma única {@link NotaCompra}
 *       (em Caixas de 12 cartelas), inclusive bonificações com valor zerado.</li>
 *   <li><b>Devoluções ({@code qtd &lt; 0})</b>: integradas via {@code NOTA_DEVOLUCAO_REGISTRAR} quando há venda
 *       compatível ou restauração direta no lote FIFO mais recente, evitando déficits em cascata.</li>
 *   <li><b>Perdas ({@code valor=0, lucro&lt;0, qtd&gt;0})</b>: baixa direta de estoque FIFO.</li>
 *   <li><b>Vendas de Clientes Cadastrados</b>: normalização canônica de nomes (case/espaços), agregadas por
 *       <b>Cliente + Data</b> em uma única {@link NotaVenda} a prazo ({@code CREDIARIO}) quitada FIFO por valor.</li>
 *   <li><b>Vendas do Cliente Padrão ({@code aleatório})</b>: individuais com {@link NotaPagamento} vinculado e
 *       reconciliação de centavos entre preço médio unitário e total CSV.</li>
 * </ul>
 */
public class IntegrarDadosReaisClientesPagamentos {

    private static final int DURABILIDADE_CARTELA_DIAS = 15;
    private static final BigDecimal CARTELAS_POR_CAIXA = new BigDecimal("12");
    private static final BigDecimal TOLERANCIA_QUITACAO = new BigDecimal("0.05");
    private static final String CHAVE_FORNECEDOR_AJUSTE = "__ajuste_inventario__";
    private static final String NOME_FORNECEDOR_AJUSTE = "Estoque Inicial / Ajuste Inventário";
    private static final Path CAMINHO_PADRAO_CSV = Paths.get(
            System.getProperty("user.home"), "OneDrive", "Documentos", "testesDadosReais18M--1.csv"
    );

    private enum TipoLinhaCsv {
        ENTRADA,
        DEVOLUCAO,
        PERDA,
        VENDA,
        PAGAMENTO
    }

    private record RegistroCsv(
            int linhaOriginal,
            LocalDate data,
            String modalidade,
            String chavePessoa,
            String nomeExibicaoPessoa,
            boolean clientePadrao,
            String produtoOuForma,
            BigDecimal quantidade,
            BigDecimal valorTotal,
            BigDecimal lucro,
            TipoLinhaCsv tipo
    ) {}

    private record ResultadoLeituraCsv(
            List<RegistroCsv> registros,
            int linhasCorrigidasAutomaticamente,
            int linhasIgnoradas
    ) {}

    public record DiagnosticoCsv(
            int totalLinhasValidas,
            LocalDate dataInicial,
            LocalDate dataFinal,
            int fornecedores,
            int clientesCadastrados,
            int produtos,
            int totalEntradas,
            int totalVendasClientes,
            int totalVendasPadrao,
            int totalPerdas,
            int totalDevolucoes,
            int totalPagamentos,
            int linhasCorrigidasAutomaticamente,
            int linhasIgnoradas
    ) {
        public String formatar() {
            return String.format(
                    "=== DIAGNÓSTICO PRÉVIO DO CSV (SEM GRAVAR NO BANCO) ===%n" +
                    "Período cronológico: %s até %s%n" +
                    "Linhas válidas: %d | Corrigidas automaticamente: %d | Ignoradas/zeradas: %d%n" +
                    "Fornecedores: %d | Clientes cadastrados (canônicos): %d | Produtos: %d%n" +
                    "Entradas: %d | Vendas (clientes): %d | Vendas (padrão): %d%n" +
                    "Devoluções (qtd < 0): %d | Perdas (valor=0, lucro<0): %d | Pagamentos: %d",
                    dataInicial != null ? dataInicial : "N/D",
                    dataFinal != null ? dataFinal : "N/D",
                    totalLinhasValidas, linhasCorrigidasAutomaticamente, linhasIgnoradas,
                    fornecedores, clientesCadastrados, produtos,
                    totalEntradas, totalVendasClientes, totalVendasPadrao,
                    totalDevolucoes, totalPerdas, totalPagamentos
            );
        }
    }

    public record ResumoInjecao(
            int totalLinhasProcessadas,
            int fornecedoresCadastrados,
            int clientesCadastrados,
            int produtosCadastrados,
            int notasCompraEmitidas,
            int notasVendaClientesAgrupadas,
            int notasVendaClientePadraoIndividuais,
            int devolucoesRegistradas,
            int baixasPerdaExecutadas,
            int ajustesEstoqueEmitidos,
            int pagamentosClientesQuitados,
            int notasCompraQuitadasNaFila,
            int linhasCorrigidasAutomaticamente,
            int ajustesNegativosIgnorados,
            int avisosOuFalhas,
            BigDecimal totalTaxasPagamentoDescontadas,
            BigDecimal saldoCaixaDinheiroRestante,
            BigDecimal saldoCaixaDisponivelTotal,
            BigDecimal saldoAbertoFornecedores,
            BigDecimal saldoAbertoClientes,
            List<String> detalhesAvisos
    ) {
        public ResumoInjecao(
                int totalLinhasProcessadas,
                int fornecedoresCadastrados,
                int clientesCadastrados,
                int produtosCadastrados,
                int notasCompraEmitidas,
                int notasVendaClientesAgrupadas,
                int notasVendaClientePadraoIndividuais,
                int devolucoesRegistradas,
                int baixasPerdaExecutadas,
                int ajustesEstoqueEmitidos,
                int pagamentosClientesQuitados,
                int notasCompraQuitadasNaFila,
                int linhasCorrigidasAutomaticamente,
                int ajustesNegativosIgnorados,
                int avisosOuFalhas,
                BigDecimal totalTaxasPagamentoDescontadas,
                BigDecimal saldoCaixaDinheiroRestante,
                BigDecimal saldoCaixaDisponivelTotal
        ) {
            this(totalLinhasProcessadas, fornecedoresCadastrados, clientesCadastrados, produtosCadastrados,
                    notasCompraEmitidas, notasVendaClientesAgrupadas, notasVendaClientePadraoIndividuais,
                    devolucoesRegistradas, baixasPerdaExecutadas, ajustesEstoqueEmitidos,
                    pagamentosClientesQuitados, notasCompraQuitadasNaFila,
                    linhasCorrigidasAutomaticamente, ajustesNegativosIgnorados, avisosOuFalhas,
                    totalTaxasPagamentoDescontadas, saldoCaixaDinheiroRestante, saldoCaixaDisponivelTotal,
                    BigDecimal.ZERO, BigDecimal.ZERO, List.of());
        }

        public String formatar() {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(
                    "=== RESUMO INJEÇÃO DE DADOS REAIS ===%n" +
                    "Linhas válidas processadas: %d (corrigidas auto: %d | ignoradas: %d)%n" +
                    "Fornecedores: %d | Clientes cadastrados: %d | Produtos (cartelas): %d%n" +
                    "Notas de Compra emitidas (Fornecedor+Data): %d | Ajustes inventário: %d%n" +
                    "Notas de Venda (Clientes cadastrados, Cliente+Data): %d%n" +
                    "Notas de Venda (Cliente padrão, individuais c/ pagamento): %d%n" +
                    "Devoluções registradas (qtd < 0): %d | Baixas de Perda (valor=0, lucro<0): %d%n" +
                    "Notas de Clientes quitadas (FIFO por valor): %d%n" +
                    "Taxas de pagamento descontadas (lucro < 0): R$ %s%n" +
                    "Notas de Compra quitadas na fila: %d | Saldo caixa dinheiro: R$ %s | Saldo fluxo total: R$ %s%n" +
                    "Saldo em aberto Fornecedores: R$ %s | Saldo em aberto Clientes: R$ %s%n" +
                    "Avisos/Falhas pontuais: %d",
                    totalLinhasProcessadas, linhasCorrigidasAutomaticamente, ajustesNegativosIgnorados,
                    fornecedoresCadastrados, clientesCadastrados, produtosCadastrados,
                    notasCompraEmitidas, ajustesEstoqueEmitidos, notasVendaClientesAgrupadas, notasVendaClientePadraoIndividuais,
                    devolucoesRegistradas, baixasPerdaExecutadas, pagamentosClientesQuitados,
                    MoedaContabilBacen.arredondarMoeda(totalTaxasPagamentoDescontadas),
                    notasCompraQuitadasNaFila,
                    MoedaContabilBacen.arredondarMoeda(saldoCaixaDinheiroRestante),
                    MoedaContabilBacen.arredondarMoeda(saldoCaixaDisponivelTotal),
                    MoedaContabilBacen.arredondarMoeda(saldoAbertoFornecedores),
                    MoedaContabilBacen.arredondarMoeda(saldoAbertoClientes),
                    avisosOuFalhas
            ));
            if (detalhesAvisos != null && !detalhesAvisos.isEmpty()) {
                sb.append(String.format("%n--- Amostra de avisos/falhas (%d) ---", detalhesAvisos.size()));
                int limite = Math.min(20, detalhesAvisos.size());
                for (int i = 0; i < limite; i++) {
                    sb.append(String.format("%n  * %s", detalhesAvisos.get(i)));
                }
            }
            return sb.toString();
        }
    }

    private static final class ContadoresInjecao {
        int notasCompraEmitidas;
        int notasVendaClientes;
        int notasVendaPadrao;
        int devolucoesRegistradas;
        int baixasPerda;
        int ajustesEstoqueEmitidos;
        int pagamentosClientesQuitados;
        int notasCompraQuitadas;
        int avisos;
        BigDecimal saldoCaixaDinheiro = BigDecimal.ZERO;
        BigDecimal saldoCaixaDisponivel = BigDecimal.ZERO;
        BigDecimal totalTaxasPagamento = BigDecimal.ZERO;
        final List<String> detalhesAvisos = new ArrayList<>();

        void registrarAviso(LocalDate data, String operacao, String mensagem) {
            avisos++;
            String linha = String.format("[%s | %s] %s", data != null ? data : "SEM_DATA", operacao, mensagem);
            if (detalhesAvisos.size() < 200) {
                detalhesAvisos.add(linha);
            }
            if (avisos <= 25) {
                System.err.println("  [AVISO] " + linha);
            }
        }
    }

    private final EstoqueManage estoqueManage = new EstoqueManage();

    public static void main(String[] args) throws Exception {
        Path csvPath = args != null && args.length > 0
                ? Paths.get(args[0])
                : CAMINHO_PADRAO_CSV;
        boolean resetarBanco = args == null || args.length < 2 || Boolean.parseBoolean(args[1]);
        boolean ajustarLimites = args == null || args.length < 3 || Boolean.parseBoolean(args[2]);

        IntegrarDadosReaisClientesPagamentos script = new IntegrarDadosReaisClientesPagamentos();
        ResumoInjecao resumo = script.executar(csvPath, resetarBanco, ajustarLimites);
        System.out.println("\n" + resumo.formatar());
    }

    /**
     * Lê e valida o arquivo CSV cronologicamente em modo 100% read-only (sem abrir conexão com banco).
     */
    public DiagnosticoCsv analisarCsvSemGravar(Path csvPath) throws IOException {
        return analisarCsvSemGravar(csvPath, false);
    }

    public DiagnosticoCsv analisarCsvSemGravar(Path csvPath, boolean ajustarLimitesAgregacao) throws IOException {
        if (csvPath == null || !Files.exists(csvPath)) {
            throw new IllegalArgumentException("Arquivo CSV não encontrado: " + csvPath);
        }
        ResultadoLeituraCsv leitura = lerEOrdenarRegistros(csvPath, ajustarLimitesAgregacao);
        List<RegistroCsv> registros = leitura.registros();

        LocalDate dataIni = registros.isEmpty() ? null : registros.get(0).data();
        LocalDate dataFim = registros.isEmpty() ? null : registros.get(registros.size() - 1).data();
        Set<String> fornecedores = new LinkedHashSet<>();
        Set<String> clientes = new LinkedHashSet<>();
        Set<String> produtos = new LinkedHashSet<>();

        int entradas = 0, vendasCli = 0, vendasPad = 0, perdas = 0, devolucoes = 0, pagamentos = 0;
        for (RegistroCsv r : registros) {
            switch (r.tipo()) {
                case ENTRADA -> {
                    entradas++;
                    fornecedores.add(r.chavePessoa());
                    produtos.add(r.produtoOuForma());
                }
                case VENDA -> {
                    produtos.add(r.produtoOuForma());
                    if (r.clientePadrao()) {
                        vendasPad++;
                    } else {
                        vendasCli++;
                        clientes.add(r.chavePessoa());
                    }
                }
                case PERDA -> {
                    perdas++;
                    produtos.add(r.produtoOuForma());
                    if (!r.clientePadrao()) clientes.add(r.chavePessoa());
                }
                case DEVOLUCAO -> {
                    devolucoes++;
                    produtos.add(r.produtoOuForma());
                    if (!r.clientePadrao()) clientes.add(r.chavePessoa());
                }
                case PAGAMENTO -> {
                    pagamentos++;
                    if (!r.clientePadrao()) clientes.add(r.chavePessoa());
                }
            }
        }
        return new DiagnosticoCsv(
                registros.size(), dataIni, dataFim,
                fornecedores.size(), clientes.size(), produtos.size(),
                entradas, vendasCli, vendasPad, perdas, devolucoes, pagamentos,
                leitura.linhasCorrigidasAutomaticamente(), leitura.linhasIgnoradas()
        );
    }

    public ResumoInjecao executar(Path csvPath, boolean resetarBancoAntes) throws IOException {
        return executar(csvPath, resetarBancoAntes, true);
    }

    public ResumoInjecao executar(Path csvPath, boolean resetarBancoAntes, boolean ajustarLimitesAgregacao) throws IOException {
        if (csvPath == null || !Files.exists(csvPath)) {
            throw new IllegalArgumentException("Arquivo CSV não encontrado: " + csvPath);
        }

        InicializadorSistemaService inicializador = new InicializadorSistemaService();
        if (resetarBancoAntes) {
            System.out.println("[1/5] Resetando banco para dados fundamentais...");
            inicializador.resetarBancoParaDadosFundamentais(InicializadorSistemaService.TOKEN_CONFIRMACAO_RESET);
        } else {
            System.out.println("[1/5] Inicializando dados fundamentais...");
            inicializador.executarScriptInicializacao();
        }

        System.out.println("[2/5] Lendo e ordenando cronologicamente: " + csvPath
                + (ajustarLimitesAgregacao ? " [Modo Condicional: Ajuste de Limites 100% ATIVO]" : " [Modo Estrito]"));
        ResultadoLeituraCsv leitura = lerEOrdenarRegistros(csvPath, ajustarLimitesAgregacao);
        List<RegistroCsv> registros = leitura.registros();

        RoteadorController roteador = new RoteadorController();
        RespostaEndpoint<Object> respPadrao = roteador.executarEndpoint(RotaSistema.PESSOA_CLIENTE_PADRAO_OBTER, Map.of());
        Pessoa clientePadrao = respPadrao.dados() instanceof Pessoa p ? p : null;

        System.out.println("[3/5] Cadastrando fornecedores, clientes (canônicos) e produtos (15 dias durabilidade)...");
        Map<String, Pessoa> fornecedoresPorChave = cadastrarPessoas(roteador, registros, true, ajustarLimitesAgregacao);
        Map<String, Pessoa> clientesPorChave = cadastrarPessoas(roteador, registros, false, ajustarLimitesAgregacao);
        Map<String, Produto> cartelasPorNome = new LinkedHashMap<>();
        Map<String, Produto> caixasPorNomeCartela = new LinkedHashMap<>();
        cadastrarProdutosCartelaECaixa(roteador, registros, cartelasPorNome, caixasPorNomeCartela);

        System.out.println("[4/5] Processando " + registros.size() + " registros via RoteadorController...");
        Queue<NotaCompra> filaComprasEmAberto = new ArrayDeque<>();
        Map<String, Queue<NotaVenda>> filaVendasPorCliente = new LinkedHashMap<>();
        Map<String, BigDecimal> creditoPagamentoPorCliente = new LinkedHashMap<>();
        Map<Long, Deque<NotaVenda>> ultimasVendasPorProduto = new LinkedHashMap<>();
        Map<Long, BigDecimal> ultimoCustoCartelaConhecido = new LinkedHashMap<>();
        ContadoresInjecao ctx = new ContadoresInjecao();

        Map<LocalDate, List<RegistroCsv>> porData = new LinkedHashMap<>();
        for (RegistroCsv r : registros) {
            porData.computeIfAbsent(r.data(), k -> new ArrayList<>()).add(r);
        }

        int mesAnteriorLog = -1;
        int anoAnteriorLog = -1;
        for (Map.Entry<LocalDate, List<RegistroCsv>> diaEntry : porData.entrySet()) {
            LocalDate dt = diaEntry.getKey();
            if (dt.getMonthValue() != mesAnteriorLog || dt.getYear() != anoAnteriorLog) {
                anoAnteriorLog = dt.getYear();
                mesAnteriorLog = dt.getMonthValue();
                System.out.printf("  -> Processando período %04d-%02d...%n", anoAnteriorLog, mesAnteriorLog);
            }
            processarMovimentosDoDia(
                    roteador, dt, diaEntry.getValue(), clientePadrao,
                    fornecedoresPorChave, clientesPorChave, cartelasPorNome, caixasPorNomeCartela,
                    filaComprasEmAberto, filaVendasPorCliente, creditoPagamentoPorCliente,
                    ultimasVendasPorProduto, ultimoCustoCartelaConhecido, ctx, ajustarLimitesAgregacao
            );
        }

        BigDecimal saldoAbertoFornecedores = BigDecimal.ZERO;
        for (NotaCompra nc : filaComprasEmAberto) {
            if (nc.getValorTotal() != null) {
                saldoAbertoFornecedores = saldoAbertoFornecedores.add(nc.getValorTotal());
            }
        }
        BigDecimal saldoAbertoClientes = BigDecimal.ZERO;
        for (Map.Entry<String, Queue<NotaVenda>> e : filaVendasPorCliente.entrySet()) {
            BigDecimal somaNotas = BigDecimal.ZERO;
            for (NotaVenda nv : e.getValue()) {
                if (nv.getValorTotal() != null) {
                    somaNotas = somaNotas.add(nv.getValorTotal());
                }
            }
            BigDecimal credito = creditoPagamentoPorCliente.getOrDefault(e.getKey(), BigDecimal.ZERO);
            saldoAbertoClientes = saldoAbertoClientes.add(somaNotas.subtract(credito).max(BigDecimal.ZERO));
        }

        System.out.println("[5/5] Injeção concluída.");
        return new ResumoInjecao(
                registros.size(),
                fornecedoresPorChave.size(),
                clientesPorChave.size(),
                cartelasPorNome.size(),
                ctx.notasCompraEmitidas,
                ctx.notasVendaClientes,
                ctx.notasVendaPadrao,
                ctx.devolucoesRegistradas,
                ctx.baixasPerda,
                ctx.ajustesEstoqueEmitidos,
                ctx.pagamentosClientesQuitados,
                ctx.notasCompraQuitadas,
                leitura.linhasCorrigidasAutomaticamente(),
                leitura.linhasIgnoradas(),
                ctx.avisos,
                ctx.totalTaxasPagamento,
                ctx.saldoCaixaDinheiro,
                ctx.saldoCaixaDisponivel,
                saldoAbertoFornecedores,
                saldoAbertoClientes,
                Collections.unmodifiableList(ctx.detalhesAvisos)
        );
    }

    private void processarMovimentosDoDia(
            RoteadorController roteador,
            LocalDate dataDia,
            List<RegistroCsv> doDia,
            Pessoa clientePadrao,
            Map<String, Pessoa> fornecedoresPorChave,
            Map<String, Pessoa> clientesPorChave,
            Map<String, Produto> cartelasPorNome,
            Map<String, Produto> caixasPorNomeCartela,
            Queue<NotaCompra> filaComprasEmAberto,
            Map<String, Queue<NotaVenda>> filaVendasPorCliente,
            Map<String, BigDecimal> creditoPagamentoPorCliente,
            Map<Long, Deque<NotaVenda>> ultimasVendasPorProduto,
            Map<Long, BigDecimal> ultimoCustoCartelaConhecido,
            ContadoresInjecao ctx,
            boolean ajustarLimitesAgregacao
    ) {
        Map<String, List<RegistroCsv>> entradasPorFornecedor = new LinkedHashMap<>();
        Map<String, List<RegistroCsv>> vendasPorClienteCadastrado = new LinkedHashMap<>();
        List<RegistroCsv> vendasClientePadrao = new ArrayList<>();
        List<RegistroCsv> devolucoesDoDia = new ArrayList<>();
        List<RegistroCsv> perdasDoDia = new ArrayList<>();
        Queue<RegistroCsv> pagamentosClientePadrao = new ArrayDeque<>();
        List<RegistroCsv> pagamentosClientesCadastrados = new ArrayList<>();

        for (RegistroCsv reg : doDia) {
            switch (reg.tipo()) {
                case ENTRADA -> entradasPorFornecedor
                        .computeIfAbsent(reg.chavePessoa(), k -> new ArrayList<>())
                        .add(reg);
                case DEVOLUCAO -> devolucoesDoDia.add(reg);
                case PERDA -> perdasDoDia.add(reg);
                case VENDA -> {
                    if (reg.clientePadrao()) {
                        vendasClientePadrao.add(reg);
                    } else {
                        vendasPorClienteCadastrado
                                .computeIfAbsent(reg.chavePessoa(), k -> new ArrayList<>())
                                .add(reg);
                    }
                }
                case PAGAMENTO -> {
                    if (reg.clientePadrao()) {
                        pagamentosClientePadrao.add(reg);
                    } else {
                        pagamentosClientesCadastrados.add(reg);
                    }
                }
            }
        }

        // 4a. Entradas: mesmo fornecedor + mesma data = mesma NotaCompra
        for (Map.Entry<String, List<RegistroCsv>> entForn : entradasPorFornecedor.entrySet()) {
            Pessoa fornecedor = fornecedoresPorChave.get(entForn.getKey());
            NotaCompra nc = emitirNotaCompraAgrupada(
                    roteador, fornecedor, dataDia, entForn.getValue(),
                    caixasPorNomeCartela, cartelasPorNome, ultimoCustoCartelaConhecido, ctx
            );
            if (nc != null) {
                ctx.notasCompraEmitidas++;
                filaComprasEmAberto.offer(nc);
            }
        }

        // 4a-bis. Devoluções (qtd < 0): executadas antes de novas vendas/perdas para restituir saldo FIFO
        for (RegistroCsv dev : devolucoesDoDia) {
            Produto cartela = cartelasPorNome.get(dev.produtoOuForma());
            Produto caixa = caixasPorNomeCartela.get(dev.produtoOuForma());
            if (cartela == null) {
                ctx.registrarAviso(dataDia, "DEVOLUCAO", "Produto não encontrado: " + dev.produtoOuForma());
                continue;
            }
            if (registrarDevolucaoOuRestaurarEstoque(roteador, cartela, caixa, dev, ultimasVendasPorProduto, ctx)) {
                ctx.devolucoesRegistradas++;
            } else {
                ctx.registrarAviso(dataDia, "DEVOLUCAO", "Não foi possível restaurar devolução de " + dev.produtoOuForma() + " (qtd=" + dev.quantidade() + ")");
            }
        }

        // 4a-ter. Perdas (valor=0, lucro<0, qtd>0): baixa direta de estoque FIFO
        for (RegistroCsv perda : perdasDoDia) {
            Produto cartela = cartelasPorNome.get(perda.produtoOuForma());
            Produto caixa = caixasPorNomeCartela.get(perda.produtoOuForma());
            if (cartela == null || caixa == null) {
                ctx.registrarAviso(dataDia, "PERDA", "Produto não encontrado: " + perda.produtoOuForma());
                continue;
            }
            garantirSaldoCartelasDesmembrandoCaixas(
                    roteador, cartela, caixa, perda.quantidade(), dataDia,
                    fornecedoresPorChave, ultimoCustoCartelaConhecido, ctx
            );
            if (baixarPerdaProduto(roteador, cartela, perda.quantidade(), dataDia, ctx)) {
                ctx.baixasPerda++;
            } else {
                ctx.registrarAviso(dataDia, "PERDA", "Saldo insuficiente para baixa de perda de " + perda.produtoOuForma() + " (qtd=" + perda.quantidade() + ")");
            }
        }

        // 4b. Vendas para Clientes Cadastrados: mesmo cliente + mesma data = mesma NotaVenda (CREDIARIO a prazo)
        for (Map.Entry<String, List<RegistroCsv>> entCli : vendasPorClienteCadastrado.entrySet()) {
            Pessoa cliente = clientesPorChave.get(entCli.getKey());
            NotaVenda nv = emitirNotaVendaClienteAgrupada(
                    roteador, cliente, dataDia, entCli.getValue(),
                    cartelasPorNome, caixasPorNomeCartela,
                    fornecedoresPorChave, ultimoCustoCartelaConhecido, ctx, ajustarLimitesAgregacao
            );
            if (nv != null) {
                ctx.notasVendaClientes++;
                registrarVendaNoHistoricoProduto(nv, entCli.getValue(), cartelasPorNome, ultimasVendasPorProduto);
                filaVendasPorCliente
                        .computeIfAbsent(entCli.getKey(), k -> new ArrayDeque<>())
                        .offer(nv);
                quitarFilaClienteComCredito(
                        roteador, entCli.getKey(), filaVendasPorCliente,
                        creditoPagamentoPorCliente, dataDia.atTime(17, 0), ctx
                );
            }
        }

        // 4c. Vendas para Cliente Padrão ("aleatório"): cada ocorrência = nova NotaVenda + pagamento vinculado
        for (RegistroCsv vendaPadrao : vendasClientePadrao) {
            RegistroCsv pagVinculado = retirarPagamentoCompativel(pagamentosClientePadrao, vendaPadrao.valorTotal());
            String codigoForma = pagVinculado != null
                    ? mapearCodigoFormaPagamento(pagVinculado.produtoOuForma())
                    : "DINHEIRO";
            BigDecimal taxaDesconto = extrairTaxaDesconto(pagVinculado);
            ctx.totalTaxasPagamento = ctx.totalTaxasPagamento.add(taxaDesconto);

            NotaVenda nv = emitirNotaVendaIndividualPadrao(
                    roteador, clientePadrao, dataDia, vendaPadrao, codigoForma,
                    cartelasPorNome, caixasPorNomeCartela,
                    fornecedoresPorChave, ultimoCustoCartelaConhecido, ctx, ajustarLimitesAgregacao
            );
            if (nv != null) {
                ctx.notasVendaPadrao++;
                registrarVendaNoHistoricoProduto(nv, List.of(vendaPadrao), cartelasPorNome, ultimasVendasPorProduto);
                BigDecimal bruto = nv.getValorTotal() != null ? nv.getValorTotal() : vendaPadrao.valorTotal();
                BigDecimal liquido = bruto.subtract(taxaDesconto).max(BigDecimal.ZERO);
                ctx.saldoCaixaDisponivel = ctx.saldoCaixaDisponivel.add(liquido);
                if ("DINHEIRO".equals(codigoForma)) {
                    ctx.saldoCaixaDinheiro = ctx.saldoCaixaDinheiro.add(liquido);
                }
            }
        }

        // Pagamentos excedentes do cliente padrão também entram no fluxo de caixa disponível
        while (!pagamentosClientePadrao.isEmpty()) {
            RegistroCsv pagRest = pagamentosClientePadrao.poll();
            BigDecimal taxa = extrairTaxaDesconto(pagRest);
            ctx.totalTaxasPagamento = ctx.totalTaxasPagamento.add(taxa);
            BigDecimal liquido = pagRest.valorTotal().subtract(taxa).max(BigDecimal.ZERO);
            ctx.saldoCaixaDisponivel = ctx.saldoCaixaDisponivel.add(liquido);
            if ("DINHEIRO".equals(mapearCodigoFormaPagamento(pagRest.produtoOuForma()))) {
                ctx.saldoCaixaDinheiro = ctx.saldoCaixaDinheiro.add(liquido);
            }
        }

        // 4d. Pagamentos de Clientes Cadastrados: quita notas em aberto do cliente (FIFO por valor acumulado)
        for (RegistroCsv pagCli : pagamentosClientesCadastrados) {
            BigDecimal taxaDesconto = extrairTaxaDesconto(pagCli);
            ctx.totalTaxasPagamento = ctx.totalTaxasPagamento.add(taxaDesconto);

            creditoPagamentoPorCliente.merge(pagCli.chavePessoa(), pagCli.valorTotal(), BigDecimal::add);
            quitarFilaClienteComCredito(
                    roteador, pagCli.chavePessoa(), filaVendasPorCliente,
                    creditoPagamentoPorCliente, dataDia.atTime(17, 0), ctx
            );

            BigDecimal liquido = pagCli.valorTotal().subtract(taxaDesconto).max(BigDecimal.ZERO);
            ctx.saldoCaixaDisponivel = ctx.saldoCaixaDisponivel.add(liquido);
            if ("DINHEIRO".equals(mapearCodigoFormaPagamento(pagCli.produtoOuForma()))) {
                ctx.saldoCaixaDinheiro = ctx.saldoCaixaDinheiro.add(liquido);
            }
        }

        // 4e. Quitação FIFO de Notas de Compra com saldo líquido disponível acumulado
        while (!filaComprasEmAberto.isEmpty()) {
            NotaCompra proxima = filaComprasEmAberto.peek();
            BigDecimal valorNota = proxima.getValorTotal() != null ? proxima.getValorTotal() : BigDecimal.ZERO;
            if (ctx.saldoCaixaDisponivel.compareTo(valorNota) < 0) {
                break;
            }
            filaComprasEmAberto.poll();
            if (valorNota.compareTo(BigDecimal.ZERO) == 0
                    || quitarPagamentosDaNota(roteador, proxima.getPagamentos(), dataDia.atTime(18, 0), ctx)) {
                ctx.saldoCaixaDisponivel = ctx.saldoCaixaDisponivel.subtract(valorNota);
                ctx.notasCompraQuitadas++;
            }
        }
    }

    private void quitarFilaClienteComCredito(
            RoteadorController roteador,
            String chaveCliente,
            Map<String, Queue<NotaVenda>> filaVendasPorCliente,
            Map<String, BigDecimal> creditoPagamentoPorCliente,
            LocalDateTime dataQuitacao,
            ContadoresInjecao ctx
    ) {
        Queue<NotaVenda> filaCli = filaVendasPorCliente.get(chaveCliente);
        if (filaCli == null || filaCli.isEmpty()) {
            return;
        }
        BigDecimal credito = creditoPagamentoPorCliente.getOrDefault(chaveCliente, BigDecimal.ZERO);
        while (!filaCli.isEmpty()) {
            NotaVenda pendente = filaCli.peek();
            BigDecimal valorNota = pendente.getValorTotal() != null ? pendente.getValorTotal() : BigDecimal.ZERO;
            if (credito.add(TOLERANCIA_QUITACAO).compareTo(valorNota) < 0) {
                break;
            }
            filaCli.poll();
            if (quitarPagamentosDaNota(roteador, pendente.getPagamentos(), dataQuitacao, ctx)) {
                ctx.pagamentosClientesQuitados++;
                credito = credito.subtract(valorNota).max(BigDecimal.ZERO);
            } else {
                break;
            }
        }
        creditoPagamentoPorCliente.put(chaveCliente, credito);
    }

    private ResultadoLeituraCsv lerEOrdenarRegistros(Path csvPath, boolean ajustarLimitesAgregacao) throws IOException {
        LeitorCsv leitor = new LeitorCsv();
        TabelaCsv tabela = leitor.lerArquivo(csvPath, ';');
        List<Map<String, String>> linhas = tabela.linhas();
        if (linhas.isEmpty()) {
            return new ResultadoLeituraCsv(Collections.emptyList(), 0, 0);
        }

        // O CSV está em ordem decrescente (mais recente no topo, 1/1/2025 no final).
        int anoAtual = 2025;
        int mesAnterior = -1;
        int corrigidas = 0;
        int ignoradas = 0;

        List<RegistroCsv> destino = new ArrayList<>();
        Map<String, String> nomeExibicaoPorChave = new LinkedHashMap<>();
        Map<String, BigDecimal> ultimoPrecoUnitProduto = new LinkedHashMap<>();

        for (int idx = linhas.size() - 1; idx >= 0; idx--) {
            Map<String, String> row = linhas.get(idx);
            String colModalidade = valorColuna(row, "atacado").toLowerCase(Locale.ROOT);
            String colClienteBruto = valorColuna(row, "cliente");
            String colProduto = valorColuna(row, "produto");
            String colQtd = valorColuna(row, "quantidade");
            String colValorTotal = valorColuna(row, "valor total");
            String colLucro = valorColuna(row, "lucro");
            String colData = valorColuna(row, "data");

            if (colClienteBruto.isEmpty() || colProduto.isEmpty() || colData.isEmpty()) {
                ignoradas++;
                continue;
            }

            int[] diaMes = parsearDiaMes(colData);
            if (diaMes == null) {
                ignoradas++;
                continue;
            }
            int dia = diaMes[0];
            int mes = diaMes[1];
            if (mesAnterior >= 11 && mes <= 2) {
                anoAtual++;
            }
            mesAnterior = mes;
            LocalDate data = criarDataSegura(anoAtual, mes, dia);
            if (data == null) {
                ignoradas++;
                continue;
            }

            boolean isPadrao = ehClientePadrao(colClienteBruto);
            String chavePessoa = isPadrao ? "aleatorio" : normalizarChaveNome(colClienteBruto);
            String nomeExibicao = resolverNomeExibicaoCanonico(nomeExibicaoPorChave, chavePessoa, colClienteBruto);

            BigDecimal valorTotal = parsearNumeroBr(colValorTotal, BigDecimal.ZERO).abs();
            BigDecimal lucro = parsearNumeroBr(colLucro, BigDecimal.ZERO);

            if ("pagamento".equalsIgnoreCase(colQtd)) {
                destino.add(new RegistroCsv(
                        idx + 2, data, colModalidade, chavePessoa, nomeExibicao, isPadrao,
                        colProduto, BigDecimal.ONE, valorTotal, lucro, TipoLinhaCsv.PAGAMENTO
                ));
                continue;
            }

            BigDecimal qtd = parsearNumeroBrStrict(colQtd);
            if (qtd == null) {
                if (!"entrada".equals(colModalidade) && valorTotal.compareTo(BigDecimal.ZERO) > 0) {
                    BigDecimal precoRef = ultimoPrecoUnitProduto.getOrDefault(colProduto, new BigDecimal("18.00"));
                    if (precoRef.compareTo(BigDecimal.ZERO) <= 0) {
                        precoRef = new BigDecimal("18.00");
                    }
                    qtd = valorTotal.divide(precoRef, 0, RoundingMode.HALF_UP).max(BigDecimal.ONE);
                    corrigidas++;
                } else {
                    ignoradas++;
                    continue;
                }
            }

            if (qtd.compareTo(BigDecimal.ZERO) == 0) {
                if (ajustarLimitesAgregacao && !"entrada".equals(colModalidade) && valorTotal.compareTo(BigDecimal.ZERO) > 0) {
                    // Condicional de agregação 100%: vendas fracionadas (ex.: ovos avulsos arredondados p/ 0 na planilha) entram com 1 UN e valor real
                    qtd = BigDecimal.ONE;
                    corrigidas++;
                } else {
                    ignoradas++;
                    continue;
                }
            }

            if (qtd.compareTo(BigDecimal.ZERO) < 0) {
                if ("avulso".equals(colModalidade) || "atacado".equals(colModalidade)) {
                    destino.add(new RegistroCsv(
                            idx + 2, data, colModalidade, chavePessoa, nomeExibicao, isPadrao,
                            colProduto, qtd.abs(), valorTotal, lucro, TipoLinhaCsv.DEVOLUCAO
                    ));
                } else {
                    ignoradas++;
                }
                continue;
            }

            TipoLinhaCsv tipo;
            if ("entrada".equals(colModalidade)) {
                tipo = TipoLinhaCsv.ENTRADA;
            } else if (valorTotal.compareTo(BigDecimal.ZERO) == 0 && lucro.compareTo(BigDecimal.ZERO) < 0) {
                tipo = TipoLinhaCsv.PERDA;
            } else {
                tipo = TipoLinhaCsv.VENDA;
                if (valorTotal.compareTo(BigDecimal.ZERO) > 0) {
                    ultimoPrecoUnitProduto.put(colProduto, valorTotal.divide(qtd, 4, RoundingMode.HALF_EVEN));
                }
            }

            destino.add(new RegistroCsv(
                    idx + 2, data, colModalidade, chavePessoa, nomeExibicao, isPadrao,
                    colProduto, qtd, valorTotal, lucro, tipo
            ));
        }

        destino.sort(Comparator
                .comparing(RegistroCsv::data)
                .thenComparingInt(r -> switch (r.tipo()) {
                    case ENTRADA -> 0;
                    case DEVOLUCAO -> 1;
                    case PERDA -> 2;
                    case VENDA -> 3;
                    case PAGAMENTO -> 4;
                })
                .thenComparingInt(RegistroCsv::linhaOriginal));
        return new ResultadoLeituraCsv(destino, corrigidas, ignoradas);
    }

    private Map<String, Pessoa> cadastrarPessoas(
            RoteadorController roteador,
            List<RegistroCsv> registros,
            boolean fornecedores,
            boolean ajustarLimitesAgregacao
    ) {
        Map<String, String> nomesPorChave = new LinkedHashMap<>();
        Map<String, BigDecimal> volumeVendasPorCliente = new LinkedHashMap<>();
        for (RegistroCsv r : registros) {
            if (fornecedores && r.tipo() == TipoLinhaCsv.ENTRADA) {
                nomesPorChave.putIfAbsent(r.chavePessoa(), r.nomeExibicaoPessoa());
            } else if (!fornecedores && r.tipo() != TipoLinhaCsv.ENTRADA && !r.clientePadrao()) {
                nomesPorChave.putIfAbsent(r.chavePessoa(), r.nomeExibicaoPessoa());
                if (r.tipo() == TipoLinhaCsv.VENDA && r.valorTotal() != null) {
                    volumeVendasPorCliente.merge(r.chavePessoa(), r.valorTotal(), BigDecimal::add);
                }
            }
        }

        // Idempotência: carrega pessoas já existentes no banco para evitar duplicação em execuções sem reset
        Map<String, Pessoa> existentes = new LinkedHashMap<>();
        RespostaEndpoint<Object> respExist = roteador.executarEndpoint(
                fornecedores ? RotaSistema.PESSOA_LISTAR_FORNECEDORES : RotaSistema.PESSOA_LISTAR_CLIENTES,
                Map.of()
        );
        if (respExist.sucesso() && respExist.dados() instanceof List<?> lista) {
            for (Object obj : lista) {
                if (obj instanceof Pessoa p && p.getNome() != null) {
                    existentes.putIfAbsent(normalizarChaveNome(p.getNome()), p);
                }
            }
        }

        String papel = fornecedores ? "FORNECEDOR" : "CLIENTE";
        Map<String, Pessoa> mapa = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : nomesPorChave.entrySet()) {
            BigDecimal limiteDesejado = new BigDecimal("100000.00");
            if (!fornecedores && ajustarLimitesAgregacao) {
                BigDecimal vol = volumeVendasPorCliente.getOrDefault(entry.getKey(), BigDecimal.ZERO);
                limiteDesejado = vol.multiply(new BigDecimal("1.50")).setScale(2, RoundingMode.CEILING).max(limiteDesejado);
            }

            Pessoa jaExiste = existentes.get(entry.getKey());
            if (jaExiste != null) {
                if (!fornecedores && (jaExiste.getLimite() == null || jaExiste.getLimite().compareTo(limiteDesejado) < 0)) {
                    roteador.executarEndpoint(
                            RotaSistema.PESSOA_CLIENTE_ATUALIZAR_LIMITE,
                            Map.of("idPessoa", jaExiste.getId(), "novoLimite", limiteDesejado.toPlainString())
                    );
                }
                mapa.put(entry.getKey(), jaExiste);
                continue;
            }
            Map<String, Object> paramsCad = new LinkedHashMap<>();
            paramsCad.put("nome", entry.getValue());
            paramsCad.put("papel", papel);
            if (!fornecedores) {
                paramsCad.put("limite", limiteDesejado.toPlainString());
            }
            RespostaEndpoint<Object> resp = roteador.executarEndpoint(
                    RotaSistema.PESSOA_SIMPLES_CADASTRAR,
                    paramsCad
            );
            if (resp.sucesso() && resp.dados() instanceof Pessoa p) {
                mapa.put(entry.getKey(), p);
                if (!fornecedores) {
                    roteador.executarEndpoint(
                            RotaSistema.PESSOA_CLIENTE_ATUALIZAR_LIMITE,
                            Map.of("idPessoa", p.getId(), "novoLimite", limiteDesejado.toPlainString())
                    );
                }
            } else {
                System.err.printf("  [AVISO Cadastro %s] %s: %s%n", papel, entry.getValue(), resp.mensagem());
            }
        }
        return mapa;
    }

    private void cadastrarProdutosCartelaECaixa(
            RoteadorController roteador,
            List<RegistroCsv> registros,
            Map<String, Produto> cartelasPorNome,
            Map<String, Produto> caixasPorNomeCartela
    ) {
        Set<String> produtos = new LinkedHashSet<>();
        for (RegistroCsv r : registros) {
            if (r.tipo() != TipoLinhaCsv.PAGAMENTO) {
                produtos.add(r.produtoOuForma());
            }
        }

        // Idempotência: reutiliza produtos já cadastrados por (nome + unidade) antes de tentar cadastrar
        Map<String, Produto> existentesPorChave = new LinkedHashMap<>();
        RespostaEndpoint<Object> respList = roteador.executarEndpoint(RotaSistema.PRODUTO_CATALOGO_LISTAR, Map.of());
        if (respList.sucesso() && respList.dados() instanceof List<?> lista) {
            for (Object obj : lista) {
                if (obj instanceof Produto p && p.getNome() != null) {
                    String sigla = p.getUm() != null && p.getUm().getSigla() != null
                            ? p.getUm().getSigla().trim().toUpperCase(Locale.ROOT)
                            : "UN";
                    existentesPorChave.putIfAbsent(normalizarChaveNome(p.getNome()) + "|" + sigla, p);
                }
            }
        }

        for (String nomeCartela : produtos) {
            Produto cartela = existentesPorChave.get(normalizarChaveNome(nomeCartela) + "|UN");
            if (cartela == null) {
                RespostaEndpoint<Object> respCartela = roteador.executarEndpoint(
                        RotaSistema.PRODUTO_FISICO_CADASTRAR,
                        Map.of(
                                "nome", nomeCartela,
                                "descricao", "Cartela de ovos (" + nomeCartela + ") - durabilidade 15 dias",
                                "precoVenda", "18.00",
                                "siglaUm", "UN",
                                "durabilidadeDias", DURABILIDADE_CARTELA_DIAS
                        )
                );
                if (respCartela.sucesso() && respCartela.dados() instanceof Produto p) {
                    cartela = p;
                } else {
                    System.err.printf("  [AVISO Cadastro Produto UN] %s: %s%n", nomeCartela, respCartela.mensagem());
                }
            }

            if (cartela != null) {
                cartelasPorNome.put(nomeCartela, cartela);
                String nomeCaixa = "CAIXA " + nomeCartela;
                Produto caixa = existentesPorChave.get(normalizarChaveNome(nomeCaixa) + "|CX");
                if (caixa == null) {
                    RespostaEndpoint<Object> respCaixa = roteador.executarEndpoint(
                            RotaSistema.PRODUTO_FISICO_CADASTRAR,
                            Map.of(
                                    "nome", nomeCaixa,
                                    "descricao", "Conjunto Caixa com 12 cartelas de " + nomeCartela,
                                    "precoVenda", "200.00",
                                    "siglaUm", "CX",
                                    "durabilidadeDias", DURABILIDADE_CARTELA_DIAS
                            )
                    );
                    if (respCaixa.sucesso() && respCaixa.dados() instanceof Produto c) {
                        caixa = c;
                    } else {
                        System.err.printf("  [AVISO Cadastro Produto CX] %s: %s%n", nomeCaixa, respCaixa.mensagem());
                    }
                }
                if (caixa != null) {
                    caixasPorNomeCartela.put(nomeCartela, caixa);
                    final Long idCartela = cartela.getId();
                    boolean jaTemComponente = caixa.getItensConjunto() != null && caixa.getItensConjunto().stream()
                            .anyMatch(ic -> ic.getItem() != null && Objects.equals(ic.getItem().getId(), idCartela));
                    if (!jaTemComponente) {
                        roteador.executarEndpoint(
                                RotaSistema.PRODUTO_KIT_ADICIONAR_COMPONENTE,
                                Map.of(
                                        "idProdutoKit", caixa.getId(),
                                        "idProdutoComponente", cartela.getId(),
                                        "quantidade", "12.000000"
                                )
                        );
                    }
                }
            }
        }
    }

    private NotaCompra emitirNotaCompraAgrupada(
            RoteadorController roteador,
            Pessoa fornecedor,
            LocalDate dataEntrada,
            List<RegistroCsv> entradas,
            Map<String, Produto> caixasPorNomeCartela,
            Map<String, Produto> cartelasPorNome,
            Map<Long, BigDecimal> ultimoCustoCartelaConhecido,
            ContadoresInjecao ctx
    ) {
        if (fornecedor == null || entradas.isEmpty()) {
            ctx.registrarAviso(dataEntrada, "NOTA_COMPRA", "Fornecedor nulo ou lista de entradas vazia.");
            return null;
        }
        List<Map<String, Object>> itens = montarItensNotaCompra(
                entradas, caixasPorNomeCartela, cartelasPorNome, ultimoCustoCartelaConhecido, dataEntrada, false
        );
        if (itens.isEmpty()) {
            ctx.registrarAviso(dataEntrada, "NOTA_COMPRA", "Nenhum item válido montado para " + fornecedor.getNome());
            return null;
        }

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("idFornecedor", fornecedor.getId());
        params.put("descricao", "Entrada agrupada - " + fornecedor.getNome() + " em " + dataEntrada);
        params.put("itens", itens);
        params.put("dataGerada", dataEntrada.atTime(8, 0));

        RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.NOTA_COMPRA_EMITIR, params);
        if (resp.sucesso() && resp.dados() instanceof NotaCompra nc) {
            return nc;
        }

        // Fallback caso alguma bonificação com custo 0 seja rejeitada pelo validador: usa valor simbólico 0.01
        List<Map<String, Object>> itensSimbolicos = montarItensNotaCompra(
                entradas, caixasPorNomeCartela, cartelasPorNome, ultimoCustoCartelaConhecido, dataEntrada, true
        );
        params.put("itens", itensSimbolicos);
        RespostaEndpoint<Object> respFallback = roteador.executarEndpoint(RotaSistema.NOTA_COMPRA_EMITIR, params);
        if (respFallback.sucesso() && respFallback.dados() instanceof NotaCompra nc2) {
            return nc2;
        }
        ctx.registrarAviso(dataEntrada, "NOTA_COMPRA_EMITIR",
                fornecedor.getNome() + " -> " + respFallback.mensagem());
        return null;
    }

    private List<Map<String, Object>> montarItensNotaCompra(
            List<RegistroCsv> entradas,
            Map<String, Produto> caixasPorNomeCartela,
            Map<String, Produto> cartelasPorNome,
            Map<Long, BigDecimal> ultimoCustoCartelaConhecido,
            LocalDate dataEntrada,
            boolean usarValorSimbolicoParaBonificacao
    ) {
        List<Map<String, Object>> itens = new ArrayList<>();
        for (RegistroCsv e : entradas) {
            Produto caixa = caixasPorNomeCartela.get(e.produtoOuForma());
            Produto cartela = cartelasPorNome.get(e.produtoOuForma());
            if (caixa == null || e.quantidade().compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }
            boolean bonificacao = e.valorTotal().compareTo(BigDecimal.ZERO) <= 0;
            BigDecimal custoCartela = bonificacao
                    ? (usarValorSimbolicoParaBonificacao ? new BigDecimal("0.0100") : BigDecimal.ZERO.setScale(4, RoundingMode.HALF_EVEN))
                    : e.valorTotal().divide(e.quantidade(), 4, RoundingMode.HALF_EVEN);
            BigDecimal custoCaixa = bonificacao
                    ? (usarValorSimbolicoParaBonificacao ? new BigDecimal("0.0100") : BigDecimal.ZERO.setScale(4, RoundingMode.HALF_EVEN))
                    : custoCartela.multiply(CARTELAS_POR_CAIXA).setScale(4, RoundingMode.HALF_EVEN);

            if (!bonificacao && cartela != null) {
                ultimoCustoCartelaConhecido.put(cartela.getId(), custoCartela);
            }

            BigDecimal[] divRem = e.quantidade().divideAndRemainder(CARTELAS_POR_CAIXA);
            if (divRem[0].compareTo(BigDecimal.ZERO) > 0) {
                itens.add(criarMapaItemCompra(caixa.getId(), divRem[0], custoCaixa, dataEntrada));
            }
            if (divRem[1].compareTo(BigDecimal.ZERO) > 0 && cartela != null) {
                itens.add(criarMapaItemCompra(cartela.getId(), divRem[1], custoCartela, dataEntrada));
            }
        }
        return itens;
    }

    private NotaVenda emitirNotaVendaClienteAgrupada(
            RoteadorController roteador,
            Pessoa cliente,
            LocalDate dataDia,
            List<RegistroCsv> vendas,
            Map<String, Produto> cartelasPorNome,
            Map<String, Produto> caixasPorNomeCartela,
            Map<String, Pessoa> fornecedoresPorChave,
            Map<Long, BigDecimal> ultimoCustoCartelaConhecido,
            ContadoresInjecao ctx,
            boolean ajustarLimitesAgregacao
    ) {
        if (cliente == null || vendas.isEmpty()) {
            ctx.registrarAviso(dataDia, "VENDA_CLIENTE", "Cliente nulo ou lista de vendas vazia.");
            return null;
        }

        // Agrupa múltiplos lançamentos do mesmo produto no mesmo cliente/dia (evita colisão de preço médio)
        Map<String, BigDecimal> qtdPorProduto = new LinkedHashMap<>();
        Map<String, BigDecimal> valPorProduto = new LinkedHashMap<>();
        for (RegistroCsv v : vendas) {
            qtdPorProduto.merge(v.produtoOuForma(), v.quantidade(), BigDecimal::add);
            valPorProduto.merge(v.produtoOuForma(), v.valorTotal(), BigDecimal::add);
        }

        List<Map<String, Object>> itens = new ArrayList<>();
        BigDecimal brutoEsperado = BigDecimal.ZERO;
        BigDecimal totalCsv = BigDecimal.ZERO;

        for (Map.Entry<String, BigDecimal> entry : qtdPorProduto.entrySet()) {
            String nomeProd = entry.getKey();
            BigDecimal somaQtd = entry.getValue();
            BigDecimal somaVal = valPorProduto.getOrDefault(nomeProd, BigDecimal.ZERO);

            Produto cartela = cartelasPorNome.get(nomeProd);
            Produto caixa = caixasPorNomeCartela.get(nomeProd);
            if (cartela == null || caixa == null || somaQtd.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }

            Produto produtoVendido = cartela;
            BigDecimal qtdVendida = somaQtd;

            // Regra de negócio: se múltiplo de 12 e houver caixas fechadas em saldo, vende como CAIXA automaticamente
            if (somaQtd.compareTo(CARTELAS_POR_CAIXA) >= 0
                    && somaQtd.remainder(CARTELAS_POR_CAIXA).compareTo(BigDecimal.ZERO) == 0) {
                BigDecimal qtdCaixas = somaQtd.divide(CARTELAS_POR_CAIXA, 0, RoundingMode.UNNECESSARY);
                BigDecimal saldoCaixas = consultarSaldoProduto(caixa.getId());
                if (saldoCaixas.compareTo(qtdCaixas) >= 0) {
                    produtoVendido = caixa;
                    qtdVendida = qtdCaixas;
                }
            }

            if (produtoVendido == cartela) {
                garantirSaldoCartelasDesmembrandoCaixas(
                        roteador, cartela, caixa, somaQtd, dataDia,
                        fornecedoresPorChave, ultimoCustoCartelaConhecido, ctx
                );
            }

            BigDecimal precoUnit = somaVal.compareTo(BigDecimal.ZERO) > 0
                    ? somaVal.divide(qtdVendida, 4, RoundingMode.HALF_EVEN)
                    : (produtoVendido.getPrecoVenda() != null ? produtoVendido.getPrecoVenda() : BigDecimal.ZERO);
            atualizarPrecoSeNecessario(roteador, produtoVendido, precoUnit);

            itens.add(Map.of("idProduto", produtoVendido.getId(), "quantidade", qtdVendida.toPlainString()));
            brutoEsperado = brutoEsperado.add(MoedaContabilBacen.arredondarMoeda(precoUnit.multiply(qtdVendida)));
            totalCsv = totalCsv.add(MoedaContabilBacen.arredondarMoeda(somaVal));
        }
        if (itens.isEmpty()) {
            ctx.registrarAviso(dataDia, "VENDA_CLIENTE", "Nenhum item válido para cliente " + cliente.getNome());
            return null;
        }

        BigDecimal descontoCupom = BigDecimal.ZERO;
        if (totalCsv.compareTo(BigDecimal.ZERO) > 0 && brutoEsperado.compareTo(totalCsv) > 0) {
            descontoCupom = MoedaContabilBacen.arredondarMoeda(brutoEsperado.subtract(totalCsv));
        }
        BigDecimal valorPagamento = MoedaContabilBacen.arredondarMoeda(brutoEsperado.subtract(descontoCupom).max(BigDecimal.ZERO));

        Map<String, Object> pagAPrazo = new LinkedHashMap<>();
        pagAPrazo.put("codigoForma", "CREDIARIO");
        pagAPrazo.put("modalidade", "A_PRAZO");
        pagAPrazo.put("valor", valorPagamento.toPlainString());
        pagAPrazo.put("dataValidade", dataDia.plusDays(30));

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("idCliente", cliente.getId());
        params.put("descricao", "Venda agrupada cliente cadastrado: " + cliente.getNome() + " (" + dataDia + ")");
        params.put("itens", itens);
        params.put("pagamentos", List.of(pagAPrazo));
        if (descontoCupom.compareTo(BigDecimal.ZERO) > 0) {
            params.put("cupom", "AJUSTE_BALCAO");
            params.put("descontoCupom", descontoCupom.toPlainString());
        }
        if (ajustarLimitesAgregacao) {
            params.put("ajustarLimitesAgregacao", true);
        }
        params.put("dataGerada", dataDia.atTime(14, 0));

        RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.NOTA_VENDA_EMITIR_FIFO, params);
        if (resp.sucesso() && resp.dados() instanceof NotaVenda nv) {
            return nv;
        }
        ctx.registrarAviso(dataDia, "NOTA_VENDA_CLIENTE", cliente.getNome() + " -> " + resp.mensagem());
        return null;
    }

    private NotaVenda emitirNotaVendaIndividualPadrao(
            RoteadorController roteador,
            Pessoa clientePadrao,
            LocalDate dataDia,
            RegistroCsv venda,
            String codigoForma,
            Map<String, Produto> cartelasPorNome,
            Map<String, Produto> caixasPorNomeCartela,
            Map<String, Pessoa> fornecedoresPorChave,
            Map<Long, BigDecimal> ultimoCustoCartelaConhecido,
            ContadoresInjecao ctx,
            boolean ajustarLimitesAgregacao
    ) {
        Produto cartela = cartelasPorNome.get(venda.produtoOuForma());
        Produto caixa = caixasPorNomeCartela.get(venda.produtoOuForma());
        if (cartela == null || caixa == null) {
            ctx.registrarAviso(dataDia, "VENDA_PADRAO", "Produto não encontrado: " + venda.produtoOuForma() + " (linha " + venda.linhaOriginal() + ")");
            return null;
        }

        Produto produtoVendido = cartela;
        BigDecimal qtdVendida = venda.quantidade();

        // Regra de negócio: vendas múltiplas de 12 (atacado ou varejo) com caixa disponível são faturadas em CAIXA
        if (venda.quantidade().compareTo(CARTELAS_POR_CAIXA) >= 0
                && venda.quantidade().remainder(CARTELAS_POR_CAIXA).compareTo(BigDecimal.ZERO) == 0) {
            BigDecimal qtdCaixas = venda.quantidade().divide(CARTELAS_POR_CAIXA, 0, RoundingMode.UNNECESSARY);
            BigDecimal saldoCaixas = consultarSaldoProduto(caixa.getId());
            if (saldoCaixas.compareTo(qtdCaixas) >= 0) {
                produtoVendido = caixa;
                qtdVendida = qtdCaixas;
            }
        }

        if (produtoVendido == cartela) {
            garantirSaldoCartelasDesmembrandoCaixas(
                    roteador, cartela, caixa, venda.quantidade(), dataDia,
                    fornecedoresPorChave, ultimoCustoCartelaConhecido, ctx
            );
        }

        BigDecimal totalCsv = MoedaContabilBacen.arredondarMoeda(venda.valorTotal());
        BigDecimal precoUnit = totalCsv.compareTo(BigDecimal.ZERO) > 0
                ? totalCsv.divide(qtdVendida, 4, RoundingMode.HALF_EVEN)
                : (produtoVendido.getPrecoVenda() != null ? produtoVendido.getPrecoVenda() : BigDecimal.ZERO);
        atualizarPrecoSeNecessario(roteador, produtoVendido, precoUnit);

        BigDecimal brutoEsperado = MoedaContabilBacen.arredondarMoeda(precoUnit.multiply(qtdVendida));
        BigDecimal descontoCupom = (totalCsv.compareTo(BigDecimal.ZERO) > 0 && brutoEsperado.compareTo(totalCsv) > 0)
                ? MoedaContabilBacen.arredondarMoeda(brutoEsperado.subtract(totalCsv))
                : BigDecimal.ZERO;
        BigDecimal valorPagamento = MoedaContabilBacen.arredondarMoeda(brutoEsperado.subtract(descontoCupom).max(BigDecimal.ZERO));

        Map<String, Object> params = new LinkedHashMap<>();
        if (clientePadrao != null) {
            params.put("idCliente", clientePadrao.getId());
        }
        params.put("descricao", "Venda individual cliente padrão (" + venda.modalidade() + " - " + dataDia + ")");
        params.put("itens", List.of(Map.of("idProduto", produtoVendido.getId(), "quantidade", qtdVendida.toPlainString())));
        if (valorPagamento.compareTo(BigDecimal.ZERO) > 0) {
            params.put("pagamentos", List.of(Map.of("codigoForma", codigoForma, "valor", valorPagamento.toPlainString())));
        }
        if (descontoCupom.compareTo(BigDecimal.ZERO) > 0) {
            params.put("cupom", "AJUSTE_BALCAO");
            params.put("descontoCupom", descontoCupom.toPlainString());
        }
        if (ajustarLimitesAgregacao) {
            params.put("ajustarLimitesAgregacao", true);
        }
        params.put("dataGerada", dataDia.atTime(15, 0));

        RespostaEndpoint<Object> resp = roteador.executarEndpoint(
                clientePadrao != null ? RotaSistema.NOTA_VENDA_EMITIR_FIFO : RotaSistema.NOTA_VENDA_EMITIR_BALCAO_CLIENTE_PADRAO,
                params
        );
        if (resp.sucesso() && resp.dados() instanceof NotaVenda nv) {
            return nv;
        }
        ctx.registrarAviso(dataDia, "VENDA_PADRAO",
                String.format("linha %d (%s, qtd=%s) -> %s", venda.linhaOriginal(), venda.produtoOuForma(), qtdVendida, resp.mensagem()));
        return null;
    }

    private void registrarVendaNoHistoricoProduto(
            NotaVenda nv,
            List<RegistroCsv> origemVendas,
            Map<String, Produto> cartelasPorNome,
            Map<Long, Deque<NotaVenda>> ultimasVendasPorProduto
    ) {
        if (nv == null || nv.getId() == null) {
            return;
        }
        for (RegistroCsv r : origemVendas) {
            Produto cartela = cartelasPorNome.get(r.produtoOuForma());
            if (cartela != null && cartela.getId() != null) {
                ultimasVendasPorProduto
                        .computeIfAbsent(cartela.getId(), k -> new ArrayDeque<>())
                        .push(nv);
            }
        }
    }

    private boolean registrarDevolucaoOuRestaurarEstoque(
            RoteadorController roteador,
            Produto cartela,
            Produto caixa,
            RegistroCsv dev,
            Map<Long, Deque<NotaVenda>> ultimasVendasPorProduto,
            ContadoresInjecao ctx
    ) {
        Deque<NotaVenda> historico = ultimasVendasPorProduto.get(cartela.getId());
        if (historico != null && !historico.isEmpty()) {
            for (NotaVenda candidata : historico) {
                BigDecimal qtdItemCartela = buscarQuantidadeProdutoNaVenda(candidata.getId(), cartela.getId());
                if (qtdItemCartela.compareTo(dev.quantidade()) >= 0) {
                    Map<String, Object> params = new LinkedHashMap<>();
                    params.put("idNotaVenda", candidata.getId());
                    params.put("idProduto", cartela.getId());
                    params.put("quantidadeDevolvida", dev.quantidade().toPlainString());
                    params.put("motivo", "Devolução registrada no CSV em " + dev.data());
                    params.put("geraPerdaFornecedor", false);
                    params.put("dataGerada", dev.data().atTime(15, 30));

                    RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.NOTA_DEVOLUCAO_REGISTRAR, params);
                    if (resp.sucesso()) {
                        return true;
                    }
                    ctx.registrarAviso(dev.data(), "DEVOLUCAO_NOTA",
                            "Nota #" + candidata.getId() + " (" + cartela.getNome() + "): " + resp.mensagem());
                } else if (caixa != null
                        && dev.quantidade().compareTo(CARTELAS_POR_CAIXA) >= 0
                        && dev.quantidade().remainder(CARTELAS_POR_CAIXA).compareTo(BigDecimal.ZERO) == 0) {
                    BigDecimal qtdCaixas = dev.quantidade().divide(CARTELAS_POR_CAIXA, 0, RoundingMode.UNNECESSARY);
                    BigDecimal qtdItemCaixa = buscarQuantidadeProdutoNaVenda(candidata.getId(), caixa.getId());
                    if (qtdItemCaixa.compareTo(qtdCaixas) >= 0) {
                        Map<String, Object> params = new LinkedHashMap<>();
                        params.put("idNotaVenda", candidata.getId());
                        params.put("idProduto", caixa.getId());
                        params.put("quantidadeDevolvida", qtdCaixas.toPlainString());
                        params.put("motivo", "Devolução registrada no CSV em " + dev.data());
                        params.put("geraPerdaFornecedor", false);
                        params.put("dataGerada", dev.data().atTime(15, 30));

                        RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.NOTA_DEVOLUCAO_REGISTRAR, params);
                        if (resp.sucesso()) {
                            return true;
                        }
                    }
                }
            }
        }
        // Fallback: restaura diretamente no lote FIFO mais recente de NotaCompra (ou abre 1 caixa antes se necessário)
        if (restaurarQuantidadeLoteMaisRecente(cartela.getId(), dev.quantidade())) {
            return true;
        }
        if (caixa != null && estoqueManage.fracionarEmbalagemSuperiorFIFO(cartela, dev.quantidade(), dev.data().atTime(15, 30))) {
            return restaurarQuantidadeLoteMaisRecente(cartela.getId(), dev.quantidade());
        }
        return false;
    }

    private BigDecimal buscarQuantidadeProdutoNaVenda(Long idNotaVenda, Long idProduto) {
        if (idNotaVenda == null || idProduto == null) return BigDecimal.ZERO;
        try (EntityManager em = JPAUtil.getEntityManager()) {
            BigDecimal sum = em.createQuery(
                            "SELECT COALESCE(SUM(i.quantidade), 0) FROM Item i WHERE i.nota.id = :idNota AND i.produto.id = :idProd",
                            BigDecimal.class)
                    .setParameter("idNota", idNotaVenda)
                    .setParameter("idProd", idProduto)
                    .getSingleResult();
            return sum != null ? sum : BigDecimal.ZERO;
        }
    }

    @SuppressWarnings("rawtypes")
    private boolean restaurarQuantidadeLoteMaisRecente(Long idProduto, BigDecimal quantidadeRestaurar) {
        if (idProduto == null || quantidadeRestaurar == null || quantidadeRestaurar.compareTo(BigDecimal.ZERO) <= 0) {
            return false;
        }
        try (EntityManager em = JPAUtil.getEntityManager()) {
            List<Item> lotes = em.createQuery(
                            "SELECT i FROM Item i JOIN i.nota n " +
                            "WHERE i.produto.id = :idProd AND TYPE(n) = br.com.senac.repository.modal.nota.NotaCompra " +
                            "ORDER BY i.data DESC, i.id DESC",
                            Item.class)
                    .setParameter("idProd", idProduto)
                    .setMaxResults(1)
                    .getResultList();
            if (lotes.isEmpty()) {
                return false;
            }
            EntityTransaction tx = em.getTransaction();
            tx.begin();
            try {
                Item lote = lotes.get(0);
                BigDecimal atual = lote.getQuantidadeDisponivel() != null ? lote.getQuantidadeDisponivel() : BigDecimal.ZERO;
                lote.setQuantidadeDisponivel(atual.add(quantidadeRestaurar));
                em.merge(lote);
                tx.commit();
                return true;
            } catch (Exception ex) {
                if (tx.isActive()) tx.rollback();
                return false;
            }
        }
    }

    private Map<String, Object> criarMapaItemCompra(Long idProduto, BigDecimal qtd, BigDecimal custoUnit, LocalDate dataEntrada) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("idProduto", idProduto);
        item.put("quantidade", qtd.toPlainString());
        item.put("valorUnitario", custoUnit.toPlainString());
        item.put("dataValidade", dataEntrada.plusDays(DURABILIDADE_CARTELA_DIAS));
        return item;
    }

    private RegistroCsv retirarPagamentoCompativel(Queue<RegistroCsv> filaPagamentos, BigDecimal valorVenda) {
        if (filaPagamentos == null || filaPagamentos.isEmpty()) {
            return null;
        }
        for (RegistroCsv p : filaPagamentos) {
            if (p.valorTotal().compareTo(valorVenda) == 0) {
                filaPagamentos.remove(p);
                return p;
            }
        }
        return filaPagamentos.poll();
    }

    private BigDecimal extrairTaxaDesconto(RegistroCsv pagamento) {
        if (pagamento == null || pagamento.lucro() == null) {
            return BigDecimal.ZERO;
        }
        return pagamento.lucro().compareTo(BigDecimal.ZERO) < 0
                ? pagamento.lucro().abs()
                : BigDecimal.ZERO;
    }

    private String mapearCodigoFormaPagamento(String textoForma) {
        if (textoForma == null) {
            return "DINHEIRO";
        }
        String norm = textoForma.trim().toLowerCase(Locale.ROOT);
        if (norm.contains("pix")) return "PIX";
        if (norm.contains("débito") || norm.contains("debito")) return "CARTAO_DEBITO";
        if (norm.contains("crédito") || norm.contains("credito")) return "CARTAO_CREDITO";
        return "DINHEIRO";
    }

    private boolean ehClientePadrao(String nomeCliente) {
        if (nomeCliente == null || nomeCliente.isBlank()) {
            return true;
        }
        String norm = normalizarChaveNome(nomeCliente);
        return norm.equals("aleatório") || norm.equals("aleatorio");
    }

    private String normalizarChaveNome(String bruto) {
        if (bruto == null) return "";
        String norm = bruto.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (norm.equals("naldo") || norm.equals("lanche do naldo") || norm.equals("naldo lanche")) {
            return "naldo lanche";
        }
        return norm;
    }

    private String resolverNomeExibicaoCanonico(Map<String, String> mapa, String chave, String candidatoBruto) {
        if ("naldo lanche".equals(chave)) {
            mapa.put(chave, "Naldo Lanche");
            return "Naldo Lanche";
        }
        String limpo = candidatoBruto != null ? candidatoBruto.trim().replaceAll("\\s+", " ") : "";
        if (limpo.isEmpty()) {
            return mapa.getOrDefault(chave, chave);
        }
        String atual = mapa.get(chave);
        if (atual == null) {
            mapa.put(chave, limpo);
            return limpo;
        }
        // Prefere variante com inicial maiúscula em caso de duplicata por case ("Naldo" sobre "naldo")
        if (Character.isLowerCase(atual.charAt(0)) && Character.isUpperCase(limpo.charAt(0))) {
            mapa.put(chave, limpo);
            return limpo;
        }
        return atual;
    }

    private void garantirSaldoCartelasDesmembrandoCaixas(
            RoteadorController roteador,
            Produto cartela,
            Produto caixa,
            BigDecimal quantidadeNecessaria,
            LocalDate dataReferencia,
            Map<String, Pessoa> fornecedoresPorChave,
            Map<Long, BigDecimal> ultimoCustoCartelaConhecido,
            ContadoresInjecao ctx
    ) {
        BigDecimal saldoCartelas = consultarSaldoProduto(cartela.getId());
        if (saldoCartelas.compareTo(quantidadeNecessaria) >= 0) {
            return;
        }
        BigDecimal faltante = quantidadeNecessaria.subtract(saldoCartelas);

        // Fraciona caixas via EstoqueManage (cria nota interna segregada sem alterar o valor da NotaCompra original)
        estoqueManage.fracionarEmbalagemSuperiorFIFO(cartela, faltante, dataReferencia.atTime(7, 45));

        BigDecimal saldoAposFracionar = consultarSaldoProduto(cartela.getId());
        BigDecimal saldoRestanteFaltante = quantidadeNecessaria.subtract(saldoAposFracionar);

        // Se mesmo após abrir todas as caixas ainda faltar saldo, emite NotaCompra de ajuste de inventário
        if (saldoRestanteFaltante.compareTo(BigDecimal.ZERO) > 0 && roteador != null) {
            Pessoa fornecedorAjuste = obterOuCadastrarFornecedorAjuste(roteador, fornecedoresPorChave);
            if (fornecedorAjuste != null) {
                BigDecimal custoRef = ultimoCustoCartelaConhecido.get(cartela.getId());
                if (custoRef == null || custoRef.compareTo(BigDecimal.ZERO) <= 0) {
                    custoRef = (cartela.getPrecoVenda() != null && cartela.getPrecoVenda().compareTo(BigDecimal.ZERO) > 0)
                            ? cartela.getPrecoVenda().multiply(new BigDecimal("0.70")).setScale(4, RoundingMode.HALF_EVEN)
                            : new BigDecimal("12.0000");
                }
                Map<String, Object> paramsAjuste = new LinkedHashMap<>();
                paramsAjuste.put("idFornecedor", fornecedorAjuste.getId());
                paramsAjuste.put("descricao", "Ajuste automático de inventário (" + cartela.getNome() + " em " + dataReferencia + ")");
                paramsAjuste.put("itens", List.of(criarMapaItemCompra(cartela.getId(), saldoRestanteFaltante, custoRef, dataReferencia)));
                paramsAjuste.put("dataGerada", dataReferencia.atTime(7, 30));

                RespostaEndpoint<Object> resp = roteador.executarEndpoint(RotaSistema.NOTA_COMPRA_EMITIR, paramsAjuste);
                if (resp.sucesso()) {
                    ctx.ajustesEstoqueEmitidos++;
                } else {
                    ctx.registrarAviso(dataReferencia, "AJUSTE_INVENTARIO", cartela.getNome() + " -> " + resp.mensagem());
                }
            }
        }
    }

    private BigDecimal consultarSaldoProduto(Long idProduto) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return consultarSaldoDisponivelProduto(em, idProduto);
        }
    }

    private BigDecimal consultarSaldoDisponivelProduto(EntityManager em, Long idProduto) {
        BigDecimal saldo = em.createQuery(
                        "SELECT COALESCE(SUM(i.quantidadeDisponivel), 0) FROM Item i JOIN i.nota n " +
                        "WHERE i.produto.id = :idProd AND TYPE(n) = br.com.senac.repository.modal.nota.NotaCompra " +
                        "AND i.quantidadeDisponivel > 0",
                        BigDecimal.class)
                .setParameter("idProd", idProduto)
                .getSingleResult();
        return saldo != null ? saldo : BigDecimal.ZERO;
    }

    private Pessoa obterOuCadastrarFornecedorAjuste(RoteadorController roteador, Map<String, Pessoa> fornecedoresPorChave) {
        Pessoa existente = fornecedoresPorChave.get(CHAVE_FORNECEDOR_AJUSTE);
        if (existente != null) {
            return existente;
        }
        RespostaEndpoint<Object> respLista = roteador.executarEndpoint(RotaSistema.PESSOA_LISTAR_FORNECEDORES, Map.of());
        if (respLista.sucesso() && respLista.dados() instanceof List<?> lista) {
            String chaveAlvo = normalizarChaveNome(NOME_FORNECEDOR_AJUSTE);
            for (Object obj : lista) {
                if (obj instanceof Pessoa p && p.getNome() != null && normalizarChaveNome(p.getNome()).equals(chaveAlvo)) {
                    fornecedoresPorChave.put(CHAVE_FORNECEDOR_AJUSTE, p);
                    return p;
                }
            }
        }
        RespostaEndpoint<Object> resp = roteador.executarEndpoint(
                RotaSistema.PESSOA_SIMPLES_CADASTRAR,
                Map.of("nome", NOME_FORNECEDOR_AJUSTE, "papel", "FORNECEDOR")
        );
        if (resp.sucesso() && resp.dados() instanceof Pessoa p) {
            fornecedoresPorChave.put(CHAVE_FORNECEDOR_AJUSTE, p);
            return p;
        }
        return null;
    }

    private boolean baixarPerdaProduto(
            RoteadorController roteador, Produto cartela, BigDecimal quantidadePerda, LocalDate dataPerda, ContadoresInjecao ctx
    ) {
        BigDecimal restante = quantidadePerda;
        List<Item<? extends Produto>> lotes = buscarLotesComSaldo(cartela.getId());
        if (lotes.isEmpty()) {
            return false;
        }
        boolean baixouAlgo = false;
        for (Item<? extends Produto> lote : lotes) {
            if (restante.compareTo(BigDecimal.ZERO) <= 0) break;
            BigDecimal disponivel = lote.getQuantidadeDisponivel();
            if (disponivel == null || disponivel.compareTo(BigDecimal.ZERO) <= 0) continue;

            BigDecimal baixar = disponivel.min(restante);
            RespostaEndpoint<Object> resp = roteador.executarEndpoint(
                    RotaSistema.ESTOQUE_BAIXAR_PERDA_DIRETA,
                    Map.of(
                            "idLote", lote.getId(),
                            "quantidade", baixar.toPlainString(),
                            "motivo", "Perda registrada em " + dataPerda + " (valor=0, lucro<0, qtd>0)",
                            "dataGerada", dataPerda.atTime(16, 0)
                    )
            );
            if (resp.sucesso()) {
                baixouAlgo = true;
                restante = restante.subtract(baixar);
            } else {
                ctx.registrarAviso(dataPerda, "PERDA_LOTE", "Lote #" + lote.getId() + ": " + resp.mensagem());
            }
        }
        return baixouAlgo && restante.compareTo(BigDecimal.ZERO) == 0;
    }

    @SuppressWarnings("unchecked")
    private List<Item<? extends Produto>> buscarLotesComSaldo(Long idProduto) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return (List<Item<? extends Produto>>) (List<?>) em.createQuery(
                            "SELECT i FROM Item i JOIN i.nota n " +
                            "WHERE i.produto.id = :idProd AND TYPE(n) = br.com.senac.repository.modal.nota.NotaCompra " +
                            "AND i.quantidadeDisponivel > 0 ORDER BY i.data ASC, i.id ASC",
                            Item.class)
                    .setParameter("idProd", idProduto)
                    .getResultList();
        }
    }

    private void atualizarPrecoSeNecessario(RoteadorController roteador, Produto produto, BigDecimal novoPreco) {
        if (novoPreco == null || novoPreco.compareTo(BigDecimal.ZERO) <= 0) return;
        if (produto.getPrecoVenda() != null && Objects.equals(
                MoedaContabilBacen.arredondarContabil(produto.getPrecoVenda()),
                MoedaContabilBacen.arredondarContabil(novoPreco))) {
            return;
        }

        RespostaEndpoint<Object> resp = roteador.executarEndpoint(
                RotaSistema.PRODUTO_CATALOGO_ATUALIZAR_PRECO,
                Map.of("idProduto", produto.getId(), "novoPreco", novoPreco.toPlainString())
        );
        if (resp.sucesso()) {
            produto.setPrecoVenda(novoPreco);
        }
    }

    private boolean quitarPagamentosDaNota(
            RoteadorController roteador,
            List<NotaPagamento> pagamentos,
            LocalDateTime dataQuitacao,
            ContadoresInjecao ctx
    ) {
        if (pagamentos == null || pagamentos.isEmpty()) {
            ctx.registrarAviso(dataQuitacao != null ? dataQuitacao.toLocalDate() : null, "QUITACAO", "Nota sem títulos de pagamento vinculados.");
            return false;
        }
        boolean tudoQuitado = true;
        for (NotaPagamento np : pagamentos) {
            RespostaEndpoint<Object> resp = roteador.executarEndpoint(
                    RotaSistema.PAGAMENTO_QUITAR_TITULO_OU_PARCELA,
                    Map.of("pagamento", np, "dataQuitacao", dataQuitacao)
            );
            if (!resp.sucesso()) {
                tudoQuitado = false;
                ctx.registrarAviso(dataQuitacao != null ? dataQuitacao.toLocalDate() : null,
                        "QUITACAO", "Pagamento #" + np.getId() + ": " + resp.mensagem());
            }
        }
        return tudoQuitado;
    }

    private String valorColuna(Map<String, String> row, String nomeEsperado) {
        if (row.containsKey(nomeEsperado)) {
            String val = row.get(nomeEsperado);
            return val != null ? val.trim() : "";
        }
        for (Map.Entry<String, String> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().trim().equalsIgnoreCase(nomeEsperado)) {
                return e.getValue() != null ? e.getValue().trim() : "";
            }
        }
        return "";
    }

    private int[] parsearDiaMes(String colData) {
        String[] dm = colData.split("/");
        if (dm.length < 2) return null;
        try {
            int dia = Integer.parseInt(dm[0].trim());
            int mes = Integer.parseInt(dm[1].trim());
            if (mes < 1 || mes > 12 || dia < 1 || dia > 31) return null;
            return new int[]{dia, mes};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private LocalDate criarDataSegura(int ano, int mes, int dia) {
        int diaAjustado = (mes == 2 && dia == 29 && !Year.isLeap(ano)) ? 28 : Math.min(dia, Year.of(ano).atMonth(mes).lengthOfMonth());
        try {
            return LocalDate.of(ano, mes, diaAjustado);
        } catch (Exception e) {
            return null;
        }
    }

    private BigDecimal parsearNumeroBrStrict(String bruto) {
        if (bruto == null || bruto.isBlank()) return null;
        String limpo = bruto.replace("R$", "").replace(" ", "").trim();
        if (limpo.isEmpty() || limpo.equals("-") || limpo.equals(",") || limpo.equals(".")) {
            return null;
        }
        if (limpo.contains(",") && limpo.contains(".")) {
            limpo = limpo.replace(".", "").replace(",", ".");
        } else if (limpo.contains(",")) {
            limpo = limpo.replace(",", ".");
        }
        try {
            return new BigDecimal(limpo);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private BigDecimal parsearNumeroBr(String bruto, BigDecimal padrao) {
        BigDecimal res = parsearNumeroBrStrict(bruto);
        return res != null ? res : padrao;
    }
}
