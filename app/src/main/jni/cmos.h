/*
 * cmos.h - Master 128 CMOS RAM / real-time clock
 */
#ifndef CMOS_H_INCLUDED
#define CMOS_H_INCLUDED

#include <stdint.h>

void cmos_update(uint8_t IC32, uint8_t sdb);
void cmos_writeaddr(uint8_t val);
uint8_t cmos_read(uint8_t IC32);
void cmos_load(const uint8_t *data, int len);
void cmos_save(uint8_t *data);
void cmos_reset(void);

#endif
