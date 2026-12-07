/*
 * cmos.c - Master 128 CMOS RAM / real-time clock (HD146818).
 *
 * Ported from B-em v2.2 (Tom Walker and contributors, GPL v2), cmos.c,
 * without the Integra-B and tube-language extras.
 *
 * Connected as:
 *   System VIA PB6 - chip enable
 *   System VIA PB7 - address strobe
 *   IC32 B1        - read/write
 *   IC32 B2        - data strobe
 *   slow data bus  - data
 */
#include <time.h>
#include "main.h"
#include "cmos.h"

static uint8_t cmos[64];
static int cmos_old, cmos_addr, cmos_ena, cmos_rw;
static uint8_t cmos_data;
static time_t rtc_adjust;     /* seconds added to the host clock */
static int rtc_set;           /* the OS wrote a time register */

extern uint8_t sdbval;

static uint8_t bin_or_bcd(unsigned value)
{
	if (cmos[11] & 4)
		return (uint8_t)value;                 /* binary mode */
	return (uint8_t)(((value / 10) << 4) | (value % 10));
}

static unsigned from_bin_or_bcd(uint8_t value)
{
	if (cmos[11] & 4)
		return value;
	return ((value >> 4) * 10) + (value & 0xF);
}

static int is_rtc_reg(unsigned addr)
{
	return (addr <= 6 && !(addr & 1)) || (addr >= 7 && addr <= 9);
}

static uint8_t read_rtc(unsigned addr)
{
	time_t now = time(NULL);
	if (rtc_set) {
		/* Convert the time the OS set into an offset from the host clock */
		struct tm tm;
		memset(&tm, 0, sizeof(tm));
		tm.tm_sec = from_bin_or_bcd(cmos[0]);
		tm.tm_min = from_bin_or_bcd(cmos[2]);
		tm.tm_hour = from_bin_or_bcd(cmos[4]);
		tm.tm_mday = from_bin_or_bcd(cmos[7]);
		tm.tm_mon = from_bin_or_bcd(cmos[8]) - 1;
		tm.tm_year = from_bin_or_bcd(cmos[9]);
		if (tm.tm_year < 80) tm.tm_year += 100;
		tm.tm_isdst = -1;
		rtc_adjust = mktime(&tm) - now;
		rtc_set = 0;
	}
	now += rtc_adjust;
	struct tm *tp = localtime(&now);
	if (!tp)
		return cmos[addr];
	switch (addr) {
	case 0: return bin_or_bcd(tp->tm_sec);
	case 2: return bin_or_bcd(tp->tm_min);
	case 4: return bin_or_bcd(tp->tm_hour);
	case 6: return bin_or_bcd(tp->tm_wday + 1);
	case 7: return bin_or_bcd(tp->tm_mday);
	case 8: return bin_or_bcd(tp->tm_mon + 1);
	case 9: return bin_or_bcd(tp->tm_year % 100);
	default: return cmos[addr];
	}
}

static uint8_t get_cmos(unsigned addr)
{
	if (is_rtc_reg(addr))
		return read_rtc(addr);
	if (addr == 0x0A)
		return cmos[addr] & 0x7F;              /* never "update in progress" */
	return cmos[addr];
}

static void set_cmos(unsigned addr, uint8_t val)
{
	cmos[addr] = val;
	if (is_rtc_reg(addr))
		rtc_set = 1;
}

/* IC32 changed (or the slow data bus changed) */
void cmos_update(uint8_t IC32, uint8_t sdb)
{
	cmos_rw = IC32 & 2;
	int strobe = (IC32 & 4) ^ cmos_old;
	cmos_old = IC32 & 4;
	if (strobe && cmos_ena) {
		if (!cmos_rw && !(IC32 & 4))           /* write on D going low */
			set_cmos(cmos_addr, sdb);
		if (cmos_rw && (IC32 & 4))             /* read while D high */
			cmos_data = get_cmos(cmos_addr);
	}
}

/* System VIA port B written: PB6 = enable, PB7 = address strobe */
void cmos_writeaddr(uint8_t val)
{
	if (val & 0x80)
		cmos_addr = sdbval & 63;
	cmos_ena = val & 0x40;
}

/* Value the CMOS drives onto the slow data bus (0xFF when not driving) */
uint8_t cmos_read(uint8_t IC32)
{
	if (cmos_ena && (IC32 & 4) && cmos_rw)
		return cmos_data;
	return 0xFF;
}

void cmos_load(const uint8_t *data, int len)
{
	memset(cmos, 0, sizeof(cmos));
	memcpy(cmos, data, len < 64 ? len : 64);
}

void cmos_save(uint8_t *data)
{
	memcpy(data, cmos, 64);
}

void cmos_reset(void)
{
	cmos[0xB] &= 0x87;      /* clear bits in register B */
	cmos[0xC] = 0;
	cmos_ena = 0;
}
