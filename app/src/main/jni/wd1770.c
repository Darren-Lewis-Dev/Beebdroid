/*
 * wd1770.c - WD1770 floppy disc controller (BBC B+ and Master 128).
 *
 * Ported from B-em v2.2 (Tom Walker, GPL v2), src/wd1770.c, which uses the
 * same disc layer (disc.c / ssd.c) as this emulator.
 *
 * B+:     control register &FE80, 1770 registers &FE84-&FE87.
 * Master: control register &FE24, 1770 registers &FE28-&FE2B.
 *
 * Changes from B-em: NMI is kept as a level here and passed to the CPU on a
 * rising edge (B-em's CPU is edge triggered; ours takes one NMI per
 * request), and names follow this emulator's FDC callback variables.
 */
#include "main.h"
#include "wd1770.h"

static void wd1770_callback(void);
static void wd1770_data(uint8_t dat);
static void wd1770_spindown(void);
static void wd1770_finishread(void);
static void wd1770_notfound(void);
static void wd1770_datacrcerror(void);
static void wd1770_headercrcerror(void);
static void wd1770_writeprotect(void);
static int  wd1770_getdata(int last);

static struct
{
	uint8_t command, sector, track, status, data;
	uint8_t ctrl;
	int curside, curtrack;
	int density;
	int written;
	int stepdir;
} wd1770;

/* NMI line level (bit 0 = command complete, bit 1 = data request) */
static int nmi, nmi_old;

static void nmi_update(void)
{
	if (nmi && !nmi_old) {
		the_cpu->nmi = 1;
	}
	nmi_old = nmi;
}

void wd1770_reset(void)
{
	nmi = nmi_old = 0;
	wd1770.status = 0;
	wd1770.curtrack = 0;
	fdctime = 0;
	fdccallback       = wd1770_callback;
	fdcdata           = wd1770_data;
	fdcspindown       = wd1770_spindown;
	fdcfinishread     = wd1770_finishread;
	fdcnotfound       = wd1770_notfound;
	fdcdatacrcerror   = wd1770_datacrcerror;
	fdcheadercrcerror = wd1770_headercrcerror;
	fdcwriteprotect   = wd1770_writeprotect;
	fdcgetdata        = wd1770_getdata;
	motorspin = 45000;
}

static void wd1770_spinup(void)
{
	wd1770.status |= 0x80;
	motoron = 1;
	motorspin = 0;
}

static void wd1770_spindown(void)
{
	wd1770.status &= ~0x80;
	motoron = 0;
}

static void wd1770_setspindown(void)
{
	motorspin = 45000;
}

#define track0 (wd1770.curtrack ? 4 : 0)

void wd1770_write(uint16_t addr, uint8_t val)
{
	switch (addr) {
	case 0xFE80:                        /* B+ control */
		wd1770.ctrl = val;
		curdrive = (val & 2) ? 1 : 0;
		wd1770.curside = (wd1770.ctrl & 4) ? 1 : 0;
		wd1770.density = !(wd1770.ctrl & 8);
		break;
	case 0xFE24:                        /* Master control */
		wd1770.ctrl = val;
		curdrive = (val & 2) ? 1 : 0;
		wd1770.curside = (wd1770.ctrl & 16) ? 1 : 0;
		wd1770.density = !(wd1770.ctrl & 0x20);
		break;
	case 0xFE84:
	case 0xFE28:                        /* command */
		if ((wd1770.status & 1) && (val >> 4) != 0xD) {
			return;                     /* busy: command rejected */
		}
		wd1770.command = val;
		if ((val >> 4) != 0xD)
			wd1770_spinup();
		switch (val >> 4) {
		case 0x0:                       /* Restore */
			wd1770.status = 0x80 | 0x21 | track0;
			disc_seek(curdrive, 0);
			break;
		case 0x1:                       /* Seek */
			wd1770.status = 0x80 | 0x21 | track0;
			disc_seek(curdrive, wd1770.data);
			break;
		case 0x2:
		case 0x3:                       /* Step */
			wd1770.status = 0x80 | 0x21 | track0;
			wd1770.curtrack += wd1770.stepdir;
			if (wd1770.curtrack < 0) wd1770.curtrack = 0;
			disc_seek(curdrive, wd1770.curtrack);
			break;
		case 0x4:
		case 0x5:                       /* Step in */
			wd1770.status = 0x80 | 0x21 | track0;
			wd1770.curtrack++;
			disc_seek(curdrive, wd1770.curtrack);
			wd1770.stepdir = 1;
			break;
		case 0x6:
		case 0x7:                       /* Step out */
			wd1770.status = 0x80 | 0x21 | track0;
			wd1770.curtrack--;
			if (wd1770.curtrack < 0) wd1770.curtrack = 0;
			disc_seek(curdrive, wd1770.curtrack);
			wd1770.stepdir = -1;
			break;
		case 0x8:                       /* Read sector */
			wd1770.status = 0x80 | 0x1;
			disc_readsector(curdrive, wd1770.sector, wd1770.track, wd1770.curside, wd1770.density);
			break;
		case 0xA:                       /* Write sector */
			wd1770.status = 0x80 | 0x1;
			disc_writesector(curdrive, wd1770.sector, wd1770.track, wd1770.curside, wd1770.density);
			nmi |= 2;
			wd1770.status |= 2;
			wd1770.written = 0;         /* wait for the first data byte */
			break;
		case 0xC:                       /* Read address */
			wd1770.status = 0x80 | 0x1;
			disc_readaddress(curdrive, wd1770.track, wd1770.curside, wd1770.density);
			break;
		case 0xD:                       /* Force interrupt */
			fdctime = 0;
			wd1770.status = 0x80 | track0;
			nmi = (val & 8) ? 1 : 0;
			wd1770_spindown();
			break;
		case 0xF:                       /* Write track */
			wd1770.status = 0x80 | 0x1;
			disc_format(curdrive, wd1770.track, wd1770.curside, wd1770.density);
			break;
		default:                        /* Unsupported command */
			fdctime = 0;
			nmi = 1;
			wd1770.status = 0x90;
			wd1770_spindown();
			break;
		}
		break;
	case 0xFE85:
	case 0xFE29:
		wd1770.track = val;
		break;
	case 0xFE86:
	case 0xFE2A:
		wd1770.sector = val;
		break;
	case 0xFE87:
	case 0xFE2B:
		nmi &= ~2;
		wd1770.status &= ~2;
		wd1770.data = val;
		wd1770.written = 1;
		break;
	}
	nmi_update();
}

