package com.personallibrary;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDPageLabelRange;
import org.apache.pdfbox.pdmodel.common.PDPageLabels;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/**
 * The two synthetic books of the requirements end-to-end check ({@code gradlew generateSamplePdfs}): two authors who
 * answer the same question, where service boundaries belong, differently.
 *
 * <ul>
 *   <li>{@code boundaries-by-responsibility.pdf}: contents at the back; two front pages numbered i and ii, then the
 *       pages 1 to 10 and the contents, so a printed page is its PDF page minus 2.</li>
 *   <li>{@code boundaries-by-change.pdf}: contents at the front (the third page); three front pages numbered i to iii,
 *       then the pages 1 to 10, so a printed page is its PDF page minus 3.</li>
 * </ul>
 *
 * Both are text PDFs with page labels, a title and an author in the document properties. The end-to-end check reads
 * the written file (it does not regenerate it), so the SHA-256 of a download can be compared with the file uploaded.
 */
public final class SamplePdfs {

    public static final String BOOK_A_FILE = "boundaries-by-responsibility.pdf";
    public static final String BOOK_A_TITLE = "Service Boundaries by Responsibility";
    public static final String BOOK_A_AUTHOR = "Maren Okafor";
    public static final String BOOK_B_FILE = "boundaries-by-change.pdf";
    public static final String BOOK_B_TITLE = "Service Boundaries by Change";
    public static final String BOOK_B_AUTHOR = "Tomas Lindqvist";

    private record Chapter(String title, int printed, String... pages) {
    }

    private static final List<Chapter> BOOK_A = List.of(
            new Chapter("Chapter 1 Responsibility First", 1,
                    "A service boundary should follow a responsibility that the business can name in one sentence. "
                            + "When the owner of a service cannot say what the service is responsible for, the boundary is drawn in the wrong place.",
                    "Responsibility is a stronger guide to service boundaries than the shape of the data. A service that answers for one "
                            + "decision, such as pricing or fulfilment, can change that decision without asking its neighbours for permission.",
                    "The assumption behind this view is that the business vocabulary is stable. The author defines a service boundary as "
                            + "the line around a responsibility and a team that can be held to it."),
            new Chapter("Chapter 2 Data Ownership", 4,
                    "Every record has exactly one service that may change it. Service boundaries drawn around data ownership keep "
                            + "the rules about a record in one place and make every other copy a read model.",
                    "Sharing a database between two services removes the boundary in practice, whatever the diagram says. The rule of one "
                            + "writer per table is the cheapest check that a service boundary is real.",
                    "The limitation of this rule is reporting, which needs data from many services. The author accepts a replicated "
                            + "reporting store as the price of clear service boundaries."),
            new Chapter("Chapter 3 Coupling Costs", 7,
                    "Each call across a service boundary costs latency, a failure mode and a contract to maintain. A boundary is justified "
                            + "only when the responsibility behind it is worth that cost.",
                    "Chatty services show a boundary in the wrong place. If two services must always be deployed together, the author "
                            + "treats them as one service with a misleading boundary.",
                    "The author disagrees with drawing service boundaries from the organisation chart. Teams change faster than "
                            + "responsibilities, and a boundary that follows the team chart moves with every reorganisation."),
            new Chapter("Bibliography", 10,
                    "Evans, Domain-Driven Design. Newman, Building Microservices. Parnas, On the Criteria to Be Used in Decomposing "
                            + "Systems into Modules. Fowler, Patterns of Enterprise Application Architecture."));

    private static final List<Chapter> BOOK_B = List.of(
            new Chapter("Chapter 1 Rates of Change", 1,
                    "A service boundary should separate the parts of a system that change at different rates. Code that is edited "
                            + "every week belongs in another service than code that is edited once a year.",
                    "Change is a stronger guide to service boundaries than responsibility. Responsibilities look stable on a diagram "
                            + "and still move, while the history of the repository shows which parts really change together.",
                    "The assumption behind this view is that the past predicts the future. The author defines a service boundary as the "
                            + "line that a change does not cross."),
            new Chapter("Chapter 2 Teams and Ownership", 4,
                    "A service boundary works when one team can change the service without a meeting. The size of the team, not the "
                            + "size of the code, decides how large a service may grow.",
                    "The author draws service boundaries along teams on purpose and expects the system to follow the organisation. "
                            + "A boundary that no team owns is the first to decay.",
                    "The limitation of team boundaries is that they are only as good as the organisation. After a reorganisation the "
                            + "boundaries have to be redrawn, which the author considers a cost worth paying."),
            new Chapter("Chapter 3 Seams in the Model", 7,
                    "A seam is a place where the model can be cut without breaking its meaning. Service boundaries drawn at seams "
                            + "keep a word meaning one thing inside each service.",
                    "The same customer is a payer in billing and a recipient in shipping. The author keeps both models and translates "
                            + "at the boundary rather than sharing one customer service.",
                    "The author disagrees with boundaries drawn from data ownership alone. Data ownership says who writes a record "
                            + "but not why two services should exist."),
            new Chapter("Index", 10,
                    "boundary, 1-9; change, 1-6; model, 7-9; ownership, 4-6; seam, 7; service, 1-9; team, 4-6."));

