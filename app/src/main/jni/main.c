/*
	main.c - some JNI entry points for Beebdroid

	Written by Reuben Scratton, based on code by Tom Walker
*/

#include "main.h"
#include "mem.h"
#include "tape.h"
#include "wd1770.h"
#include "cmos.h"
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>

extern BITMAP* b;
extern uint8_t crtc[];
#define PAL_SIZE 256
extern int pal[256];
int* current_palette;
unsigned short *current_palette16;

int samples;
int autoboot=0;
int ctrlboot=0;   /* frames to hold CTRL after a reset (Ctrl+BREAK) */
int joybutton[2];
int ideenable=0;
int resetting=0;
int numSndbufSamples;
short* sndbuf;


extern uint8_t keys[16][16];


jobject  g_obj;
jclass cls;
static JavaVM *gJavaVM = 0;
JNIEnv* env = 0;
/* JNIEnv of the thread running the emulator (callbacks must use the
 * calling thread's env, and the emulator no longer runs on the UI thread) */
static JNIEnv* cb_env = 0;
jmethodID midAudioCallback;
jmethodID midVideoCallback;

jint JNI_OnLoad(JavaVM *jvm, void *reserved) {
	LOGI("JNI_OnLoad");
	gJavaVM = jvm;
	int status = (*gJavaVM)->GetEnv(gJavaVM, (void **) &env, JNI_VERSION_1_4);
	cls = (*env)->FindClass(env, "com/littlefluffytoys/beebdroid/Beebdroid");
	midAudioCallback = (*env)->GetMethodID(env, cls, "audioCallback", "(II)V");
	midVideoCallback = (*env)->GetMethodID(env, cls, "videoCallback", "()V");

	//importGLInit();

	return JNI_VERSION_1_4;

}
/* Reset the disc controller for the current machine (8271 or 1770). */
static void reset_fdc() {
	if (machine_model == MODEL_B) {
		reset8271();
	} else {
		wd1770_reset();
	}
}

void reset_all() {
	mem_reset();
	tape_reset();
	disc_reset();
	ssd_reset();
	reset6502();
	resetsysvia();
	resetuservia();
	reset_fdc();
}

JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcBreak(JNIEnv * env, jobject  obj, jint flags) {
	LOGI("bbcBreak");

	autoboot = 0;
	resetting = 1;
	reset_all();

	the_cpu->pc_triggers[0]=0;
	the_cpu->pc_triggers[1]=0;
	the_cpu->pc_triggers[2]=0;
	the_cpu->pc_triggers[3]=0;

}


extern int ssd_changed[2];

/* 1 if the disc in drive 0 has been written to since the last call. */
JNIEXPORT jint JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcTakeDiscChanged(JNIEnv * env, jobject  obj) {
	int changed = ssd_changed[0];
	ssd_changed[0] = 0;
	return changed;
}

/* RS423 serial link: connect/disconnect, and move bytes each frame. */
JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcSerialConnect(JNIEnv * env, jobject  obj, jint connected) {
	rs423_connect(connected);
}

JNIEXPORT jint JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcSerialTake(JNIEnv * env, jobject  obj, jbyteArray out) {
	uint8_t buf[4096];
	int max = (*env)->GetArrayLength(env, out);
	int n = rs423_take(buf, max < (int) sizeof buf ? max : (int) sizeof buf);
	if (n > 0)
		(*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte*) buf);
	return n;
}

JNIEXPORT jint JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcSerialGive(JNIEnv * env, jobject  obj, jbyteArray in, jint len) {
	uint8_t buf[4096];
	if (len > (int) sizeof buf)
		len = sizeof buf;
	(*env)->GetByteArrayRegion(env, in, 0, len, (jbyte*) buf);
	return rs423_give(buf, len);
}

