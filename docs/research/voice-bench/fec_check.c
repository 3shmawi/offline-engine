#include <opus.h>
#include <stdio.h>
#include <stdlib.h>
int main(int c,char**v){int br=atoi(v[1]),loss=atoi(v[2]),ms=atoi(v[3]),maxwb=atoi(v[4]);int e;OpusEncoder*E=opus_encoder_create(16000,1,OPUS_APPLICATION_VOIP,&e);
opus_encoder_ctl(E,OPUS_SET_BITRATE(br));opus_encoder_ctl(E,OPUS_SET_INBAND_FEC(1));opus_encoder_ctl(E,OPUS_SET_PACKET_LOSS_PERC(loss));opus_encoder_ctl(E,OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
if(maxwb)opus_encoder_ctl(E,OPUS_SET_BANDWIDTH(OPUS_BANDWIDTH_WIDEBAND));
int N=16*ms;short b[1920];unsigned char p[1500];long n=0,f=0,by=0,mb=0;while(fread(b,2,N,stdin)==N){int l=opus_encode(E,b,N,p,1500);n++;by+=l;f+=opus_packet_has_lbrr(p,l)>0;mb+=opus_packet_get_bandwidth(p)<OPUS_BANDWIDTH_WIDEBAND;}
printf("br %d loss %d ms %d fixedWB %d: packets %ld, with FEC %.0f%%, below WB %.0f%%, avg %.1f B\n",br,loss,ms,maxwb,n,100.*f/n,100.*mb/n,(double)by/n);}
