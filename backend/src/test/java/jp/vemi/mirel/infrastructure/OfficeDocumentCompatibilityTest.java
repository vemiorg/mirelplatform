package jp.vemi.mirel.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.tika.Tika;
import org.junit.jupiter.api.Test;

/** Guard both ProMarker's workbook handling and Mira's Office text extraction. */
class OfficeDocumentCompatibilityTest {
    private static final String TEXT = "mirel compatibility marker";

    @Test
    void xlsxRoundTripAndTikaExtraction() throws Exception {
        try (Workbook workbook = new XSSFWorkbook()) {
            byte[] bytes = spreadsheet(workbook);
            try (Workbook reopened = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
                assertThat(reopened.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo(TEXT);
            }
            assertText(bytes);
        }
    }

    @Test
    void xlsTikaExtraction() throws Exception {
        try (Workbook workbook = new HSSFWorkbook()) {
            assertText(spreadsheet(workbook));
        }
    }

    @Test
    void docxTikaExtraction() throws Exception {
        try (XWPFDocument document = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText(TEXT);
            document.write(out);
            assertText(out.toByteArray());
        }
    }

    @Test
    void pptxTikaExtraction() throws Exception {
        try (XMLSlideShow presentation = new XMLSlideShow(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            presentation.createSlide().createTextBox().setText(TEXT);
            presentation.write(out);
            assertText(out.toByteArray());
        }
    }

    private static byte[] spreadsheet(Workbook workbook) throws Exception {
        workbook.createSheet("sample").createRow(0).createCell(0).setCellValue(TEXT);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static void assertText(byte[] bytes) throws Exception {
        try (ByteArrayInputStream in = new ByteArrayInputStream(bytes)) {
            assertThat(new Tika().parseToString(in)).contains(TEXT);
        }
    }
}
