package br.com.senac.repository.modal.analise;

import jakarta.persistence.*;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Mapeamento persistido de eventos regionais/locais com público-alvo e produtos estratégicos indicados.
 */
@Entity
@Table(
        name = "mapeamento_evento_sazonal",
        indexes = {
                @Index(name = "idx_map_evento_data", columnList = "data_inicio")
        }
)
public class MapeamentoEventoSazonal implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "chave_externa", unique = true, length = 120)
    private String chaveExterna;

    @Column(name = "nome", nullable = false, length = 200)
    private String nome;

    @Column(name = "tipo_evento", nullable = false, length = 40)
    private String tipoEvento = "CULTURAL";

    @Column(name = "data_inicio", nullable = false)
    private LocalDate dataInicio = LocalDate.now();

    @Column(name = "data_fim")
    private LocalDate dataFim;

    @Column(name = "local_nome", length = 200)
    private String localNome = "";

    @Column(name = "bairro", length = 100)
    private String bairro = "";

    @Column(name = "cidade", length = 80)
    private String cidade = "Manaus";

    @Column(name = "uf", length = 5)
    private String uf = "AM";

    @Column(name = "publico_alvo", length = 120)
    private String publicoAlvo = "Famílias e Moradores";

    @Column(name = "publico_estimado")
    private Integer publicoEstimado = 500;

    @Column(name = "produtos_indicados_manual", length = 500)
    private String produtosIndicadosManual = "";

    @Column(name = "observacoes", length = 600)
    private String observacoes = "";

    @Column(name = "atualizado_em", nullable = false)
    private LocalDateTime atualizadoEm = LocalDateTime.now();

    public MapeamentoEventoSazonal() {
    }

    @PrePersist
    @PreUpdate
    protected void touch() {
        this.atualizadoEm = LocalDateTime.now();
        if (this.tipoEvento == null || this.tipoEvento.isBlank()) {
            this.tipoEvento = "CULTURAL";
        }
        if (this.dataInicio == null) {
            this.dataInicio = LocalDate.now();
        }
        if (this.dataFim == null) {
            this.dataFim = this.dataInicio;
        }
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getChaveExterna() {
        return chaveExterna;
    }

    public void setChaveExterna(String chaveExterna) {
        this.chaveExterna = chaveExterna;
    }

    public String getNome() {
        return nome;
    }

    public void setNome(String nome) {
        this.nome = nome;
    }

    public String getTipoEvento() {
        return tipoEvento;
    }

    public void setTipoEvento(String tipoEvento) {
        this.tipoEvento = tipoEvento;
    }

    public LocalDate getDataInicio() {
        return dataInicio;
    }

    public void setDataInicio(LocalDate dataInicio) {
        this.dataInicio = dataInicio;
    }

    public LocalDate getDataFim() {
        return dataFim;
    }

    public void setDataFim(LocalDate dataFim) {
        this.dataFim = dataFim;
    }

    public String getLocalNome() {
        return localNome;
    }

    public void setLocalNome(String localNome) {
        this.localNome = localNome;
    }

    public String getBairro() {
        return bairro;
    }

    public void setBairro(String bairro) {
        this.bairro = bairro;
    }

    public String getCidade() {
        return cidade;
    }

    public void setCidade(String cidade) {
        this.cidade = cidade;
    }

    public String getUf() {
        return uf;
    }

    public void setUf(String uf) {
        this.uf = uf;
    }

    public String getPublicoAlvo() {
        return publicoAlvo;
    }

    public void setPublicoAlvo(String publicoAlvo) {
        this.publicoAlvo = publicoAlvo;
    }

    public Integer getPublicoEstimado() {
        return publicoEstimado;
    }

    public void setPublicoEstimado(Integer publicoEstimado) {
        this.publicoEstimado = publicoEstimado;
    }

    public String getProdutosIndicadosManual() {
        return produtosIndicadosManual;
    }

    public void setProdutosIndicadosManual(String produtosIndicadosManual) {
        this.produtosIndicadosManual = produtosIndicadosManual;
    }

    public String getObservacoes() {
        return observacoes;
    }

    public void setObservacoes(String observacoes) {
        this.observacoes = observacoes;
    }

    public LocalDateTime getAtualizadoEm() {
        return atualizadoEm;
    }

    public void setAtualizadoEm(LocalDateTime atualizadoEm) {
        this.atualizadoEm = atualizadoEm;
    }
}