    private SamplePdfs() {
    }

    /** {@code SamplePdfs <output directory>}: writes both books. */
    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: SamplePdfs <output directory>");
        }
        Path directory = Path.of(args[0]);
        Files.createDirectories(directory);
        Files.write(directory.resolve(BOOK_A_FILE), contentsAtBack());
        Files.write(directory.resolve(BOOK_B_FILE), contentsAtFront());
        System.out.println("Sample PDFs written to " + directory.toAbsolutePath());
    }

    /** Two front pages (i, ii), the pages 1 to 10, the contents last. */
    public static byte[] contentsAtBack() {
        List<List<String>> pages = new ArrayList<>();
        pages.add(List.of(BOOK_A_TITLE, "by " + BOOK_A_AUTHOR));
        pages.add(List.of("Copyright", "A synthetic book for the end-to-end check of the personal library."));
        pages.addAll(bodyPages(BOOK_A));
        pages.add(contents(BOOK_A));
        return build(pages, 2, BOOK_A_TITLE, BOOK_A_AUTHOR);
    }

    /** Three front pages (i to iii, the third is the contents), then the pages 1 to 10. */
    public static byte[] contentsAtFront() {
        List<List<String>> pages = new ArrayList<>();
        pages.add(List.of(BOOK_B_TITLE, "by " + BOOK_B_AUTHOR));
        pages.add(List.of("Copyright", "A synthetic book for the end-to-end check of the personal library."));
        pages.add(contents(BOOK_B));
        pages.addAll(bodyPages(BOOK_B));
        return build(pages, 3, BOOK_B_TITLE, BOOK_B_AUTHOR);
    }

    private static List<String> contents(List<Chapter> chapters) {
        List<String> lines = new ArrayList<>();
        lines.add("Contents");
        for (Chapter c : chapters) {
            lines.add(c.title() + " ........ " + c.printed());
        }
        return lines;
    }

    /** The printed pages 1 to 10: every chapter's pages in order, its title as the first line of its first page. */
    private static List<List<String>> bodyPages(List<Chapter> chapters) {
        List<List<String>> pages = new ArrayList<>();
        for (Chapter chapter : chapters) {
            for (int i = 0; i < chapter.pages().length; i++) {
                List<String> lines = new ArrayList<>();
                if (i == 0) {
                    lines.add(chapter.title());
                }
                lines.add(chapter.pages()[i]);
                pages.add(lines);
            }
        }
        return pages;
    }

    private static byte[] build(List<List<String>> pages, int frontPages, String title, String author) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            PDType1Font bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
            for (List<String> lines : pages) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    float y = 700;
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        boolean heading = (i == 0 && lines.size() > 1) || line.equals("Contents");
                        PDType1Font f = heading ? bold : font;
                        float size = heading ? 18 : 12;
                        for (String wrapped : wrap(line, f, size, 460)) {
                            content.beginText();
                            content.setFont(f, size);
                            content.newLineAtOffset(72, y);
                            content.showText(wrapped);
                            content.endText();
                            y -= size + 6;
                        }
                        y -= 8;
                    }
                }
            }
            PDPageLabels labels = new PDPageLabels(document);
            PDPageLabelRange roman = new PDPageLabelRange();
            roman.setStyle(PDPageLabelRange.STYLE_ROMAN_LOWER);
            labels.setLabelItem(0, roman);
            PDPageLabelRange arabic = new PDPageLabelRange();
            arabic.setStyle(PDPageLabelRange.STYLE_DECIMAL);
            arabic.setStart(1);
            labels.setLabelItem(frontPages, arabic);
            document.getDocumentCatalog().setPageLabels(labels);
            document.getDocumentInformation().setTitle(title);
            document.getDocumentInformation().setAuthor(author);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> wrap(String text, PDType1Font font, float size, float width) throws IOException {
        List<String> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String word : text.split(" ")) {
            String candidate = current.isEmpty() ? word : current + " " + word;
            if (font.getStringWidth(candidate) / 1000 * size > width && !current.isEmpty()) {
                lines.add(current.toString());
                current = new StringBuilder(word);
            } else {
                current = new StringBuilder(candidate);
            }
        }
        if (!current.isEmpty()) {
            lines.add(current.toString());
        }
        return lines;
    }
}
