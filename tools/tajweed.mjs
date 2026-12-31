// Tajweed colours for the Madinah Mushaf text. The Quran text itself is never changed: the rules marked in Quran.com's
// tajweed text are matched letter by letter to the Mushaf words, and only "from–to–rule" is stored.
// Output: {"1:1": ["", "0,1,s", …one string per word…]}  ("from,to,rule;from,to,rule", to = not included)
export const RULES = {
  ham_wasl: "s", laam_shamsiyah: "s", slnt: "s", "custom-alef-maksora": "",
  madda_normal: "", // natural madd (2 counts): mostly a small sign that a screen cannot colour by itself, so left plain everywhere
  madda_permissible: "b", madda_obligatory: "c", madda_obligatory_mottasel: "c", madda_obligatory_monfasel: "c", madda_necessary: "d",
  qalaqah: "q", ghunnah: "g", ikhafa: "k", ikhafa_shafawi: "k", iqlab: "i",
  idgham_ghunnah: "n", idgham_shafawi: "n", idgham_wo_ghunnah: "w", idgham_mutajanisayn: "w", idgham_mutaqaribayn: "w",
};
// letters written a little differently in the two texts
const EQ = { "\u0649": "\u064A", "\u066E": "\u064A", "\u06CC": "\u064A", "\u0657": "\u064B", "\u065E": "\u064C", "\u0656": "\u064D" };
const eq = c => EQ[c] || c;
const MARK = /[\u0610-\u061A\u064B-\u065F\u0670\u06D6-\u06ED\u08D3-\u08FF]/;

function parse(s) {
  const ch = [], st = [];
  for (const p of s.split(/(<[^>]*>)/)) {
    const m = p.match(/^<rule[^>]*class=["']?([^"'\s>]+)/);
    if (m) { if (!(m[1] in RULES)) throw new Error("unknown tajweed rule " + m[1]); st.push(RULES[m[1]]); }
    else if (/^<\//.test(p)) st.pop();
    else if (!p.startsWith("<")) for (const c of p) ch.push([c, st.filter(Boolean).pop() || ""]);
  }
  return ch.filter(x => !/[\u0640\u200B-\u200F\uFEFF]/.test(x[0]));
}
export function mapWord(tj, w) {
  const a = parse(tj), b = [...w], n = a.length, m = b.length;
  if (!a.some(x => x[1])) return "";
  const cost = (x, y) => eq(x) === eq(y) ? 0 : MARK.test(x) === MARK.test(y) ? (MARK.test(x) ? 1.2 : 1.9) : 9;
  const D = Array.from({ length: n + 1 }, () => new Float64Array(m + 1));
  for (let i = 0; i <= n; i++) for (let j = 0; j <= m; j++) {
    if (!i && !j) continue;
    D[i][j] = Math.min(i ? D[i - 1][j] + 1 : 1e9, j ? D[i][j - 1] + 1 : 1e9, i && j ? D[i - 1][j - 1] + cost(a[i - 1][0], b[j - 1]) : 1e9);
  }
  const col = new Array(m).fill(null);
  for (let i = n, j = m; i || j;) {
    if (i && j && D[i][j] === D[i - 1][j - 1] + cost(a[i - 1][0], b[j - 1])) { col[--j] = a[--i][1]; }
    else if (j && D[i][j] === D[i][j - 1] + 1) j--;
    else i--;
  }
  // a mark that only the Mushaf text has goes with the letter before it
  for (let j = 0; j < m; j++) if (col[j] === null) col[j] = MARK.test(b[j]) && j ? col[j - 1] : "";
  // vowels, shadda and the madd sign take the colour of their letter; a vowel before a madd letter stays plain
  const SHORT = /[\u064B-\u0653\u0656\u0657\u065E\u06E1]/;
  for (let j = 1; j < m; j++) if (!col[j] && SHORT.test(b[j])) col[j] = col[j - 1];
  for (let j = 1; j < m; j++) if (/[\u064E-\u0650]/.test(b[j]) && "bcd".includes(col[j] || "-") && col[j] !== col[j - 1]) col[j] = col[j - 1];
  const out = []; let lost = [...new Set(a.map(x => x[1]).filter(Boolean))].filter(r => !col.includes(r));
  for (let j = 0; j < m;) { let e = j + 1; while (e < m && col[e] === col[j]) e++; if (col[j]) out.push(`${j},${e},${col[j]}`); j = e; }
  if (lost.length) mapWord.lost.push([tj, w, lost.join("")]);
  return out.join(";");
}
mapWord.lost = [];
export function buildTajweed(tajweed, words) {
  const out = {}; mapWord.lost = [];
  for (const k in words) {
    if (!tajweed[k] || tajweed[k].length !== words[k].length) throw new Error("tajweed: words differ in " + k);
    out[k] = words[k].map((w, i) => mapWord(tajweed[k][i], w));
  }
  return out;
}
