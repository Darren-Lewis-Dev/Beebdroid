/*
 * tape.c - cassette support: 6850 ACIA (&FE08), serial ULA (&FE10) and
 * UEF tape images.
 *
 * Ported from B-em v2.2 (Tom Walker and contributors, GPL v2):
 * acia.c, serial.c, tape.c and uef.c, simplified to the system ACIA and
 * UEF only (no CSW, no tape noise). RS423 is connected to Beebdroid's
 * serial link (SerialLink.java) instead of a real port.
 */

#include <zlib.h>
#include "main.h"
#include "tape.h"

/* ---- 6850 ACIA ----------------------------------------------------------- */

#define RXD_REG_FUL 0x01
#define TXD_REG_EMP 0x02
#define DCD         0x04
#define CTS         0x08
#define INTERUPT    0x80

#define ACIA_IRQ    0x04      /* bit in the_cpu->interrupt */

static uint8_t acia_control, acia_status = TXD_REG_EMP, acia_rx, acia_tx;
static uint8_t serial_reg;     /* serial ULA: bit 6 = RS423, bits 0-5 = baud rates */

static int rx_int(void) { return (acia_status & INTERUPT) && (acia_control & INTERUPT); }
static int tx_int(void) { return (acia_status & TXD_REG_EMP) && ((acia_control & 0x60) == 0x20); }

static void acia_updateint(void)
{
	if (rx_int() || tx_int())
		the_cpu->interrupt |= ACIA_IRQ;
	else
		the_cpu->interrupt &= ~ACIA_IRQ;
}

uint8_t acia_read(uint16_t addr)
{
	if (addr & 1) {
		uint8_t temp = acia_rx;
		acia_status &= ~(INTERUPT | RXD_REG_FUL);
		acia_updateint();
		return temp;
	}
	uint8_t temp = acia_status & ~INTERUPT;
	if (rx_int() || tx_int())
		temp |= INTERUPT;
	return temp;
}

void acia_write(uint16_t addr, uint8_t val)
{
	if (addr & 1) {
		acia_tx = val;
		acia_status &= ~TXD_REG_EMP;
		acia_updateint();
	} else if (val != acia_control) {
		acia_control = val;
		if (val == 3) {                     /* master reset */
			acia_status &= CTS | DCD;
			if (!(acia_status & CTS))
				acia_status |= TXD_REG_EMP;
		}
		acia_updateint();
	}
}

static void acia_dcdhigh(void)
{
	if (acia_status & DCD)
		return;
	acia_status |= DCD | INTERUPT;
	acia_updateint();
}

static void acia_dcdlow(void)
{
	acia_status &= ~DCD;
	acia_updateint();
}

static void acia_receive(uint8_t val)
{
	acia_rx = val;
	acia_status |= RXD_REG_FUL | INTERUPT;
	acia_updateint();
}

/* ---- RS423 serial link ------------------------------------------------------
 *
 * While a link is connected and the serial ULA selects RS423, bytes the BBC
 * sends go into rs423_out for Java to send to the other device, and bytes
 * from the other device wait in rs423_in until the ACIA can take them.
 * Both move at the baud rates set with *FX 7 and *FX 8. Incoming bytes are
 * held while the OS raises RTS (its input buffer is full), so none are lost.
 * Everything here runs on the emulator thread.
 */

#define RS423_BUF 4096

static uint8_t rs423_out[RS423_BUF], rs423_in[RS423_BUF];
static int out_head, out_tail, in_head, in_tail;
static int link_connected;
static int tx_ticks, rx_ticks;

/* Serial ULA rate bits -> baud (bits 0-2 transmit, bits 3-5 receive). */
static const int baud_rates[8] = {19200, 1200, 4800, 150, 9600, 300, 2400, 75};

/* Time for one byte (start + 8 data + stop bits) in 128-cycle ticks. */
static int byte_ticks(int rate)
{
	int t = (10 * 2000000 / baud_rates[rate & 7] + 127) / 128;
	return t > 0 ? t : 1;
}

