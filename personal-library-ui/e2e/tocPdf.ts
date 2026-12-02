import { randomUUID } from "node:crypto";

/** A line of text on a page: font size, position (PDF user space, origin bottom left) and the text. */
interface Line {
  size: number;
  y: number;
  text: string;
}

export interface TocBook {
  /** Printed title of each chapter and the printed page it starts on; the contents list them in this order. */
  chapters: { title: string; printed: number }[];
  /** The contents are the last page. */
  pdf: Buffer;
  /** The PDF page of the printed page 1 (two roman-numbered front pages come first). */
  firstArabicPdfPage: number;
}

const ARABIC_PAGES = 21;
const ROMAN_PAGES = 2;

/**
 * A 23-page book: two front pages numbered i and ii, 20 numbered pages, and the contents on the last page. Chapter
 * headings are the first line of the page they start on; the contents list "title ........ printed page".
 * `sentence`, when given, is repeated at the foot of the printed pages 1 to 3 (a line of the author's own words).
 * With `filler` every page carries 40 more lines of small text, so that a chapter has the text a summary needs (a
 * section of fewer than 2,000 characters is not summarised).
 */
export function tocAtBackBook(sentence?: string, filler = false): TocBook {
  const chapters = [
    { title: "Chapter 1 Memory", printed: 1 },
    { title: "Chapter 2 Attention", printed: 5 },
    { title: "Chapter 3 Language", printed: 9 },
    { title: "Chapter 4 Reasoning", printed: 13 },
    { title: "Bibliography", printed: 17 },
    { title: "Index", printed: 19 },
  ];
  const pageCount = ROMAN_PAGES + ARABIC_PAGES;
  const pages: Line[][] = [];
  for (let p = 1; p < pageCount; p++) {
    const printed = p - ROMAN_PAGES;
    const chapter = chapters.find((c) => c.printed === printed);
    const lines: Line[] = [];
    if (chapter) lines.push({ size: 18, y: 500, text: chapter.title });
    lines.push({ size: 12, y: 300, text: `Some words of running text on page ${p}` });
    lines.push({ size: 12, y: 280, text: "More words that do not look like a table of contents" });
    if (sentence && printed >= 1 && printed <= 3) lines.push({ size: 8, y: 260, text: sentence });
    if (filler) {
      for (let i = 0; i < 40; i++) {
        lines.push({ size: 8, y: 240 - 5 * i, text: `Filler line ${i} of page ${p} keeps the running text of the chapter long enough` });
      }
    }
    pages.push(lines);
  }
  const contents: Line[] = [{ size: 12, y: 530, text: "Contents" }];
  chapters.forEach((c, i) =>
    contents.push({ size: 12, y: 505 - 20 * i, text: `${c.title} ........ ${c.printed}` }),
  );
  pages.push(contents);
  return {
    chapters,
    pdf: build(pages),
    firstArabicPdfPage: ROMAN_PAGES + 1,
  };
}

function build(pages: Line[][]): Buffer {
  const font = 3;
  const firstPage = 4;
  const info = firstPage + 2 * pages.length;
  const objectCount = info;
  let head = "%PDF-1.4\n";
  const offsets: number[] = [];
  const add = (number: number, body: string) => {
    offsets[number] = head.length;
    head += `${number} 0 obj\n${body}\nendobj\n`;
  };
  add(
    1,
    `<< /Type /Catalog /Pages 2 0 R /PageLabels << /Nums [0 << /S /r >> ${ROMAN_PAGES} << /S /D >>] >> >>`,
  );
  add(
    2,
    `<< /Type /Pages /Count ${pages.length} /Kids [${pages.map((_, i) => `${firstPage + 2 * i} 0 R`).join(" ")}] >>`,
  );
  add(font, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
  pages.forEach((lines, i) => {
    const page = firstPage + 2 * i;
    add(
      page,
      `<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 600] /Resources << /Font << /F1 ${font} 0 R >> >> /Contents ${page + 1} 0 R >>`,
    );
    const content = lines
      .map((l) => `BT /F1 ${l.size} Tf 40 ${l.y} Td (${l.text}) Tj ET`)
      .join(" ");
    add(
      page + 1,
      `<< /Length ${content.length} >>\nstream\n${content}\nendstream`,
    );
  });
  add(info, `<< /Title (${randomUUID()}) >>`);
  let tail = `xref\n0 ${objectCount + 1}\n0000000000 65535 f \n`;
  for (let n = 1; n <= objectCount; n++)
    tail += `${String(offsets[n]).padStart(10, "0")} 00000 n \n`;
  tail += `trailer\n<< /Size ${objectCount + 1} /Root 1 0 R /Info ${info} 0 R >>\nstartxref\n${head.length}\n%%EOF\n`;
  return Buffer.from(head + tail, "latin1");
}
