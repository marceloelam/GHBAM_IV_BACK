package br.com.iv.hospital;

import static br.com.iv.hospital.HospDb.texto;

import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/** Laudo dos exames vindos do aparelho, no mesmo formato (PDF) que as telas de resultado ja abrem. */
final class LaudoPdf {

    private LaudoPdf() {
    }

    static byte[] gerar(Ator ator, Map<String, Object> amostra, List<Map<String, Object>> itens) {
        ByteArrayOutputStream saida = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 42, 42, 42, 42);
        PdfWriter.getInstance(doc, saida);
        doc.open();
        Font normal = FontFactory.getFont(FontFactory.HELVETICA, 10);
        Font forte = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 10);
        doc.add(new Paragraph("Resultado de exames laboratoriais", FontFactory.getFont(FontFactory.HELVETICA_BOLD, 15)));
        doc.add(new Paragraph("Unidade: " + ator.unidade(), normal));
        doc.add(new Paragraph("Paciente: " + texto(amostra.get("paciente")) + "    BAM: " + texto(amostra.get("bam")), forte));
        doc.add(new Paragraph("Amostra: " + texto(amostra.get("codigo")) + " (" + texto(amostra.get("material")) + "), coletada em "
                + LabInterfaceService.dataHoraBr(amostra.get("coletado_em")), normal));
        if (amostra.get("medico") != null) doc.add(new Paragraph("Solicitante: " + texto(amostra.get("medico")) + " " + texto(amostra.get("crm")), normal));
        PdfPTable t = new PdfPTable(new float[] { 4, 2, 2, 4 });
        t.setWidthPercentage(100);
        t.setSpacingBefore(14);
        t.setHeaderRows(1);
        for (String c : List.of("Exame", "Resultado", "Unidade", "Referência")) t.addCell(celula(c, forte));
        for (Map<String, Object> i : itens) {
            t.addCell(celula(texto(i.get("nome_exame")), normal));
            t.addCell(celula(texto(i.get("valor")) + (HospDb.sim(i.get("critico")) ? " (crítico)" : ""), forte));
            t.addCell(celula(texto(i.get("unidade_medida")), normal));
            t.addCell(celula(texto(i.get("referencia")), normal));
        }
        doc.add(t);
        Paragraph fim = new Paragraph("Liberado por " + ator.assinatura() + " em "
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm")), normal);
        fim.setSpacingBefore(18);
        doc.add(fim);
        doc.close();
        return saida.toByteArray();
    }

    private static PdfPCell celula(String texto, Font fonte) {
        PdfPCell c = new PdfPCell(new Phrase(texto, fonte));
        c.setPadding(5);
        c.setBorder(PdfPCell.BOTTOM);
        c.setHorizontalAlignment(Element.ALIGN_LEFT);
        return c;
    }
}