static void rs423_poll(void)
{
	if (tx_ticks > 0)
		tx_ticks--;
	if (!(acia_status & TXD_REG_EMP) && tx_ticks == 0) {
		int next = (out_head + 1) % RS423_BUF;
		if (next != out_tail) {          /* else wait for Java to send some */
			rs423_out[out_head] = acia_tx;
			out_head = next;
			acia_status |= TXD_REG_EMP;
			acia_updateint();
			tx_ticks = byte_ticks(serial_reg);
		}
	}

	if (rx_ticks > 0)
		rx_ticks--;
	if (rx_ticks == 0 && in_tail != in_head && !(acia_status & RXD_REG_FUL)
			&& (acia_control & 0x60) != 0x40) {      /* 0x40: RTS high, wait */
		acia_receive(rs423_in[in_tail]);
		in_tail = (in_tail + 1) % RS423_BUF;
		rx_ticks = byte_ticks(serial_reg >> 3);
	}
}

static void acia_poll(void)
{
	if (link_connected && (serial_reg & 0x40)) {
		rs423_poll();
		return;
	}
	/* Tape, or RS423 with nothing connected: the byte is sent at once. */
	if (!(acia_status & (TXD_REG_EMP | CTS))) {
		acia_status |= TXD_REG_EMP;
		acia_updateint();
	}
}

void rs423_connect(int connected)
{
	link_connected = connected;
	out_head = out_tail = in_head = in_tail = 0;
	tx_ticks = rx_ticks = 0;
}

int rs423_take(uint8_t *dst, int max)
{
	int n = 0;
	while (n < max && out_tail != out_head) {
		dst[n++] = rs423_out[out_tail];
		out_tail = (out_tail + 1) % RS423_BUF;
	}
	return n;
}

int rs423_give(const uint8_t *src, int len)
{
	int n = 0;
	while (n < len) {
		int next = (in_head + 1) % RS423_BUF;
		if (next == in_tail)
			break;                       /* full: Java keeps the rest */
		rs423_in[in_head] = src[n++];
		in_head = next;
	}
	return n;
}

/* ---- Serial ULA ----------------------------------------------------------- */

static int motor;              /* cassette motor relay */

void serial_write(uint16_t addr, uint8_t val)
{
	serial_reg = val;
	int new_motor = val & 0x80;
	if (new_motor && !motor)
		motor = tape_loaded();
	else if (!new_motor && motor)
		motor = 0;
	if (val & 0x40)
		acia_status &= ~(DCD | CTS);      /* RS423 */
	else
		acia_status &= ~CTS;              /* tape */
}

uint8_t serial_read(uint16_t addr)
{
	/* Reading has the same effect as writing &FE */
	serial_write(0, 0xFE);
	return 0;
}

int tape_motor_on(void)
{
	return motor;
}

/* ---- UEF ------------------------------------------------------------------ */

static gzFile uef_f;
static int uef_toneon;
static int uef_inchunk, uef_chunkid, uef_chunklen, uef_chunkpos, uef_chunkdatabits = 8;
static int uef_startchunk, uef_intone;
static float uef_chunkf;
static int pps = 120;
static int tapelcount, tapellatch = 130;
int tape_fast = 1;

int tape_loaded(void)
{
	return uef_f != NULL;
}

void tape_eject(void)
{
	if (uef_f) {
		gzclose(uef_f);
		uef_f = NULL;
	}
	motor = 0;
}

static int read_u16(void)
{
	int lo = gzgetc(uef_f);
	return lo | (gzgetc(uef_f) << 8);
}

static uint32_t read_u32(void)
{
	uint32_t v = (uint32_t)gzgetc(uef_f);
	v |= (uint32_t)gzgetc(uef_f) << 8;
	v |= (uint32_t)gzgetc(uef_f) << 16;
	v |= (uint32_t)gzgetc(uef_f) << 24;
	return v;
}

static float read_float(void)
{
	uint32_t v = read_u32();
	float f;
	memcpy(&f, &v, sizeof(f));
	return f;
}

int tape_load(const char *path)
{
	char magic[10];
	tape_eject();
	uef_f = gzopen(path, "rb");
	if (!uef_f) {
		LOGE("tape: cannot open %s", path);
		return 0;
	}
	/* "UEF File!\0" + 2 version bytes */
	if (gzread(uef_f, magic, 10) != 10 || memcmp(magic, "UEF File!", 9) != 0) {
		LOGE("tape: %s is not a UEF file", path);
		tape_eject();
		return 0;
	}
	gzgetc(uef_f);
	gzgetc(uef_f);
	uef_inchunk = uef_chunklen = uef_chunkid = 0;
	uef_intone = 0;
	tapellatch = (1000000 / (1200 / 10)) / 64;
	tapelcount = 0;
	pps = 120;
	LOGI("tape: loaded %s", path);
	return 1;
}

