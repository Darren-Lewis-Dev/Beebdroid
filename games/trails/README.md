# Trails

A two-player light-trail duel for the BBC Micro, written for Beebdroid's
serial link. Each player leaves a solid trail; whoever hits a wall or a
trail first loses the round. First to five wins.

- **One keyboard:** RED steers with Z, X, : and /, CYAN with the cursor keys.
- **Link game:** two BBCs joined by RS423, either a real serial cable or
  Beebdroid's **⋮ → Serial link…**. One player chooses *Host* (RED), the
  other *Join* (CYAN). Either set of keys steers.

On Beebdroid, set up **⋮ → Keyboard and mouse… → Game controls…** to put
the cursor keys (or Z, X, :, /) on the D-pad.

## How a link game works

Both BBCs run the same game in lockstep. Every tick (1/20 s) each sends its
player's direction as one byte (`0`-`3`) and waits for the other's, then
both apply the same moves, so the screens never differ. RED decides when
each round starts.

| Byte | Meaning |
|---|---|
| `J` | CYAN asking to join (repeated until answered) |
| `H` | RED's answer |
| `R` | RED starts a round |
| `0`-`3` | a player's direction this tick: up, right, down, left |
| `Q` | the player pressed ESCAPE and left |

Both machines use 9600 baud (`*FX 7,7` / `*FX 8,7`).

## Files

- `TRAILS.bas`: the program, as text. Lines are numbered when it is built;
  comment lines other than the first are left out to save memory (MODE 2
  leaves under 6K for BASIC with DFS).
- `trails.ssd`: the bootable disc (SHIFT+BREAK, or open it in Beebdroid).
- `build.mjs`: builds the disc, using the BASIC tokeniser from a
  [jsbeeb](https://github.com/mattgodbolt/jsbeeb) checkout:
  `node build.mjs <jsbeeb checkout>`.
- `test-link.mjs`: plays a link match between two jsbeeb BBCs with random
  steering and checks both screens are identical.

Trails is part of Beebdroid and under the same licence (GPL v2).
