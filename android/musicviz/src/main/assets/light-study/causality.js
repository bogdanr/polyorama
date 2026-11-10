// Explanatory geometry, never an audio renderer. Constants match StudyAudio's AMY wires.
import {clamp} from './signal.js';
export const ROUTE=[
 {name:'Sources',color:'#3fd8e8'}, {name:'Level',color:'#d9d9d9'},
 {name:'Envelope',color:'#a6e86b'}, {name:'Filter',color:'#d5ec45'},
 {name:'Drive',color:'#ffb54a'}, {name:'Chorus',color:'#3fd8e8'},
 {name:'Delay',color:'#3fd8e8'}, {name:'Reverb',color:'#d9d9d9'}, {name:'Out',color:'#d9d9d9'}
];
export const CONTROL={
 level:{stage:1,screen:0,explain:'Changes the height of the source signal. Existing effect tails can continue.'},
 shape:{stage:2,screen:1,explain:'Switches between the original recorded hit and an added attack / decay shape.'},
 attack:{stage:2,screen:1,explain:'Longer attack makes the rise slower; the peak moves to the right.'},
 decay:{stage:2,screen:1,explain:'Longer decay stretches the fall from the peak.'},
 sustain:{stage:2,screen:1,explain:'Raises or lowers the held level; it does not set a duration.'},
 release:{stage:2,screen:1,explain:'Longer release stretches the tail after the key is released.'},
 filter:{stage:3,screen:1,explain:'Bypass passes the full signal; enabling the filter removes high-frequency detail.'},
 cutoff:{stage:3,screen:1,explain:'Moves the boundary. Harmonics above it shrink; the outgoing wave becomes smoother.'},
 resonance:{stage:3,screen:1,explain:'Raises a narrow peak near cutoff, emphasizing that band.'},
 drive:{stage:4,screen:2,explain:'Bends and flattens peaks. The grey input and amber output show the same signal.'},
 chorus:{stage:5,screen:2,explain:'Adds stronger, slowly shifting copies around the dry signal.'},
 delay:{stage:6,screen:2,explain:'Changes the height of the repeated signals, leaving the dry signal intact.'},
 time:{stage:6,screen:2,explain:'Moves repetitions apart on a fixed time scale. Delay must be above zero to hear them.'},
 feedback:{stage:6,screen:2,explain:'Makes later repetitions persist. With Delay at zero this remains a bypassed preview.'},
 reverb:{stage:7,screen:2,explain:'Adds more diffuse reflected sound. Room size stays fixed; this controls the wet level.'}
};
export function clipCurve(x,drive){if(drive===0)return x;const v=clamp(x*(1+12*drive),-1,1);return x*(1-drive)+drive*(v-v*v*v/3);}
export function filterGain(freq,p,drum=false){if(!p.filter)return 1;const r=freq/p.cutoff,q=.7+5*p.resonance;const g=1/Math.sqrt((1-r*r)**2+(r/q)**2);return g**(drum?1:2);}
export function echoTrain(p,seconds=4){const a=[{time:0,amp:1,dry:true}];for(let i=1;i<=32&&i*p.time<=seconds;i++){const amp=p.delay*.6*(p.feedback*.85)**(i-1);a.push({time:i*p.time,amp,dry:false});}return a;}
export function envelopeGeometry(p,drum=false){const hold=drum?0:1,total=p.attack+p.decay+hold+(drum?0:p.release);const scale=total<=2?2:total<=4?4:8;return {hold,total,scale,attack:p.attack,decay:p.attack+p.decay,sustain:p.attack+p.decay+hold,end:total};}
// Fourier amplitude sketch for a drawing, not a generated audio signal or measured FFT.
export function filteredSketch(descriptor,phase,fundamental,p,drum=false){
 let sum=0,weight=0;
 for(const s of descriptor.sources){if(!s.kind)continue;weight+=s.amp;const duty=s.duty??.5;if(s.kind==='pulse')sum+=s.amp*(2*duty-1);
  for(let k=1;k<=20;k++){const angle=2*Math.PI*k*phase*(s.ratio??1),gain=filterGain(fundamental*(s.ratio??1)*k,p,drum),a=s.kind==='saw'?-2*Math.sin(angle)/(Math.PI*k):4*Math.sin(Math.PI*k*duty)*Math.cos(angle-Math.PI*k*duty)/(Math.PI*k);sum+=s.amp*a*gain;}
 }
 return sum/Math.max(1,weight);
}
