package br.com.senac.controller;

import br.com.senac.repository.dao.nota.NotaDAO;
import br.com.senac.repository.modal.nota.*;
import br.com.senac.repository.modal.pagamento.NotaPagamento;
import br.com.senac.repository.modal.pessoa.Pessoa;
import br.com.senac.repository.modal.produto.Produto;
import br.com.senac.service.ManageNotas;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Controller responsável por todas as rotas de Notas Fiscais/Operacionais:
 * - NotaCompra (Entrada de Lotes FIFO, Abatimento de Perdas de Fornecedor, Reposição de Itens Perdidos, Sugestão de Preço)
 * - NotaVenda (Venda Automática via Algoritmo FIFO, Venda por Lote Desejável, Venda para Cliente Padrão Não Registrado, Descontos/Cupons)
 * - NotaDevolucao (Devolução com Reintegração ao Lote Original ou Geração de Perda Pós-Venda dentro da Validade)
 * - NotaPerda e Relatórios das Views Contábeis/Sazonais (Lucro BACEN, Perdas por Fornecedor e Análise Sazonal)
 */
public class NotaController {

    private final ManageNotas manageNotas;
    private final NotaDAO notaDAO = new NotaDAO();

    public NotaController(ManageNotas manageNotas) {
        this.manageNotas = manageNotas;
    }

    // ==================== ROTAS DE NOTA DE COMPRA (ENTRADA DE LOTES) ====================

    public NotaCompra emitirNotaCompra(NotaCompra notaCompra, List<NotaPagamento> pagamentos) {
        return manageNotas.emitirNotaCompra(notaCompra, pagamentos);
    }

    public BigDecimal abaterPerdasPosVendaEmNovaCompra(NotaCompra novaCompra, Produto filtroProdutoOpcional) {
        List<NotaPerda> perdasElegiveis = manageNotas.buscarPerdasPosVendaValidadePorFornecedor(
                novaCompra.getPessoa(), filtroProdutoOpcional);
        return manageNotas.abaterPerdasEmCompra(novaCompra, perdasElegiveis);
    }

    public void adicionarReposicaoSemCustoDePerdaNaCompra(NotaCompra novaCompra, NotaPerda perdaElegivel) {
        novaCompra.adicionarItensPerdidosReposicao(perdaElegivel);
        novaCompra.adicionarNotaPerda(perdaElegivel);
    }

    public Map<Produto, BigDecimal> sugerirPrecosVendaDaCompra(NotaCompra notaCompra, BigDecimal margemDesejada) {
        return notaCompra.sugerirPrecoVendaItens(margemDesejada);
    }

    // ==================== ROTAS DE NOTA DE VENDA (FIFO, LOTE DESEJÁVEL E CLIENTE PADRÃO) ====================

    /**
     * Rota de Venda via Algoritmo FIFO para cliente registrado ou para o Cliente Padrão (quando cliente == null).
     */
    public NotaVenda emitirVendaFIFO(
            Pessoa clienteOuNullParaPadrao,
            String descricaoVenda,
            Map<Produto, BigDecimal> produtosEQuantidades,
            List<NotaPagamento> pagamentos,
            String cupomDescontoOpcional,
            BigDecimal valorDescontoCupom) {
        return emitirVendaFIFO(clienteOuNullParaPadrao, descricaoVenda, produtosEQuantidades, pagamentos, cupomDescontoOpcional, valorDescontoCupom, null);
    }

    public NotaVenda emitirVendaFIFO(
            Pessoa clienteOuNullParaPadrao,
            String descricaoVenda,
            Map<Produto, BigDecimal> produtosEQuantidades,
            List<NotaPagamento> pagamentos,
            String cupomDescontoOpcional,
            BigDecimal valorDescontoCupom,
            java.time.LocalDateTime dataGeradaOpcional) {
        return emitirVendaFIFO(
                clienteOuNullParaPadrao,
                descricaoVenda,
                produtosEQuantidades,
                pagamentos,
                cupomDescontoOpcional,
                valorDescontoCupom,
                dataGeradaOpcional,
                false
        );
    }

    public NotaVenda emitirVendaFIFO(
            Pessoa clienteOuNullParaPadrao,
            String descricaoVenda,
            Map<Produto, BigDecimal> produtosEQuantidades,
            List<NotaPagamento> pagamentos,
            String cupomDescontoOpcional,
            BigDecimal valorDescontoCupom,
            java.time.LocalDateTime dataGeradaOpcional,
            boolean ajustarLimitesAgregacao) {

        NotaVenda venda = new NotaVenda(clienteOuNullParaPadrao, descricaoVenda, dataGeradaOpcional);
        if (cupomDescontoOpcional != null && !cupomDescontoOpcional.isBlank()) {
            venda.aplicarCupomDesconto(cupomDescontoOpcional, valorDescontoCupom);
        }
        return manageNotas.emitirNotaVendaFIFO(venda, produtosEQuantidades, pagamentos, ajustarLimitesAgregacao);
    }

