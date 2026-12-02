package br.com.senac.integracao.ia;

import br.com.senac.controller.RespostaEndpoint;
import br.com.senac.controller.RotaSistema;
import br.com.senac.controller.RoteadorController;
import br.com.senac.integracao.gemini.GeminiToolRegistry;
import br.com.senac.integracao.ia.validacao.LeitorParametros;
import br.com.senac.integracao.ia.validacao.RegistroValidadores;
import br.com.senac.integracao.ia.validacao.ResultadoValidacao;
import br.com.senac.integracao.ia.validacao.ValidadorExecucao;
import br.com.senac.integracao.ia.validacao.ValidadorLoteBandeja;
import br.com.senac.repository.dao.PadraoDAO;
import br.com.senac.repository.modal.nota.Nota;
import br.com.senac.repository.modal.pessoa.Pessoa;
import br.com.senac.repository.modal.produto.Produto;
import br.com.senac.repository.modal.produto.Um;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bandeja de Operações e Contexto do Usuário (Sessão).
 * Acumula instruções operacionais validadas ou com dados parciais ao longo do diálogo,
 * permitindo confirmação e execução conjunta em lote (batch) de todas as operações validadas,
 * fechando a janela de contexto limpa após a execução ou descarte.
 */
public class BandejaOperacoesContexto {

    private final String idSessao;
    private final List<ItemBandeja> itens = new CopyOnWriteArrayList<>();
    private final AtomicInteger sequencial = new AtomicInteger(1);
    private final LocalDateTime dataAberturaJanela;
    private volatile boolean janelaAberta;
    private volatile RoteadorController roteadorValidacao;

    public BandejaOperacoesContexto(String idSessao) {
        this.idSessao = idSessao != null ? idSessao : "default";
        this.dataAberturaJanela = LocalDateTime.now();
        this.janelaAberta = true;
    }

    public void vincularRoteadorValidacao(RoteadorController roteador) {
        if (roteador != null) {
            this.roteadorValidacao = roteador;
        }
    }

    public ValidadorLoteBandeja.RelatorioValidacaoLote validarLote() {
        return validarLote(this.roteadorValidacao);
    }

    public ValidadorLoteBandeja.RelatorioValidacaoLote validarLote(RoteadorController roteador) {
        if (roteador != null) {
            this.roteadorValidacao = roteador;
        }
        return ValidadorLoteBandeja.validar(this, this.roteadorValidacao);
    }

    public String getIdSessao() {
        return idSessao;
    }

    public LocalDateTime getDataAberturaJanela() {
        return dataAberturaJanela;
    }

    public boolean isJanelaAberta() {
        return janelaAberta;
    }

    public List<ItemBandeja> getItens() {
        return Collections.unmodifiableList(itens);
    }

    public List<ItemBandeja> getItensValidados() {
        return itens.stream().filter(ItemBandeja::isValido).toList();
    }

    public List<ItemBandeja> getItensPendentes() {
        return itens.stream().filter(ItemBandeja::isPendente).toList();
    }

    public boolean temItens() {
        return !itens.isEmpty();
    }

    public boolean temItensValidados() {
        return itens.stream().anyMatch(ItemBandeja::isValido);
    }

    public boolean temItensPendentes() {
        return itens.stream().anyMatch(ItemBandeja::isPendente);
    }

    public int totalItens() {
        return itens.size();
    }

    /**
     * Adiciona uma nova instrução ou atualiza uma instrução pendente compatível na bandeja.
     */
    public synchronized ItemBandeja adicionarOuAtualizar(RotaSistema rota, Map<String, Object> params, String descricaoAmigavel) {
        if (rota == RotaSistema.PRODUTO_UNIDADE_CADASTRAR && params != null && params.get("sigla") != null) {
            String siglaNova = String.valueOf(params.get("sigla")).trim().toUpperCase(Locale.ROOT);
            for (ItemBandeja existente : itens) {
                if (existente.getRota() == RotaSistema.PRODUTO_UNIDADE_CADASTRAR
                        && existente.getParametros() != null
                        && existente.getParametros().get("sigla") != null
                        && siglaNova.equalsIgnoreCase(String.valueOf(existente.getParametros().get("sigla")).trim())) {
                    List<String> falt = ManualInstrucoesIA.obrigatoriosFaltando(rota, params);
                    existente.mesclarParametros(params, falt);
                    if (descricaoAmigavel != null && !descricaoAmigavel.isBlank()) {
                        existente.setDescricaoAmigavel(descricaoAmigavel);
                    }
                    return existente;
                }
            }
        }
        // Procura se já existe um item pendente da mesma rota que possa ser complementado
        ItemBandeja pendenteCompativel = itens.stream()
                .filter(i -> i.isPendente() && i.getRota() == rota)
                .findFirst()
                .orElse(null);

        Map<String, Object> paramsMesclados = new LinkedHashMap<>();
        if (pendenteCompativel != null) {
            paramsMesclados.putAll(pendenteCompativel.getParametros());
        }
        if (params != null) {
            paramsMesclados.putAll(params);
        }

        List<String> faltantes = ManualInstrucoesIA.obrigatoriosFaltando(rota, paramsMesclados);

        if (pendenteCompativel != null) {
            pendenteCompativel.mesclarParametros(params, faltantes);
            if (descricaoAmigavel != null && !descricaoAmigavel.isBlank()) {
                pendenteCompativel.setDescricaoAmigavel(descricaoAmigavel);
            }
            return pendenteCompativel;
        }

        String id = "OP-" + sequencial.getAndIncrement();
        ItemBandeja novo = new ItemBandeja(id, rota, params, faltantes, descricaoAmigavel);
        itens.add(novo);
        registrarBloqueioRecursoNaBandeja(rota, novo.getParametros());
        return novo;
    }

