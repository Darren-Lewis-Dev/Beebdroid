/*
 * mem.c - BBC Micro memory map using per-page pointers.
 *
 * Replaces the original "memcpy the selected ROM into &8000" scheme, and
 * adds what the B+ and Master need. The banking rules follow B-em (GPL v2):
 *
 * Model B:  &0000-&7FFF RAM, &8000-&BFFF paged ROM/RAM (ROMSEL bits 0-3),
 *           &C000-&FFFF OS ROM.
 * B+:       ROMSEL bit 7 pages 12K private RAM into &8000-&AFFF.
 *           ACCCON bit 7 = shadow mode: the display shows the 20K shadow
 *           RAM (&3000-&7FFF), and code running in the VDU driver
 *           (&C000-&DFFF, or &A000-&AFFF in private RAM) accesses it.
 * Master:   ROMSEL bit 7 pages ANDY (4K) into &8000-&8FFF.
 *           ACCCON: bit 3 Y = HAZEL (8K) at &C000-&DFFF,
 *                   bit 2 X = CPU accesses shadow RAM,
 *                   bit 1 E = VDU-driver code accesses shadow RAM,
 *                   bit 0 D = display shows shadow RAM,
 *                   bit 6 TST = &FC00-&FEFF reads come from the OS ROM.
 */

#include "main.h"
#include "mem.h"

int machine_model = MODEL_B;

uint8_t *mem_rd[256];
uint8_t *mem_wr[256];

int swram[16];
uint8_t ram_fe30;
uint8_t ram_fe34;

int mem_pc_dependent;

static uint8_t shadow_ram[0x8000];   /* indexed by address; &3000-&7FFF used */
static uint8_t private_ram[0x4000];  /* indexed by address-&8000 */
static uint8_t hazel_ram[0x2000];    /* indexed by address-&C000 */

static int vdu_code;                 /* PC is in VDU-driver code */
static int video_shadow;

uint8_t *mem_shadow_ram(void)  { return shadow_ram; }
uint8_t *mem_private_ram(void) { return private_ram; }
uint8_t *mem_hazel_ram(void)   { return hazel_ram; }

int mem_tst(void)
{
	return machine_model == MODEL_MASTER && (ram_fe34 & 0x40);
}

static void map_range(int first, int last, uint8_t *base, int writable)
{
	/* base points at the byte for address first*256 */
	for (int p = first; p <= last; p++) {
		uint8_t *page = base + (p - first) * 256;
		mem_rd[p] = page;
		mem_wr[p] = writable ? page : 0;
	}
}

static int cpu_sees_shadow(void)
{
	if (machine_model == MODEL_BPLUS) {
		return (ram_fe34 & 0x80) && vdu_code;
	}
	if (machine_model == MODEL_MASTER) {
		int in_vdu = vdu_code && !(ram_fe34 & 0x08);
		return in_vdu ? (ram_fe34 & 0x02) != 0 : (ram_fe34 & 0x04) != 0;
	}
	return 0;
}

static void update_map(void)
{
	uint8_t *ram = the_cpu->mem;
	int bank = ram_fe30 & 15;

	/* &0000-&7FFF: main RAM, or shadow RAM for &3000-&7FFF */
	map_range(0x00, 0x7F, ram, 1);
	if (cpu_sees_shadow()) {
		map_range(0x30, 0x7F, shadow_ram + 0x3000, 1);
	}

	/* &8000-&BFFF: paged ROM / sideways RAM */
	map_range(0x80, 0xBF, roms + bank * 16384, swram[bank]);
	if (ram_fe30 & 0x80) {
		if (machine_model == MODEL_BPLUS) {
			map_range(0x80, 0xAF, private_ram, 1);
		} else if (machine_model == MODEL_MASTER) {
			map_range(0x80, 0x8F, private_ram, 1);   /* ANDY */
		}
	}

	/* &C000-&FFFF: OS ROM (held in the top of the main RAM buffer) */
	map_range(0xC0, 0xFF, ram + 0xC000, 0);
	if (machine_model == MODEL_MASTER && (ram_fe34 & 0x08)) {
		map_range(0xC0, 0xDF, hazel_ram, 1);     /* HAZEL */
	}

	/* I/O pages are never written directly */
	mem_wr[0xFC] = mem_wr[0xFD] = mem_wr[0xFE] = 0;

	video_shadow = (machine_model == MODEL_BPLUS && (ram_fe34 & 0x80))
	            || (machine_model == MODEL_MASTER && (ram_fe34 & 0x01));
}

static void update_pc_dependency(void)
{
	mem_pc_dependent = (machine_model == MODEL_BPLUS && (ram_fe34 & 0x80))
	                || (machine_model == MODEL_MASTER && (ram_fe34 & 0x06));
}

void mem_pc_changed(uint16_t pc)
{
	int page = pc >> 12;
	int in_vdu = (page == 0xC || page == 0xD)
	          || (machine_model == MODEL_BPLUS && page == 0xA && (ram_fe30 & 0x80));
	if (in_vdu != vdu_code) {
		vdu_code = in_vdu;
		update_map();
	}
}

void mem_write_romsel(uint8_t val)
{
	if (machine_model == MODEL_B) {
		val &= 0x0F;
	}
	ram_fe30 = val;
	update_map();
}

void mem_write_acccon(uint8_t val)
{
	ram_fe34 = val;
	update_pc_dependency();
	update_map();
}

uint8_t mem_video_read(uint16_t addr)
{
	if (video_shadow && addr >= 0x3000 && addr < 0x8000) {
		return shadow_ram[addr];
	}
	return the_cpu->mem[addr];
}

void mem_init(int model)
{
	machine_model = model;
	memset(shadow_ram, 0, sizeof(shadow_ram));
	memset(private_ram, 0, sizeof(private_ram));
	memset(hazel_ram, 0, sizeof(hazel_ram));
	mem_reset();
}

void mem_reset(void)
{
	ram_fe30 = 0;
	ram_fe34 = 0;
	vdu_code = 0;
	update_pc_dependency();
	update_map();
}
