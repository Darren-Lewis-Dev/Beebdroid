// Test: two jsbeeb Model Bs joined by an RS423 "cable" play a link match of
// Trails with random steering, then check both saw the same game.
//   SEED=1 node test-link.mjs <jsbeeb checkout> trails.ssd
// jsbeeb's rts() is true when the receiver is ready.
import { readFileSync } from "node:fs";
const [repo, ssd] = process.argv.slice(2);
process.chdir(repo);
const { TestMachine } = await import(repo + "/src/test-machine.js");
const disc = readFileSync(ssd);

const A = new TestMachine("B-DFS1.2"), B = new TestMachine("B-DFS1.2");
await A.initialise(); await B.initialise();
const aToB = [], bToA = [];
let sentA = 0, sentB = 0;
A.processor.acia.setRs423Handler({ onTransmit: (v) => { aToB.push(v); sentA++; }, tryReceive: (rts) => (rts && bToA.length ? bToA.shift() : -1) });
B.processor.acia.setRs423Handler({ onTransmit: (v) => { bToA.push(v); sentB++; }, tryReceive: (rts) => (rts && aToB.length ? aToB.shift() : -1) });
const cps = A.processor.peripheralCyclesPerSecond;
const text = { A: "", B: "" };
for (const [n, m] of [["A", A], ["B", B]]) {
  m.loadDiscData(disc, "trails.ssd"); m.reset(true);
  await m.runFor(2 * cps);
  m.startCapture();
  await m.type('CHAIN "TRAILS"');
}
const both = async (secs) => {
  for (let t = 0; t < secs * cps; t += 4000) { await A.runFor(4000); await B.runFor(4000); }
  text.A += A.drainText({ raw: true }); text.B += B.drainText({ raw: true });
};
const tap = async (m, code) => { m.keyDown(code); await both(0.1); m.keyUp(code); await both(0.1); };
const rint = (m, c) => { const a = 0x400 + 4 * (c.charCodeAt(0) - 64); return m.readbyte(a) | (m.readbyte(a + 1) << 8); };
const state = (label) => console.log(label, "A: V,W,U =", rint(A, "V"), rint(A, "W"), rint(A, "U"), " B:", rint(B, "V"), rint(B, "W"), rint(B, "U"), " bytes A->B", sentA, "B->A", sentB);

await both(2);
await tap(A, "Digit2");          // RED hosts
await both(1);
await tap(B, "Digit3");          // CYAN joins
// Both players steer at random (seeded), pressing a key every 0.2-0.6s.
let seed = Number(process.env.SEED || 1);
const rnd = (n) => { seed = (seed * 1103515245 + 12345) & 0x7fffffff; return seed % n; };
const keysA = ["KeyZ", "KeyX", "Quote", "Slash"], keysB = ["ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight"];
for (let t = 0; t < 400 && !(rint(A, "V") >= 5 || rint(A, "W") >= 5); t++) {
  const ka = keysA[rnd(4)], kb = keysB[rnd(4)];
  A.keyDown(ka); B.keyDown(kb); await both(0.1); A.keyUp(ka); B.keyUp(kb);
  await both(0.1 + rnd(5) / 10);
}
await both(1);
state("after match:"); { const w = (a) => A.readbyte(a) | (A.readbyte(a + 1) << 8); console.log("PAGE", A.readbyte(0x18).toString(16), "TOP", w(0x12).toString(16), "VARTOP", w(0x02).toString(16), "stack", w(0x04).toString(16), "HIMEM", w(0x06).toString(16), "free", w(0x04) - w(0x02)); }
const msgs = (s) => (s.match(/(RED|CYAN) (scores|WINS)!|Both crashed!|link to the other BBC was lost/g) || []).join(" | ");
console.log("A says:", msgs(text.A));
console.log("B says:", msgs(text.B));
let diff = 0; for (let a = 0x3000; a < 0x8000; a++) if (A.readbyte(a) !== B.readbyte(a)) diff++;
console.log("screen bytes that differ:", diff);
if (/No room|at line/.test(text.A + text.B)) console.log("ERROR TEXT:", JSON.stringify((text.A + text.B).match(/.{0,40}(No room|at line).{0,20}/g)));