    /**
     * Bloqueia preventivamente a informação/recurso (Produto, Pessoa, Nota, Lote, etc.) enquanto estiver na Bandeja de Contexto da IA,
     * impedindo mutações concorrentes conflitantes e protegendo a integridade dos dados.
     */
    private void registrarBloqueioRecursoNaBandeja(RotaSistema rota, Map<String, Object> params) {
        String chave = chaveBloqueio(rota, params);
        if (chave != null) {
            PadraoDAO.BLOQUEIOS_BANDEJA_IA.put(chave, new PadraoDAO.BloqueioBandejaInfo(
                    chave,
                    idSessao,
                    "Retido na Bandeja de Contexto da IA (" + rota.name() + ")",
                    LocalDateTime.now().plusMinutes(10)
            ));
        }
    }

    /** Monta a chave do recurso (ex.: {@code ProdutoDAO:10}) ou {@code null} se a instrução não aponta para um registro. */
    private String chaveBloqueio(RotaSistema rota, Map<String, Object> params) {
        if (rota == null || params == null || params.isEmpty()) return null;
        Object idAlvo = params.get("idProduto");
        String prefixo = "ProdutoDAO";
        if (idAlvo == null && params.containsKey("idPessoa")) {
            idAlvo = params.get("idPessoa");
            prefixo = "PessoaDAO";
        } else if (idAlvo == null && params.containsKey("idNota")) {
            idAlvo = params.get("idNota");
            prefixo = "NotaDAO";
        } else if (idAlvo == null && params.containsKey("idImagem")) {
            idAlvo = params.get("idImagem");
            prefixo = "ProdutoImagemDAO";
        }
        return idAlvo != null ? prefixo + ":" + idAlvo : null;
    }

    /**
     * Solta a trava do registro deste item para que a execução dele não seja barrada pela própria bandeja.
     * Usado na execução passo a passo; as travas dos itens que seguem abertos são reaplicadas depois
     * por {@link #reaplicarBloqueiosEmAberto()}.
     */
    public synchronized void liberarBloqueioParaExecucao(ItemBandeja item) {
        if (item == null) return;
        String chave = chaveBloqueio(item.getRota(), item.getParametros());
        if (chave != null) {
            PadraoDAO.BLOQUEIOS_BANDEJA_IA.remove(chave);
        }
    }

    /** Recoloca a trava de todos os itens que ainda não foram concluídos. */
    public synchronized void reaplicarBloqueiosEmAberto() {
        for (ItemBandeja it : itens) {
            if (!it.isConcluido()) {
                registrarBloqueioRecursoNaBandeja(it.getRota(), it.getParametros());
            }
        }
    }

    // ==================== NAVEGAÇÃO (cursor) ====================

    private volatile int cursor = 0;

    /** Posição atual (0-based) do cursor de navegação. */
    public int getCursor() {
        return Math.max(0, Math.min(cursor, Math.max(0, itens.size() - 1)));
    }

    /** Item apontado pelo cursor, ou {@code null} se a bandeja estiver vazia. */
    public synchronized ItemBandeja itemSobCursor() {
        return itens.isEmpty() ? null : itens.get(getCursor());
    }

    /** Move o cursor para a instrução seguinte (circular) e a devolve. */
    public synchronized ItemBandeja moverProximo() {
        if (itens.isEmpty()) return null;
        cursor = (getCursor() + 1) % itens.size();
        return itens.get(cursor);
    }

    /** Move o cursor para a instrução anterior (circular) e a devolve. */
    public synchronized ItemBandeja moverAnterior() {
        if (itens.isEmpty()) return null;
        cursor = (getCursor() - 1 + itens.size()) % itens.size();
        return itens.get(cursor);
    }

    /** Posiciona o cursor em uma instrução pelo ID (OP-2) ou índice (2). Devolve o item ou {@code null}. */
    public synchronized ItemBandeja irPara(String idOuIndice) {
        ItemBandeja alvo = buscarItemPorIdOuIndice(idOuIndice);
        if (alvo != null) {
            cursor = itens.indexOf(alvo);
        }
        return alvo;
    }

    /**
     * Próxima instrução pronta para executar, partindo do cursor e percorrendo a bandeja
     * de forma circular (ignora pendentes, puladas e já executadas).
     */
    public synchronized ItemBandeja proximaExecutavel() {
        int n = itens.size();
        for (int i = 0; i < n; i++) {
            ItemBandeja it = itens.get((getCursor() + i) % n);
            if (it.isValido()) {
                return it;
            }
        }
        return null;
    }

    /**
     * Instruções que ainda dependem de ação do usuário: prontas, com dados faltando, puladas
     * ou que falharam (podem ser corrigidas e executadas de novo).
     */
    public synchronized List<ItemBandeja> itensEmAberto() {
        return itens.stream()
                .filter(i -> i.isValido() || i.isPendente() || i.isPulado()
                        || i.getStatus() == ItemBandeja.StatusItem.FALHA_EXECUCAO)
                .toList();
    }

