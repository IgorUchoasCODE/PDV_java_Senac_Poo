package br.com.senac.repository.modal.analise;

import jakarta.persistence.*;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Mapeamento persistido do padrão de consumo, público-alvo e preferências sazonais de um cliente específico.
 */
@Entity
@Table(
        name = "mapeamento_consumo_cliente",
        indexes = {
                @Index(name = "uk_map_cliente_pessoa", columnList = "id_pessoa", unique = true)
        }
)
public class MapeamentoConsumoCliente implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "id_pessoa", nullable = false, unique = true)
    private Long idPessoa;

    @Column(name = "publico_alvo", length = 80)
    private String publicoAlvo = "Geral / Bairro";

    @Column(name = "faixa_manual", nullable = false, length = 20)
    private String faixaManual = "AUTO"; // AUTO, BAIXA, MEDIA, ALTA

    @Column(name = "produtos_preferidos", length = 500)
    private String produtosPreferidos = "";

    @Column(name = "sensibilidade_clima", length = 40)
    private String sensibilidadeClima = "AUTO";

    @Column(name = "sensibilidade_rio", length = 40)
    private String sensibilidadeRio = "AUTO";

    @Column(name = "dias_preferidos", length = 120)
    private String diasPreferidos = "";

    @Column(name = "observacoes", length = 600)
    private String observacoes = "";

    @Column(name = "atualizado_em", nullable = false)
    private LocalDateTime atualizadoEm = LocalDateTime.now();

    public MapeamentoConsumoCliente() {
    }

    public MapeamentoConsumoCliente(Long idPessoa) {
        this.idPessoa = idPessoa;
    }

    @PrePersist
    @PreUpdate
    protected void touch() {
        this.atualizadoEm = LocalDateTime.now();
        if (this.faixaManual == null || this.faixaManual.isBlank()) {
            this.faixaManual = "AUTO";
        }
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getIdPessoa() {
        return idPessoa;
    }

    public void setIdPessoa(Long idPessoa) {
        this.idPessoa = idPessoa;
    }

    public String getPublicoAlvo() {
        return publicoAlvo;
    }

    public void setPublicoAlvo(String publicoAlvo) {
        this.publicoAlvo = publicoAlvo;
    }

    public String getFaixaManual() {
        return faixaManual;
    }

    public void setFaixaManual(String faixaManual) {
        this.faixaManual = faixaManual;
    }

    public String getProdutosPreferidos() {
        return produtosPreferidos;
    }

    public void setProdutosPreferidos(String produtosPreferidos) {
        this.produtosPreferidos = produtosPreferidos;
    }

    public String getSensibilidadeClima() {
        return sensibilidadeClima;
    }

    public void setSensibilidadeClima(String sensibilidadeClima) {
        this.sensibilidadeClima = sensibilidadeClima;
    }

    public String getSensibilidadeRio() {
        return sensibilidadeRio;
    }

    public void setSensibilidadeRio(String sensibilidadeRio) {
        this.sensibilidadeRio = sensibilidadeRio;
    }

    public String getDiasPreferidos() {
        return diasPreferidos;
    }

    public void setDiasPreferidos(String diasPreferidos) {
        this.diasPreferidos = diasPreferidos;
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