    /**
     * Rota de Venda Rápida de Balcão (sem cliente registrado -> vincula automaticamente ao Cliente Padrão).
     */
    public NotaVenda emitirVendaBalcaoClienteNaoRegistradoFIFO(
            Map<Produto, BigDecimal> produtosEQuantidades,
            List<NotaPagamento> pagamentos) {
        return emitirVendaBalcaoClienteNaoRegistradoFIFO(produtosEQuantidades, pagamentos, null);
    }

    public NotaVenda emitirVendaBalcaoClienteNaoRegistradoFIFO(
            Map<Produto, BigDecimal> produtosEQuantidades,
            List<NotaPagamento> pagamentos,
            java.time.LocalDateTime dataGeradaOpcional) {

        NotaVenda vendaBalcao = new NotaVenda(null, "Venda de Balcão - Consumidor Não Registrado", dataGeradaOpcional);
        return manageNotas.emitirNotaVendaFIFO(vendaBalcao, produtosEQuantidades, pagamentos);
    }

    /**
     * Rota de Venda escolhendo manualmente o Lote Desejável (idLote -> quantidade) para cliente registrado ou Cliente Padrão.
     */
    public NotaVenda emitirVendaPorLoteDesejado(
            Pessoa clienteOuNullParaPadrao,
            String descricaoVenda,
            Map<Long, BigDecimal> lotesDesejadosEQuantidades,
            List<NotaPagamento> pagamentos) {
        return emitirVendaPorLoteDesejado(clienteOuNullParaPadrao, descricaoVenda, lotesDesejadosEQuantidades, pagamentos, null);
    }

    public NotaVenda emitirVendaPorLoteDesejado(
            Pessoa clienteOuNullParaPadrao,
            String descricaoVenda,
            Map<Long, BigDecimal> lotesDesejadosEQuantidades,
            List<NotaPagamento> pagamentos,
            java.time.LocalDateTime dataGeradaOpcional) {

        NotaVenda venda = new NotaVenda(clienteOuNullParaPadrao, descricaoVenda, dataGeradaOpcional);
        return manageNotas.emitirNotaVendaPorLoteDesejado(venda, lotesDesejadosEQuantidades, pagamentos);
    }

    public NotaVenda emitirVendaMistaLoteEFifo(
            Pessoa clienteOuNullParaPadrao,
            String descricaoVenda,
            Map<Long, BigDecimal> lotesDesejadosEQuantidades,
            Map<Produto, BigDecimal> itensFifoAutomatico,
            List<NotaPagamento> pagamentos,
            java.time.LocalDateTime dataGeradaOpcional) {

        NotaVenda venda = new NotaVenda(clienteOuNullParaPadrao, descricaoVenda, dataGeradaOpcional);
        return manageNotas.emitirNotaVendaMistaLoteEFifo(venda, lotesDesejadosEQuantidades, itensFifoAutomatico, pagamentos);
    }

    /**
     * Rota de execução direta da Stored Procedure MySQL sp_consumir_estoque_fifo.
     */
    public void executarBaixaViaProcedureMySqlFIFO(Long idNotaVenda, Long idProduto, BigDecimal quantidade, BigDecimal precoVenda) {
        notaDAO.executarProcedureBaixaFIFO(idNotaVenda, idProduto, quantidade, precoVenda);
    }

    /**
     * Rota de execução direta da Stored Procedure MySQL sp_consumir_lote_especifico.
     */
    public void executarBaixaViaProcedureMySqlLoteEspecifico(Long idNotaVenda, Long idLoteDesejado, BigDecimal quantidade, BigDecimal precoVenda) {
        notaDAO.executarProcedureBaixaLoteEspecifico(idNotaVenda, idLoteDesejado, quantidade, precoVenda);
    }

    // ==================== ROTAS DE DEVOLUÇÃO E PERDA PÓS-VENDA ====================

    /**
     * Registra uma devolução de venda. Se o produto devolvido estiver com avaria/impróprio ou vencido,
     * gera automaticamente a NotaPerda pós-venda vinculada ao fornecedor do lote de compra original.
     */
    public NotaDevolucao registrarDevolucaoVenda(
            NotaVenda notaVendaOriginal,
            Map<Item<? extends Produto>, BigDecimal> itensDevolvidosEQuantidades,
            String motivoDevolucao,
            boolean produtoImproprioGeraPerdaFornecedor) {
        return registrarDevolucaoVenda(
                notaVendaOriginal,
                itensDevolvidosEQuantidades,
                motivoDevolucao,
                produtoImproprioGeraPerdaFornecedor,
                null
        );
    }

