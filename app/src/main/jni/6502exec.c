/*
 * 6502exec.c - portable C implementation of exec6502().
 *
 * Replaces the 32-bit-only hand-written assembly cores (6502asm_arm.S and
 * 6502asm_x86.S), which cannot be built for arm64-v8a or x86_64. The
 * behaviour follows those cores:
 *
 *  - exec6502() runs 40000 cycles (1/50th of a second at 2MHz) per call.
 *  - Memory goes through the page tables in mem.c (paged ROM/RAM, shadow
 *    RAM); reads from 0xFE00 up and writes to ROM/I/O pages go through
 *    readmem_ex()/writemem_ex().
 *  - Each opcode returns its cycle count. A negative count means the opcode
 *    has already dealt with the interrupt latch (CLI, SEI, PLP, BRK), so it
 *    is not recalculated afterwards.
 *  - NMIs and IRQs are taken between instructions, then do_poll() advances
 *    the rest of the machine (video, VIAs, disc, sound).
 *  - PC triggers (used by the Java controller layer) are checked before
 *    each instruction.
 *  - Undocumented opcodes that the assembly delegated to C (the fns[] table
 *    in 6502.c) are still called through that table.
 *
 * Differences from the assembly versions:
 *  - Standard NMOS page-crossing penalties for indexed reads and branches.
 *  - Addresses wrap at 16 bits and zero-page pointers wrap within page 0.
 *  - Decimal-mode ADC/SBC follow documented NMOS behaviour.
 *  - A KIL/JAM opcode halts the CPU (until BREAK) instead of exiting the app.
 */

#include "main.h"
#include "mem.h"

#define CYCLES_PER_CALL 40000

/* 1 = CMOS 65C02 / 65SC12 (BBC Master), 0 = NMOS 6502 */
int cpu_65c02 = 0;

typedef int (*FN)(M6502*);
extern FN fns[];

uint8_t readmem_ex(uint16_t addr);
void writemem_ex(uint16_t addr, uint8_t val);
void do_poll(M6502* cpu, int c);

/* ---- Memory access ---------------------------------------------------- */

static inline uint8_t rd(M6502* c, uint16_t a) {
	return (a < 0xFE00) ? mem_rd[a >> 8][a & 0xFF] : readmem_ex(a);
}

static inline void wr(M6502* c, uint16_t a, uint8_t v) {
	uint8_t* p = mem_wr[a >> 8];
	if (p) p[a & 0xFF] = v; else writemem_ex(a, v);
}

static inline uint8_t fetch8(M6502* c) {
	return rd(c, c->pc++);
}

static inline uint16_t fetch16(M6502* c) {
	uint16_t lo = fetch8(c);
	return lo | ((uint16_t)fetch8(c) << 8);
}

static inline void push8(M6502* c, uint8_t v) {
	c->mem[0x100 + c->s] = v;
	c->s--;
}

static inline uint8_t pull8(M6502* c) {
	c->s++;
	return c->mem[0x100 + c->s];
}

/* Zero-page pointer read, wrapping within page 0. */
static inline uint16_t zpword(M6502* c, uint8_t z) {
	return c->mem[z] | ((uint16_t)c->mem[(uint8_t)(z + 1)] << 8);
}

/* ---- Addressing modes (return effective address) ---------------------- */

static inline uint16_t am_zp(M6502* c)  { return fetch8(c); }
static inline uint16_t am_zpx(M6502* c) { return (uint8_t)(fetch8(c) + c->x); }
static inline uint16_t am_zpy(M6502* c) { return (uint8_t)(fetch8(c) + c->y); }
static inline uint16_t am_abs(M6502* c) { return fetch16(c); }
static inline uint16_t am_indx(M6502* c) { return zpword(c, (uint8_t)(fetch8(c) + c->x)); }

/* Indexed modes set *pen to 1 if a page boundary is crossed. */
static inline uint16_t am_absi(M6502* c, uint8_t i, int* pen) {
	uint16_t base = fetch16(c);
	uint16_t ea = (uint16_t)(base + i);
	*pen = ((base ^ ea) & 0xFF00) ? 1 : 0;
	return ea;
}