    /**
     * Tenta aplicar novos dados em um item que esteja pendente de parâmetros.
     */
    public synchronized boolean complementarItemPendente(Map<String, Object> dadosNovos) {
        ItemBandeja pendente = itens.stream().filter(ItemBandeja::isPendente).findFirst().orElse(null);
        if (pendente == null || dadosNovos == null || dadosNovos.isEmpty()) {
            return false;
        }
        Map<String, Object> paramsMesclados = new LinkedHashMap<>(pendente.getParametros());
        paramsMesclados.putAll(dadosNovos);
        List<String> faltantes = ManualInstrucoesIA.obrigatoriosFaltando(pendente.getRota(), paramsMesclados);
        pendente.mesclarParametros(dadosNovos, faltantes);
        return true;
    }

    /**
     * Executa todas as operações com status VALIDADO na bandeja através do RoteadorController.
     */
    public synchronized RelatorioExecucaoBandeja executarTodasValidadas(RoteadorController roteador) {
        PadraoDAO.desbloquearTodosDaSessao(idSessao);
        List<ItemBandeja> validados = getItensValidados();
        List<RelatorioExecucaoBandeja.ItemExecutado> detalhes = new ArrayList<>();
        Map<String, Long> idsCriadosPorItem = new LinkedHashMap<>();
        java.util.Set<String> jaExecutados = new java.util.HashSet<>();
        java.util.Set<String> emExecucao = new java.util.HashSet<>();
        Map<String, ItemBandeja> mapaValidados = new LinkedHashMap<>();
        for (ItemBandeja v : validados) {
            mapaValidados.put(v.getIdItem().toUpperCase(Locale.ROOT), v);
        }

        for (ItemBandeja item : validados) {
            executarItemComDependencias(item, roteador, mapaValidados, idsCriadosPorItem, jaExecutados, emExecucao, detalhes);
        }

        int sucessos = (int) detalhes.stream().filter(RelatorioExecucaoBandeja.ItemExecutado::sucesso).count();
        int falhas = detalhes.size() - sucessos;
        return new RelatorioExecucaoBandeja(validados.size(), sucessos, falhas, detalhes);
    }

    private void executarItemComDependencias(
            ItemBandeja item,
            RoteadorController roteador,
            Map<String, ItemBandeja> mapaValidados,
            Map<String, Long> idsCriadosPorItem,
            java.util.Set<String> jaExecutados,
            java.util.Set<String> emExecucao,
            List<RelatorioExecucaoBandeja.ItemExecutado> detalhes) {
        String idUpper = item.getIdItem().toUpperCase(Locale.ROOT);
        if (jaExecutados.contains(idUpper) || !emExecucao.add(idUpper)) {
            return;
        }
        try {
            // Executa antes eventuais sub-instruções referenciadas por "OP-N" (inclusive aninhadas em listas/mapas como itens)
            Set<String> refsDependentes = new LinkedHashSet<>();
            coletarReferenciasOp(item.getParametros(), refsDependentes);
            for (String ref : refsDependentes) {
                if (!ref.equals(idUpper)) {
                    ItemBandeja dep = mapaValidados.get(ref);
                    if (dep != null && !jaExecutados.contains(ref)) {
                        executarItemComDependencias(dep, roteador, mapaValidados, idsCriadosPorItem, jaExecutados, emExecucao, detalhes);
                    }
                }
            }

            // Resolve referências a sub-instruções já executadas no mesmo lote (ex.: idProdutoKit = "OP-1", idCliente = "OP-2")
            resolverReferenciasDinamicas(item, idsCriadosPorItem);

            // Se ainda houver referência "OP-N" não resolvida (porque a operação anterior falhou ou não existe), aborta com erro legível.
            Set<String> refsPendentes = new LinkedHashSet<>();
            coletarReferenciasOp(item.getParametros(), refsPendentes);
            if (!refsPendentes.isEmpty()) {
                String refFalha = refsPendentes.iterator().next();
                ItemBandeja dep = mapaValidados.get(refFalha);
                String detalheDep = (dep != null && dep.getMensagemErro() != null && !dep.getMensagemErro().isBlank())
                        ? dep.getMensagemErro()
                        : (dep != null ? "não gerou identificador para " + dep.getDescricaoAmigavel() : "operação não encontrada no lote");
                String msgErro = "Dependência " + refFalha + " não concluída: " + detalheDep;
                item.setMensagemErro(msgErro);
                detalhes.add(new RelatorioExecucaoBandeja.ItemExecutado(
                        item.getIdItem(), item.getRota().name(), item.getDescricaoAmigavel(),
                        false, msgErro, null, item.getParametros()));
                return;
            }

            // Se produtos/unidades referenciados por nome nesta operação estão na mesma bandeja, garante criação prévia.
            executarCadastrosPreviosDoLoteSeNecessario(item, mapaValidados, idsCriadosPorItem, jaExecutados, emExecucao, roteador, detalhes);

            // Se uma venda/compra foi enfileirada no mesmo lote que um cadastro de pessoa sem idCliente/idFornecedor explícito,
            // vincula automaticamente a pessoa recém-cadastrada no lote (evita cair em CONSUMIDOR FINAL por omissão da IA).
            vincularPessoaDoMesmoLoteSeOmitida(item, mapaValidados, idsCriadosPorItem, jaExecutados, emExecucao, roteador, detalhes);

            // Verifica dependências por nome/sigla que falharam em operações anteriores do mesmo lote.
            String erroDepPorNome = verificarDependenciaPorNomeOuSiglaFalhada(item, mapaValidados, jaExecutados);
            if (erroDepPorNome != null) {
                item.setMensagemErro(erroDepPorNome);
                detalhes.add(new RelatorioExecucaoBandeja.ItemExecutado(
                        item.getIdItem(), item.getRota().name(), item.getDescricaoAmigavel(),
                        false, erroDepPorNome, null, item.getParametros()));
                return;
            }

            // Pré-validação por rota (RegistroValidadores) antes de mutar o banco
            RegistroValidadores validadores = RegistroValidadores.padrao();
            Optional<ValidadorExecucao> validadorOpt = validadores.para(item.getRota());
            Map<String, Object> fotoAntes = Map.of();
            if (validadorOpt.isPresent()) {
                ValidadorExecucao validador = validadorOpt.get();
                fotoAntes = validador.capturarEstadoAntes(item, roteador);
                ResultadoValidacao pre = validador.antes(item, roteador);
                if (!pre.ok()) {
                    item.setMensagemErro(pre.mensagem());
                    detalhes.add(new RelatorioExecucaoBandeja.ItemExecutado(
                            item.getIdItem(),
                            item.getRota().name(),
                            item.getDescricaoAmigavel(),
                            false,
                            pre.mensagem(),
                            null,
                            item.getParametros()
                    ));
                    return;
                }
            }

            RespostaEndpoint<Object> resp = roteador.executarEndpoint(item.getRota(), item.getParametros());
            if (resp.sucesso()) {
                if (validadorOpt.isPresent()) {
                    ResultadoValidacao pos = validadorOpt.get().depois(item, resp.dados(), fotoAntes, roteador);
                    if (!pos.ok()) {
                        item.setMensagemErro(pos.mensagem());
                        detalhes.add(new RelatorioExecucaoBandeja.ItemExecutado(
                                item.getIdItem(),
                                item.getRota().name(),
                                item.getDescricaoAmigavel(),
                                false,
                                pos.mensagem(),
                                resp.dados(),
                                item.getParametros()
                        ));
                        return;
                    }
                }
                item.setResultadoExecucao(resp.dados());
                Long idGerado = extrairIdResultado(resp.dados());
                if (idGerado != null) {
                    idsCriadosPorItem.put(idUpper, idGerado);
                }
                detalhes.add(new RelatorioExecucaoBandeja.ItemExecutado(
                        item.getIdItem(),
                        item.getRota().name(),
                        item.getDescricaoAmigavel(),
                        true,
                        resp.mensagem() != null ? resp.mensagem() : "Executado com sucesso.",
                        resp.dados(),
                        item.getParametros()
                ));
            } else {
                item.setMensagemErro(resp.mensagem());
                detalhes.add(new RelatorioExecucaoBandeja.ItemExecutado(
                        item.getIdItem(),
                        item.getRota().name(),
                        item.getDescricaoAmigavel(),
                        false,
                        resp.mensagem() != null ? resp.mensagem() : "Falha na execução.",
                        null,
                        item.getParametros()
                ));
            }
        } catch (Exception e) {
            item.setMensagemErro(e.getMessage());
            detalhes.add(new RelatorioExecucaoBandeja.ItemExecutado(
                    item.getIdItem(),
                    item.getRota().name(),
                    item.getDescricaoAmigavel(),
                    false,
                    "Erro inesperado: " + e.getMessage(),
                    null,
                    item.getParametros()
            ));
        } finally {
            emExecucao.remove(idUpper);
            jaExecutados.add(idUpper);
        }
    }