uint8_t wd1770_read(uint16_t addr)
{
	uint8_t v = 0xFE;
	switch (addr) {
	case 0xFE84:
	case 0xFE28:
		nmi &= ~1;
		v = wd1770.status;
		break;
	case 0xFE85:
	case 0xFE29:
		v = wd1770.track;
		break;
	case 0xFE86:
	case 0xFE2A:
		v = wd1770.sector;
		break;
	case 0xFE87:
	case 0xFE2B:
		nmi &= ~2;
		wd1770.status &= ~2;
		v = wd1770.data;
		break;
	}
	nmi_update();
	return v;
}

static void wd1770_callback(void)
{
	fdctime = 0;
	switch (wd1770.command >> 4) {
	case 0:                             /* Restore */
		wd1770.curtrack = wd1770.track = 0;
		wd1770.status = 0x80;
		wd1770_setspindown();
		nmi |= 1;
		break;
	case 1:                             /* Seek */
		wd1770.curtrack = wd1770.track = wd1770.data;
		wd1770.status = 0x80 | track0;
		wd1770_setspindown();
		nmi |= 1;
		break;
	case 3:                             /* Step (update track register) */
	case 5:
	case 7:
		wd1770.track = wd1770.curtrack;
		/* fall through */
	case 2:
	case 4:
	case 6:
		wd1770.status = 0x80 | track0;
		wd1770_setspindown();
		nmi |= 1;
		break;
	case 8:                             /* Read sector */
	case 0xA:                           /* Write sector */
	case 0xF:                           /* Write track */
		wd1770.status = 0x80;
		wd1770_setspindown();
		nmi |= 1;
		break;
	case 0xC:                           /* Read address */
		wd1770.status = 0x80;
		wd1770_setspindown();
		nmi |= 1;
		wd1770.sector = wd1770.track;
		break;
	}
	nmi_update();
}

static void wd1770_data(uint8_t dat)
{
	wd1770.data = dat;
	wd1770.status |= 2;
	nmi |= 2;
	nmi_update();
}

static void wd1770_finishread(void)
{
	fdctime = 200;
}

static void wd1770_error(uint8_t status)
{
	fdctime = 0;
	nmi = 1;
	wd1770.status = status;
	wd1770_spindown();
	nmi_update();
}

static void wd1770_notfound(void)       { wd1770_error(0x90); }
static void wd1770_datacrcerror(void)   { wd1770_error(0x88); }
static void wd1770_headercrcerror(void) { wd1770_error(0x98); }
static void wd1770_writeprotect(void)   { wd1770_error(0xC0); }

static int wd1770_getdata(int last)
{
	if (!wd1770.written)
		return -1;
	if (!last) {
		nmi |= 2;
		wd1770.status |= 2;
		nmi_update();
	}
	wd1770.written = 0;
	return wd1770.data;
}