static inline uint16_t am_indy(M6502* c, int* pen) {
	uint16_t base = zpword(c, fetch8(c));
	uint16_t ea = (uint16_t)(base + c->y);
	*pen = ((base ^ ea) & 0xFF00) ? 1 : 0;
	return ea;
}

/* ---- Flags and ALU ---------------------------------------------------- */

static inline void zn(M6502* c, uint8_t v) {
	c->p = (c->p & ~(FLAG_Z | FLAG_N)) | (v ? 0 : FLAG_Z) | (v & FLAG_N);
}

static inline void setflag(M6502* c, uint8_t f, int on) {
	if (on) c->p |= f; else c->p &= ~f;
}

static void op_adc(M6502* c, uint8_t v) {
	int carry = (c->p & FLAG_C) ? 1 : 0;
	if (!(c->p & FLAG_D)) {
		int r = c->a + v + carry;
		setflag(c, FLAG_V, (~(c->a ^ v) & (c->a ^ r)) & 0x80);
		setflag(c, FLAG_C, r > 0xFF);
		c->a = (uint8_t)r;
		zn(c, c->a);
	} else {
		/* NMOS 6502 decimal mode: Z from the binary sum, N and V from the
		 * intermediate result before the high-nibble adjustment. */
		uint8_t bin = (uint8_t)(c->a + v + carry);
		int al = (c->a & 0x0F) + (v & 0x0F) + carry;
		if (al >= 0x0A) al = ((al + 0x06) & 0x0F) + 0x10;
		int r = (c->a & 0xF0) + (v & 0xF0) + al;
		setflag(c, FLAG_N, r & 0x80);
		setflag(c, FLAG_V, (~(c->a ^ v) & (c->a ^ r)) & 0x80);
		if (r >= 0xA0) r += 0x60;
		setflag(c, FLAG_C, r >= 0x100);
		setflag(c, FLAG_Z, bin == 0);
		c->a = (uint8_t)r;
		if (cpu_65c02) zn(c, c->a);            /* 65C02: flags from the BCD result */
	}
}

static void op_sbc(M6502* c, uint8_t v) {
	int borrow = (c->p & FLAG_C) ? 0 : 1;
	int r = c->a - v - borrow;
	/* NMOS: all flags come from the binary result, even in decimal mode. */
	setflag(c, FLAG_V, ((c->a ^ v) & (c->a ^ r)) & 0x80);
	setflag(c, FLAG_C, r >= 0);
	zn(c, (uint8_t)r);
	if (!(c->p & FLAG_D)) {
		c->a = (uint8_t)r;
	} else {
		int al = (c->a & 0x0F) - (v & 0x0F) - borrow;
		if (al < 0) al = ((al - 0x06) & 0x0F) - 0x10;
		int d = (c->a & 0xF0) - (v & 0xF0) + al;
		if (d < 0) d -= 0x60;
		c->a = (uint8_t)d;
		if (cpu_65c02) zn(c, c->a);
	}
}

static inline void op_cmp(M6502* c, uint8_t reg, uint8_t v) {
	setflag(c, FLAG_C, reg >= v);
	zn(c, (uint8_t)(reg - v));
}

static inline void op_bit(M6502* c, uint8_t v) {
	setflag(c, FLAG_Z, (c->a & v) == 0);
	c->p = (c->p & ~(FLAG_N | FLAG_V)) | (v & (FLAG_N | FLAG_V));
}

static inline uint8_t op_asl(M6502* c, uint8_t v) {
	setflag(c, FLAG_C, v & 0x80);
	v <<= 1; zn(c, v); return v;
}

static inline uint8_t op_lsr(M6502* c, uint8_t v) {
	setflag(c, FLAG_C, v & 1);
	v >>= 1; zn(c, v); return v;
}

static inline uint8_t op_rol(M6502* c, uint8_t v) {
	uint8_t r = (uint8_t)((v << 1) | ((c->p & FLAG_C) ? 1 : 0));
	setflag(c, FLAG_C, v & 0x80);
	zn(c, r); return r;
}