    /**
     * Fecha e limpa a janela de contexto.
     */
    public synchronized void fecharJanela() {
        PadraoDAO.desbloquearTodosDaSessao(idSessao);
        itens.clear();
        janelaAberta = false;
    }

    /**
     * Busca uma instrução em memória de execução pelo ID (ex: "OP-1") ou pelo índice numérico 1-based (ex: "1").
     * Se idOuIndice for vazio/nulo, retorna a última instrução adicionada.
     */
    public synchronized ItemBandeja buscarItemPorIdOuIndice(String idOuIndice) {
        if (itens.isEmpty()) return null;
        if (idOuIndice == null || idOuIndice.isBlank()) {
            return itens.get(itens.size() - 1);
        }
        String chave = idOuIndice.trim().toUpperCase(Locale.ROOT);
        for (ItemBandeja item : itens) {
            if (item.getIdItem().equalsIgnoreCase(chave)) {
                return item;
            }
        }
        String apenasDigitos = chave.replace("OP-", "").replace("#", "").trim();
        try {
            int idx = Integer.parseInt(apenasDigitos);
            if (idx >= 1 && idx <= itens.size()) {
                return itens.get(idx - 1);
            }
        } catch (NumberFormatException ignored) {
        }
        return null;
    }

    /**
     * Remove uma instrução específica da bandeja pelo ID (ex: "OP-1" via close<OP-1>)
     * ou remove a última instrução caso nenhum ID seja especificado (close<>).
     */
    public synchronized ItemBandeja removerItemPorIdOuIndice(String idOuIndice) {
        ItemBandeja alvo = buscarItemPorIdOuIndice(idOuIndice);
        if (alvo != null) {
            itens.remove(alvo);
        }
        return alvo;
    }