static void uef_receive(uint8_t val)
{
	uef_toneon--;
	acia_receive(val);
}

static void uef_skip_chunk(void)
{
	for (int c = 0; c < uef_chunklen; c++)
		gzgetc(uef_f);
	uef_inchunk = 0;
}

static void uef_poll(void)
{
	if (!uef_f)
		return;
	if (!uef_inchunk) {
		uef_startchunk = 1;
		uef_chunkid = read_u16();
		uef_chunklen = (int)read_u32();
		if (gzeof(uef_f)) {
			/* End of tape: stop rather than loop */
			motor = 0;
			return;
		}
		uef_inchunk = 1;
		uef_chunkpos = 0;
	}
	switch (uef_chunkid) {
	case 0x100:          /* Raw data */
		if (uef_startchunk) {
			acia_dcdlow();
			uef_startchunk = 0;
		}
		uef_chunklen--;
		if (!uef_chunklen)
			uef_inchunk = 0;
		uef_receive(gzgetc(uef_f));
		return;

	case 0x104:          /* Defined data */
		if (!uef_chunkpos) {
			uef_chunkdatabits = gzgetc(uef_f);
			gzgetc(uef_f);
			gzgetc(uef_f);
			uef_chunklen -= 3;
			uef_chunkpos = 1;
			acia_dcdlow();
		} else {
			uef_chunklen--;
			if (uef_chunklen <= 0)
				uef_inchunk = 0;
			uint8_t temp = gzgetc(uef_f);
			uef_receive(uef_chunkdatabits == 7 ? (temp & 0x7F) : temp);
		}
		return;

	case 0x110:          /* High tone */
		uef_toneon = 2;
		if (!uef_intone) {
			acia_dcdhigh();
			uef_intone = read_u16() / 20;
			if (!uef_intone) uef_intone = 1;
		} else if (--uef_intone == 0) {
			uef_inchunk = 0;
		}
		return;

	case 0x111:          /* High tone with dummy byte */
		uef_toneon = 2;
		if (!uef_intone) {
			acia_dcdhigh();
			uef_intone = read_u16() / 20;
			if (!uef_intone) uef_intone = 1;
		} else {
			uef_intone--;
			if (uef_intone == 0 && uef_inchunk == 2) {
				uef_inchunk = 0;
			} else if (!uef_intone) {
				uef_inchunk = 2;
				uef_intone = read_u16() / 20;
				if (!uef_intone) uef_intone = 1;
				uef_receive(0xAA);
			}
		}
		return;

	case 0x112:          /* Gap */
		uef_toneon = 0;
		if (!uef_intone) {
			uef_intone = read_u16() / 20;
			if (!uef_intone) uef_intone = 1;
		} else if (--uef_intone == 0) {
			uef_inchunk = 0;
		}
		return;

	case 0x113: {        /* Float baud rate */
		float baud = read_float();
		if (baud > 0) {
			tapellatch = (int)((1000000 / (baud / 10)) / 64);
			pps = (int)(baud / 10);
		}
		uef_inchunk = 0;
		return;
	}

	case 0x116:          /* Float gap */
		uef_toneon = 0;
		if (!uef_chunkpos) {
			uef_chunkf = read_float();
			uef_chunkpos = 1;
		} else {
			uef_chunkf -= 1.0f / (float)pps;
			if (uef_chunkf <= 0)
				uef_inchunk = 0;
		}
		return;

	default:             /* Origin, target platform, security, etc. */
		uef_skip_chunk();
		return;
	}
}

/* Called every 128 CPU cycles (see do_poll). */
void tape_tick(void)
{
	acia_poll();
	if (tapelcount <= 0) {
		if (motor)
			uef_poll();
		/* Fast tape: poll ten times as often (about 12000 baud) */
		int latch = tape_fast ? tapellatch / 10 : tapellatch;
		tapelcount = latch > 0 ? latch : 1;
	}
	tapelcount--;
}

void tape_reset(void)
{
	acia_control = 0;
	acia_status = TXD_REG_EMP;
	serial_reg = 0;
	motor = 0;
	the_cpu->interrupt &= ~ACIA_IRQ;
}
