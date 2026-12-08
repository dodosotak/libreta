// A small PDF writer for the office exports (Podklady k mzdám) – no library, no embedded font.
// Text is set in the PDF's built-in Helvetica with an own encoding: ASCII plus the Slovak (and neighbouring) letters,
// €, dashes and quotes; the widths below are from Adobe's Helvetica metrics, so wrapping and ellipsizing fit.
// Like PdfReport.Writer in the Android app: lines go top to bottom and a full page starts the next one.

const EXTRA = "€–—…·„“”‘’°×•áÁäÄčČďĎéÉěĚíÍĺĹľĽňŇóÓôÔöÖŕŔřŘšŠťŤúÚůŮüÜýÝžŽőŐűŰąĄęĘłŁńŃśŚźŹżŻćĆß";
const EXTRA_NAMES = "Euro endash emdash ellipsis periodcentered quotedblbase quotedblleft quotedblright quoteleft quoteright degree multiply bullet aacute Aacute adieresis Adieresis ccaron Ccaron dcaron Dcaron eacute Eacute ecaron Ecaron iacute Iacute lacute Lacute lcaron Lcaron ncaron Ncaron oacute Oacute ocircumflex Ocircumflex odieresis Odieresis racute Racute rcaron Rcaron scaron Scaron tcaron Tcaron uacute Uacute uring Uring udieresis Udieresis yacute Yacute zcaron Zcaron ohungarumlaut Ohungarumlaut uhungarumlaut Uhungarumlaut aogonek Aogonek eogonek Eogonek lslash Lslash nacute Nacute sacute Sacute zacute Zacute zdotaccent Zdotaccent cacute Cacute germandbls";
const WIDTHS = [278,278,355,556,556,889,667,191,333,333,389,584,278,333,278,278,556,556,556,556,556,556,556,556,556,556,278,278,584,584,584,556,1015,667,667,722,722,667,611,778,722,278,500,667,556,833,722,778,667,778,722,667,611,722,667,944,667,667,611,278,278,278,469,556,333,556,556,500,556,556,278,556,556,222,222,500,222,833,556,556,556,556,333,500,278,556,500,722,500,500,500,334,260,334,584,556,556,1000,1000,278,333,333,333,222,222,400,584,350,556,667,556,667,500,722,643,722,556,667,556,667,278,278,222,556,299,556,556,722,556,778,556,778,556,778,333,722,333,722,500,667,317,611,556,722,556,722,556,722,500,667,500,611,556,778,556,722,556,667,556,667,222,556,556,722,500,667,500,611,500,611,500,722,611];
const BOLD_WIDTHS = [278,333,474,556,556,889,722,238,333,333,389,584,278,333,278,278,556,556,556,556,556,556,556,556,556,556,333,333,584,584,584,611,975,722,722,722,722,667,611,778,722,278,556,722,611,833,722,778,667,778,722,667,611,722,667,944,667,667,611,333,278,333,584,556,333,556,611,556,611,556,333,611,611,278,278,556,278,889,611,611,611,611,389,556,333,611,556,778,556,556,500,389,280,389,584,556,556,1000,1000,278,500,500,500,278,278,400,584,350,556,722,556,722,556,722,743,722,556,667,556,667,278,278,278,611,400,611,611,722,611,778,611,778,611,778,389,722,389,722,556,667,389,611,611,722,611,722,611,722,556,667,500,611,611,778,611,722,556,722,556,667,278,611,611,722,556,667,500,611,500,611,556,722,611];

const CODES = new Map();
for (let c = 32; c <= 126; c++) CODES.set(String.fromCharCode(c), c);
[...EXTRA].forEach((ch, i) => CODES.set(ch, 128 + i));
CODES.set(" ", 32);

/** Text as bytes of the encoding; other letters lose their accents, anything else becomes "?". */
function encode(text) {
  let out = "";
  for (const ch of String(text ?? "")) {
    let code = CODES.get(ch);
    if (code == null) code = CODES.get(ch.normalize("NFD").replace(/\p{M}/gu, "")) ?? 63;
    out += String.fromCharCode(code);
  }
  return out;
}

const widthOf = (code, bold) => {
  const index = code < 127 ? code - 32 : code - 128 + 95;
  return (bold ? BOLD_WIDTHS : WIDTHS)[index] ?? 556;
};

export const STYLES = {
  title: { size: 16, bold: true },
  bold: { size: 10, bold: true },
  /** Table headers: Helvetica bold is wider than Android's font, so smaller than the Android PDF's 10. */
  header: { size: 8, bold: true },
  normal: { size: 9 },
  small: { size: 7, gray: 0.47 },
};

const ROW = 15;

export class PdfWriter {
  constructor({ width = 842, height = 595, margin = 36, title = "" } = {}) {
    Object.assign(this, { width, height, margin, title });
    this.pages = [];
    this.page = null;
    this.y = 0;
    this.columns = [];
    this.inTable = false;
  }

  measure(text, style = STYLES.normal) {
    let sum = 0;
    for (const ch of encode(text)) sum += widthOf(ch.charCodeAt(0), style.bold);
    return (sum * style.size) / 1000;
  }

  startPage() {
    this.page = [];
    this.pages.push(this.page);
    this.y = this.margin;
    if (this.inTable) this.tableHeader();
  }

  ensureSpace(h) {
    if (!this.page || this.y + h > this.height - this.margin) this.startPage();
  }

  gap(h) {
    this.ensureSpace(h);
    this.y += h;
  }

  draw(text, x, style = STYLES.normal, y = this.y) {
    const font = style.bold ? "F2" : "F1";
    const s = escapePdf(encode(text));
    const color = style.gray != null ? `${style.gray} g ` : "";
    this.page.push(`BT ${color}/${font} ${style.size} Tf 1 0 0 1 ${num(x)} ${num(this.height - y)} Tm (${s}) Tj ET${color ? " 0 g" : ""}`);
  }