    /**
     * Corrige automaticamente conflitos de unidade de medida no lote atual quando há uma criação
     * redundante de {@link Um} cujo nome ou sigla já existe no banco (ex.: tentar criar "PT/Pacote"
     * quando "PCT/Pacote" já existe), removendo o cadastro redundante sem renumerar os demais
     * {@code OP-N} e atualizando os produtos da bandeja que referenciam a sigla substituída.
     */
    public synchronized List<String> corrigirConflitosUnidadeNoLote(RoteadorController roteador) {
        if (roteador == null || itens.isEmpty()) {
            return List.of();
        }
        List<Um> unidadesExistentes = roteador.produtos().listarUnidadesMedida();
        if (unidadesExistentes == null || unidadesExistentes.isEmpty()) {
            return List.of();
        }

        List<String> correcoes = new ArrayList<>();
        Map<String, String> siglasSubstituidas = new LinkedHashMap<>();
        List<ItemBandeja> paraRemover = new ArrayList<>();

        for (ItemBandeja item : itens) {
            if (item.isConcluido() || item.isPulado()) {
                continue;
            }
            if (item.getRota() != RotaSistema.PRODUTO_UNIDADE_CADASTRAR) {
                continue;
            }
            String sigla = LeitorParametros.textoOuNulo(item.getParametros(), "sigla", "siglaAtual");
            String nome = LeitorParametros.textoOuNulo(item.getParametros(), "nome");
            Um conflito = null;
            for (Um um : unidadesExistentes) {
                if (sigla != null && um.getSigla() != null && um.getSigla().equalsIgnoreCase(sigla.trim())) {
                    conflito = um;
                    break;
                }
                if (nome != null && um.getNome() != null && um.getNome().equalsIgnoreCase(nome.trim())) {
                    conflito = um;
                    break;
                }
            }
            if (conflito != null && conflito.getSigla() != null) {
                paraRemover.add(item);
                String siglaBanco = conflito.getSigla().trim().toUpperCase(Locale.ROOT);
                if (sigla != null && !sigla.trim().equalsIgnoreCase(siglaBanco)) {
                    siglasSubstituidas.put(sigla.trim().toUpperCase(Locale.ROOT), siglaBanco);
                    correcoes.add("Removida " + item.getIdItem() + " (cadastro redundante de '" + sigla.trim()
                            + "' / " + (nome != null ? nome : conflito.getNome())
                            + "): o banco já possui '" + conflito.getNome() + "' com sigla '" + siglaBanco + "'.");
                } else {
                    correcoes.add("Removida " + item.getIdItem() + " (unidade '" + siglaBanco
                            + "' já está cadastrada no banco).");
                }
            }
        }

        if (!paraRemover.isEmpty()) {
            itens.removeAll(paraRemover);
        }

        if (!siglasSubstituidas.isEmpty()) {
            for (ItemBandeja item : itens) {
                if (item.isConcluido() || item.isPulado()) {
                    continue;
                }
                String siglaAtual = LeitorParametros.textoOuNulo(item.getParametros(), "siglaUm");
                if (siglaAtual == null) {
                    continue;
                }
                String siglaNova = siglasSubstituidas.get(siglaAtual.trim().toUpperCase(Locale.ROOT));
                if (siglaNova != null && !siglaNova.equalsIgnoreCase(siglaAtual)) {
                    item.getParametrosModificaveis().put("siglaUm", siglaNova);
                    String desc = item.getDescricaoAmigavel();
                    if (desc != null && !desc.isBlank()) {
                        item.setDescricaoAmigavel(desc.replace("(" + siglaAtual.trim(), "(" + siglaNova));
                    }
                    correcoes.add("Atualizada " + item.getIdItem() + " (" + item.getDescricaoAmigavel()
                            + "): unidade alterada de '" + siglaAtual.trim() + "' para '" + siglaNova + "'.");
                }
            }
        }
        return correcoes;
    }

