/*
 * mem.h - BBC Micro memory map (page tables, paged ROM/RAM, shadow RAM)
 */
#ifndef MEM_H_INCLUDED
#define MEM_H_INCLUDED

#include <stdint.h>

/* Machine types */
#define MODEL_B       0
#define MODEL_BPLUS   1
#define MODEL_MASTER  2

extern int machine_model;

/* Per-page (256 bytes) read and write pointers: mem_rd[page] points at the
 * first byte of that page. A NULL write pointer means the page is ROM or
 * memory-mapped I/O (writes go to writemem_ex). Pages 0xFC-0xFE are I/O. */
extern uint8_t *mem_rd[256];
extern uint8_t *mem_wr[256];

/* Sideways RAM banks (1 = bank is RAM). */
extern int swram[16];

/* Main RAM (64K buffer from Java; 0xC000-0xFFFF holds the OS ROM) and the
 * 16 x 16K paged ROM/RAM banks. */
extern uint8_t *roms;

/* Registers */
extern uint8_t ram_fe30;   /* ROMSEL */
extern uint8_t ram_fe34;   /* ACCCON (B+ / Master) */

/* Set up the memory map for a machine model. */
void mem_init(int model);
void mem_reset(void);

/* ROMSEL (&FE30) and ACCCON (&FE34) writes. */
void mem_write_romsel(uint8_t val);
void mem_write_acccon(uint8_t val);

/* Some shadow-RAM modes depend on whether the code running is in the
 * VDU driver area (&C000-&DFFF); called before each instruction. */
extern int mem_pc_dependent;
void mem_pc_changed(uint16_t pc);

/* Video reads: honour the "display shadow RAM" setting. */
uint8_t mem_video_read(uint16_t addr);

/* Raw access to the extra RAM, for save states. */
uint8_t *mem_shadow_ram(void);   /* 0x8000 bytes, indexed by address */
uint8_t *mem_private_ram(void);  /* 0x4000 bytes, indexed by address-0x8000 */
uint8_t *mem_hazel_ram(void);    /* 0x2000 bytes, indexed by address-0xC000 */

/* Master: ACCCON TST bit - &FC00-&FEFF reads come from the OS ROM. */
int mem_tst(void);

#endif
