package br.com.senac.application;

import br.com.senac.controller.RespostaEndpoint;
import br.com.senac.controller.RotaSistema;
import br.com.senac.controller.RoteadorController;
import br.com.senac.integracao.geolocalizacao.Coordenada;
import br.com.senac.repository.dao.JPAUtil;
import br.com.senac.repository.modal.nota.NotaCompra;
import br.com.senac.repository.modal.nota.NotaVenda;
import br.com.senac.repository.modal.pessoa.Pessoa;
import br.com.senac.repository.modal.produto.Produto;
import br.com.senac.service.AnaliseAvancadaDadosService;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Suite de verificacao do banco de dados, mapeamentos persistidos e motor de Analise Avancada de Dados:
 * - Conexao e status do banco (JPAUtil.getStatusConexaoBanco)
 * - Padroes de consumo (geral e cliente isolado: BAIXA / MEDIA / ALTA) e MapeamentoConsumoCliente
 * - Padroes de fornecimento, flutuacao de precos, qualidade e ranking custo-beneficio + "Por que?"
 * - Fatores externos (dias uteis, 5o dia util, clima, rios e eventos)
 * - Mapeamento de eventos (MapeamentoEventoSazonal), clima previsto, publico-alvo e produtos indicados
 */
public class TesteAnaliseAvancadaDados {

    private static int assertsOk = 0;