  line(x1, y1, x2, y2) {
    const h = this.height;
    this.page.push(`0.6 G 0.5 w ${num(x1)} ${num(h - y1)} m ${num(x2)} ${num(h - y2)} l S 0 G`);
  }

  /** One paragraph from the left margin, wrapped at the right margin. */
  text(text, style = STYLES.normal) {
    const max = this.width - 2 * this.margin;
    let line = "";
    const lines = [];
    for (const word of String(text).split(" ")) {
      const next = line ? `${line} ${word}` : word;
      if (line && this.measure(next, style) > max) {
        lines.push(line);
        line = word;
      } else line = next;
    }
    lines.push(line);
    for (const l of lines) {
      this.ensureSpace(style.size + 6);
      this.y += style.size + 4;
      this.draw(l, this.margin, style);
    }
  }

  /** columns: [[title, x], …]; rows use the columns of the last header. */
  tableHeader(columns = this.columns) {
    this.columns = columns;
    this.inTable = true;
    this.ensureSpace(ROW * 2);
    this.y += ROW;
    for (const [name, x] of columns) this.draw(name, this.margin + x, STYLES.header);
    this.line(this.margin, this.y + 4, this.width - this.margin, this.y + 4);
  }

  row(cells) {
    this.ensureSpace(ROW);
    this.y += ROW;
    cells.forEach((text, i) => {
      const [, x] = this.columns[i] || [];
      if (x == null) return;
      const nextX = this.columns[i + 1]?.[1] ?? this.width - 2 * this.margin;
      this.draw(this.ellipsize(String(text ?? ""), nextX - x - 4), this.margin + x);
    });
  }

  endTable() {
    this.inTable = false;
  }

  /** Two signature lines side by side: the employee's and the employer's. */
  signatures() {
    const m = this.margin;
    const half = (this.width - 2 * m) / 2;
    this.line(m, this.y, m + half - 30, this.y);
    this.line(m + half + 30, this.y, this.width - m, this.y);
    this.draw("Podpis zamestnanca", m, STYLES.normal, this.y + 12);
    this.draw("Podpis zamestnávateľa", m + half + 30, STYLES.normal, this.y + 12);
    this.y += 20;
  }

  ellipsize(text, max) {
    if (this.measure(text) <= max) return text;
    let t = text;
    while (t && this.measure(`${t}…`) > max) t = t.slice(0, -1);
    return `${t}…`;
  }

  toBlob() {
    if (!this.pages.length) this.startPage();
    const objects = [];
    const add = (body) => objects.push(body) && objects.length;
    const catalog = add("");
    const pagesId = add("");
    const differences = `/Differences [39 /quotesingle 96 /grave 128 ${EXTRA_NAMES.split(" ").map((n) => `/${n}`).join(" ")}]`;
    const encoding = add(`<< /Type /Encoding /BaseEncoding /WinAnsiEncoding ${differences} >>`);
    const last = 127 + [...EXTRA].length;
    const fontObject = (name, widths) => add(`<< /Type /Font /Subtype /Type1 /BaseFont /${name} /Encoding ${encoding} 0 R `
      + `/FirstChar 32 /LastChar ${last} /Widths [${[...widths.slice(0, 95), 0, ...widths.slice(95)].join(" ")}] >>`);
    const f1 = fontObject("Helvetica", WIDTHS);
    const f2 = fontObject("Helvetica-Bold", BOLD_WIDTHS);
    const kids = [];
    for (const page of this.pages) {
      const content = page.join("\n");
      const stream = add(`<< /Length ${content.length} >>\nstream\n${content}\nendstream`);
      kids.push(add(`<< /Type /Page /Parent ${pagesId} 0 R /MediaBox [0 0 ${this.width} ${this.height}] `
        + `/Resources << /Font << /F1 ${f1} 0 R /F2 ${f2} 0 R >> >> /Contents ${stream} 0 R >>`));
    }
    objects[catalog - 1] = `<< /Type /Catalog /Pages ${pagesId} 0 R >>`;
    objects[pagesId - 1] = `<< /Type /Pages /Kids [${kids.map((k) => `${k} 0 R`).join(" ")}] /Count ${kids.length} >>`;
    const ascii = (t) => t.normalize("NFD").replace(/\p{M}/gu, "").replace(/[^\x20-\x7e]/g, "");
    const plain = (t) => escapePdf(ascii(t));
    const info = add(`<< /Title (${plain(this.title)}) /Producer (Libreta) >>`);

    let pdf = "%PDF-1.4\n%\xe2\xe3\xcf\xd3\n";
    const offsets = objects.map((body, i) => {
      const at = pdf.length;
      pdf += `${i + 1} 0 obj\n${body}\nendobj\n`;
      return at;
    });
    const xref = pdf.length;
    pdf += `xref\n0 ${objects.length + 1}\n0000000000 65535 f \n${offsets.map((o) => `${String(o).padStart(10, "0")} 00000 n \n`).join("")}`;
    pdf += `trailer\n<< /Size ${objects.length + 1} /Root ${catalog} 0 R /Info ${info} 0 R >>\nstartxref\n${xref}\n%%EOF\n`;
    const bytes = new Uint8Array(pdf.length);
    for (let i = 0; i < pdf.length; i++) bytes[i] = pdf.charCodeAt(i);
    return new Blob([bytes], { type: "application/pdf" });
  }
}

const num = (n) => String(Math.round(n * 100) / 100);

/** Backslash and parentheses are special inside a PDF string. */
const escapePdf = (s) => s.replace(/[\\()]/g, (c) => `\\${c}`);