static inline uint8_t op_ror(M6502* c, uint8_t v) {
	uint8_t r = (uint8_t)((v >> 1) | ((c->p & FLAG_C) ? 0x80 : 0));
	setflag(c, FLAG_C, v & 1);
	zn(c, r); return r;
}

static inline uint8_t op_inc(M6502* c, uint8_t v) {
	v++; zn(c, v); return v;
}

static inline uint8_t op_dec(M6502* c, uint8_t v) {
	v--; zn(c, v); return v;
}

/* ---- Opcode helper macros --------------------------------------------- */

/* Read-type instructions. `ea` is computed by the addressing mode. */
#define READ_OP(body, base_cycles) \
	{ uint8_t v = rd(c, ea); body; cyc = (base_cycles) + pen; }

/* Expand the eight standard read addressing modes for an ALU op.
 * op_imm..op_indy are the opcodes. */
#define ALU_GROUP(o_indx, o_zp, o_imm, o_abs, o_indy, o_zpx, o_absy, o_absx, body) \
	case o_indx: ea = am_indx(c);              READ_OP(body, 6); break; \
	case o_zp:   ea = am_zp(c);                READ_OP(body, 3); break; \
	case o_imm:  ea = c->pc++;                 READ_OP(body, 2); break; \
	case o_abs:  ea = am_abs(c);               READ_OP(body, 4); break; \
	case o_indy: ea = am_indy(c, &pen);        READ_OP(body, 5); break; \
	case o_zpx:  ea = am_zpx(c);               READ_OP(body, 4); break; \
	case o_absy: ea = am_absi(c, c->y, &pen);  READ_OP(body, 4); break; \
	case o_absx: ea = am_absi(c, c->x, &pen);  READ_OP(body, 4); break;

/* Read-modify-write on memory: zp, abs, zp,x, abs,x */
#define RMW_GROUP(o_zp, o_abs, o_zpx, o_absx, fn) \
	case o_zp:   ea = am_zp(c);               { uint8_t v = rd(c, ea); wr(c, ea, fn(c, v)); } cyc = 5; break; \
	case o_abs:  ea = am_abs(c);              { uint8_t v = rd(c, ea); wr(c, ea, fn(c, v)); } cyc = 6; break; \
	case o_zpx:  ea = am_zpx(c);              { uint8_t v = rd(c, ea); wr(c, ea, fn(c, v)); } cyc = 6; break; \
	case o_absx: ea = am_absi(c, c->x, &pen); { uint8_t v = rd(c, ea); wr(c, ea, fn(c, v)); } cyc = 7; break;

/* Undocumented combined RMW + ALU ops (SLO, RLA, RRA): all seven modes. */
#define URMW_GROUP(o_indx, o_zp, o_abs, o_indy, o_zpx, o_absy, o_absx, body) \
	case o_indx: ea = am_indx(c);              { uint8_t v = rd(c, ea); body; wr(c, ea, v); } cyc = 8; break; \
	case o_zp:   ea = am_zp(c);                { uint8_t v = rd(c, ea); body; wr(c, ea, v); } cyc = 5; break; \
	case o_abs:  ea = am_abs(c);               { uint8_t v = rd(c, ea); body; wr(c, ea, v); } cyc = 6; break; \
	case o_indy: ea = am_indy(c, &pen);        { uint8_t v = rd(c, ea); body; wr(c, ea, v); } cyc = 8; break; \
	case o_zpx:  ea = am_zpx(c);               { uint8_t v = rd(c, ea); body; wr(c, ea, v); } cyc = 6; break; \
	case o_absy: ea = am_absi(c, c->y, &pen);  { uint8_t v = rd(c, ea); body; wr(c, ea, v); } cyc = 7; break; \
	case o_absx: ea = am_absi(c, c->x, &pen);  { uint8_t v = rd(c, ea); body; wr(c, ea, v); } cyc = 7; break;

