/* ==================================================================
   Strip recorder · copy as-is to webroot/strip.js
   Tokens are strings such as "up click", "down hold", "power press".

   const s = new Strip(element, small?)
   s.start()               live strip; then feed it s.press(key) / s.release(key)
   s.onrest = tokens => …  fires each time every button has been released
   s.freeze('ok'|'bad'|'idle')   stop and settle what was pressed
   s.show(tokens, mode)    draw a saved combo
   ================================================================== */
const KEYS=['power','up','down'], NAME={power:'Power',up:'Vol+',down:'Vol−'};

/* tokens -> marks, in seconds */
function layout(tokens){
  let t=0;const m=[],open={};
  for(const x of tokens){const[k,a]=x.split(' ');
    if(a==='click'){m.push({k,t0:t,t1:t+.16});t+=.38}
    else if(a==='hold'){m.push({k,t0:t,t1:t+.8});t+=1.02}
    else if(a==='press'){m.push(open[k]={k,t0:t,t1:null});t+=.26}
    else if(open[k]){open[k].t1=t;delete open[k];t+=.22}}
  m.forEach(x=>x.t1??=Math.max(t,x.t0+.16));return m;
}
/* marks -> tokens; overlapping presses become press / unpress pairs */
function read(marks,holdMs){
  const ev=[];marks.forEach((m,i)=>{ev.push({t:m.t0,i,d:1});ev.push({t:m.t1,i,d:0})});
  ev.sort((a,b)=>a.t-b.t);
  const lone=marks.map((_,i)=>{const a=ev.findIndex(e=>e.i===i&&e.d);return ev[a+1].i===i});
  return ev.flatMap(e=>{const m=marks[e.i];
    if(lone[e.i])return e.d?[`${m.k} ${(m.t1-m.t0)*1000>=holdMs?'hold':'click'}`]:[];
    return [`${m.k} ${e.d?'press':'unpress'}`]});
}
/* thumbnail beside each combo; lanes follow the phone's button order */
function drawThumb(svg,tokens,chassis){
  const W=104,m=layout(tokens),Y=chassis==='vol-top'?{up:4,down:14,power:28}:{power:4,up:18,down:28};
  const s=Math.min(48,W/Math.max(.1,...m.map(x=>x.t1)));
  svg.innerHTML=KEYS.map(k=>`<path d="M0 ${Y[k]}H${W}" stroke="currentColor" opacity=".22"/>`).join('')
    +m.map(x=>`<rect x="${x.t0*s}" y="${Y[x.k]-3}" width="${Math.max(5,(x.t1-x.t0)*s)}" height="6" rx="1.5" fill="currentColor"/>`).join('');
}
class Strip{
  static SPEED=90;          /* px per second */
  static holdMs=500;        /* keep in step with the Hold threshold setting */
  constructor(el,small){
    this.el=el;el.className='strip'+(small?' small':'');el.setAttribute('aria-hidden','true');
    el.innerHTML=KEYS.map(k=>`<div class="lane ${k}"><div class="paper"></div><div class="tab">${NAME[k]}</div></div>`).join('');
    this.marks=[];this.mode('idle');
  }
  lane(k){return this.el.querySelector('.lane.'+k)}
  get width(){return this.el.querySelector('.paper').clientWidth}
  mode(m){this.el.dataset.mode=m}
  lift(){this.el.querySelectorAll('.lane').forEach(n=>n.classList.remove('pressed'))}
  wipe(){this.stop();this.marks=[];this.el.querySelectorAll('.mark').forEach(n=>n.remove());this.lift();this.el.classList.remove('settle','shake')}
  add(m){m.el=document.createElement('i');m.el.className='mark';this.lane(m.k).querySelector('.paper').append(m.el);this.marks.push(m)}
  show(tokens,mode){this.wipe();layout(tokens).forEach(m=>this.add(m));this.mode(mode);this.fit()}
  fit(){
    if(!this.marks.length)return;
    const a=this.marks[0].t0,span=Math.max(...this.marks.map(m=>m.t1))-a;
    const s=Math.min(this.el.classList.contains('small')?100:125,(this.width-32)/span);
    this.marks.forEach(m=>{m.el.style.left=16+(m.t0-a)*s+'px';m.el.style.width=Math.max(8,(m.t1-m.t0)*s)+'px'});
  }
  start(){
    this.wipe();this.mode('live');this.on=true;const z=performance.now(),run=this.run=(this.run||0)+1;
    const still=matchMedia('(prefers-reduced-motion:reduce)').matches;
    const frame=()=>{if(!this.on||run!==this.run)return;const n=performance.now()/1000,W=this.width;
      if(!still)this.el.style.setProperty('--shift',-((performance.now()-z)/1000*Strip.SPEED%45)+'px');
      this.marks.forEach(m=>{m.el.style.left=W-(n-m.t0)*Strip.SPEED+'px';m.el.style.width=Math.max(8,((m.t1??n)-m.t0)*Strip.SPEED)+'px'});
      requestAnimationFrame(frame)};frame();
  }
  press(k){
    if(!this.on||this.marks.some(m=>m.k===k&&m.t1==null))return;
    this.lane(k).classList.add('pressed');this.add({k,t0:performance.now()/1000,t1:null});this.onpress?.();
  }
  release(k){
    this.lane(k).classList.remove('pressed');
    const m=this.marks.find(m=>m.k===k&&m.t1==null);if(!this.on||!m)return;
    m.t1=performance.now()/1000;if(this.marks.every(m=>m.t1!=null))this.onrest?.(this.tokens());
  }
  tokens(){return read(this.marks,Strip.holdMs)}
  stop(){this.on=false}
  freeze(mode){
    this.stop();const n=performance.now()/1000;this.marks.forEach(m=>m.t1??=n);this.lift();
    this.el.classList.add('settle');if(mode==='bad')this.el.classList.add('shake');this.mode(mode);this.fit();
  }
}