    /**
     * Verifica se há um produto agendado para criação nesta mesma bandeja em memória de execução,
     * permitindo que instruções seguintes no mesmo bloco $$ referenciem o produto antes do commit no banco.
     */
    public synchronized boolean possuiProdutoEmEstagio(String nomeProduto) {
        if (nomeProduto == null || nomeProduto.isBlank()) return false;
        String alvo = nomeProduto.trim();
        for (ItemBandeja item : itens) {
            if (item.getRota() == RotaSistema.PRODUTO_FISICO_CADASTRAR
                    || item.getRota() == RotaSistema.PRODUTO_DIGITAL_CADASTRAR) {
                Object n = item.getParametros().get("nome");
                if (n != null && (n.toString().equalsIgnoreCase(alvo)
                        || br.com.senac.repository.dao.BuscaPalavrasParciaisUtil.calcularPontuacaoMatch(n.toString(), alvo) >= 400)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Verifica se há uma pessoa (cliente/fornecedor) agendada para criação nesta mesma bandeja em memória.
     */
    public synchronized boolean possuiPessoaEmEstagio(String nomePessoa) {
        if (nomePessoa == null || nomePessoa.isBlank()) return false;
        String alvo = nomePessoa.trim();
        for (ItemBandeja item : itens) {
            if (item.getRota() == RotaSistema.PESSOA_SIMPLES_CADASTRAR
                    || item.getRota() == RotaSistema.PESSOA_CLIENTE_PF_CADASTRAR
                    || item.getRota() == RotaSistema.PESSOA_CLIENTE_PJ_CADASTRAR
                    || item.getRota() == RotaSistema.PESSOA_FORNECEDOR_PF_CADASTRAR
                    || item.getRota() == RotaSistema.PESSOA_FORNECEDOR_PJ_CADASTRAR) {
                Object n = item.getParametros().get("nome");
                if (n == null) n = item.getParametros().get("razaoSocial");
                if (n != null && (n.toString().equalsIgnoreCase(alvo)
                        || br.com.senac.repository.dao.BuscaPalavrasParciaisUtil.calcularPontuacaoMatch(n.toString(), alvo) >= 400)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Formata visualmente o conteúdo da bandeja para exibição no console/UI sem poluição de markdown.
     */
    public String formatarVisualizacao() {
        if (itens.isEmpty()) {
            return "Bandeja de Contexto vazia (nenhuma instrução pendente).";
        }

        StringBuilder sb = new StringBuilder();
        int total = itens.size();
        long validados = itens.stream().filter(ItemBandeja::isValido).count();
        long pendentes = itens.stream().filter(ItemBandeja::isPendente).count();

        sb.append(String.format("BANDEJA DE CONTEXTO ATIVA (%d instrução%s: %d validada%s, %d pendente%s):\n",
                total, total > 1 ? "ões" : "",
                validados, validados > 1 ? "s" : "",
                pendentes, pendentes > 1 ? "s" : ""));

        ValidadorLoteBandeja.RelatorioValidacaoLote relatorioPre =
                roteadorValidacao != null ? ValidadorLoteBandeja.validar(this, roteadorValidacao) : null;

        for (int i = 0; i < itens.size(); i++) {
            ItemBandeja item = itens.get(i);
            String statusTxt = switch (item.getStatus()) {
                case VALIDADO -> "PRONTA";
                case PENDENTE_DADOS -> "FALTAM DADOS";
                case PULADO -> "PULADA";
                case EXECUTADO_SUCESSO -> "EXECUTADA";
                case FALHA_EXECUCAO -> "ERRO";
            };

            sb.append(String.format("  %d. [%s - %s] %s (%s)\n",
                    (i + 1), item.getIdItem(), statusTxt, item.getDescricaoAmigavel(), item.getRota().name()));

            if (item.isPendente() && !item.getCamposFaltantes().isEmpty()) {
                sb.append("     Faltam informar: ").append(item.getCamposFaltantes()).append("\n");
            } else if (relatorioPre != null) {
                String conflitoOp = relatorioPre.primeiroConflito(item.getIdItem());
                if (conflitoOp != null) {
                    sb.append("     [!] PRÉ-VALIDAÇÃO: ").append(conflitoOp).append("\n");
                }
            }
        }

        if (relatorioPre != null && !relatorioPre.todoValido()) {
            sb.append("\nATENÇÃO PRÉ-VALIDAÇÃO: ").append(relatorioPre.totalConflitos())
              .append(" operação(ões) possuem conflito ou dependência quebrada (marcadas com [!] acima).\n")
              .append("Corrija os itens antes de confirmar para evitar execução parcial ou falhas em cascata.\n");
        }

        if (pendentes > 0) {
            sb.append("\nInforme os dados que faltam acima para concluir.");
        } else if (validados > 0) {
            sb.append("\nVocê pode executar uma por vez: diga \"próxima\" ou \"executar OP-1\". ")
              .append("Para deixar uma para depois: \"pular OP-1\".\n")
              .append("Confirma a execução de todas? Digite SIM para salvar ou NÃO para cancelar.\n")
              .append("[BOTAO_CONFIRMAR:SIM] [BOTAO_CANCELAR:NAO]");
        }

        return sb.toString().trim();
    }

    private void vincularPessoaDoMesmoLoteSeOmitida(
            ItemBandeja item,
            Map<String, ItemBandeja> mapaValidados,
            Map<String, Long> idsCriadosPorItem,
            java.util.Set<String> jaExecutados,
            java.util.Set<String> emExecucao,
            RoteadorController roteador,
            List<RelatorioExecucaoBandeja.ItemExecutado> detalhes) {
        if (item.getRota() == null) return;
        String rotaNome = item.getRota().name();
        boolean ehVenda = rotaNome.startsWith("NOTA_VENDA_EMITIR_")
                && !rotaNome.equals("NOTA_VENDA_EMITIR_BALCAO_CLIENTE_PADRAO");
        boolean ehCompra = rotaNome.equals("NOTA_COMPRA_EMITIR");
        if (!ehVenda && !ehCompra) return;

        Map<String, Object> p = item.getParametrosModificaveis();
        String campoChave = ehVenda ? "idCliente" : "idFornecedor";
        String campoNome = ehVenda ? "nomeCliente" : "nomeFornecedor";
        boolean temPessoa = (p.get(campoChave) != null && !p.get(campoChave).toString().isBlank())
                || (p.get("idPessoa") != null && !p.get("idPessoa").toString().isBlank())
                || (p.get(campoNome) != null && !p.get(campoNome).toString().isBlank());
        if (temPessoa) return;

        ItemBandeja pessoaCadastro = null;
        for (ItemBandeja candidato : mapaValidados.values()) {
            if (candidato.getRota() == null) continue;
            String nomeRotaCand = candidato.getRota().name();
            if (!nomeRotaCand.startsWith("PESSOA_") || !nomeRotaCand.endsWith("_CADASTRAR")) continue;
            boolean compativelPapel = (ehCompra && nomeRotaCand.contains("FORNECEDOR"))
                    || (ehVenda && nomeRotaCand.contains("CLIENTE"));
            if (compativelPapel) {
                pessoaCadastro = candidato;
                break;
            }
            if (nomeRotaCand.equals("PESSOA_SIMPLES_CADASTRAR") && pessoaCadastro == null) {
                pessoaCadastro = candidato;
            }
        }
        if (pessoaCadastro == null) return;

        String depId = pessoaCadastro.getIdItem().toUpperCase(Locale.ROOT);
        if (!jaExecutados.contains(depId)) {
            executarItemComDependencias(pessoaCadastro, roteador, mapaValidados, idsCriadosPorItem, jaExecutados, emExecucao, detalhes);
        }
        Long idPessoaCriada = idsCriadosPorItem.get(depId);
        if (idPessoaCriada != null) {
            p.put(campoChave, idPessoaCriada);
        }
    }

    private void resolverReferenciasDinamicas(ItemBandeja item, Map<String, Long> idsCriados) {
        if (idsCriados == null || idsCriados.isEmpty()) return;
        resolverReferenciasEmMapa(item.getParametrosModificaveis(), idsCriados::get);
    }

    private void executarCadastrosPreviosDoLoteSeNecessario(
            ItemBandeja item,
            Map<String, ItemBandeja> mapaValidados,
            Map<String, Long> idsCriadosPorItem,
            java.util.Set<String> jaExecutados,
            java.util.Set<String> emExecucao,
            RoteadorController roteador,
            List<RelatorioExecucaoBandeja.ItemExecutado> detalhes) {
        if (item.getRota() == null || mapaValidados.isEmpty()) return;
        String idAtual = item.getIdItem().toUpperCase(Locale.ROOT);
        boolean precisaUnidade = item.getRota() == RotaSistema.PRODUTO_FISICO_CADASTRAR
                || item.getRota() == RotaSistema.PRODUTO_DIGITAL_CADASTRAR;
        boolean precisaProdutos = item.getRota() == RotaSistema.PRODUTO_KIT_ADICIONAR_COMPONENTE
                || item.getRota() == RotaSistema.NOTA_COMPRA_EMITIR
                || item.getRota().name().startsWith("NOTA_VENDA_EMITIR_");
        if (!precisaUnidade && !precisaProdutos) return;

        for (ItemBandeja candidato : mapaValidados.values()) {
            String depId = candidato.getIdItem().toUpperCase(Locale.ROOT);
            if (depId.equals(idAtual) || jaExecutados.contains(depId) || emExecucao.contains(depId)) continue;
            RotaSistema r = candidato.getRota();
            boolean ehDep = (precisaUnidade && r == RotaSistema.PRODUTO_UNIDADE_CADASTRAR)
                    || (precisaProdutos && (r == RotaSistema.PRODUTO_UNIDADE_CADASTRAR
                    || r == RotaSistema.PRODUTO_FISICO_CADASTRAR
                    || r == RotaSistema.PRODUTO_DIGITAL_CADASTRAR));
            if (ehDep) {
                executarItemComDependencias(candidato, roteador, mapaValidados, idsCriadosPorItem, jaExecutados, emExecucao, detalhes);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private String verificarDependenciaPorNomeOuSiglaFalhada(
            ItemBandeja item,
            Map<String, ItemBandeja> mapaValidados,
            Set<String> jaExecutados) {
        if (item == null || item.getRota() == null || mapaValidados.isEmpty()) return null;
        Map<String, Object> p = item.getParametros();
        String idAtual = item.getIdItem().toUpperCase(Locale.ROOT);

        if (item.getRota() == RotaSistema.PRODUTO_FISICO_CADASTRAR
                || item.getRota() == RotaSistema.PRODUTO_DIGITAL_CADASTRAR) {
            Object siglaObj = p.get("siglaUm");
            String sigla = (item.getRota() == RotaSistema.PRODUTO_DIGITAL_CADASTRAR) ? "UN"
                    : (siglaObj != null && !siglaObj.toString().isBlank() ? siglaObj.toString().trim() : "UN");
            for (ItemBandeja cand : mapaValidados.values()) {
                if (cand.getIdItem().equalsIgnoreCase(idAtual)) continue;
                if (cand.getRota() == RotaSistema.PRODUTO_UNIDADE_CADASTRAR
                        && jaExecutados.contains(cand.getIdItem().toUpperCase(Locale.ROOT))
                        && cand.getMensagemErro() != null) {
                    Object candSigla = cand.getParametros().get("sigla");
                    if (candSigla != null && candSigla.toString().trim().equalsIgnoreCase(sigla)) {
                        return "Dependência " + cand.getIdItem() + " (unidade \"" + sigla + "\") não concluída: " + cand.getMensagemErro();
                    }
                }
            }
        }

        if (item.getRota() == RotaSistema.PRODUTO_KIT_ADICIONAR_COMPONENTE) {
            String erroKit = buscarProdutoFalhadoNoLote(p.get("nomeKit"), idAtual, mapaValidados, jaExecutados);
            if (erroKit != null) return erroKit;
            String erroComp = buscarProdutoFalhadoNoLote(p.get("nomeComponente"), idAtual, mapaValidados, jaExecutados);
            if (erroComp != null) return erroComp;
        }

        if (item.getRota() == RotaSistema.NOTA_COMPRA_EMITIR
                || item.getRota().name().startsWith("NOTA_VENDA_EMITIR_")) {
            Object nomePessoa = item.getRota() == RotaSistema.NOTA_COMPRA_EMITIR
                    ? (p.get("nomeFornecedor") != null ? p.get("nomeFornecedor") : p.get("idFornecedor"))
                    : (p.get("nomeCliente") != null ? p.get("nomeCliente") : p.get("idCliente"));
            if (nomePessoa != null && !nomePessoa.toString().isBlank()) {
                String termo = nomePessoa.toString().trim();
                for (ItemBandeja cand : mapaValidados.values()) {
                    if (cand.getRota() == null || !cand.getRota().name().startsWith("PESSOA_")) continue;
                    if (!jaExecutados.contains(cand.getIdItem().toUpperCase(Locale.ROOT)) || cand.getMensagemErro() == null) continue;
                    Object nCand = cand.getParametros().get("nome");
                    if (nCand == null) nCand = cand.getParametros().get("razaoSocial");
                    if (nCand != null && nCand.toString().trim().equalsIgnoreCase(termo)) {
                        return "Dependência " + cand.getIdItem() + " (\"" + termo + "\") não concluída: " + cand.getMensagemErro();
                    }
                }
            }
            Object itensObj = p.get("itens");
            if (itensObj instanceof List<?> lista) {
                for (Object el : lista) {
                    if (el instanceof Map<?, ?> m) {
                        Object np = m.get("nomeProduto") != null ? m.get("nomeProduto") : m.get("nome");
                        String errItem = buscarProdutoFalhadoNoLote(np, idAtual, mapaValidados, jaExecutados);
                        if (errItem != null) return errItem;
                    }
                }
            }
        }
        return null;
    }

    private String buscarProdutoFalhadoNoLote(
            Object nomeProdutoObj,
            String idAtual,
            Map<String, ItemBandeja> mapaValidados,
            Set<String> jaExecutados) {
        if (nomeProdutoObj == null) return null;
        String nomeProd = nomeProdutoObj.toString().trim();
        if (nomeProd.isEmpty()) return null;
        for (ItemBandeja cand : mapaValidados.values()) {
            if (cand.getIdItem().equalsIgnoreCase(idAtual)) continue;
            if ((cand.getRota() == RotaSistema.PRODUTO_FISICO_CADASTRAR
                    || cand.getRota() == RotaSistema.PRODUTO_DIGITAL_CADASTRAR)
                    && jaExecutados.contains(cand.getIdItem().toUpperCase(Locale.ROOT))
                    && cand.getMensagemErro() != null) {
                Object candNome = cand.getParametros().get("nome");
                if (candNome != null && candNome.toString().trim().equalsIgnoreCase(nomeProd)) {
                    return "Dependência " + cand.getIdItem() + " (produto \"" + nomeProd + "\") não concluída: " + cand.getMensagemErro();
                }
            }
        }
        return null;
    }

    /**
     * Verifica se um texto representa uma referência simbólica de lote ({@code OP-N}).
     */
    public static boolean ehReferenciaOp(String texto) {
        if (texto == null) return false;
        String normalizado = texto.trim().toUpperCase(Locale.ROOT);
        if (!normalizado.startsWith("OP-") || normalizado.length() <= 3) return false;
        for (int i = 3; i < normalizado.length(); i++) {
            if (!Character.isDigit(normalizado.charAt(i))) return false;
        }
        return true;
    }

    /**
     * Coleta recursivamente referências {@code OP-N} em valores simples, mapas e listas de parâmetros.
     */
    public static void coletarReferenciasOp(Object valor, Set<String> destino) {
        if (valor == null || destino == null) return;
        if (valor instanceof String s) {
            if (ehReferenciaOp(s)) {
                destino.add(s.trim().toUpperCase(Locale.ROOT));
            }
        } else if (valor instanceof Map<?, ?> map) {
            for (Object v : map.values()) {
                coletarReferenciasOp(v, destino);
            }
        } else if (valor instanceof Iterable<?> it) {
            for (Object el : it) {
                coletarReferenciasOp(el, destino);
            }
        }
    }

    /**
     * Substitui recursivamente referências {@code OP-N} pelos IDs gerados, incluindo listas e mapas aninhados
     * (ex.: {@code itens: [{idProduto: "OP-3"}]}), copiando estruturas imutáveis quando necessário.
     */
    public static void resolverReferenciasEmMapa(
            Map<String, Object> mapa,
            java.util.function.Function<String, Long> resolvedor) {
        if (mapa == null || mapa.isEmpty() || resolvedor == null) return;
        for (Map.Entry<String, Object> entry : new ArrayList<>(mapa.entrySet())) {
            Object original = entry.getValue();
            Object resolvido = resolverValorRecursivo(original, resolvedor);
            if (resolvido != original) {
                entry.setValue(resolvido);
            }
        }
    }

    private static Object resolverValorRecursivo(
            Object valor,
            java.util.function.Function<String, Long> resolvedor) {
        if (valor instanceof String str) {
            if (ehReferenciaOp(str)) {
                Long id = resolvedor.apply(str.trim().toUpperCase(Locale.ROOT));
                if (id != null) {
                    return id;
                }
            }
            return valor;
        }
        if (valor instanceof Map<?, ?> map) {
            boolean alterado = false;
            Map<Object, Object> copia = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                Object origVal = e.getValue();
                Object novoVal = resolverValorRecursivo(origVal, resolvedor);
                if (novoVal != origVal) {
                    alterado = true;
                }
                copia.put(e.getKey(), novoVal);
            }
            return alterado ? copia : valor;
        }
        if (valor instanceof List<?> list) {
            boolean alterado = false;
            List<Object> copia = new ArrayList<>(list.size());
            for (Object el : list) {
                Object novoEl = resolverValorRecursivo(el, resolvedor);
                if (novoEl != el) {
                    alterado = true;
                }
                copia.add(novoEl);
            }
            return alterado ? copia : valor;
        }
        return valor;
    }

    private static Long extrairIdResultado(Object res) {
        if (res instanceof Produto prod) return prod.getId();
        if (res instanceof Nota nota) return nota.getId();
        if (res instanceof Pessoa pes) return pes.getId();
        if (res != null) {
            try {
                var m = res.getClass().getMethod("getId");
                Object id = m.invoke(res);
                if (id instanceof Long l) return l;
                if (id instanceof Number n) return n.longValue();
            } catch (Exception ignored) {}
        }
        return null;
    }
}