    public NotaDevolucao registrarDevolucaoVenda(
            NotaVenda notaVendaOriginal,
            Map<Item<? extends Produto>, BigDecimal> itensDevolvidosEQuantidades,
            String motivoDevolucao,
            boolean produtoImproprioGeraPerdaFornecedor,
            java.time.LocalDateTime dataGeradaOpcional) {

        NotaDevolucao devolucao = new NotaDevolucao(notaVendaOriginal, motivoDevolucao, dataGeradaOpcional);
        for (Map.Entry<Item<? extends Produto>, BigDecimal> entry : itensDevolvidosEQuantidades.entrySet()) {
            devolucao.adicionarItemDevolvido(entry.getKey(), entry.getValue());
        }
        notaVendaOriginal.registrarDevolucao(devolucao);

        if (produtoImproprioGeraPerdaFornecedor) {
            NotaPerda perdaPosVenda = devolucao.gerarNotaPerdaPosVenda("PERDA_POS_VENDA_VALIDADE", motivoDevolucao);
            if (dataGeradaOpcional != null) {
                perdaPosVenda.setDataGerada(dataGeradaOpcional);
            }
            manageNotas.vincularFatoresExternosNaNota(perdaPosVenda);
        }
        return manageNotas.emitirNotaDevolucao(devolucao);
    }

    public List<NotaPerda> buscarPerdasPosVendaValidadePorFornecedor(Pessoa fornecedor, Produto produtoOpcional) {
        return manageNotas.buscarPerdasPosVendaValidadePorFornecedor(fornecedor, produtoOpcional);
    }

    // ==================== ROTAS DE RELATÓRIOS CONTÁBEIS E SAZONAIS (VIEWS) ====================

    public List<Object[]> consultarRelatorioLucroContabilBacen(Long idNotaVendaOpcional) {
        return notaDAO.consultarViewApuracaoLucroContabil(idNotaVendaOpcional);
    }

    public List<Object[]> consultarRelatorioPerdasPorFornecedor(
            Pessoa fornecedor,
            Produto produtoOpcional,
            boolean apenasPosVendaDentroValidade) {
        return manageNotas.consultarRelatorioViewPerdasFornecedor(fornecedor, produtoOpcional, apenasPosVendaDentroValidade);
    }

    public List<Object[]> consultarRelatorioAnaliseSazonalVendas() {
        return notaDAO.consultarViewAnaliseSazonalVendas();
    }

    /**
     * Gera o relatório padronizado de fatores externos (Clima, Rios, Calendário e Eventos) citando cada Nota.
     */
    public String gerarRelatorioIntegradoFatoresExternosCitandoNotas(List<? extends Nota> notas) {
        return manageNotas.gerarRelatorioIntegradoCitandoNotas(notas);
    }

    public List<Map<String, Object>> consultarRelatorioIntegradoFatoresExternosPorNotas(List<? extends Nota> notas) {
        return manageNotas.estruturarRelatorioIntegradoCitandoNotas(notas);
    }

    public Nota buscarNotaPorId(Long idNota) {
        return notaDAO.buscarNotaPorId(idNota);
    }

    public List<Nota> listarTodasNotas() {
        return notaDAO.listarTodos();
    }

    public List<Nota> listarNotasPorPessoa(Long idPessoa) {
        return notaDAO.listarNotasPorPessoa(idPessoa);
    }

    public Nota definirDataNota(Long idNota, java.time.LocalDateTime novaData) {
        if (idNota == null) {
            throw new IllegalArgumentException("O ID da nota é obrigatório para definir a data.");
        }
        Nota nota = notaDAO.buscarNotaPorId(idNota);
        if (nota == null) {
            throw new IllegalArgumentException("Nota não encontrada para o ID #" + idNota);
        }
        nota.definirData(novaData != null ? novaData : java.time.LocalDateTime.now());
        return notaDAO.atualizar(nota);
    }

    public Map<String, Object> gerarRelatorioIntegradoPadraoNotas(Long idNotaOpcional) {
        List<Nota> notasAlvo;
        if (idNotaOpcional != null) {
            Nota unica = notaDAO.buscarNotaPorId(idNotaOpcional);
            notasAlvo = unica != null ? List.of(unica) : java.util.Collections.emptyList();
        } else {
            notasAlvo = notaDAO.listarTodos();
        }
        Map<String, Object> resultado = new java.util.LinkedHashMap<>();
        resultado.put("quantidadeNotasCitadas", notasAlvo.size());
        resultado.put("relatorioTextoPadronizado", manageNotas.gerarRelatorioIntegradoCitandoNotas(notasAlvo));
        resultado.put("notasCitadas", manageNotas.estruturarRelatorioIntegradoCitandoNotas(notasAlvo));
        return resultado;
    }

    public <T extends Nota> List<T> listarNotasPorTipo(Class<T> tipoNota) {
        return notaDAO.listarNotasPorTipo(tipoNota);
    }

    public <T extends Nota> List<T> listarNotasComProdutoVencido(Class<T> tipoNota) {
        return notaDAO.buscarNotasComProdutoVencido(tipoNota);
    }
}