/* Insert a UEF tape image (path to a file in app storage). */
JNIEXPORT jboolean JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcLoadTape(JNIEnv * env, jobject  obj, jstring jpath) {
	const char* path = (*env)->GetStringUTFChars(env, jpath, 0);
	int ok = tape_load(path);
	(*env)->ReleaseStringUTFChars(env, jpath, path);
	return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcSetFastTape(JNIEnv * env, jobject  obj, jint fast) {
	tape_fast = fast ? 1 : 0;
}

/* Read a byte of main RAM (used to check the OS keyboard status). */
JNIEXPORT jint JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcPeek(JNIEnv * env, jobject  obj, jint addr) {
	return the_cpu->mem[addr & 0xFFFF];
}

/* Master 128 CMOS RAM (64 bytes): load before bbcSetMachine, save on pause. */
JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcSetCmos(JNIEnv * env, jobject  obj, jbyteArray data) {
	jsize len = (*env)->GetArrayLength(env, data);
	jbyte* bytes = (*env)->GetByteArrayElements(env, data, 0);
	cmos_load((const uint8_t*)bytes, len);
	(*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
}

JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcGetCmos(JNIEnv * env, jobject  obj, jbyteArray data) {
	if ((*env)->GetArrayLength(env, data) < 64) {
		return;
	}
	jbyte* bytes = (*env)->GetByteArrayElements(env, data, 0);
	cmos_save((uint8_t*)bytes);
	(*env)->ReleaseByteArrayElements(env, data, bytes, 0);
}

/*
 * Select the machine type (MODEL_B / MODEL_BPLUS / MODEL_MASTER, see mem.h)
 * and which paged banks are sideways RAM, then power-on reset. The Java side
 * has already loaded the right ROMs into the RAM/ROM buffers.
 */
JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcSetMachine(JNIEnv * env, jobject  obj, jint model, jint swramMask) {
	LOGI("bbcSetMachine %d swram=%04X", model, swramMask);
	for (int i = 0; i < 16; i++) {
		swram[i] = (swramMask >> i) & 1;
	}
	mem_init(model);
	{
		extern int cpu_65c02;
		cpu_65c02 = (model == MODEL_MASTER);
	}
	if (model == MODEL_MASTER) {
		cmos_reset();
	}
	autoboot = 0;
	ctrlboot = 0;
	reset_all();
}

/*
 * The BREAK key. On a real BBC Micro this is wired to the 6502 reset line,
 * not the keyboard matrix. A plain BREAK is a soft reset (memory is kept);
 * the OS does a hard reset if CTRL is held, and boots the disc if SHIFT is
 * held. flags: 1 = CTRL, 2 = SHIFT.
 */
JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcPressBreak(JNIEnv * env, jobject  obj, jint flags) {
	LOGI("bbcPressBreak %d", flags);
	if (flags & 1) {
		ctrlboot = 50;
	}
	if (flags & 2) {
		autoboot = 150;
	}
	resetting = 1;
}

/*
 * Analogue joystick (via the BBC's ADC) and fire buttons (System VIA PB4/5).
 * x, y: -128 (left/up) .. 127 (right/down). fire: 0 or 1.
 */
JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcSetJoystick(JNIEnv * env, jobject  obj, jint stick, jint x, jint y, jint fire) {
	stick &= 1;
	int vx = (128 - x) * 256, vy = (128 - y) * 256;
	if (vx < 0) vx = 0;
	if (vx > 0xFFFF) vx = 0xFFFF;
	if (vy < 0) vy = 0;
	if (vy > 0xFFFF) vy = 0xFFFF;
	joyaxis[stick * 2] = vx;
	joyaxis[stick * 2 + 1] = vy;
	joybutton[stick] = fire ? 1 : 0;
}

JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcLoadDisc(JNIEnv * env, jobject  obj, jobject directBuffer, jint do_autoboot, jint double_sided)
{
	LOGI("bbcLoadDisc");

	unsigned int size = (*env)->GetDirectBufferCapacity(env, directBuffer);
	unsigned char* disc = (*env)->GetDirectBufferAddress(env, directBuffer);

	// Loader 0 = single-sided SSD, 1 = double-sided interleaved DSD (see disc.c)
	loaddisc(0, double_sided ? 1 : 0, disc, size);

	if (do_autoboot) {
		autoboot = 150;
		resetting = 1;
		resetsysvia();
	}
}

JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcSetTriggers(JNIEnv * env, jobject  obj, jshortArray pc_triggers)
{
	LOGI("bbcSetTriggers");

	unsigned int c = (*env)->GetArrayLength(env, pc_triggers);
	unsigned short* tmp = (*env)->GetShortArrayElements(env, pc_triggers, 0);
	the_cpu->pc_triggers[0]=0;
	the_cpu->pc_triggers[1]=0;
	the_cpu->pc_triggers[2]=0;
	the_cpu->pc_triggers[3]=0;
	if (c>0) the_cpu->pc_triggers[0]=tmp[0];
	if (c>1) the_cpu->pc_triggers[1]=tmp[1];
	if (c>2) the_cpu->pc_triggers[2]=tmp[2];
	if (c>3) the_cpu->pc_triggers[3]=tmp[3];
}



JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcExit(JNIEnv * env, jobject  obj) {
	//moncleanup();
}



JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcInit(JNIEnv * env, jobject  obj,
		jobject amem, jobject aroms, jobject audiobuff, jint firstTime) {

	LOGI("bbcInit");
	autoboot = 0;

	// Profiling
	//monstartup("bbcmicro.so");

	// Get reference to the Java Beebdroid object (needed for callbacks)
	if (g_obj) {
		(*env)->DeleteGlobalRef(env, g_obj);
	}
	g_obj = (*env)->NewGlobalRef(env, obj);

	// Get pointers to memory and ROMs arrays, allocated on the Java side.
	the_cpu->mem = (*env)->GetDirectBufferAddress(env, amem);
	roms = (*env)->GetDirectBufferAddress(env, aroms);

	// Get sound buffer details
	numSndbufSamples = (*env)->GetDirectBufferCapacity(env, audiobuff);
	sndbuf = (short*) (*env)->GetDirectBufferAddress(env, audiobuff);

	if (firstTime) {
		mem_init(MODEL_B);
	}


	// First-time init
	if (firstTime) {
		LOGI("calling initvideo()");
		initvideo();
		makemode7chars();

		reset_all();

		initsound();
		initadc();
	}

	LOGI("exiting initbbc()");
}



JNIEXPORT jint JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcRun(JNIEnv * env, jobject  obj)
{
	cb_env = env;

	if (autoboot)
		autoboot--;
	if (ctrlboot)
		ctrlboot--;

	exec6502();

	checkkeys();

	// Break!
	if (resetting) {
		LOGI("resetting... ");
		reset6502();
		reset_fdc();
		resetting = 0;
	}


	return the_cpu->pc_trigger_hit;
}




extern void dump_pages();

JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcKeyEvent(JNIEnv * env, jobject  obj, jint vkey, jint flags, jint down) {
	//if (vkey==0xaa) return;
	if (vkey&0x100) {
		vkey &= 0xff;
		flags = 1;
	}
	if (vkey&0x200) {
		vkey &= 0xff;
		flags = 0;
	}
	int col=vkey&15;
	int row=(vkey>>4)&15;

	if (down && vkey==0x37) {
		dump_pages();
	}

	// SHIFT state after this event (computed on the Java side)
	keys[0][0] = flags ? 1 : 0;
	// Press / unpress the key
	keys[col][row] = down? 1:0;
	//LOGI("Key event %d,%d = %d", col, row, down);
}







extern uint8_t* load_cpu(uint8_t* p);
extern uint8_t* save_cpu(uint8_t* p);
extern uint8_t* load_video(uint8_t* p);
extern uint8_t* save_video(uint8_t* p);
extern uint8_t* load_sysvia(uint8_t* p);
extern uint8_t* save_sysvia(uint8_t* p);

JNIEXPORT int JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcSerialize(JNIEnv * env, jobject  obj, jbyteArray abuff) {

	LOGI("bbcSerialize");
	uint8_t* buff = (uint8_t*) (*env)->GetByteArrayElements(env, abuff, 0);
	uint8_t* buff_orig = buff;

	// RAM
	memcpy(buff, the_cpu->mem, 65536);
	buff += 65536;

	// Save state
	buff = save_cpu(buff);
	buff = save_video(buff);
	buff = save_sysvia(buff);

	/* Extension block (B+/Master/sideways RAM): machine, paging registers
	 * and the extra RAM. Older saves end before this marker. */
	{
		jsize cap = (*env)->GetArrayLength(env, abuff);
		int need = 3 + 2 + 0x5000 + 0x3000 + 0x2000 + 2 + 16 * 16384;
		if ((buff - buff_orig) + need <= cap) {
			*buff++ = 'M'; *buff++ = '2';
			*buff++ = (uint8_t)machine_model;
			*buff++ = ram_fe30;
			*buff++ = ram_fe34;
			memcpy(buff, mem_shadow_ram() + 0x3000, 0x5000); buff += 0x5000;
			memcpy(buff, mem_private_ram(), 0x3000); buff += 0x3000;
			memcpy(buff, mem_hazel_ram(), 0x2000); buff += 0x2000;
			int mask = 0;
			for (int i = 0; i < 16; i++) if (swram[i]) mask |= 1 << i;
			*buff++ = mask & 0xFF; *buff++ = (mask >> 8) & 0xFF;
			for (int i = 0; i < 16; i++) {
				if (swram[i]) {
					memcpy(buff, roms + i * 16384, 16384);
					buff += 16384;
				}
			}
		}
	}

	int size = (int)(buff - buff_orig);
	(*env)->ReleaseByteArrayElements(env, abuff, (jbyte*)buff_orig, 0);   /* copy back */
	return size;
}

JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcDeserialize(JNIEnv * env, jobject  obj, jbyteArray abuff) {

	LOGI("bbcDeserialize");
	uint8_t* buff = (uint8_t*) (*env)->GetByteArrayElements(env, abuff, 0);
	uint8_t* buff_orig = buff;

	// RAM
	memcpy(the_cpu->mem, buff, 65536);
	buff += 65536;

	// Video controller registers
	buff = load_cpu(buff);
	buff = load_video(buff);
	buff = load_sysvia(buff);

	/* Extension block, if present and for the current machine */
	{
		jsize len = (*env)->GetArrayLength(env, abuff);
		if ((buff - buff_orig) + 5 <= len && buff[0] == 'M' && buff[1] == '2'
				&& buff[2] == (uint8_t)machine_model) {
			uint8_t fe30 = buff[3], fe34 = buff[4];
			buff += 5;
			if ((buff - buff_orig) + 0xA002 <= len) {
				memcpy(mem_shadow_ram() + 0x3000, buff, 0x5000); buff += 0x5000;
				memcpy(mem_private_ram(), buff, 0x3000); buff += 0x3000;
				memcpy(mem_hazel_ram(), buff, 0x2000); buff += 0x2000;
				int mask = buff[0] | (buff[1] << 8);
				buff += 2;
				for (int i = 0; i < 16; i++) {
					if ((mask >> i) & 1) {
						if ((buff - buff_orig) + 16384 > len) break;
						if (swram[i]) memcpy(roms + i * 16384, buff, 16384);
						buff += 16384;
					}
				}
			}
			if (machine_model != MODEL_B) mem_write_acccon(fe34);
			mem_write_romsel(fe30);
		} else {
			/* Old save (Model B): re-page the ROM the OS last selected */
			mem_write_romsel(the_cpu->mem[0xF4]);
		}
	}

	(*env)->ReleaseByteArrayElements(env, abuff, (jbyte*)buff_orig, JNI_ABORT);   /* read only */
}

void givealbuffer(int16_t *buf, int pos, int cb) {
	//numSndbufSamples = (*env)->GetArrayLength(env, aaudiobuff);
	// (*env)->ReleaseByteArrayElements(env, aaudiobuff, 0);

	//LOGI("givealbuffer! %02X %02X %02X %02X %02X %02X %02X %02X", buf[0], buf[1], buf[2], buf[3], buf[4], buf[5], buf[6], buf[7]);
	(*cb_env)->CallVoidMethod(cb_env, g_obj, midAudioCallback, pos, cb);

}




/*
 * Clears the bitmap to the specified color
 */
void clear_to_color(BITMAP *bitmap, int color) {
	LOGI("clear_to_color");
	int x,y;
	unsigned char* pixels = bitmap->pixels;
	for (y=0 ; y<bitmap->height ; y++) {
		for (x=0 ; x<bitmap->width ; x++) {
			pixels[x] = color;
		}
		pixels += bitmap->stride;
	}
}

/*
 * Sets the entire palette of 256 colors. You should provide an array of 256 RGB structures.
 * Unlike set_color(), there is no need to call vsync() before this function
 */

unsigned short RGB_TO_565(unsigned int rgb) {
	return (RED(rgb)>>3)<<11 | ((GREEN(rgb)>>2)<<5) | ((BLUE(rgb)>>3));
}

void set_palette(int* p) {
	LOGI("set_palette");
	int i;
	current_palette16 = (unsigned short*)malloc(2*256);
	for (i=0 ; i<256 ; i++) {
		current_palette16[i] = RGB_TO_565(p[i]);
	}
}



extern int s_firstx, s_lastx, s_firsty, s_lasty;


JNIEXPORT jint JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcGetThumbnail(JNIEnv * env, jobject  obj, jobject jbitmap)
{
	AndroidBitmapInfo info;
	void* pixels;
	int ret;

    if ((ret = AndroidBitmap_getInfo(env, jbitmap, &info)) < 0) {
        LOGE("AndroidBitmap_getInfo() failed ! error=%d", ret);
        return ret;
    }


    if ((ret = AndroidBitmap_lockPixels(env, jbitmap, &pixels)) < 0) {
        LOGE("AndroidBitmap_lockPixels() failed ! error=%d", ret);
    }

	uint8_t* pixelsSrc = (uint8_t*)(b->pixels + s_firsty * b->stride);
	uint8_t* pixelsDst = (uint8_t*)(pixels   + 0 * info.stride);
	int cx = s_lastx - s_firstx;
	int cy = s_lasty - s_firsty;
	int y;
	for (y=0 ; y<cy ; y++) {
		memcpy(pixelsDst, pixelsSrc + s_firstx*2, cx*2);
		pixelsSrc += b->stride;
		pixelsDst += info.stride;
	}
    AndroidBitmap_unlockPixels(env, jbitmap);
    return 0;
}

/*

JNIEXPORT jint JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcRender(JNIEnv * env, jobject  obj, jobject jbitmap)
{
	AndroidBitmapInfo info;
    void*              pixels;
    int                ret;

    if (b == NULL) {
    	return;
    }

    if ((ret = AndroidBitmap_getInfo(env, jbitmap, &info)) < 0) {
        LOGE("AndroidBitmap_getInfo() failed ! error=%d", ret);
        return ret;
    }


    if ((ret = AndroidBitmap_lockPixels(env, jbitmap, &pixels)) < 0) {
        LOGE("AndroidBitmap_lockPixels() failed ! error=%d", ret);
    }


	if (screenblitinfo.source_y<0) {
		screenblitinfo.height += screenblitinfo.source_y;
		screenblitinfo.dest_y -= screenblitinfo.source_y;
		screenblitinfo.source_y=0;
	}
	if (screenblitinfo.source_y<64000) {
		screenblitinfo.pixels = pixels;
		screenblitinfo.stride = info.stride;
		screenblitinfo.source_y >>= 1;
		register unsigned char*  pixelsSrc = (unsigned char*)(b->pixels + screenblitinfo.source_y * b->stride);
		register unsigned short* pixelsDst = (unsigned short*)(pixels   + screenblitinfo.dest_y   * info.stride);
		pixelsDst += screenblitinfo.dest_x;
		register int x,y;
		register unsigned short* pal = current_palette16;
		for (y=0 ; y<screenblitinfo.height>>1 ; y++) {
			for (x=0 ; x<screenblitinfo.width; x+=4) {
				// Read 4 pixel values at once (source bitmap is 8-bit)
				register uint32_t pixval = *(uint32_t*)(pixelsSrc+xoff+x);
				// Write 2 output pixel values at a time
				*(unsigned int*)(pixelsDst + x) = (pal[(pixval&0xff00u)>>8]<<16) | pal[pixval&0xff];
				*(unsigned int*)(pixelsDst + x + 2) = (pal[pixval>>24]<<16) | pal[(pixval&0xff0000u)>>16];
			}
			pixelsSrc += b->stride;
			pixelsDst += info.stride/2;
		}
	}


    AndroidBitmap_unlockPixels(env, jbitmap);
    return (((crtc[9]+1)*crtc[4]) <<16) | (crtc[1]*8);
}*/

BITMAP *create_bitmap(int width, int height) {
//	LOGI("create_bitmap %d x %d on 0x%X", width, height, g_obj);
	BITMAP* bmp = (BITMAP*)malloc(sizeof(BITMAP));
	bmp->width=width;
	bmp->height=height;
	bmp->bpp = 16;
	bmp->stride = width * (16/8);
	bmp->pixels = (unsigned char*) malloc(bmp->stride*height);
	return bmp;
}

typedef struct _VERTEX {
    float x;
    float y;
    float z;
    float s;
    float t;
} VERTEX;

VERTEX vertexes[4] = {
        {-1,-1,-1,  0,0.5f},
        { 1,-1,-1,  1,0.5f},
        {-1, 1,-1,  0,0},
        { 1, 1,-1,  1,0}
};

short indexes[4] = {0,1,2,3};


int tex;
int beebview_width;
int beebview_height;

static void checkGlError(const char* op) {
    GLint error;
    for (error = glGetError(); error; error = glGetError()) {
        LOGI("after %s() glError (0x%x)\n", op, error);
    }
}
GLuint loadShader(GLenum shaderType, const char* pSource) {
    GLuint shader = glCreateShader(shaderType);
    if (shader) {
        glShaderSource(shader, 1, &pSource, NULL);
        glCompileShader(shader);
        GLint compiled = 0;
        glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
        if (!compiled) {
            GLint infoLen = 0;
            glGetShaderiv(shader, GL_INFO_LOG_LENGTH, &infoLen);
            if (infoLen) {
                char* buf = (char*) malloc(infoLen);
                if (buf) {
                    glGetShaderInfoLog(shader, infoLen, NULL, buf);
                    LOGE("Could not compile shader %d:\n%s\n",
                         shaderType, buf);
                    free(buf);
                }
                glDeleteShader(shader);
                shader = 0;
            }
        }
    }
    return shader;
}

GLuint vertexBufferId;
GLuint indexBufferId;
GLuint gProgram;
GLuint gvPositionHandle;
GLuint gvTexCoord;

#define ATTRIB_VERTEX 1
#define ATTRIB_TEXCOORD 2

static const char gVertexShader[] =
        "attribute vec4 vPosition;\n"
        "attribute vec2 texcoord;\n"
        "varying mediump vec2 v_texcoord;\n"
                "void main() {\n"
                "  gl_Position = vPosition;\n"
                "  v_texcoord = texcoord;\n"
                "}\n";


static const char* gFragmentShader = "\
    varying mediump vec2 v_texcoord;\n\
    uniform sampler2D texture;\n\
    \n\
    void main()\n\
    {\n\
    gl_FragColor = texture2D(texture, v_texcoord);\n\
    }\n\
    ";

/* "CRT look": slight barrel curve, dark gaps between scanlines and darker
 * edges. u_rect is the picture's area in the texture (s0, t0, s1, t1) and
 * u_lines the number of BBC scanlines in it. */
static const char* gCrtFragmentShader =
    "precision mediump float;\n"
    "varying mediump vec2 v_texcoord;\n"
    "uniform sampler2D texture;\n"
    "uniform vec4 u_rect;\n"
    "uniform float u_lines;\n"
    "void main() {\n"
    "  vec2 uv = (v_texcoord - u_rect.xy) / (u_rect.zw - u_rect.xy);\n"
    "  vec2 c = uv * 2.0 - 1.0;\n"
    "  c *= 1.0 + 0.045 * (c.yx * c.yx);\n"
    "  if (abs(c.x) > 1.0 || abs(c.y) > 1.0) { gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0); return; }\n"
    "  vec2 p = c * 0.5 + 0.5;\n"
    "  vec3 col = texture2D(texture, u_rect.xy + p * (u_rect.zw - u_rect.xy)).rgb;\n"
    "  float scan = 0.6 + 0.4 * sin(fract(p.y * u_lines) * 3.14159);\n"
    "  float vig = 1.0 - 0.3 * dot(c * c, vec2(0.5, 0.5));\n"
    "  gl_FragColor = vec4(min(col * scan * vig * 1.15, 1.0), 1.0);\n"
    "}\n";

GLuint gProgramCrt;
static GLint uCrtRect = -1, uCrtLines = -1;

static GLuint linkProgram(GLuint vs, GLuint fs)
{
    GLuint p = glCreateProgram();
    glAttachShader(p, vs);
    glAttachShader(p, fs);
    glBindAttribLocation(p, ATTRIB_VERTEX, "vPosition");
    glBindAttribLocation(p, ATTRIB_TEXCOORD, "texcoord");
    glLinkProgram(p);
    GLint ok = GL_FALSE;
    glGetProgramiv(p, GL_LINK_STATUS, &ok);
    if (ok != GL_TRUE) {
        LOGE("Could not link CRT program");
        glDeleteProgram(p);
        return 0;
    }
    return p;
}

//
// bbcInitGl
//
JNIEXPORT jint JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcInitGl(JNIEnv * env, jobject  obj, jint width, jint height)
{
	beebview_width = width;
	beebview_height = height;

    GLuint vertexShader = loadShader(GL_VERTEX_SHADER, gVertexShader);
    if (!vertexShader) {
        return 0;
    }

    GLuint pixelShader = loadShader(GL_FRAGMENT_SHADER, gFragmentShader);
    if (!pixelShader) {
        return 0;
    }

    gProgram = glCreateProgram();
    glAttachShader(gProgram, vertexShader);
    checkGlError("glAttachShader");
    glAttachShader(gProgram, pixelShader);
    checkGlError("glAttachShader");

    glBindAttribLocation(gProgram, ATTRIB_VERTEX, "vPosition");
    glBindAttribLocation(gProgram, ATTRIB_TEXCOORD, "texcoord");

    glLinkProgram(gProgram);
    GLint linkStatus = GL_FALSE;
    glGetProgramiv(gProgram, GL_LINK_STATUS, &linkStatus);
    if (linkStatus != GL_TRUE) {
        GLint bufLength = 0;
        glGetProgramiv(gProgram, GL_INFO_LOG_LENGTH, &bufLength);
        if (bufLength) {
            char* buf = (char*) malloc(bufLength);
            if (buf) {
                glGetProgramInfoLog(gProgram, bufLength, NULL, buf);
                LOGE("Could not link program:\n%s\n", buf);
                free(buf);
            }
        }
        glDeleteProgram(gProgram);
        gProgram = 0;
    }

    if (!gProgram) {
        LOGE("Could not create program.");
        return 0;
    }
    /* Optional CRT shader; without it the plain picture is used */
    gProgramCrt = 0;
    GLuint crtShader = loadShader(GL_FRAGMENT_SHADER, gCrtFragmentShader);
    if (crtShader) {
        gProgramCrt = linkProgram(vertexShader, crtShader);
        if (gProgramCrt) {
            uCrtRect = glGetUniformLocation(gProgramCrt, "u_rect");
            uCrtLines = glGetUniformLocation(gProgramCrt, "u_lines");
        }
    }

    gvPositionHandle = glGetAttribLocation(gProgram, "vPosition");
    checkGlError("glGetAttribLocation");
    gvTexCoord = glGetAttribLocation(gProgram, "texcoord");
    checkGlError("glGetAttribLocation");

 	glEnable(GL_TEXTURE_2D);
    glGenBuffers(1, &vertexBufferId);
    glGenBuffers(1, &indexBufferId);

 	// Get a texture ID
	int textures[] = {1};
	glGenTextures(1, textures);
	tex = textures[0];

	// Set up the texture
	glBindTexture(GL_TEXTURE_2D, tex);
	glTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
	glTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

	// Assign the bitmap pixels to the texture
	glTexImage2D(GL_TEXTURE_2D,
		0,
		GL_RGB,
		1024,
		512,
		0,
		GL_RGB,
		GL_UNSIGNED_SHORT_5_6_5,
		b->pixels);

	return 0;
}



extern int display_flags;

JNIEXPORT void JNICALL Java_com_littlefluffytoys_beebdroid_Beebdroid_bbcSetDisplay(JNIEnv * env, jobject  obj, jint flags) {
	display_flags = flags;
}

void blit_to_screen(int source_x, int source_y, int width, int height)
{
	int vx = 0, vy = 0, vw = beebview_width, vh = beebview_height;
	if ((display_flags & 2) && width > 0 && height > 0 && vw > 0 && vh > 0) {
		/* Keep the BBC's proportions: 640 pixels by 256 lines fill a 4:3
		 * screen, so width/height = (w/640*4) / (h/256*3) = w / (1.875 h) */
		float aspect = (float)width / (1.875f * (float)height);
		/* "Taller in portrait": allow up to 1.6x vertical stretch on a tall
		 * screen, about what the original Beebdroid showed, so wide games
		 * aren't tiny. Still never more than the space available. */
		if ((display_flags & 8) && vh > vw) {
			aspect /= 1.6f;
		}
		if ((float)vw / (float)vh > aspect) {
			vw = (int)(vh * aspect + 0.5f);
			vx = (beebview_width - vw) / 2;            /* centred left-right */
		} else {
			vh = (int)(vw / aspect + 0.5f);
			vy = beebview_height - vh;                 /* at the top (GL y is upwards) */
		}
	}
	glViewport(0, 0, beebview_width, beebview_height);
	glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
	glClear(GL_COLOR_BUFFER_BIT);
	glViewport(vx, vy, vw, vh);

    glBindTexture(GL_TEXTURE_2D, tex);

    //LOGI("blit_to_screen source_y=%d, height=%d", source_y, height);
    vertexes[0].s = vertexes[2].s = (float)source_x / (float)1024.0f;
    vertexes[1].s = vertexes[3].s = (float)(source_x+width) / (float)1024.0f;
    vertexes[2].t = vertexes[3].t = (float)source_y / (float)512.0f;
    vertexes[0].t = vertexes[1].t = (float)(source_y+height) / (float)512.0f;

    glBindBuffer(GL_ARRAY_BUFFER, vertexBufferId);
    glBufferData(GL_ARRAY_BUFFER, sizeof(vertexes), vertexes, GL_STATIC_DRAW);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indexBufferId);
    glBufferData(GL_ELEMENT_ARRAY_BUFFER, sizeof(indexes), indexes, GL_STATIC_DRAW);


    // Update the texture with the updated bitmap pixels
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0,0,
            	             1024,320, GL_RGB, GL_UNSIGNED_SHORT_5_6_5, b->pixels);


    if ((display_flags & 4) && gProgramCrt) {
        glUseProgram(gProgramCrt);
        glUniform4f(uCrtRect, source_x / 1024.0f, source_y / 512.0f,
                    (source_x + width) / 1024.0f, (source_y + height) / 512.0f);
        glUniform1f(uCrtLines, (float)height);
    } else {
        glUseProgram(gProgram);
    }

    glBindBuffer(GL_ARRAY_BUFFER, vertexBufferId);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indexBufferId);

    glVertexAttribPointer(gvPositionHandle, 3, GL_FLOAT, GL_FALSE, sizeof(VERTEX), 0);
    glEnableVertexAttribArray(gvPositionHandle);
    glVertexAttribPointer(gvTexCoord, 2, GL_FLOAT, GL_FALSE, sizeof(VERTEX), (void*)(3*sizeof(float)));
    glEnableVertexAttribArray(gvTexCoord);
    glDrawElements(GL_TRIANGLE_STRIP, 4, GL_UNSIGNED_SHORT, 0);

	// Swap buffers on the java side (also updates FPS display)
	(*cb_env)->CallVoidMethod(cb_env, g_obj, midVideoCallback);

}




