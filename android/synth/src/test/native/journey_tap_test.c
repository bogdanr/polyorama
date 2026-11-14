/* The optional visual observer must leave audio bit-identical. */
#include "pse.h"
#include "amy.h"
#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <string.h>
extern void (*amy_journey_observer)(uint16_t,uint8_t,const SAMPLE*,uint16_t);
static SAMPLE stages[5][256];
static int visits[5];
static double drive_difference,echo_difference,reverb_difference;
static void observe(uint16_t bus,uint8_t stage,const SAMPLE*buf,uint16_t len){
 if(bus!=4||stage>4)return;
 assert(len*AMY_NCHANS<=256);memcpy(stages[stage],buf,len*AMY_NCHANS*sizeof(SAMPLE));visits[stage]++;
 if(stage==1)for(int i=0;i<len*AMY_NCHANS;i++)drive_difference+=fabs(S2F(buf[i])-S2F(stages[0][i]));
 if(stage==3)for(int i=0;i<len*AMY_NCHANS;i++)echo_difference+=fabs(S2F(buf[i])-S2F(stages[2][i]));
 if(stage==4)for(int i=0;i<len*AMY_NCHANS;i++)reverb_difference+=fabs(S2F(buf[i])-S2F(stages[3][i]));
}
static void start(void){pse_config c=pse_default_config();c.output=PSE_OUT_NONE;c.default_synths=0;c.tap_frames=0;assert(pse_start(&c)==0);assert(pse_send("v0w0f220a0.4y4l1Z")==0);}
int main(void){
 int16_t first[4096*2],second[4096*2],block[128*2];
 /* pse_start installs the engine's own observer (the VMS-1 taps); the test swaps in its own after it. */
 start();amy_journey_observer=0;for(int i=0;i<4096;i+=128)pse_render(first+i*2,128);pse_stop();
 start();amy_journey_observer=observe;for(int i=0;i<4096;i+=128)pse_render(second+i*2,128);
 long energy=0;for(int i=0;i<4096*2;i++)energy+=first[i]<0?-first[i]:first[i];assert(energy>0);
 assert(memcmp(first,second,sizeof first)==0);
 for(int i=0;i<5;i++)assert(visits[i]>0);
 assert(drive_difference==0&&echo_difference==0&&reverb_difference==0);
 assert(pse_send("y4GC1GD5GM0.7Zy4M0.4,120,1000,0.4,0.5Zy4h0.5,0.75,0.5,3000Z")==0);
 for(int i=0;i<96000;i+=128)pse_render(block,128);
 assert(drive_difference>0&&echo_difference>0&&reverb_difference>0);
 pse_stop();amy_journey_observer=0;
 puts("PASS: observer audio bit-identical; actual drive, echo and reverb contributions captured.");return 0;
}