#define BRANCH(cond) { \
	int8_t off = (int8_t)fetch8(c); \
	cyc = 2; \
	if (cond) { \
		uint16_t np = (uint16_t)(c->pc + off); \
		cyc += ((np ^ c->pc) & 0xFF00) ? 2 : 1; \
		c->pc = np; \
	} \
}

/*
 * 65C02 / 65SC12 (BBC Master): opcodes that differ from the NMOS 6502.
 * Returns the cycle count, or -1 if the opcode behaves as on the NMOS part.
 * The Master's 65SC12 has no Rockwell bit instructions (RMB/SMB/BBR/BBS)
 * and no WDC WAI/STP; those opcodes are NOPs.
 */
static int exec_65c02_op(M6502* c, uint8_t op, int* latch_done)
{
	uint16_t ea;
	int pen = 0;
	int cyc = -1;
	switch (op) {
	/* (zp) addressing */
	case 0x12: case 0x32: case 0x52: case 0x72: case 0x92: case 0xB2: case 0xD2: case 0xF2:
		ea = zpword(c, fetch8(c));
		if (op == 0x92) {
			wr(c, ea, c->a);
		} else {
			uint8_t v = rd(c, ea);
			switch (op) {
			case 0x12: c->a |= v; zn(c, c->a); break;
			case 0x32: c->a &= v; zn(c, c->a); break;
			case 0x52: c->a ^= v; zn(c, c->a); break;
			case 0x72: op_adc(c, v); break;
			case 0xB2: c->a = v; zn(c, c->a); break;
			case 0xD2: op_cmp(c, c->a, v); break;
			case 0xF2: op_sbc(c, v); break;
			}
		}
		return 5;
	case 0x80: BRANCH(1); return cyc;                       /* BRA */
	case 0x04: case 0x0C: case 0x14: case 0x1C: {           /* TSB / TRB */
		ea = (op & 0x08) ? am_abs(c) : am_zp(c);
		uint8_t v = rd(c, ea);
		setflag(c, FLAG_Z, (c->a & v) == 0);
		wr(c, ea, (op & 0x10) ? (uint8_t)(v & ~c->a) : (uint8_t)(v | c->a));
		return (op & 0x08) ? 6 : 5;
	}
	case 0x1A: c->a++; zn(c, c->a); return 2;               /* INC A */
	case 0x3A: c->a--; zn(c, c->a); return 2;               /* DEC A */
	case 0x34: op_bit(c, rd(c, am_zpx(c))); return 4;       /* BIT zp,x */
	case 0x3C: op_bit(c, rd(c, am_absi(c, c->x, &pen))); return 4 + pen;
	case 0x89:                                              /* BIT imm: Z only */
		setflag(c, FLAG_Z, (c->a & fetch8(c)) == 0);
		return 2;
	case 0x5A: push8(c, c->y); return 3;                    /* PHY */
	case 0x7A: c->y = pull8(c); zn(c, c->y); return 4;      /* PLY */
	case 0xDA: push8(c, c->x); return 3;                    /* PHX */
	case 0xFA: c->x = pull8(c); zn(c, c->x); return 4;      /* PLX */
	case 0x64: wr(c, am_zp(c), 0); return 3;                /* STZ */
	case 0x74: wr(c, am_zpx(c), 0); return 4;
	case 0x9C: wr(c, am_abs(c), 0); return 4;
	case 0x9E: wr(c, am_absi(c, c->x, &pen), 0); return 5;
	case 0x6C: {                                            /* JMP (abs), no page bug */
		uint16_t ptr = fetch16(c);
		c->pc = rd(c, ptr) | ((uint16_t)rd(c, (uint16_t)(ptr + 1)) << 8);
		return 6;
	}
	case 0x7C: {                                            /* JMP (abs,x) */
		uint16_t ptr = (uint16_t)(fetch16(c) + c->x);
		c->pc = rd(c, ptr) | ((uint16_t)rd(c, (uint16_t)(ptr + 1)) << 8);
		return 6;
	}
	case 0x00:                                              /* BRK clears D */
		c->pc++;
		push8(c, c->pc >> 8);
		push8(c, c->pc & 0xFF);
		push8(c, c->p | 0x30);
		c->pc = c->mem[0xFFFE] | ((uint16_t)c->mem[0xFFFF] << 8);
		c->p |= FLAG_I;
		c->p &= ~FLAG_D;
		c->takeint = 0;
		*latch_done = 1;
		return 7;
	/* NOPs where the NMOS part had undocumented or halting opcodes */
	case 0x02: case 0x22: case 0x42: case 0x62: case 0x82: case 0xC2: case 0xE2:
		c->pc++; return 2;
	case 0x44: c->pc++; return 3;
	case 0x54: case 0xD4: case 0xF4: c->pc++; return 4;
	case 0x5C: c->pc += 2; return 8;
	case 0xDC: case 0xFC: c->pc += 2; return 4;
	default:
		if ((op & 0x0F) == 0x03 || (op & 0x0F) == 0x07 || (op & 0x0F) == 0x0B || (op & 0x0F) == 0x0F) {
			return 1;                                       /* 1-byte, 1-cycle NOPs */
		}
		return -1;
	}
}

