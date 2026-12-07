/*
 * wd1770.h - WD1770 floppy disc controller (B+ / Master)
 */
#ifndef WD1770_H_INCLUDED
#define WD1770_H_INCLUDED

#include <stdint.h>

void wd1770_reset(void);
uint8_t wd1770_read(uint16_t addr);
void wd1770_write(uint16_t addr, uint8_t val);

#endif
