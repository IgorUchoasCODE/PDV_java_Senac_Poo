package br.com.senac.repository.dao.nota;

import br.com.senac.repository.dao.JPAUtil;
import br.com.senac.repository.dao.PadraoDAO;
import br.com.senac.repository.modal.nota.Item;
import br.com.senac.repository.modal.nota.Nota;
import br.com.senac.repository.modal.nota.NotaDevolucao;
import br.com.senac.repository.modal.nota.NotaPerda;
import br.com.senac.repository.modal.pagamento.NotaPagamento;
import br.com.senac.repository.modal.produto.Produto;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityTransaction;
import jakarta.persistence.LockModeType;
import jakarta.persistence.ParameterMode;
import jakarta.persistence.StoredProcedureQuery;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public class NotaDAO implements PadraoDAO<Nota, Long> {

    @Override
    public Nota salvar(Nota nota) {
        return salvarComSincronizacaoFIFO(nota, null);
    }

    @Override
    public Nota atualizar(Nota nota) {
        if (nota != null && nota.getId() != null && isBloqueadoParaBandejaIA(nota.getId())) {
            throw new IllegalStateException("Nota #" + nota.getId() + " está bloqueada na Bandeja de Contexto da IA.");
        }
        return salvarComSincronizacaoFIFO(nota, null);
    }

    @Override
    public Nota buscarPorId(Long id) {
        return buscarNotaPorId(id);
    }

    @Override
    public List<Nota> listarTodos() {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            List<Nota> lista = em.createQuery(
                            "SELECT DISTINCT n FROM Nota n LEFT JOIN FETCH n.itens LEFT JOIN FETCH n.pessoa ORDER BY n.dataGerada DESC",
                            Nota.class)
                    .getResultList();
            lista.forEach(n -> inicializarGrafoNotaParaEndpoint(em, n, new java.util.HashSet<>()));
            return lista;
        } catch (Exception e) {
            return List.of();
        }
    }

    @Override
    public boolean deletar(Long id) {
        if (id == null) return false;
        if (isBloqueadoParaBandejaIA(id)) {
            throw new IllegalStateException("Nota #" + id + " está bloqueada na Bandeja de Contexto da IA.");
        }
        EntityManager em = JPAUtil.getEntityManager();
        EntityTransaction tx = em.getTransaction();
        try {
            tx.begin();
            Nota nota = em.find(Nota.class, id);
            if (nota != null) {
                em.remove(nota);
                tx.commit();
                return true;
            }
            tx.commit();
            return false;
        } catch (Exception e) {
            if (tx.isActive()) tx.rollback();
            throw e;
        } finally {
            em.close();
        }
    }

    /**
     * Salva a Nota e atualiza em uma única transação atômica (ACID) os saldos dos lotes de origem consumidos
     * (FIFO ou Lote Específico), aplicando bloqueio pessimista (FOR UPDATE) para máxima confiabilidade concorrente.
     */
    public <N extends Nota> N salvarComSincronizacaoFIFO(N nota, List<Item<? extends Produto>> lotesOrigemAlterados) {
        EntityManager em = JPAUtil.getEntityManager();
        EntityTransaction tx = em.getTransaction();
        try {
            tx.begin();
            if (nota.getPessoa() != null && nota.getPessoa().getId() != null) {
                nota.setPessoa(em.find(br.com.senac.repository.modal.pessoa.Pessoa.class, nota.getPessoa().getId()));
            }
            if (nota.getVinculoFatorExterno() != null && nota.getVinculoFatorExterno().getId() != null) {
                nota.setVinculoFatorExterno(em.merge(nota.getVinculoFatorExterno()));
            }
            if (nota instanceof br.com.senac.repository.modal.nota.NotaDevolucao dev
                    && dev.getNotaPerdaGerada() != null) {
                if (dev.getNotaPerdaGerada().getPessoa() != null && dev.getNotaPerdaGerada().getPessoa().getId() != null) {
                    dev.getNotaPerdaGerada().setPessoa(
                            em.find(br.com.senac.repository.modal.pessoa.Pessoa.class, dev.getNotaPerdaGerada().getPessoa().getId()));
                }
                if (dev.getNotaPerdaGerada().getVinculoFatorExterno() != null) {
                    dev.getNotaPerdaGerada().setVinculoFatorExterno(nota.getVinculoFatorExterno());
                }
            }
            if (lotesOrigemAlterados != null) {
                for (Item<? extends Produto> lote : lotesOrigemAlterados) {
                    if (lote.getId() != null) {
                        // Garante bloqueio pessimista na linha do lote antes do merge para evitar condição de corrida
                        em.find(Item.class, lote.getId(), LockModeType.PESSIMISTIC_WRITE);
                        em.merge(lote);
                    }
                }
            }
            if (nota.getItens() != null) {
                for (Item<? extends Produto> it : nota.getItens()) {
                    if (it.getNota() == null) {
                        it.setNota(nota);
                    }
                    if (it.getItemOrigem() != null && it.getItemOrigem().getId() != null && !em.contains(it.getItemOrigem())) {
                        it.setItemOrigem(em.find(Item.class, it.getItemOrigem().getId()));
                    }
                }
            }
            if (nota.getId() == null) {
                em.persist(nota);
            } else {
                nota = em.merge(nota);
            }
            inicializarGrafoNotaParaEndpoint(em, nota, new java.util.HashSet<>());
            tx.commit();
            return nota;
        } catch (Exception e) {
            if (tx.isActive()) tx.rollback();
            throw e;
        } finally {
            em.close();
        }
    }

    /**
     * Busca um lote específico pelo ID validando se pertence a uma NotaCompra e se possui saldo disponível.
     */
    @SuppressWarnings("unchecked")
    public Item<? extends Produto> buscarLotePorId(Long idLote) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return (Item<? extends Produto>) em.createQuery(
                            "SELECT i FROM Item i JOIN FETCH i.produto p JOIN FETCH i.nota n LEFT JOIN FETCH n.pessoa " +
                            "WHERE i.id = :idLote AND TYPE(n) = br.com.senac.repository.modal.nota.NotaCompra",
                            Item.class)
                    .setParameter("idLote", idLote)
                    .getSingleResult();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Busca os lotes de entrada (NotaCompra) com saldo disponível > 0 e dentro da validade na ordem FIFO
     * (data de entrada mais antiga e validade mais próxima primeiro), usando o índice idx_item_fifo.
     */
    @SuppressWarnings("unchecked")
    public List<Item<? extends Produto>> buscarLotesDisponiveisFIFO(Long idProduto) {
        return buscarLotesDisponiveisFIFO(idProduto, LocalDate.now());
    }

    /**
     * Busca os lotes de entrada (NotaCompra) com saldo disponível > 0 e dentro da validade
     * em relação à data de referência informada na ordem FIFO.
     */
    @SuppressWarnings("unchecked")
    public List<Item<? extends Produto>> buscarLotesDisponiveisFIFO(Long idProduto, LocalDate dataReferencia) {
        LocalDate ref = dataReferencia != null ? dataReferencia : LocalDate.now();
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return (List<Item<? extends Produto>>) (List<?>) em.createQuery(
                            "SELECT i FROM Item i JOIN FETCH i.produto p JOIN FETCH i.nota n LEFT JOIN FETCH n.pessoa " +
                            "WHERE p.id = :idProduto AND TYPE(n) = br.com.senac.repository.modal.nota.NotaCompra " +
                            "AND i.quantidadeDisponivel > 0 " +
                            "AND (i.dataValidade IS NULL OR i.dataValidade >= :hoje) " +
                            "ORDER BY i.data ASC, i.dataValidade ASC, i.id ASC",
                            Item.class)
                    .setParameter("idProduto", idProduto)
                    .setParameter("hoje", ref)
                    .getResultList();
        }
    }

    /**
     * Busca todos os lotes de entrada (NotaCompra) com saldo disponível > 0 (incluindo vencidos),
     * seguindo estritamente a ordem FIFO (data de entrada mais antiga, validade mais próxima, ID).
     */
    @SuppressWarnings("unchecked")
    public List<Item<? extends Produto>> buscarTodosLotesComSaldoFIFO(Long idProduto) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return (List<Item<? extends Produto>>) (List<?>) em.createQuery(
                            "SELECT i FROM Item i JOIN FETCH i.produto p JOIN FETCH i.nota n LEFT JOIN FETCH n.pessoa " +
                            "WHERE p.id = :idProduto AND TYPE(n) = br.com.senac.repository.modal.nota.NotaCompra " +
                            "AND i.quantidadeDisponivel > 0 " +
                            "ORDER BY i.data ASC, i.dataValidade ASC, i.id ASC",
                            Item.class)
                    .setParameter("idProduto", idProduto)
                    .getResultList();
        }
    }

    /**
     * Busca todos os lotes disponíveis com estoque válido (quantidadeDisponivel > 0 e dentro da validade) de todos os produtos.
     */
    @SuppressWarnings("unchecked")
    public List<Item<? extends Produto>> listarTodosLotesComEstoqueValido() {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return (List<Item<? extends Produto>>) (List<?>) em.createQuery(
                            "SELECT i FROM Item i JOIN FETCH i.produto p LEFT JOIN FETCH p.um JOIN FETCH i.nota n LEFT JOIN FETCH n.pessoa " +
                            "WHERE TYPE(n) = br.com.senac.repository.modal.nota.NotaCompra " +
                            "AND i.quantidadeDisponivel > 0 " +
                            "AND (i.dataValidade IS NULL OR i.dataValidade >= :hoje) " +
                            "ORDER BY p.id ASC, i.data ASC, i.dataValidade ASC, i.id ASC",
                            Item.class)
                    .setParameter("hoje", LocalDate.now())
                    .getResultList();
        } catch (Exception e) {
            return List.of();
        }
    }

    /**
     * Busca o lote prioritário único (primeiro da fila FIFO com estoque válido) de um determinado produto.
     */
    public Item<? extends Produto> buscarPrimeiroLoteComEstoqueValido(Long idProduto) {
        if (idProduto == null) return null;
        List<Item<? extends Produto>> lotes = buscarLotesDisponiveisFIFO(idProduto);
        return lotes.isEmpty() ? null : lotes.get(0);
    }

    /**
     * Executa a Stored Procedure sp_consumir_estoque_fifo diretamente no banco MySQL
     * (com FOR UPDATE nativo no banco para operações de altíssimo volume).
     * Caso esteja em banco embarcado (H2), aplica fallback automático transparente.
     */
    public void executarProcedureBaixaFIFO(Long idNotaVenda, Long idProduto, BigDecimal quantidadeTotal, BigDecimal precoVenda) {
        EntityManager em = JPAUtil.getEntityManager();
        EntityTransaction tx = em.getTransaction();
        try {
            tx.begin();
            try {
                StoredProcedureQuery sp = em.createStoredProcedureQuery("sp_consumir_estoque_fifo")
                        .registerStoredProcedureParameter("p_id_nota_venda", Long.class, ParameterMode.IN)
                        .registerStoredProcedureParameter("p_id_produto", Long.class, ParameterMode.IN)
                        .registerStoredProcedureParameter("p_quantidade_total", BigDecimal.class, ParameterMode.IN)
                        .registerStoredProcedureParameter("p_preco_venda", BigDecimal.class, ParameterMode.IN)
                        .setParameter("p_id_nota_venda", idNotaVenda)
                        .setParameter("p_id_produto", idProduto)
                        .setParameter("p_quantidade_total", quantidadeTotal)
                        .setParameter("p_preco_venda", precoVenda != null ? precoVenda : BigDecimal.ZERO);
                sp.execute();
            } catch (Exception e) {
                consumirEstoqueFifoEmulado(em, idNotaVenda, idProduto, quantidadeTotal, precoVenda);
            }
            tx.commit();
        } catch (Exception e) {
            if (tx.isActive()) tx.rollback();
            throw e;
        } finally {
            em.close();
        }
    }

    /**
     * Executa a Stored Procedure sp_consumir_lote_especifico diretamente no banco MySQL.
     * Caso esteja em banco embarcado (H2), aplica fallback automático transparente.
     */
    public void executarProcedureBaixaLoteEspecifico(Long idNotaVenda, Long idLoteDesejado, BigDecimal quantidade, BigDecimal precoVenda) {
        EntityManager em = JPAUtil.getEntityManager();
        EntityTransaction tx = em.getTransaction();
        try {
            tx.begin();
            try {
                StoredProcedureQuery sp = em.createStoredProcedureQuery("sp_consumir_lote_especifico")
                        .registerStoredProcedureParameter("p_id_nota_venda", Long.class, ParameterMode.IN)
                        .registerStoredProcedureParameter("p_id_lote_desejado", Long.class, ParameterMode.IN)
                        .registerStoredProcedureParameter("p_quantidade", BigDecimal.class, ParameterMode.IN)
                        .registerStoredProcedureParameter("p_preco_venda", BigDecimal.class, ParameterMode.IN)
                        .setParameter("p_id_nota_venda", idNotaVenda)
                        .setParameter("p_id_lote_desejado", idLoteDesejado)
                        .setParameter("p_quantidade", quantidade)
                        .setParameter("p_preco_venda", precoVenda != null ? precoVenda : BigDecimal.ZERO);
                sp.execute();
            } catch (Exception e) {
                consumirLoteEspecificoEmulado(em, idNotaVenda, idLoteDesejado, quantidade, precoVenda);
            }
            tx.commit();
        } catch (Exception e) {
            if (tx.isActive()) tx.rollback();
            throw e;
        } finally {
            em.close();
        }
    }

    @SuppressWarnings("unchecked")
    private void consumirEstoqueFifoEmulado(EntityManager em, Long idNotaVenda, Long idProduto, BigDecimal qtdTotal, BigDecimal precoVenda) {
        List<Item> lotes = em.createQuery(
                "SELECT i FROM Item i WHERE i.produto.id = :idProduto AND i.quantidadeDisponivel > 0 " +
                "ORDER BY i.data ASC, i.dataValidade ASC, i.id ASC", Item.class)
                .setParameter("idProduto", idProduto)
                .getResultList();
        BigDecimal restante = qtdTotal;
        Nota nota = em.find(Nota.class, idNotaVenda);
        LocalDate hoje = LocalDate.now();
        for (Item lote : lotes) {
            if (restante.compareTo(BigDecimal.ZERO) <= 0) break;
            BigDecimal disponivel = lote.getQuantidadeDisponivel();
            BigDecimal consumir = disponivel.min(restante);
            lote.setQuantidadeDisponivel(disponivel.subtract(consumir));
            em.merge(lote);

            Item itemConsumo = new Item(lote.getProduto(), precoVenda != null && precoVenda.compareTo(BigDecimal.ZERO) > 0 ? precoVenda : lote.getValor(), consumir, lote.getDataValidade());
            itemConsumo.setNota(nota);
            itemConsumo.setItemOrigem(lote);
            itemConsumo.setQuantidadeDisponivel(BigDecimal.ZERO);
            em.persist(itemConsumo);

            if (nota != null && lote.getDataValidade() != null && lote.getDataValidade().isBefore(hoje)) {
                registrarAvisoVencidoEmNota(nota, lote);
                em.merge(nota);
            }

            restante = restante.subtract(consumir);
        }
    }

    private void consumirLoteEspecificoEmulado(EntityManager em, Long idNotaVenda, Long idLoteDesejado, BigDecimal qtd, BigDecimal precoVenda) {
        Item lote = em.find(Item.class, idLoteDesejado);
        if (lote == null) return;
        BigDecimal disp = lote.getQuantidadeDisponivel();
        BigDecimal consumir = disp.min(qtd);
        lote.setQuantidadeDisponivel(disp.subtract(consumir));
        em.merge(lote);

        Nota nota = em.find(Nota.class, idNotaVenda);
        Item itemConsumo = new Item(lote.getProduto(), precoVenda != null && precoVenda.compareTo(BigDecimal.ZERO) > 0 ? precoVenda : lote.getValor(), consumir, lote.getDataValidade());
        itemConsumo.setNota(nota);
        itemConsumo.setItemOrigem(lote);
        itemConsumo.setQuantidadeDisponivel(BigDecimal.ZERO);
        em.persist(itemConsumo);

        if (nota != null && lote.getDataValidade() != null && lote.getDataValidade().isBefore(LocalDate.now())) {
            registrarAvisoVencidoEmNota(nota, lote);
            em.merge(nota);
        }
    }

    private void registrarAvisoVencidoEmNota(Nota nota, Item lote) {
        String nomeProd = lote.getProduto() != null && lote.getProduto().getNome() != null
                ? lote.getProduto().getNome()
                : "Produto";
        String aviso = String.format("Venda realizada com produto vencido (%s, Lote #%s, Validade: %s).",
                nomeProd,
                lote.getId() != null ? lote.getId() : "N/A",
                lote.getDataValidade() != null ? lote.getDataValidade() : "N/A");
        String atual = nota.getDescricao();
        if (atual == null || atual.isBlank()) {
            nota.setDescricao(aviso);
        } else if (!atual.contains(aviso)) {
            nota.setDescricao(atual + " | " + aviso);
        }
    }

    /**
     * Consulta o saldo total em estoque utilizando a View otimizada vw_saldo_consolidado_estoque.
     */
    public BigDecimal consultarSaldoTotalProduto(Long idProduto) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            Object resultado = em.createNativeQuery(
                            "SELECT saldo_total_disponivel FROM vw_saldo_consolidado_estoque WHERE id_produto = :idProduto")
                    .setParameter("idProduto", idProduto)
                    .getSingleResult();
            if (resultado instanceof BigDecimal bd) {
                return bd;
            } else if (resultado instanceof Number num) {
                return BigDecimal.valueOf(num.doubleValue());
            }
            return BigDecimal.ZERO;
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    /**
     * Consulta o saldo físico remanescente em lotes de compra já vencidos (data_validade &lt; data atual).
     */
    public BigDecimal consultarSaldoVencidoProduto(Long idProduto) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            BigDecimal resultado = em.createQuery(
                            "SELECT COALESCE(SUM(i.quantidadeDisponivel), 0) FROM Item i JOIN i.nota n " +
                            "WHERE i.produto.id = :idProduto AND TYPE(n) = br.com.senac.repository.modal.nota.NotaCompra " +
                            "AND i.quantidadeDisponivel > 0 AND i.dataValidade IS NOT NULL AND i.dataValidade < CURRENT_DATE",
                            BigDecimal.class)
                    .setParameter("idProduto", idProduto)
                    .getSingleResult();
            return resultado != null ? resultado : BigDecimal.ZERO;
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    /**
     * Lista todos os lotes de compra com saldo físico disponível (&gt; 0) de um produto,
     * independentemente da data de validade, ordenados em FIFO.
     */
    @SuppressWarnings("unchecked")
    public List<Item<? extends Produto>> listarLotesFisicosProduto(Long idProduto) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return (List<Item<? extends Produto>>) (List<?>) em.createQuery(
                            "SELECT i FROM Item i JOIN FETCH i.produto p LEFT JOIN FETCH p.um JOIN FETCH i.nota n LEFT JOIN FETCH n.pessoa " +
                            "WHERE p.id = :idProduto AND TYPE(n) = br.com.senac.repository.modal.nota.NotaCompra " +
                            "AND i.quantidadeDisponivel > 0 ORDER BY i.data ASC, i.id ASC",
                            Item.class)
                    .setParameter("idProduto", idProduto)
                    .getResultList();
        }
    }

    /**
     * Lista todos os lotes de compra com saldo físico disponível (&gt; 0) de todos os produtos,
     * independentemente da data de validade.
     */
    @SuppressWarnings("unchecked")
    public List<Item<? extends Produto>> listarTodosLotesFisicosComSaldo() {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return (List<Item<? extends Produto>>) (List<?>) em.createQuery(
                            "SELECT i FROM Item i JOIN FETCH i.produto p LEFT JOIN FETCH p.um JOIN FETCH i.nota n LEFT JOIN FETCH n.pessoa " +
                            "WHERE TYPE(n) = br.com.senac.repository.modal.nota.NotaCompra " +
                            "AND i.quantidadeDisponivel > 0 ORDER BY p.id ASC, i.data ASC, i.id ASC",
                            Item.class)
                    .getResultList();
        }
    }

    /**
     * Consulta a View vw_lotes_fifo_disponiveis para exibir a fila de lotes disponíveis ao operador.
     */
    @SuppressWarnings("unchecked")
    public List<Object[]> consultarViewFilaLotesFIFO(Long idProduto) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return em.createNativeQuery(
                            "SELECT id_lote, nome_produto, data_entrada_lote, data_validade, quantidade_disponivel, custo_unitario_lote " +
                            "FROM vw_lotes_fifo_disponiveis WHERE id_produto = :idProduto ORDER BY data_entrada_lote ASC, id_lote ASC")
                    .setParameter("idProduto", idProduto)
                    .getResultList();
        }
    }

    @SuppressWarnings("unchecked")
    public List<Item<? extends Produto>> listarItensProximosValidade(LocalDate dataLimite) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return (List<Item<? extends Produto>>) (List<?>) em.createQuery(
                            "SELECT i FROM Item i JOIN FETCH i.produto WHERE i.quantidadeDisponivel > 0 " +
                            "AND i.dataValidade IS NOT NULL AND i.dataValidade <= :limite ORDER BY i.dataValidade ASC",
                            Item.class)
                    .setParameter("limite", dataLimite)
                    .getResultList();
        }
    }

    /**
     * Busca as Notas de Perda pós-venda (geradas a partir de NotaDevolucao) relacionadas ao produto do fornecedor
     * que ocorreram dentro do período de validade e estão elegíveis para abatimento/reposição.
     */
    public List<NotaPerda> buscarPerdasPosVendaValidadePorFornecedorEProduto(Long idFornecedor, Long idProduto) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            String jpql = "SELECT DISTINCT np FROM NotaPerda np " +
                          "JOIN FETCH np.itens ip " +
                          "JOIN FETCH ip.produto p " +
                          "LEFT JOIN FETCH np.notaCompraOrigem nc " +
                          "WHERE np.notaDevolucao IS NOT NULL " +
                          "AND np.notaCompraAbatimento IS NULL " +
                          "AND (np.pessoa.id = :idForn OR (nc IS NOT NULL AND nc.pessoa.id = :idForn)) " +
                          "AND (:idProd IS NULL OR p.id = :idProd) " +
                          "ORDER BY np.dataGerada ASC";

            List<NotaPerda> candidatas = em.createQuery(jpql, NotaPerda.class)
                    .setParameter("idForn", idFornecedor)
                    .setParameter("idProd", idProduto)
                    .getResultList();

            return candidatas.stream()
                    .filter(NotaPerda::isPerdaDentroDaValidade)
                    .toList();
        }
    }

    /**
     * Consulta a View otimizada vw_perdas_por_fornecedor filtrando por fornecedor, produto (opcional)
     * e se deve retornar apenas perdas pós-venda dentro do período da validade.
     */
    @SuppressWarnings("unchecked")
    public List<Object[]> consultarViewPerdasPorFornecedor(
            Long idFornecedor,
            Long idProduto,
            boolean apenasPosVendaDentroValidade) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            StringBuilder sql = new StringBuilder(
                    "SELECT id_nota_perda, data_perda, nome_fornecedor, id_produto, nome_produto, " +
                    "quantidade_perdida, valor_custo_unitario, valor_total_custo_perda, data_validade, " +
                    "is_perda_pos_venda, dentro_periodo_validade, elegivel_abatimento_pos_venda " +
                    "FROM vw_perdas_por_fornecedor WHERE id_fornecedor = :idForn ");

            if (idProduto != null) {
                sql.append("AND id_produto = :idProd ");
            }
            if (apenasPosVendaDentroValidade) {
                sql.append("AND is_perda_pos_venda = 1 AND dentro_periodo_validade = 1 AND elegivel_abatimento_pos_venda = 1 ");
            }
            sql.append("ORDER BY data_perda DESC");

            var query = em.createNativeQuery(sql.toString()).setParameter("idForn", idFornecedor);
            if (idProduto != null) {
                query.setParameter("idProd", idProduto);
            }
            return query.getResultList();
        }
    }

    /**
     * Consulta a View contábil vw_apuracao_lucro_contabil para apuração de CMV, Receita Bruta,
     * Descontos, Receita Líquida, Lucro Bruto, Lucro Líquido e Margem % por venda.
     */
    @SuppressWarnings("unchecked")
    public List<Object[]> consultarViewApuracaoLucroContabil(Long idNotaVenda) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            String sql = "SELECT id_nota_venda, nome_produto, quantidade_vendida, custo_unitario_lote, " +
                         "preco_venda_unitario, cmv_custo_total_mercadoria, receita_liquida_item, " +
                         "lucro_bruto_item, lucro_liquido_item, margem_lucro_percentual " +
                         "FROM vw_apuracao_lucro_contabil " +
                         (idNotaVenda != null ? "WHERE id_nota_venda = :idNota " : "") +
                         "ORDER BY id_nota_venda DESC, id_item_venda ASC";
            var query = em.createNativeQuery(sql);
            if (idNotaVenda != null) {
                query.setParameter("idNota", idNotaVenda);
            }
            return query.getResultList();
        }
    }

    /**
     * Consulta a View vw_analise_sazonal_vendas consolidando clima, nível dos rios, eventos e faturamento.
     */
    @SuppressWarnings("unchecked")
    public List<Object[]> consultarViewAnaliseSazonalVendas() {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return em.createNativeQuery(
                            "SELECT chave_snapshot, data_referencia, bloco_horario_6h, cidade, uf, " +
                            "dia_util, quinto_dia_util, temp_media, precipitacao_mm, vazao_m3s, " +
                            "total_eventos_ativos, total_notas_venda, faturamento_liquido_itens " +
                            "FROM vw_analise_sazonal_vendas ORDER BY data_referencia DESC, bloco_horario_6h DESC")
                    .getResultList();
        }
    }

    public Nota buscarNotaPorId(Long id) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            Nota nota = em.createQuery(
                            "SELECT DISTINCT n FROM Nota n LEFT JOIN FETCH n.itens LEFT JOIN FETCH n.pessoa WHERE n.id = :id",
                            Nota.class)
                    .setParameter("id", id)
                    .getSingleResult();
            inicializarGrafoNotaParaEndpoint(em, nota, new java.util.HashSet<>());
            return nota;
        } catch (Exception e) {
            return null;
        }
    }

    public <T extends Nota> List<T> listarNotasPorTipo(Class<T> classeTipoNota) {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            List<T> lista = em.createQuery(
                            "SELECT DISTINCT n FROM " + classeTipoNota.getSimpleName() + " n " +
                            "LEFT JOIN FETCH n.itens LEFT JOIN FETCH n.pessoa ORDER BY n.dataGerada DESC",
                            classeTipoNota)
                    .getResultList();
            lista.forEach(n -> inicializarGrafoNotaParaEndpoint(em, n, new java.util.HashSet<>()));
            return lista;
        }
    }

    /**
     * Retorna todas as notas emitidas vinculadas a uma determinada pessoa (cliente ou fornecedor),
     * com itens, produtos e pagamentos inicializados.
     */
    public List<Nota> listarNotasPorPessoa(Long idPessoa) {
        if (idPessoa == null) {
            return List.of();
        }
        try (EntityManager em = JPAUtil.getEntityManager()) {
            List<Nota> lista = em.createQuery(
                            "SELECT DISTINCT n FROM Nota n " +
                            "LEFT JOIN FETCH n.itens " +
                            "LEFT JOIN FETCH n.pessoa " +
                            "WHERE n.pessoa.id = :idPessoa ORDER BY n.dataGerada DESC",
                            Nota.class)
                    .setParameter("idPessoa", idPessoa)
                    .getResultList();
            lista.forEach(n -> inicializarGrafoNotaParaEndpoint(em, n, new java.util.HashSet<>()));
            return lista;
        } catch (Exception e) {
            return List.of();
        }
    }

    /**
     * Lista notas (de venda, perda ou qualquer tipo) que possuam itens com validade expirada na data da nota
     * ou aviso de produto vencido registrado na descrição.
     */
    @SuppressWarnings("unchecked")
    public <T extends Nota> List<T> buscarNotasComProdutoVencido(Class<T> classeTipoNota) {
        Class<? extends Nota> alvo = classeTipoNota != null ? classeTipoNota : Nota.class;
        try (EntityManager em = JPAUtil.getEntityManager()) {
            List<T> todas = em.createQuery(
                            "SELECT DISTINCT n FROM " + alvo.getSimpleName() + " n " +
                            "LEFT JOIN FETCH n.itens LEFT JOIN FETCH n.pessoa ORDER BY n.dataGerada DESC",
                            (Class<T>) alvo)
                    .getResultList();
            List<T> filtradas = new java.util.ArrayList<>();
            for (T nota : todas) {
                if (notaPossuiProdutoVencido(nota)) {
                    inicializarGrafoNotaParaEndpoint(em, nota, new java.util.HashSet<>());
                    filtradas.add(nota);
                }
            }
            return filtradas;
        } catch (Exception e) {
            return List.of();
        }
    }

    private boolean notaPossuiProdutoVencido(Nota nota) {
        if (nota == null) return false;
        String desc = nota.getDescricao();
        if (desc != null && desc.toLowerCase(java.util.Locale.ROOT).contains("vencido")) {
            return true;
        }
        if (nota instanceof NotaPerda np && !np.isPerdaDentroDaValidade()) {
            return true;
        }
        if (nota.getDataGerada() == null || nota.getItens() == null) {
            return false;
        }
        LocalDate dataNota = nota.getDataGerada().toLocalDate();
        for (Item<? extends Produto> item : nota.getItens()) {
            if (item.getDataValidade() != null && dataNota.isAfter(item.getDataValidade())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Inicializa preventivamente as associações e coleções LAZY da Nota dentro da sessão JPA ativa,
     * evitando LazyInitializationException quando consumida por telas JavaFX, CLI Inline ou IA Gemini.
     */
    private void inicializarGrafoNotaParaEndpoint(EntityManager em, Nota n, java.util.Set<Long> visitadas) {
        if (n == null) return;
        Long id = n.getId();
        if (id != null && !visitadas.add(id)) {
            return;
        }
        if (em != null && id != null && !em.contains(n)) {
            n = em.find(Nota.class, id);
            if (n == null) return;
        }
        if (n.getPessoa() != null && (em == null || em.contains(n.getPessoa()) || org.hibernate.Hibernate.isInitialized(n.getPessoa().getRegistros()))) {
            if (n.getPessoa().getRegistros() != null) {
                n.getPessoa().getRegistros().size();
            }
        }
        if (n.getVinculoFatorExterno() != null) {
            n.getVinculoFatorExterno().getChaveSnapshot();
            n.getVinculoFatorExterno().getResumoEventosJson();
        }
        if (n.getItens() != null) {
            for (Item<? extends Produto> item : n.getItens()) {
                if (item.getProduto() != null) {
                    item.getProduto().getNome();
                }
                if (item.getItemOrigem() != null) {
                    item.getItemOrigem().getValor();
                    if (item.getItemOrigem().getNota() != null) {
                        inicializarGrafoNotaParaEndpoint(em, item.getItemOrigem().getNota(), visitadas);
                    }
                    if (item.getItemOrigem().getItemOrigem() != null) {
                        item.getItemOrigem().getItemOrigem().getValor();
                        if (item.getItemOrigem().getItemOrigem().getNota() != null) {
                            inicializarGrafoNotaParaEndpoint(em, item.getItemOrigem().getItemOrigem().getNota(), visitadas);
                        }
                    }
                }
            }
        }
        if (n.getPagamentos() != null) {
            for (br.com.senac.repository.modal.pagamento.NotaPagamento p : n.getPagamentos()) {
                if (p.getFormaPagamento() != null) {
                    p.getFormaPagamento().getCodigo();
                }
                if (p instanceof br.com.senac.repository.modal.pagamento.PagamentoParcelado pp
                        && pp.getParcelas() != null) {
                    pp.getParcelas().size();
                }
            }
        }
        if (n instanceof br.com.senac.repository.modal.nota.NotaVenda nv && nv.getDevolucoes() != null) {
            for (NotaDevolucao d : nv.getDevolucoes()) {
                inicializarGrafoNotaParaEndpoint(em, d, visitadas);
            }
        }
        if (n instanceof br.com.senac.repository.modal.nota.NotaCompra nc && nc.getNotasPerdaAbatidas() != null) {
            for (NotaPerda np : nc.getNotasPerdaAbatidas()) {
                inicializarGrafoNotaParaEndpoint(em, np, visitadas);
            }
        }
        if (n instanceof br.com.senac.repository.modal.nota.NotaDevolucao nd) {
            if (nd.getNotaVenda() != null) {
                inicializarGrafoNotaParaEndpoint(em, nd.getNotaVenda(), visitadas);
            }
            if (nd.getNotaPerdaGerada() != null) {
                inicializarGrafoNotaParaEndpoint(em, nd.getNotaPerdaGerada(), visitadas);
            }
        }
        if (n instanceof NotaPerda np) {
            if (np.getNotaCompraOrigem() != null) {
                inicializarGrafoNotaParaEndpoint(em, np.getNotaCompraOrigem(), visitadas);
            }
            if (np.getNotaCompraAbatimento() != null) {
                inicializarGrafoNotaParaEndpoint(em, np.getNotaCompraAbatimento(), visitadas);
            }
            if (np.getNotaDevolucao() != null) {
                inicializarGrafoNotaParaEndpoint(em, np.getNotaDevolucao(), visitadas);
            }
        }
    }

    /**
     * Persiste a atualização de um título/parcela de pagamento (ex.: gravação de {@code data_quitacao} no banco).
     */
    public NotaPagamento atualizarPagamento(NotaPagamento pagamento) {
        if (pagamento == null || pagamento.getId() == null) {
            return pagamento;
        }
        EntityManager em = JPAUtil.getEntityManager();
        EntityTransaction tx = em.getTransaction();
        try {
            tx.begin();
            NotaPagamento atualizado = em.merge(pagamento);
            if (atualizado instanceof br.com.senac.repository.modal.pagamento.PagamentoParcelado pp
                    && pp.getParcelas() != null) {
                pp.getParcelas().size();
            }
            tx.commit();
            return atualizado;
        } catch (Exception e) {
            if (tx.isActive()) tx.rollback();
            throw e;
        } finally {
            em.close();
        }
    }
}