/* Interrupt latch, as the original cores calculate it. */
#define CALC_TAKEINT() (c->takeint = (c->interrupt && !(c->p & FLAG_I)))

/* ---- Main loop -------------------------------------------------------- */

static int s_jam_logged = 0;

void exec6502(void)
{
	M6502* c = the_cpu;
	c->cycles += CYCLES_PER_CALL;

	do {
		/* PC triggers for the Java controller layer */
		for (int i = 0; i < 4; i++) {
			if (c->pc_triggers[i] == c->pc) c->pc_trigger_hit = (uint16_t)(i + 1);
		}

		/* B+/Master shadow RAM access depends on where the code is running */
		if (mem_pc_dependent) mem_pc_changed(c->pc);

		uint8_t op = fetch8(c);
		uint16_t ea;
		int pen = 0;
		int cyc;
		int latch_done = 0;   /* opcode already updated takeint */

		if (cpu_65c02 && (cyc = exec_65c02_op(c, op, &latch_done)) >= 0) {
			goto executed;
		}

		switch (op) {

		/* ---- Loads, stores, ALU ---- */
		ALU_GROUP(0x01, 0x05, 0x09, 0x0D, 0x11, 0x15, 0x19, 0x1D, { c->a |= v; zn(c, c->a); })
		ALU_GROUP(0x21, 0x25, 0x29, 0x2D, 0x31, 0x35, 0x39, 0x3D, { c->a &= v; zn(c, c->a); })
		ALU_GROUP(0x41, 0x45, 0x49, 0x4D, 0x51, 0x55, 0x59, 0x5D, { c->a ^= v; zn(c, c->a); })
		ALU_GROUP(0x61, 0x65, 0x69, 0x6D, 0x71, 0x75, 0x79, 0x7D, { op_adc(c, v); })
		ALU_GROUP(0xA1, 0xA5, 0xA9, 0xAD, 0xB1, 0xB5, 0xB9, 0xBD, { c->a = v; zn(c, c->a); })
		ALU_GROUP(0xC1, 0xC5, 0xC9, 0xCD, 0xD1, 0xD5, 0xD9, 0xDD, { op_cmp(c, c->a, v); })
		ALU_GROUP(0xE1, 0xE5, 0xE9, 0xED, 0xF1, 0xF5, 0xF9, 0xFD, { op_sbc(c, v); })
		case 0xEB: ea = c->pc++; READ_OP(op_sbc(c, v), 2); break;   /* undocumented SBC imm */

		/* STA */
		case 0x81: wr(c, am_indx(c), c->a); cyc = 6; break;
		case 0x85: wr(c, am_zp(c), c->a); cyc = 3; break;
		case 0x8D: wr(c, am_abs(c), c->a); cyc = 4; break;
		case 0x91: wr(c, am_indy(c, &pen), c->a); cyc = 6; break;
		case 0x95: wr(c, am_zpx(c), c->a); cyc = 4; break;
		case 0x99: wr(c, am_absi(c, c->y, &pen), c->a); cyc = 5; break;
		case 0x9D: wr(c, am_absi(c, c->x, &pen), c->a); cyc = 5; break;

		/* LDX / LDY */
		case 0xA2: ea = c->pc++;                READ_OP({ c->x = v; zn(c, v); }, 2); break;
		case 0xA6: ea = am_zp(c);               READ_OP({ c->x = v; zn(c, v); }, 3); break;
		case 0xAE: ea = am_abs(c);              READ_OP({ c->x = v; zn(c, v); }, 4); break;
		case 0xB6: ea = am_zpy(c);              READ_OP({ c->x = v; zn(c, v); }, 4); break;
		case 0xBE: ea = am_absi(c, c->y, &pen); READ_OP({ c->x = v; zn(c, v); }, 4); break;
		case 0xA0: ea = c->pc++;                READ_OP({ c->y = v; zn(c, v); }, 2); break;
		case 0xA4: ea = am_zp(c);               READ_OP({ c->y = v; zn(c, v); }, 3); break;
		case 0xAC: ea = am_abs(c);              READ_OP({ c->y = v; zn(c, v); }, 4); break;
		case 0xB4: ea = am_zpx(c);              READ_OP({ c->y = v; zn(c, v); }, 4); break;
		case 0xBC: ea = am_absi(c, c->x, &pen); READ_OP({ c->y = v; zn(c, v); }, 4); break;

		/* STX / STY */
		case 0x86: wr(c, am_zp(c), c->x); cyc = 3; break;
		case 0x8E: wr(c, am_abs(c), c->x); cyc = 4; break;
		case 0x96: wr(c, am_zpy(c), c->x); cyc = 4; break;
		case 0x84: wr(c, am_zp(c), c->y); cyc = 3; break;
		case 0x8C: wr(c, am_abs(c), c->y); cyc = 4; break;
		case 0x94: wr(c, am_zpx(c), c->y); cyc = 4; break;

		/* CPX / CPY / BIT */
		case 0xE0: ea = c->pc++;   READ_OP(op_cmp(c, c->x, v), 2); break;
		case 0xE4: ea = am_zp(c);  READ_OP(op_cmp(c, c->x, v), 3); break;
		case 0xEC: ea = am_abs(c); READ_OP(op_cmp(c, c->x, v), 4); break;
		case 0xC0: ea = c->pc++;   READ_OP(op_cmp(c, c->y, v), 2); break;
		case 0xC4: ea = am_zp(c);  READ_OP(op_cmp(c, c->y, v), 3); break;
		case 0xCC: ea = am_abs(c); READ_OP(op_cmp(c, c->y, v), 4); break;
		case 0x24: ea = am_zp(c);  READ_OP(op_bit(c, v), 3); break;
		case 0x2C: ea = am_abs(c); READ_OP(op_bit(c, v), 4); break;

		/* ---- Shifts, rotates, INC/DEC ---- */
		case 0x0A: c->a = op_asl(c, c->a); cyc = 2; break;
		case 0x4A: c->a = op_lsr(c, c->a); cyc = 2; break;
		case 0x2A: c->a = op_rol(c, c->a); cyc = 2; break;
		case 0x6A: c->a = op_ror(c, c->a); cyc = 2; break;
		RMW_GROUP(0x06, 0x0E, 0x16, 0x1E, op_asl)
		RMW_GROUP(0x46, 0x4E, 0x56, 0x5E, op_lsr)
		RMW_GROUP(0x26, 0x2E, 0x36, 0x3E, op_rol)
		RMW_GROUP(0x66, 0x6E, 0x76, 0x7E, op_ror)
		RMW_GROUP(0xE6, 0xEE, 0xF6, 0xFE, op_inc)
		RMW_GROUP(0xC6, 0xCE, 0xD6, 0xDE, op_dec)

		/* ---- Register transfers and increments ---- */
		case 0xAA: c->x = c->a; zn(c, c->x); cyc = 2; break;   /* TAX */
		case 0x8A: c->a = c->x; zn(c, c->a); cyc = 2; break;   /* TXA */
		case 0xA8: c->y = c->a; zn(c, c->y); cyc = 2; break;   /* TAY */
		case 0x98: c->a = c->y; zn(c, c->a); cyc = 2; break;   /* TYA */
		case 0xBA: c->x = c->s; zn(c, c->x); cyc = 2; break;   /* TSX */
		case 0x9A: c->s = c->x; cyc = 2; break;                /* TXS */
		case 0xE8: c->x++; zn(c, c->x); cyc = 2; break;        /* INX */
		case 0xCA: c->x--; zn(c, c->x); cyc = 2; break;        /* DEX */
		case 0xC8: c->y++; zn(c, c->y); cyc = 2; break;        /* INY */
		case 0x88: c->y--; zn(c, c->y); cyc = 2; break;        /* DEY */

		/* ---- Flags ---- */
		case 0x18: c->p &= ~FLAG_C; cyc = 2; break;
		case 0x38: c->p |= FLAG_C; cyc = 2; break;
		case 0xD8: c->p &= ~FLAG_D; cyc = 2; break;
		case 0xF8: c->p |= FLAG_D; cyc = 2; break;
		case 0xB8: c->p &= ~FLAG_V; cyc = 2; break;
		/* CLI / SEI / PLP: the I flag change takes effect after the next
		 * instruction, so latch the interrupt state before changing P. */
		case 0x58: CALC_TAKEINT(); c->p &= ~FLAG_I; cyc = 2; latch_done = 1; break;
		case 0x78: CALC_TAKEINT(); c->p |= FLAG_I; cyc = 2; latch_done = 1; break;

		/* ---- Stack ---- */
		case 0x48: push8(c, c->a); cyc = 3; break;                       /* PHA */
		case 0x08: push8(c, c->p | 0x30); cyc = 3; break;                /* PHP */
		case 0x68: c->a = pull8(c); zn(c, c->a); cyc = 4; break;         /* PLA */
		case 0x28: CALC_TAKEINT(); c->p = pull8(c) & ~0x30; cyc = 4; latch_done = 1; break; /* PLP */

		/* ---- Jumps, calls, returns ---- */
		case 0x4C: c->pc = fetch16(c); cyc = 3; break;                   /* JMP abs */
		case 0x6C: {                                                     /* JMP (ind) */
			uint16_t ptr = fetch16(c);
			/* NMOS bug: the high byte is read from the same page */
			uint16_t hi_addr = (ptr & 0xFF00) | (uint8_t)(ptr + 1);
			c->pc = rd(c, ptr) | ((uint16_t)rd(c, hi_addr) << 8);
			cyc = 5;
			break;
		}
		case 0x20: {                                                     /* JSR */
			uint16_t lo = fetch8(c);
			push8(c, c->pc >> 8);
			push8(c, c->pc & 0xFF);
			c->pc = lo | ((uint16_t)rd(c, c->pc) << 8);
			cyc = 6;
			break;
		}
		case 0x60: {                                                     /* RTS */
			uint16_t lo = pull8(c);
			c->pc = (uint16_t)((lo | ((uint16_t)pull8(c) << 8)) + 1);
			cyc = 6;
			break;
		}
		case 0x40: {                                                     /* RTI */
			c->p = pull8(c) & ~0x30;
			uint16_t lo = pull8(c);
			c->pc = lo | ((uint16_t)pull8(c) << 8);
			cyc = 6;
			break;
		}

		/* ---- Branches ---- */
		case 0x10: BRANCH(!(c->p & FLAG_N)); break;
		case 0x30: BRANCH(c->p & FLAG_N); break;
		case 0x50: BRANCH(!(c->p & FLAG_V)); break;
		case 0x70: BRANCH(c->p & FLAG_V); break;
		case 0x90: BRANCH(!(c->p & FLAG_C)); break;
		case 0xB0: BRANCH(c->p & FLAG_C); break;
		case 0xD0: BRANCH(!(c->p & FLAG_Z)); break;
		case 0xF0: BRANCH(c->p & FLAG_Z); break;

		/* ---- Undocumented: SLO, RLA, RRA, LAX zp,y ---- */
		URMW_GROUP(0x03, 0x07, 0x0F, 0x13, 0x17, 0x1B, 0x1F,
			{ setflag(c, FLAG_C, v & 0x80); v <<= 1; c->a |= v; zn(c, c->a); })
		URMW_GROUP(0x23, 0x27, 0x2F, 0x33, 0x37, 0x3B, 0x3F,
			{ uint8_t r_ = (uint8_t)((v << 1) | ((c->p & FLAG_C) ? 1 : 0)); setflag(c, FLAG_C, v & 0x80); v = r_; c->a &= v; zn(c, c->a); })
		URMW_GROUP(0x63, 0x67, 0x6F, 0x73, 0x77, 0x7B, 0x7F,
			{ uint8_t r_ = (uint8_t)((v >> 1) | ((c->p & FLAG_C) ? 0x80 : 0)); setflag(c, FLAG_C, v & 1); v = r_; op_adc(c, v); })
		case 0xB7: ea = am_zpy(c); READ_OP({ c->a = c->x = v; zn(c, v); }, 4); break;

		/* ---- NOPs (documented and undocumented) ---- */
		case 0xEA: case 0x1A: case 0x3A: case 0x5A: case 0x7A: case 0xDA: case 0xFA:
			cyc = 2; break;
		case 0x80: case 0x82: case 0x89: case 0xC2: case 0xE2:
			c->pc++; cyc = 2; break;
		case 0x04: case 0x44: case 0x64:
			rd(c, am_zp(c)); cyc = 3; break;
		case 0x14: case 0x34: case 0x54: case 0x74: case 0xD4: case 0xF4:
			rd(c, am_zpx(c)); cyc = 4; break;
		case 0x0C:
			rd(c, am_abs(c)); cyc = 4; break;
		case 0x1C: case 0x3C: case 0x5C: case 0x7C: case 0xDC: case 0xFC:
			rd(c, am_absi(c, c->x, &pen)); cyc = 4 + pen; break;

		/* ---- KIL / JAM: the CPU locks up until reset ---- */
		case 0x02: case 0x12: case 0x22: case 0x32: case 0x42: case 0x52:
		case 0x62: case 0x72: case 0x92: case 0xB2: case 0xD2: case 0xF2:
			if (!s_jam_logged) {
				LOGE("6502 halted on opcode %02X at %04X", op, (uint16_t)(c->pc - 1));
				s_jam_logged = 1;
			}
			c->pc--;
			c->takeint = 0;
			c->nmi = 0;
			cyc = 2;
			latch_done = 1;
			break;

		/* ---- Everything else (BRK and the remaining undocumented
		 *      opcodes) is implemented in 6502.c ---- */
		default: {
			int r = fns[op] ? fns[op](c) : 2;
			if (r < 0) { cyc = -r; latch_done = 1; }
			else cyc = r;
			break;
		}
		}

	executed:
		if (!latch_done) CALC_TAKEINT();

		/* Interrupts: NMI has priority over IRQ */
		uint16_t vector = 0;
		if (c->nmi) {
			c->nmi = 0;
			vector = 0xFFFA;
		} else if (c->takeint) {
			c->takeint = 0;
			vector = 0xFFFE;
		}
		if (vector) {
			push8(c, c->pc >> 8);
			push8(c, c->pc & 0xFF);
			push8(c, (c->p | 0x20) & ~0x10);
			c->pc = c->mem[vector] | ((uint16_t)c->mem[vector + 1] << 8);
			c->p |= FLAG_I;
			if (cpu_65c02) c->p &= ~FLAG_D;     /* 65C02 clears D on interrupts */
			cyc += 7;
		}
		c->interrupt &= ~128;

		c->cycles -= cyc;
		do_poll(c, cyc);
	} while (c->cycles > 0);
}
