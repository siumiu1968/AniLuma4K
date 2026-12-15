import {readFileSync,writeSync} from 'node:fs';
import {readAiHdrWeights,encodeAiHdrCondition,buildAiHdrLut} from '../../src/aiHdrModel.js';
const wt=readAiHdrWeights(new Uint8Array(readFileSync('assets/aiHdrAgcm.bin')).buffer);
const frames=readFileSync(0);
const stride=112*64*4;
for(let off=0;off<frames.length;off+=stride){
  const f=encodeAiHdrCondition(wt,frames.subarray(off,off+stride),112,64);
  for(const data of [f,buildAiHdrLut(wt,f,Number(process.argv[2])||17)]){
    const bytes=Buffer.from(data.buffer);let i=0;
    while(i<bytes.length)i+=writeSync(1,bytes,i,bytes.length-i);
  }
}
