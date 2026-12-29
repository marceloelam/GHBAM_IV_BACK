package br.com.iv.ccih;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Um antimicrobiano do antibiograma de uma cultura (V320): S, I ou R. */
@Entity
@Table(name = "ccih_cultura_teste")
public class CcihCulturaTeste extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "cultura_id", nullable = false)
    public Long culturaId;

    @Column(nullable = false, length = 60)
    public String antimicrobiano;

    @Column(nullable = false, length = 1)
    public String resultado;
}