/* generate_332_palette:
 *  Used when loading a truecolor image into an 8 bit bitmap, to generate
 *  a 3.3.2 RGB palette.
 */
#define MAKE_RGB(r,g,b) ((b<<16)|(g<<8)|r)

void generate_332_palette(int* pal)
{
   int c;

   for (c=0; c<PAL_SIZE; c++) {
	   unsigned char r = ((c>>5)&7) * 255/7;
	   unsigned char g = ((c>>2)&7) * 255/7;
	   unsigned char b = (c&3) * 255/3;
	   pal[c] = MAKE_RGB(r,g,b);
   }
}


/*void updatewindowsize(int x, int y)
{
	x=(x+3)&~3; y=(y+3)&~3;
	if (x<128) x=128;
	if (y<64)  y=64;
	if (windx!=x || windy!=y) {
		windx=winsizex=x; windy=winsizey=y;
		set_palette(pal);
	}
}*/




int page_hits[256];
int inpage_hits[256];
int inpage = 0x32;

void chk_triggers(M6502* cpu, uint16_t pc) {
	page_hits[pc>>8]++;

	if (pc>>8 == inpage) {
		inpage_hits[pc&255]++;
	}
}

void dump_pages() {
	int i;
	LOGI("Page dump:");
	for (i=0 ; i<128 ; i++) {
		if (page_hits[i] > 0) {
			LOGI("Page 0x%04X hit %d times", i*256, page_hits[i]);
			page_hits[i] = 0;
		}
	}
	LOGI("In-page dump:");
	for (i=0 ; i<256 ; i++) {
		if (inpage_hits[i] > 0) {
			LOGI("0x%02X%02X hit %d times", inpage, i, inpage_hits[i]);
			inpage_hits[i] = 0;
		}
	}
}

void closebbc()
{
        closedisc(0);
        closedisc(1);

}

