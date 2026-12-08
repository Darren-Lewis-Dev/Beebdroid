// Builds trails.ssd from TRAILS.bas: numbers the lines, tokenises them with
// jsbeeb's BASIC tokeniser and writes a bootable DFS disc.
//   node build.mjs <path to a jsbeeb checkout>
import { readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const jsbeeb = process.argv[2];
if (!jsbeeb) throw new Error("usage: node build.mjs <jsbeeb checkout>");
process.chdir(jsbeeb);    // the tokeniser loads ROMs relative to its checkout
const { create } = await import(join(process.cwd(), "src/basic-tokenise.js"));

// Comment lines (other than the first) are left out: MODE 2 leaves under
// 6K for the program and its variables.
const lines = readFileSync(join(here, "TRAILS.bas"), "latin1").split(/\r?\n/)
    .filter((l, i) => l.trim() !== "" && l.trim() !== ":" && (i === 0 || !l.startsWith("REM")));
const numbered = lines.map((l, i) => `${(i + 1) * 10} ${l}`).join("\n");
const tokeniser = await create();
const program = Buffer.from(await tokeniser.tokenise(numbered), "latin1");
console.log(`TRAILS: ${lines.length} lines, ${program.length} bytes`);

const files = [
    { name: "!BOOT", load: 0xffffffff, exec: 0xffffffff, data: Buffer.from('CHAIN "TRAILS"\r', "latin1") },
    { name: "TRAILS", load: 0xffff1900, exec: 0xffff8023, data: program },
];

// DFS catalogue: sectors 0 and 1; files from sector 2, 80 tracks of 10 sectors.
const sectors = 800;
const disc = Buffer.alloc(sectors * 256);
const title = "TRAILS      ";
disc.write(title.slice(0, 8), 0, "latin1");
disc.write(title.slice(8, 12), 256, "latin1");
let sector = 2;
const placed = files.map((f) => {
    const start = sector;
    f.data.copy(disc, start * 256);
    sector += Math.ceil(f.data.length / 256);
    return { ...f, start };
});
// The catalogue lists files with the highest start sector first.
placed.sort((a, b) => b.start - a.start).forEach((f, i) => {
    const o = 8 + i * 8;
    disc.write(f.name.padEnd(7, " "), o, "latin1");
    disc[o + 7] = "$".charCodeAt(0);
    const len = f.data.length;
    disc.writeUInt16LE(f.load & 0xffff, 256 + o);
    disc.writeUInt16LE(f.exec & 0xffff, 256 + o + 2);
    disc.writeUInt16LE(len & 0xffff, 256 + o + 4);
    const hi = (v) => ((v >>> 16) & 0xffff) === 0xffff ? 3 : (v >>> 16) & 3;
    disc[256 + o + 6] = (hi(f.exec) << 6) | (((len >> 16) & 3) << 4) | (hi(f.load) << 2) | ((f.start >> 8) & 3);
    disc[256 + o + 7] = f.start & 0xff;
});
disc[256 + 4] = 0;                          // cycle number
disc[256 + 5] = files.length * 8;
disc[256 + 6] = (3 << 4) | ((sectors >> 8) & 3);   // *OPT 4,3: EXEC !BOOT
disc[256 + 7] = sectors & 0xff;
writeFileSync(join(here, "trails.ssd"), disc.subarray(0, sector * 256));
console.log(`trails.ssd: ${sector} sectors used`);
