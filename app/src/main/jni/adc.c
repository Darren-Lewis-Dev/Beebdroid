/*B-em v2.1 by Tom Walker
  ADC emulation*/

#include "main.h"

int joy1x,joy1y,joy2x,joy2y;

uint8_t adcstatus,adchigh,adclow,adclatch;
int adcconvert;

uint8_t readadc(uint16_t addr)
{
        switch (addr&3)
        {
                case 0:
                return adcstatus;
                break;
                case 1:
                return adchigh;
                break;
                case 2:
                return adclow;
                break;
        }
        return 0x40;
}

void writeadc(uint16_t addr, uint8_t val)
{
        if (!(addr&3))
        {
                adclatch=val;
                adcconvert=60;
                adcstatus=(val&0xF)|0x80; /*Busy, converting*/
//                printf("ADC conversion - %02X\n",val);
        }
}

/* Analogue joystick positions, 0..0xFFFF per ADC channel (0 = joystick 1 X,
 * 1 = joystick 1 Y, 2/3 = joystick 2). As on a real BBC, left/up is high. */
int joyaxis[4] = {0x8000, 0x8000, 0x8000, 0x8000};

void polladc()
{
        uint32_t val = joyaxis[adcstatus & 3] & 0xFFFF;
        adcstatus=(adcstatus&0xF)|0x40; /*Not busy, conversion complete*/
        adcstatus|=(val&0xC000)>>10;
        adchigh=val>>8;
        adclow=val&0xFF;
        syscb1();                       /*End of conversion interrupt*/
}

void initadc()
{
        adcstatus=0x40;            /*Not busy, conversion complete*/
        adchigh=adclow=adclatch=0;
        adcconvert=0;
        //rjh install_joystick(JOY_TYPE_AUTODETECT);
}

void saveadcstate(FILE *f)
{
        putc(adcstatus,f);
        putc(adclow,f);
        putc(adchigh,f);
        putc(adclatch,f);
        putc(adcconvert,f);
}

void loadadcstate(FILE *f)
{
        adcstatus=getc(f);
        adclow=getc(f);
        adchigh=getc(f);
        adclatch=getc(f);
        adcconvert=getc(f);
}
