import { randomUUID } from "node:crypto";
import { createWriteStream } from "node:fs";
import { once } from "node:events";
import { mkdtemp } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

export interface TestPdfOptions {
  pages: number;
  /** The first `romanPages` pages are labelled i, ii, ...; the rest 1, 2, ... (a /PageLabels tree with two ranges). */
  romanPages: number;
  /** Bytes of an unreferenced stream placed after the pages, to make the file large without making it heavy to read. */
  paddingBytes?: number;
  /** 1-based pages that carry /Rotate 90. */
  rotatedPages?: number[];
  /** False leaves out the /PageLabels tree (default true). */
  pageLabels?: boolean;
  /** When set, a printed page number is drawn in the footer: PDF page `n` shows `n - footerNumbersFrom + 1` from there on. */
  footerNumbersFrom?: number;
  /** Adds a line of running text to every page, so that the page counts as having a text layer. */
  runningText?: boolean;
}

/** Builds a PDF of 300 x 450 pt pages whose page N shows the text "Page N" (standard Helvetica, not embedded). The random title makes every file (and its hash) unique. */
function layout({
  pages,
  romanPages,
  paddingBytes = 0,
  rotatedPages = [],
  pageLabels = true,
  footerNumbersFrom,
  runningText = false,
}: TestPdfOptions) {
  const padded = paddingBytes > 0;
  const objectCount = 3 + 2 * pages + 1 + (padded ? 1 : 0); // catalog, pages node, font, page + content per page, info, padding
  const font = 3;
  const firstPage = 4;
  const info = firstPage + 2 * pages;
  const padding = info + 1;

  let head = "%PDF-1.4\n";
  const offsets: number[] = [];
  const add = (number: number, body: string) => {
    offsets[number] = head.length;
    head += `${number} 0 obj\n${body}\nendobj\n`;
  };
  const labels =
    romanPages > 0
      ? `0 << /S /r >> ${romanPages} << /S /D >>`
      : `0 << /S /D >>`;
  add(
    1,
    `<< /Type /Catalog /Pages 2 0 R${pageLabels ? ` /PageLabels << /Nums [${labels}] >>` : ""} >>`,
  );
  const kids = Array.from(
    { length: pages },
    (_, i) => `${firstPage + 2 * i} 0 R`,
  ).join(" ");
  add(2, `<< /Type /Pages /Count ${pages} /Kids [${kids}] >>`);
  add(font, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
  for (let i = 0; i < pages; i++) {
    const page = firstPage + 2 * i;
    add(
      page,
      `<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 450]${rotatedPages.includes(i + 1) ? " /Rotate 90" : ""} /Resources << /Font << /F1 ${font} 0 R >> >> /Contents ${page + 1} 0 R >>`,
    );
    const footer =
      footerNumbersFrom !== undefined && i + 1 >= footerNumbersFrom
        ? ` BT /F1 10 Tf 145 15 Td (${i + 1 - footerNumbersFrom + 1}) Tj ET`
        : "";
    const running = runningText
      ? " BT /F1 12 Tf 40 300 Td (Some words of running text for the text layer) Tj ET"
      : "";
    const content = `BT /F1 24 Tf 40 150 Td (Page ${i + 1}) Tj ET${running}${footer}`;
    add(
      page + 1,
      `<< /Length ${content.length} >>\nstream\n${content}\nendstream`,
    );
  }
  add(info, `<< /Title (${randomUUID()}) >>`);
  let endStream = "";
  if (padded) {
    offsets[padding] = head.length;
    head += `${padding} 0 obj\n<< /Length ${paddingBytes} >>\nstream\n`;
    endStream = "\nendstream\nendobj\n";
  }
  const xrefOffset = head.length + paddingBytes + endStream.length;
  let tail = endStream + `xref\n0 ${objectCount + 1}\n0000000000 65535 f \n`;
  for (let n = 1; n <= objectCount; n++)
    tail += `${String(offsets[n]).padStart(10, "0")} 00000 n \n`;
  tail += `trailer\n<< /Size ${objectCount + 1} /Root 1 0 R /Info ${info} 0 R >>\nstartxref\n${xrefOffset}\n%%EOF\n`;
  return {
    head: Buffer.from(head, "latin1"),
    tail: Buffer.from(tail, "latin1"),
  };
}

export function testPdf(options: TestPdfOptions): Buffer {
  const { head, tail } = layout({ ...options, paddingBytes: 0 });
  return Buffer.concat([head, tail]);
}

/** Writes a large PDF to a temporary file without holding it in memory; returns its path and exact size. */
export async function writeLargeTestPdf(
  options: TestPdfOptions & { paddingBytes: number },
) {
  const { head, tail } = layout(options);
  const path = join(
    await mkdtemp(join(tmpdir(), "pl-e2e-")),
    `large-${Date.now()}.pdf`,
  );
  const out = createWriteStream(path);
  out.write(head);
  const chunk = Buffer.alloc(1024 * 1024, "x");
  for (let left = options.paddingBytes; left > 0; left -= chunk.length) {
    if (!out.write(left >= chunk.length ? chunk : chunk.subarray(0, left)))
      await once(out, "drain");
  }
  out.end(tail);
  await once(out, "finish");
  return { path, size: head.length + options.paddingBytes + tail.length };
}
