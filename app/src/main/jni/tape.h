/*
 * tape.h - cassette support (ACIA, serial ULA, UEF)
 */
#ifndef TAPE_H_INCLUDED
#define TAPE_H_INCLUDED

#include <stdint.h>

uint8_t acia_read(uint16_t addr);
void acia_write(uint16_t addr, uint8_t val);
uint8_t serial_read(uint16_t addr);
void serial_write(uint16_t addr, uint8_t val);

int tape_load(const char *path);   /* returns 1 on success */
void tape_eject(void);
int tape_loaded(void);
int tape_motor_on(void);
void tape_tick(void);              /* every 128 CPU cycles */
void tape_reset(void);

/* RS423 serial link (see SerialLink.java); emulator thread only. */
void rs423_connect(int connected);
int rs423_take(uint8_t *dst, int max);         /* bytes the BBC sent */
int rs423_give(const uint8_t *src, int len);   /* returns how many fitted */

extern int tape_fast;

#endif
