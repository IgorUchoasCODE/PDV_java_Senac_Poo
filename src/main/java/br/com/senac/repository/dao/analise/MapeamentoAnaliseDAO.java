package br.com.senac.repository.dao.analise;

import br.com.senac.repository.dao.JPAUtil;
import br.com.senac.repository.modal.analise.MapeamentoConsumoCliente;
import br.com.senac.repository.modal.analise.MapeamentoEventoSazonal;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityTransaction;

import java.util.List;
import java.util.Optional;

/**
 * DAO para persistência dos mapeamentos de padrões de consumo de clientes e eventos sazonais.
 */
public class MapeamentoAnaliseDAO {

    public List<MapeamentoConsumoCliente> listarMapeamentosClientes() {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return em.createQuery(
                    "SELECT m FROM MapeamentoConsumoCliente m ORDER BY m.atualizadoEm DESC",
                    MapeamentoConsumoCliente.class
            ).getResultList();
        } catch (Exception e) {
            return List.of();
        }
    }

    public Optional<MapeamentoConsumoCliente> buscarMapeamentoClientePorPessoa(Long idPessoa) {
        if (idPessoa == null) return Optional.empty();
        try (EntityManager em = JPAUtil.getEntityManager()) {
            List<MapeamentoConsumoCliente> lista = em.createQuery(
                            "SELECT m FROM MapeamentoConsumoCliente m WHERE m.idPessoa = :idPessoa",
                            MapeamentoConsumoCliente.class)
                    .setParameter("idPessoa", idPessoa)
                    .setMaxResults(1)
                    .getResultList();
            return lista.isEmpty() ? Optional.empty() : Optional.of(lista.get(0));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public MapeamentoConsumoCliente salvarOuAtualizarCliente(MapeamentoConsumoCliente entrada) {
        if (entrada == null || entrada.getIdPessoa() == null) {
            throw new IllegalArgumentException("Informe idPessoa para mapear o cliente.");
        }
        EntityManager em = JPAUtil.getEntityManager();
        EntityTransaction tx = em.getTransaction();
        try {
            tx.begin();
            List<MapeamentoConsumoCliente> existentes = em.createQuery(
                            "SELECT m FROM MapeamentoConsumoCliente m WHERE m.idPessoa = :idPessoa",
                            MapeamentoConsumoCliente.class)
                    .setParameter("idPessoa", entrada.getIdPessoa())
                    .setMaxResults(1)
                    .getResultList();

            MapeamentoConsumoCliente alvo;
            if (existentes.isEmpty()) {
                alvo = entrada;
                em.persist(alvo);
            } else {
                alvo = existentes.get(0);
                alvo.setPublicoAlvo(entrada.getPublicoAlvo());
                alvo.setFaixaManual(entrada.getFaixaManual());
                alvo.setProdutosPreferidos(entrada.getProdutosPreferidos());
                alvo.setSensibilidadeClima(entrada.getSensibilidadeClima());
                alvo.setSensibilidadeRio(entrada.getSensibilidadeRio());
                alvo.setDiasPreferidos(entrada.getDiasPreferidos());
                alvo.setObservacoes(entrada.getObservacoes());
                alvo = em.merge(alvo);
            }
            tx.commit();
            return alvo;
        } catch (Exception e) {
            if (tx.isActive()) tx.rollback();
            throw e;
        } finally {
            em.close();
        }
    }

    public List<MapeamentoEventoSazonal> listarMapeamentosEventos() {
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return em.createQuery(
                    "SELECT e FROM MapeamentoEventoSazonal e ORDER BY e.dataInicio ASC, e.id DESC",
                    MapeamentoEventoSazonal.class
            ).getResultList();
        } catch (Exception e) {
            return List.of();
        }
    }

    public Optional<MapeamentoEventoSazonal> buscarMapeamentoEventoPorId(Long id) {
        if (id == null) return Optional.empty();
        try (EntityManager em = JPAUtil.getEntityManager()) {
            return Optional.ofNullable(em.find(MapeamentoEventoSazonal.class, id));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public Optional<MapeamentoEventoSazonal> buscarMapeamentoEventoPorChave(String chaveExterna) {
        if (chaveExterna == null || chaveExterna.isBlank()) return Optional.empty();
        try (EntityManager em = JPAUtil.getEntityManager()) {
            List<MapeamentoEventoSazonal> lista = em.createQuery(
                            "SELECT e FROM MapeamentoEventoSazonal e WHERE e.chaveExterna = :chave",
                            MapeamentoEventoSazonal.class)
                    .setParameter("chave", chaveExterna.trim())
                    .setMaxResults(1)
                    .getResultList();
            return lista.isEmpty() ? Optional.empty() : Optional.of(lista.get(0));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public MapeamentoEventoSazonal salvarOuAtualizarEvento(MapeamentoEventoSazonal entrada) {
        if (entrada == null || entrada.getNome() == null || entrada.getNome().isBlank()) {
            throw new IllegalArgumentException("Informe o nome do evento para mapear.");
        }
        EntityManager em = JPAUtil.getEntityManager();
        EntityTransaction tx = em.getTransaction();
        try {
            tx.begin();
            MapeamentoEventoSazonal existente = null;
            if (entrada.getId() != null) {
                existente = em.find(MapeamentoEventoSazonal.class, entrada.getId());
            }
            if (existente == null && entrada.getChaveExterna() != null && !entrada.getChaveExterna().isBlank()) {
                List<MapeamentoEventoSazonal> porChave = em.createQuery(
                                "SELECT e FROM MapeamentoEventoSazonal e WHERE e.chaveExterna = :chave",
                                MapeamentoEventoSazonal.class)
                        .setParameter("chave", entrada.getChaveExterna().trim())
                        .setMaxResults(1)
                        .getResultList();
                if (!porChave.isEmpty()) {
                    existente = porChave.get(0);
                }
            }

            MapeamentoEventoSazonal alvo;
            if (existente == null) {
                alvo = entrada;
                em.persist(alvo);
            } else {
                alvo = existente;
                if (entrada.getChaveExterna() != null && !entrada.getChaveExterna().isBlank()) {
                    alvo.setChaveExterna(entrada.getChaveExterna().trim());
                }
                alvo.setNome(entrada.getNome());
                alvo.setTipoEvento(entrada.getTipoEvento());
                alvo.setDataInicio(entrada.getDataInicio());
                alvo.setDataFim(entrada.getDataFim());
                alvo.setLocalNome(entrada.getLocalNome());
                alvo.setBairro(entrada.getBairro());
                alvo.setCidade(entrada.getCidade());
                alvo.setUf(entrada.getUf());
                alvo.setPublicoAlvo(entrada.getPublicoAlvo());
                alvo.setPublicoEstimado(entrada.getPublicoEstimado());
                alvo.setProdutosIndicadosManual(entrada.getProdutosIndicadosManual());
                alvo.setObservacoes(entrada.getObservacoes());
                alvo = em.merge(alvo);
            }
            tx.commit();
            return alvo;
        } catch (Exception e) {
            if (tx.isActive()) tx.rollback();
            throw e;
        } finally {
            em.close();
        }
    }

    public boolean deletarEvento(Long id) {
        if (id == null) return false;
        EntityManager em = JPAUtil.getEntityManager();
        EntityTransaction tx = em.getTransaction();
        try {
            tx.begin();
            MapeamentoEventoSazonal ev = em.find(MapeamentoEventoSazonal.class, id);
            if (ev != null) {
                em.remove(ev);
                tx.commit();
                return true;
            }
            tx.commit();
            return false;
        } catch (Exception e) {
            if (tx.isActive()) tx.rollback();
            return false;
        } finally {
            em.close();
        }
    }
}