    @SuppressWarnings("unchecked")
    public static void main(String[] args) {
        System.out.println("=== INICIANDO TESTE ANALISE AVANCADA DE DADOS ===");
        RoteadorController roteador = new RoteadorController();
        roteador.executarEndpoint(RotaSistema.SISTEMA_INICIALIZAR_DADOS_PADRAO, Map.of());

        String suf = String.valueOf(System.currentTimeMillis() % 100000);

        // 1. Verifica status de conexao do banco
        Map<String, Object> dbStatus = JPAUtil.getStatusConexaoBanco();
        assertTrue(Boolean.TRUE.equals(dbStatus.get("conectado")), "Banco deve estar conectado");
        assertTrue(dbStatus.get("contadores") instanceof Map<?, ?>, "Status deve retornar contadores");

        // 2. Semeia produtos, clientes e fornecedores
        Produto prodAgua = criarProduto(roteador, "Agua Mineral Analise " + suf, "18.00");
        Produto prodOvo = criarProduto(roteador, "Cartela Ovos Analise " + suf, "22.00");

        Pessoa cliAlto = criarPessoa(roteador, "Cliente Alto Consumo " + suf, true, false);
        Pessoa cliMedio = criarPessoa(roteador, "Cliente Medio Consumo " + suf, true, false);
        Pessoa cliBaixo = criarPessoa(roteador, "Cliente Baixo Consumo " + suf, true, false);

        Pessoa fornQualidade = criarPessoa(roteador, "Fornecedor Qualidade estavel " + suf, false, true);
        Pessoa fornInstavel = criarPessoa(roteador, "Fornecedor Preco Instavel " + suf, false, true);

        // Compras do Fornecedor Qualidade (preco estavel: 10.00 -> 10.50)
        NotaCompra cQ1 = emitirCompra(roteador, fornQualidade.getId(), prodAgua.getId(), 20, "10.00");
        emitirCompra(roteador, fornQualidade.getId(), prodOvo.getId(), 15, "11.00");
        // Compras do Fornecedor Instavel (flutuacao alta: 8.50 -> 14.80 + perda prematura)
        NotaCompra cI1 = emitirCompra(roteador, fornInstavel.getId(), prodAgua.getId(), 10, "8.50");
        emitirCompra(roteador, fornInstavel.getId(), prodAgua.getId(), 10, "14.80");

        // Registra perda no lote do Fornecedor Instavel para validar penalidade de qualidade
        Long idLoteInstavel = cI1.getItens().get(0).getId();
        RespostaEndpoint<Object> respPerda = roteador.executarEndpoint(RotaSistema.ESTOQUE_BAIXAR_PERDA_DIRETA, Map.of(
                "idLote", idLoteInstavel,
                "quantidade", "5.000000",
                "tipoPerda", "AVARIA",
                "motivo", "Produto chegou danificado no lote"
        ));
        assertTrue(respPerda.sucesso(), "Baixa de perda deve funcionar: " + respPerda.mensagem());

        // Vendas para clientes distintos consumindo os lotes FIFO (consumira primeiro os lotes de cQ1 e cI1)
        emitirVenda(roteador, cliAlto.getId(), prodAgua.getId(), 18, 18.00);
        emitirVenda(roteador, cliAlto.getId(), prodOvo.getId(), 10, 22.00);
        emitirVenda(roteador, cliMedio.getId(), prodAgua.getId(), 6, 18.00);
        emitirVenda(roteador, cliBaixo.getId(), prodOvo.getId(), 1, 22.00);

        AnaliseAvancadaDadosService serv = new AnaliseAvancadaDadosService(roteador);

        // 3. Testa Padroes de Consumo (Geral e Isolado) + Persistencia MapeamentoConsumoCliente
        serv.salvarMapeamentoCliente(Map.of(
                "idPessoa", cliAlto.getId(),
                "publicoAlvo", "Revenda e Familias",
                "faixaManual", "ALTA",
                "produtosPreferidos", prodAgua.getNome(),
                "sensibilidadeClima", "QUENTE",
                "observacoes", "Compra recorrente"
        ));
        Map<String, Object> consumo = serv.analisarPadroesConsumo(cliAlto.getId(), null, null);
        Map<String, Object> vg = (Map<String, Object>) consumo.get("visaoGeral");
        assertTrue(vg != null && asInt(vg.get("totalVendas")) >= 4, "Visao geral deve computar vendas");
        Map<String, Object> cliSel = (Map<String, Object>) consumo.get("clienteSelecionado");
        assertTrue(cliSel != null && "ALTA".equals(cliSel.get("padraoEfetivo")), "Cliente alto consumo deve ficar na faixa ALTA");
        assertTrue("Revenda e Familias".equals(cliSel.get("publicoAlvo")), "Publico-alvo mapeado deve persistir");

        // 4. Testa Padroes de Fornecimento, Flutuacao de Precos e Melhor Custo-Beneficio
        Map<String, Object> fornecimento = serv.analisarPadroesFornecimento(null, null);
        List<Map<String, Object>> forns = (List<Map<String, Object>>) fornecimento.get("fornecedores");
        assertTrue(forns.size() >= 2, "Deve ranquear pelo menos 2 fornecedores");
        Map<String, Object> fQual = forns.stream().filter(f -> fornQualidade.getId().equals(f.get("idFornecedor"))).findFirst().orElse(null);
        Map<String, Object> fInst = forns.stream().filter(f -> fornInstavel.getId().equals(f.get("idFornecedor"))).findFirst().orElse(null);
        assertTrue(fQual != null && fInst != null, "Ambos fornecedores devem aparecer no ranking");
        assertTrue(asDouble(fQual.get("scoreQualidade")) > asDouble(fInst.get("scoreQualidade")),
                "Fornecedor sem perda deve ter score de qualidade maior que o fornecedor com perda");
        assertTrue(asDouble(fInst.get("volatilidadeMediaPct")) > 30.0,
                "Fornecedor com flutuacao 8.50->14.80 deve registrar alta volatilidade");
        assertTrue(!String.valueOf(fQual.get("resumoPorQue")).isBlank(), "Explicacao Por que deve ser preenchida");

        // 5. Testa Fatores Externos & Calendario (Dias Uteis, 5o Dia Util, Clima, Rios)
        Coordenada manaus = new Coordenada(-3.1190, -60.0217, 10.0, "Manaus", "AM", "Centro", "");
        Map<String, Object> fatores = serv.analisarFatoresExternosECalendario(null, null, manaus);
        assertTrue(fatores.get("porTipoDia") instanceof List<?> td && td.size() == 5, "Deve retornar as 5 categorias de dia");
        assertTrue(fatores.get("alertasTresEtapas") instanceof List<?> al && !al.isEmpty(), "Deve retornar alertas em 3 etapas");

        // 6. Testa Mapeamento de Eventos (CRUD + Clima Previsto + Rio + Publico + 5 Pilares)
        var evSalvo = serv.salvarMapeamentoEvento(Map.of(
                "nome", "Feira do Bairro Teste " + suf,
                "tipoEvento", "LOCAL_COMERCIO",
                "dataInicio", LocalDate.now().plusDays(3).toString(),
                "localNome", "Praca Central",
                "bairro", "Flores",
                "publicoAlvo", "Familias e Moradores",
                "publicoEstimado", 1200,
                "produtosIndicadosManual", prodAgua.getNome()
        ));
        assertTrue(evSalvo.getId() != null, "Evento mapeado deve gerar ID no banco");

        Map<String, Object> eventosMap = serv.analisarEMapearEventos(manaus);
        List<Map<String, Object>> listaEv = (List<Map<String, Object>>) eventosMap.get("eventos");
        Map<String, Object> evEncontrado = listaEv.stream()
                .filter(e -> evSalvo.getId().equals(e.get("idMapeamento")))
                .findFirst().orElse(null);
        assertTrue(evEncontrado != null, "Evento mapeado deve aparecer na consolidacao");
        assertTrue(evEncontrado.get("climaPrevisto") instanceof Map<?, ?>, "Evento deve trazer clima previsto");
        assertTrue(evEncontrado.get("rioPrevisto") instanceof Map<?, ?>, "Evento deve trazer nivel do rio previsto");
        List<Map<String, Object>> prodsRec = (List<Map<String, Object>>) evEncontrado.get("produtosRecomendados");
        assertTrue(prodsRec != null && !prodsRec.isEmpty(), "Evento deve indicar produtos recomendados");
        assertTrue(prodsRec.get(0).get("pilares") instanceof Map<?, ?> pil && pil.containsKey("publicoAlvo") && pil.containsKey("rio"),
                "Produto recomendado deve detalhar os 5 pilares de relevancia");

        boolean removido = serv.deletarMapeamentoEvento(evSalvo.getId());
        assertTrue(removido, "Remocao de evento mapeado deve retornar true");

        System.out.println("=== TODOS OS " + assertsOk + " ASSERTS DE ANALISE AVANCADA PASSARAM! ===");
        JPAUtil.close();
    }

