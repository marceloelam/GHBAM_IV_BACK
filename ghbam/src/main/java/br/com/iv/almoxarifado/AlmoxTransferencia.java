package br.com.iv.almoxarifado;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

/** Material enviado a outra unidade: ENVIADA (em transito), RECEBIDA, DIVERGENTE ou CANCELADA. */
@Entity
@Table(name = "almox_transferencia")
public class AlmoxTransferencia extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "idtransferencia")
    public Long idtransferencia;

    @Column(name = "origem", nullable = false, length = 20)
    public String origem;

    @Column(name = "destino", nullable = false, length = 20)
    public String destino;

    @Column(name = "status", nullable = false, length = 20)
    public String status;

    @Column(name = "observacao", columnDefinition = "text")
    public String observacao;

    @Column(name = "motivo", columnDefinition = "text")
    public String motivo;

    @Column(name = "resolucao", columnDefinition = "text")
    public String resolucao;

    @Column(name = "dataenvio")
    public LocalDateTime dataEnvio;

    @Column(name = "usuarioenvio", length = 80)
    public String usuarioEnvio;

    @Column(name = "datarecebimento")
    public LocalDateTime dataRecebimento;

    @Column(name = "usuariorecebimento", length = 80)
    public String usuarioRecebimento;

    @PrePersist
    public void prePersist() {
        if (dataEnvio == null) dataEnvio = LocalDateTime.now();
    }
}
