// Noor Quran TV — puts the Quran text, translations, word timing and font inside the app.
// Runs on GitHub Actions before the APK is built. Data comes from the phone app's "packs" release
// (marzcarcare/noor-quran-app) so both apps use exactly the same text.
import fs from "node:fs/promises";
import { buildTajweed, mapWord } from "./tajweed.mjs";

const PACKS = process.env.NQ_PACKS || "https://github.com/marzcarcare/noor-quran-app/releases/download/packs/";
const API = "https://api.quran.com/api/v4";
const FONT = "https://raw.githubusercontent.com/thetruetruth/quran-data-kfgqpc/281dbbe8eed1370daa5a023b6cd81655cbfd6473/hafs/font/hafs.18.woff2";
const OUT = "app/src/main/assets/data", FONTS = "app/src/main/assets/fonts";
const COUNTS = [7,286,200,176,120,165,206,75,129,109,123,111,43,52,99,128,111,110,98,135,112,78,118,64,77,227,93,88,69,60,34,30,73,54,45,83,182,88,75,85,54,53,89,59,37,35,38,29,18,45,60,49,62,55,78,96,29,22,24,13,14,11,11,18,12,12,30,52,52,44,28,28,20,56,40,31,50,40,46,42,29,19,36,25,22,17,19,26,30,20,15,21,11,8,8,19,5,8,8,11,11,8,3,9,5,4,7,3,6,3,5,4,5,6];

await fs.mkdir(OUT, { recursive: true });
await fs.mkdir(FONTS, { recursive: true });
const sleep = ms => new Promise(r => setTimeout(r, ms));
async function get(url, bin) {
  for (let i = 0; i < 6; i++) {
    try {
      const r = await fetch(url, { headers: { "User-Agent": "NoorQuranTV/1.0" } });
      if (r.ok) return bin ? Buffer.from(await r.arrayBuffer()) : await r.json();
      console.warn("HTTP", r.status, url);
    } catch (e) { console.warn("retry", url, e.message); }
    await sleep(2000 * (i + 1));
  }
  throw new Error("Failed: " + url);
}

// 1) packs from the phone app
const packs = {};
for (const id of ["script-qpc", "tr-133", "tm-7", "tm-97"]) {
  packs[id] = await get(PACKS + id + ".json");
  console.log("got", id);
}

// 2) the Madinah Mushaf text skips a few ayahs: fill them from Quran.com (Uthmani words)
const words = packs["script-qpc"].data;
const missing = [];
COUNTS.forEach((n, i) => { for (let a = 1; a <= n; a++) if (!words[`${i + 1}:${a}`]) missing.push(`${i + 1}:${a}`); });
for (const k of missing) {
  const d = await get(`${API}/verses/by_key/${k}?words=true&word_fields=text_uthmani`);
  const ws = (d.verse.words || []).filter(w => w.char_type_name === "word").map(w => w.text_uthmani);
  if (!ws.length) throw new Error("no words for " + k);
  words[k] = ws;
}
console.log("filled ayahs:", missing.join(" ") || "none");
let total = 0; COUNTS.forEach((n, i) => { for (let a = 1; a <= n; a++) if (words[`${i + 1}:${a}`]) total++; });
if (total !== 6236) throw new Error("Quran text incomplete: " + total);

// 3) translations must be complete too
for (const id of ["tr-133"]) {
  const n = Object.keys(packs[id].data).length;
  if (n < 6236) throw new Error(id + " has only " + n + " ayahs");
}
// 4) timing sanity
for (const id of ["tm-7", "tm-97"]) { // Mishary Alafasy, Yasser Al-Dosari
  const tm = packs[id].data.surahs;
  COUNTS.forEach((n, i) => { const x = tm[i + 1]; if (!x || x.v.length !== n || x.v.some(a => !a)) throw new Error(`${id}: timing incomplete, surah ${i + 1}`); });
}

// 4b) tajweed colours, matched to the Mushaf words
{
  const tj = await get(PACKS + "script-tajweed.json"), data = {};
  const have = Object.fromEntries(Object.entries(words).filter(([k]) => tj.data[k]));
  Object.assign(data, buildTajweed(tj.data, have));
  if (Object.keys(data).length !== 6236) throw new Error("tajweed incomplete: " + Object.keys(data).length);
  if (mapWord.lost.length > 10) throw new Error("tajweed: " + mapWord.lost.length + " words could not be matched");
  await fs.writeFile(`${OUT}/tajweed.json`, JSON.stringify({ data }));
  console.log("tajweed ready, unmatched words:", mapWord.lost.length);
}

for (const [id, p] of Object.entries(packs)) await fs.writeFile(`${OUT}/${id}.json`, JSON.stringify(p));

// 5) Islam Sobhi word timing is not built in: each TV downloads it once from QUA (see README rules).

// 6) Madinah Mushaf font
await fs.writeFile(`${FONTS}/qpc-hafs.woff2`, await get(FONT, true));
console.log("data ready");