    private static Produto criarProduto(RoteadorController r, String nome, String preco) {
        var resp = r.executarEndpoint(RotaSistema.PRODUTO_FISICO_CADASTRAR, Map.of(
                "nome", nome,
                "descricao", "Produto teste analise",
                "precoVenda", preco,
                "siglaUm", "UN"
        ));
        assertTrue(resp.sucesso() && resp.dados() instanceof Produto, "Cadastro produto falhou: " + resp.mensagem());
        return (Produto) resp.dados();
    }

    private static Pessoa criarPessoa(RoteadorController r, String nome, boolean isCliente, boolean isFornecedor) {
        var resp = r.executarEndpoint(RotaSistema.PESSOA_SIMPLES_CADASTRAR, Map.of(
                "nome", nome,
                "isCliente", isCliente,
                "isFornecedor", isFornecedor
        ));
        assertTrue(resp.sucesso() && resp.dados() instanceof Pessoa, "Cadastro pessoa falhou: " + resp.mensagem());
        return (Pessoa) resp.dados();
    }

    private static NotaCompra emitirCompra(RoteadorController r, Long idForn, Long idProd, int qtd, String custoUnit) {
        double total = qtd * Double.parseDouble(custoUnit);
        var resp = r.executarEndpoint(RotaSistema.NOTA_COMPRA_EMITIR, Map.of(
                "idFornecedor", idForn,
                "descricao", "Compra teste analise",
                "itens", List.of(Map.of(
                        "idProduto", idProd,
                        "quantidade", qtd,
                        "valor", custoUnit,
                        "dataValidade", LocalDate.now().plusDays(30).toString()
                )),
                "pagamentos", List.of(Map.of(
                        "codigoForma", "DINHEIRO",
                        "valor", String.format(java.util.Locale.US, "%.2f", total)
                ))
        ));
        assertTrue(resp.sucesso() && resp.dados() instanceof NotaCompra, "Compra falhou: " + resp.mensagem());
        return (NotaCompra) resp.dados();
    }

    private static NotaVenda emitirVenda(RoteadorController r, Long idCliente, Long idProd, int qtd, double precoUnit) {
        var resp = r.executarEndpoint(RotaSistema.NOTA_VENDA_EMITIR_FIFO, Map.of(
                "idCliente", idCliente,
                "descricao", "Venda teste analise",
                "itens", List.of(Map.of("idProduto", idProd, "quantidade", qtd)),
                "pagamentos", List.of(Map.of("codigoForma", "PIX", "valor", String.format(java.util.Locale.US, "%.2f", qtd * precoUnit)))
        ));
        assertTrue(resp.sucesso() && resp.dados() instanceof NotaVenda, "Venda falhou: " + resp.mensagem());
        return (NotaVenda) resp.dados();
    }

    private static double asDouble(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0.0;
    }

    private static int asInt(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FALHA: " + msg);
        }
        assertsOk++;
    }
}
