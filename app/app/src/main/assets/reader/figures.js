/* Both legacy drawing lists and sanitized SVG stay inside isolated images.
   Never insert model content into the book's HTML. */
(()=>{
  const ns='http://www.w3.org/2000/svg', records=new WeakMap();
  function assert(ok,rule='RENDER_FORMAT',reason='Unsupported drawing data in the local renderer.'){
    if(!ok)throw Object.assign(Error(reason),{rule});
  }
  function element(name,attrs,parent){
    const node=document.createElementNS(ns,name);
    for(const [key,value] of Object.entries(attrs))node.setAttribute(key,String(value));
    if(parent)parent.appendChild(node);
    return node;
  }
  // Work only on the detached, validated SVG. The saved source and the
  // original image stay unchanged. Canvas resolves named, hex, RGB and HSL
  // colors without mounting a stylesheet or asking the WebView for layout.
  const colorCache=new Map();
  let probe;
  function colorBytes(value){
    if(!value || /^(none|currentcolor|inherit|initial|unset|context-|url\()/i.test(value))return null;
    if(colorCache.has(value))return colorCache.get(value);
    if(!probe)probe=document.createElement('canvas').getContext('2d');
    probe.fillStyle='#010203';probe.fillStyle=value;
    const css=probe.fillStyle;
    if(css==='#010203'){
      probe.fillStyle='#040506';probe.fillStyle=value;
      if(probe.fillStyle!==css)return null;
    }
    let bytes=null;
    if(/^#[\da-f]{6}$/i.test(css))bytes=[1,3,5].map(i=>parseInt(css.slice(i,i+2),16));
    else if(css.startsWith('rgba(')){
      const [r,g,b,a]=css.slice(5,-1).split(',').map(Number);
      if(a>0)bytes=[r,g,b,a];
    }
    if(colorCache.size>=256)colorCache.clear();
    colorCache.set(value,bytes);
    return bytes;
  }
  const linear=Array.from({length:256},(_,i)=>i<=10?i/3294.6:((i/255+.055)/1.055)**2.4);
  const luminance=c=>.2126*linear[c[0]]+.7152*linear[c[1]]+.0722*linear[c[2]];
  const mix=(a,b,t)=>[0,1,2].map(i=>Math.round(a[i]+(b[i]-a[i])*t));
  function paintString(rgb,alpha){
    return alpha<1?'rgba('+rgb.join(',')+','+alpha+')':'#'+rgb.map(v=>v.toString(16).padStart(2,'0')).join('');
  }
  function contrast(a,b){
    const l=luminance(a),r=luminance(b);
    return (Math.max(l,r)+.05)/(Math.min(l,r)+.05);
  }
  function adaptColors(root,nodes,inMask,palette,night){
    const paper=colorBytes(palette.paper),ink=colorBytes(palette.ink);
    const mapped=new Map();
    function themed(value){
      if(mapped.has(value))return mapped.get(value);
      const c=colorBytes(value);
      if(!c)return value;
      const [r,g,b,a=1]=c,hi=Math.max(r,g,b),lo=Math.min(r,g,b);
      let result=value;
      // Preserve the ordering of gray shades. For saturated paints, keep the
      // original color unless a stroke or label actually has poor contrast.
      if(hi-lo<=12){
        if(hi<=24)result=paintString(ink,a);
        else if(lo>=248)result=paintString(paper,a);
        else if(night)result=paintString(mix(ink,paper,Math.max(0,Math.min(1,((r+g+b)/3-24)/224))),a);
      }
      mapped.set(value,result);
      return result;
    }
    const states=new WeakMap(),seriesColors=new Map();
    const base={color:palette.ink,fill:'currentColor',stroke:'none',opacity:1,strokeAlpha:1,fillAlpha:1};
    const opacity=(n,key,def)=>{
      const s=n.getAttribute(key);
      if(!s)return def;
      const x=s.endsWith('%')?Number(s.slice(0,-1))/100:Number(s);
      return Number.isFinite(x)?Math.max(0,Math.min(1,x)):def;
    };
    // These are deliberate visual encodings. Do not recolor a gradient,
    // a luminance mask, its dependencies, or the inside of a filter.
    const preserve=new Set(['linearGradient','radialGradient','stop','filter','clipPath']);
    for(const n of nodes){
      if(inMask.has(n) || preserve.has(n.localName) || n.localName.startsWith('fe'))continue;
      const p=states.get(n.parentElement)||base;
      for(const key of ['color','fill','stroke']){
        const v=n.getAttribute(key);
        if(v){
          const c=themed(v);
          if(c!==v)n.setAttribute(key,c);
        }
      }
      const attr=(key,def)=>{
        const v=n.getAttribute(key);
        return !v || v==='inherit' || v==='unset'?def:v;
      };
      const own=opacity(n,'opacity',1);
      const color=attr('color',p.color);
      const state={
        color:/^currentcolor$/i.test(color)?p.color:color,
        fill:attr('fill',p.fill),stroke:attr('stroke',p.stroke),
        opacity:own*p.opacity,strokeAlpha:opacity(n,'stroke-opacity',p.strokeAlpha),
        fillAlpha:opacity(n,'fill-opacity',p.fillAlpha)
      };
      states.set(n,state);
      const text=/^(text|tspan|textPath)$/.test(n.localName);
      const line=/^(line|polyline|path|polygon|rect|ellipse|circle)$/.test(n.localName);
      if(!text && !line)continue;
      const key=text?'fill':'stroke',paint=state[key];
      const c=colorBytes(/^currentcolor$/i.test(paint)?state.color:paint);
      if(!c)continue;
      const alpha=state.opacity*(text?state.fillAlpha:state.strokeAlpha)*(c[3]??1);
      // Leave grid lines, transparent overlays and intentional knockout ink alone.
      if(alpha<.25 || c.slice(0,3).every((v,i)=>v===paper[i]))continue;
      const target=text?4.5:3;
      const ratio=(rgb,a)=>contrast(mix(paper,rgb,a),paper);
      if(ratio(c,alpha)>=target && !(line && own<1 && alpha===own))continue;
      let rgb=c;
      if(contrast(c,paper)<target){
        // Mix toward the light or dark endpoint without changing hue. Give
        // different shades of the same series room to remain distinguishable.
        const end=night?[255,255,255]:[0,0,0];
        let t=0;
        while(t<.875 && contrast(rgb,paper)<target){
          t+=.125;rgb=mix(c,end,t);
        }
        n.setAttribute(key,paintString(rgb,c[3]));
        if(line)seriesColors.set(c.slice(0,3).join(','),rgb);
      }
      // Only lift the element's own fade on an unfilled curve. Never make
      // shaded regions opaque or flatten the opacity of a whole group.
      if(line && (state.fill==='none'||n.localName==='line') && own<1 && alpha===own &&
         ratio(rgb,.25)<target && contrast(rgb,paper)>=target){
        let low=.25,high=1;
        for(let i=0;i<8;i++){
          const mid=(low+high)/2;
          if(ratio(rgb,mid)<target)low=mid;else high=mid;
        }
        // Stretch the series interval instead of clamping several weak lines
        // to an identical opacity. Keep fully opaque lines and faint grids.
        const lifted=high+(own-.25)*(1-high)/.75;
        n.setAttribute('opacity',String(Math.ceil(lifted*1000)/1000));
      }
    }
    // Apply a curve's corrected color to matching arrowheads too. Leave
    // colored data regions, gradients and mask definitions alone.
    if(seriesColors.size)for(const marker of root.querySelectorAll('marker')){
      for(const node of [marker,...marker.querySelectorAll('*')]){
        if(inMask.has(node))continue;
        for(const key of ['color','fill','stroke']){
          const c=colorBytes(node.getAttribute(key));
          const rgb=c && seriesColors.get(c.slice(0,3).join(','));
          if(rgb)node.setAttribute(key,paintString(rgb,c[3]));
        }
      }
    }
    if(!root.hasAttribute('color') || /^(currentcolor|inherit|unset)$/i.test(root.getAttribute('color')))
      root.setAttribute('color',palette.ink);
  }
  function draw(scene,inspectLabels=false){
    const {w,h,items}=scene;
    assert(Number.isInteger(w)&&Number.isInteger(h)&&Math.max(w,h)===1000&&Math.min(w,h)>0);
    const night=document.documentElement.dataset.theme==='Night';
    const palette=night
      ?{paper:'#1c2522',ink:'#edf3ed',blue:'#81caff',red:'#ff9c91',green:'#80ddbb',gold:'#ffd478',muted:'#b2c5bd',shade:'#364a43',none:'none'}
      :{paper:document.documentElement.dataset.theme==='Sepia'?'#f0e5d0':'#fbfaf6',ink:'#1b302c',blue:'#1e5795',red:'#ac352b',green:'#006954',gold:'#915400',muted:'#596c68',shade:'#dce8e2',none:'none'};
    if(scene.v===2){
      // Kotlin rebuilt this static document before it reached the store.
      // Check local resources before applying the reading palette.
      const xml=scene.svg;
      assert(typeof xml==='string' && xml.length<=96000 && xml.startsWith('<svg ') && !/<[!?]/.test(xml));
      const root=new DOMParser().parseFromString(xml,'image/svg+xml').documentElement;
      assert(root.namespaceURI===ns&&root.localName==='svg'&&Number(root.getAttribute('width'))===w&&Number(root.getAttribute('height'))===h);
      const nodes=[root,...root.querySelectorAll('*')];
      assert(nodes.length<=900);
      const localIds=new Set(nodes.map(n=>n.getAttribute('id')).filter(Boolean));
      const byId=new Map(nodes.filter(n=>n.id).map(n=>[n.id,n]));
      const inMask=new Set();
      const pending=[...root.querySelectorAll('mask')];
      while(pending.length){
        const n=pending.pop();
        if(inMask.has(n))continue;
        inMask.add(n);
        pending.push(...n.children);
        for(const a of n.attributes){
          const id=a.name==='href'?a.value.slice(1):/^url\(#([^)]+)\)$/.exec(a.value)?.[1];
          if(id && byId.has(id))pending.push(byId.get(id));
        }
      }
      const links=new Set(['use','textPath','linearGradient','radialGradient','pattern']);
      for(const node of nodes){
        assert(node.namespaceURI===ns && /^(svg|defs|g|path|rect|circle|ellipse|line|polyline|polygon|text|tspan|textPath|title|desc|linearGradient|radialGradient|stop|marker|clipPath|pattern|symbol|use|mask|filter|feGaussianBlur|feDropShadow|feOffset|feFlood|feBlend|feComposite|feColorMatrix|feMerge|feMergeNode|feMorphology)$/.test(node.localName),
          'RENDER_ELEMENT','Element is unsupported in the offline viewer.');
        for(const a of node.attributes){
          assert(!/^(on|style$|src$|base$)/i.test(a.localName));
          if(a.localName.toLowerCase()==='href'){
            assert(a.name==='href' && links.has(node.localName) && /^#[A-Za-z_][A-Za-z0-9._-]{0,62}$/.test(a.value) &&
              localIds.has(a.value.slice(1)),'RENDER_REFERENCE','Expected a link to a local definition.');
          }
          if(/url\s*\(/i.test(a.value)){
            const ref=/^url\(#([A-Za-z_][A-Za-z0-9._-]{0,62})\)$/.exec(a.value);
            assert(ref && localIds.has(ref[1]),'RENDER_REFERENCE','Missing or nonlocal paint, marker or effect.');
          }
        }
      }
      adaptColors(root,nodes,inMask,palette,night);
      const box=root.getAttribute('viewBox').trim().split(/[,\s]+/).map(Number);
      assert(box.length===4 && box.every(Number.isFinite) && box[2]>0 && box[3]>0);
      const paper=element('rect',{x:box[0],y:box[1],width:box[2],height:box[3],fill:palette.paper,stroke:'none'});
      root.insertBefore(paper,root.firstChild);
      return 'data:image/svg+xml;charset=utf-8,'+encodeURIComponent(new XMLSerializer().serializeToString(root));
    }
    assert(scene.v===1&&Array.isArray(items)&&items.length>0&&items.length<=220);
    const color=c=>{assert(Object.hasOwn(palette,c));return palette[c];};
    const number=n=>{assert(Number.isFinite(n)&&n>=0&&n<=1000);return n;};
    const svg=element('svg',{width:w,height:h,viewBox:'0 0 '+w+' '+h,'stroke-linecap':'round','stroke-linejoin':'round'});
    element('rect',{width:w,height:h,fill:palette.paper},svg);
    const defs=element('defs',{},svg),tips=new Set();
    function stroke(c,width,dash='solid',arrow='none',fill='none'){
      const attrs={stroke:color(c),'stroke-width':number(width),fill:color(fill)};
      if(dash==='dash')attrs['stroke-dasharray']=(width*3.2)+' '+(width*2.5);
      if(dash==='dot')attrs['stroke-dasharray']='0.1 '+(width*2.6);
      if(arrow==='end'||arrow==='both'){
        if(!tips.has(c)){
          const def=element('marker',{id:'head-'+c,viewBox:'0 0 8 8',refX:7.7,refY:4,markerWidth:5,markerHeight:5,orient:'auto-start-reverse'},defs);
          element('path',{d:'M0 0 L8 4 L0 8 L1.6 4 Z',fill:color(c)},def);tips.add(c);
        }
        attrs['marker-end']='url(#head-'+c+')';
        if(arrow==='both')attrs['marker-start']=attrs['marker-end'];
      }
      return attrs;
    }
    const labelBounds=[];
    function label(op,index){
      const [type,x,y,s,size,c,anchor]=op;
      assert(typeof s==='string'&&s.length<=140&&['start','middle','end'].includes(anchor));
      number(x);number(y);number(size);
      let tw,th=size;
      if(type==='text'){
        const probe=document.createElement('canvas').getContext('2d');
        probe.font=size+'px sans-serif';tw=probe.measureText(s).width;
        const text=element('text',{x,y,fill:color(c),'text-anchor':anchor,'dominant-baseline':'central','font-size':size,'font-family':'sans-serif'},svg);
        text.textContent=s;
      }else{
        // KaTeX constructs MathML locally. Only a fixed vocabulary of presentation
        // elements can go into the isolated SVG, without annotation or links.
        const holder=document.createElement('div');
        try{katex.render(s,holder,{output:'mathml',throwOnError:true,trust:false,strict:'error',maxExpand:60,maxSize:3});}
        catch{assert(false,'LABEL_KATEX','Item '+index+' could not be typeset with the supported KaTeX commands.');}
        const m=holder.querySelector('math');assert(m);
        m.querySelectorAll('annotation').forEach(n=>n.remove());
        for(const e of m.querySelectorAll('*')){
          assert(/^(semantics|mrow|mi|mn|mo|msup|msub|msubsup|mfrac|msqrt|mroot|mover|munder|munderover|mtext|mspace|mstyle|mpadded|mtable|mtr|mtd)$/.test(e.localName));
          for(const a of [...e.attributes])if(!/^(mathvariant|stretchy|accent|displaystyle|scriptlevel|lspace|rspace|fence|separator)$/.test(a.name))e.removeAttribute(a.name);
        }
        const div=document.createElement('div');
        div.style.cssText='position:fixed;left:-10000px;top:0;width:max-content;font:'+size+'px serif;line-height:1.2;color:'+color(c);
        div.append(m);document.body.append(div);
        try{tw=Math.ceil(div.getBoundingClientRect().width);th=Math.ceil(div.getBoundingClientRect().height);}finally{div.remove();}
        assert(tw>0&&th>0,'LABEL_SIZE','Math label at item '+index+' has no measurable area.');
        const dx=anchor==='middle'?tw/2:anchor==='end'?tw:0;
        div.style.position='static';div.style.padding='2px';
        element('foreignObject',{x:x-dx-2,y:y-th/2-2,width:tw+6,height:th+6},svg).append(div);
      }
      const left=x-(anchor==='middle'?tw/2:anchor==='end'?tw:0);
      // Only a diagnostic raster of an already parsed shapes list can show
      // misplaced labels. Normal validation, previews and saved figures stay strict.
      if(inspectLabels)return;
      assert(left>=-1&&left+tw<=w+1&&y>=th/2-1&&y+th/2<=h+1,'LABEL_BOUNDS',
        'Label at item '+index+' extends beyond the '+w+' × '+h+' canvas. Bounds '+[left,y-th/2,left+tw,y+th/2].map(Math.round).join(', ')+'.');
      const box=[left,y-th*.43,left+tw,y+th*.43];
      for(const b of labelBounds)assert(Math.min(b[2],box[2])-Math.max(b[0],box[0])<1||Math.min(b[3],box[3])-Math.max(b[1],box[1])<1,
        'LABEL_OVERLAP','Labels at items '+b[4]+' and '+index+' overlap by at least one unit on both axes.');
      labelBounds.push([...box,index]);
    }
    for(const [index,op] of items.entries()){
      const [type,a,b,c,d,e,f,g,i]=op;
      switch(type){
        case 'line':element('line',{x1:number(a),y1:number(b),x2:number(c),y2:number(d),...stroke(e,f,g,i)},svg);break;
        case 'curve':element('path',{d:'M'+number(a)+' '+number(b)+' C'+op.slice(3,9).map(number).join(' '),...stroke(...op.slice(9))},svg);break;
        case 'rect':element('rect',{x:number(a),y:number(b),width:number(c),height:number(d),...stroke(e,f,'solid','none',g)},svg);break;
        case 'oval':element('ellipse',{cx:number(a),cy:number(b),rx:number(c),ry:number(d),...stroke(e,f,'solid','none',g)},svg);break;
        case 'poly':element(d==='none'?'polyline':'polygon',{points:a.map(number).join(' '),...stroke(b,c,e,'none',d)},svg);break;
        case 'grid':{
          assert(Number.isInteger(c)&&Number.isInteger(d)&&c<=18&&d<=18);
          const pen=stroke(i,op[9]);[a,b,e,f,g].forEach(number);
          for(let j=0;j<c;j++)element('line',{x1:a+j*e,y1:b,x2:a+j*e,y2:b+(d-1)*f,...pen},svg);
          for(let k=0;k<d;k++)element('line',{x1:a,y1:b+k*f,x2:a+(c-1)*e,y2:b+k*f,...pen},svg);
          for(let j=0;j<c;j++)for(let k=0;k<d;k++)element('circle',{cx:a+j*e,cy:b+k*f,r:g,...pen,fill:palette.paper},svg);
          break;
        }
        case 'text':case 'math':label(op,index+1);break;
        default:throw Error('Unknown figure primitive');
      }
    }
    return 'data:image/svg+xml;charset=utf-8,'+encodeURIComponent(new XMLSerializer().serializeToString(svg));
  }
  // Resolve only the requested figure. The gallery can show an image from
  // an unmounted chapter without creating or changing the reading page.
  function resolveChoice(rec){
    const payload=window.ReaderBridge?.figure?.(rec.path);
    if(!payload)return null;
    const scene=JSON.parse(payload);
    const pdf=typeof scene.pdf==='string'&&/^[a-f0-9]{64}$/.test(scene.pdf);
    const url=pdf?'https://qbook.local/figures/'+scene.pdf+'.svg':draw(scene);
    return {url,original:scene.finalized?null:rec.original,kind:pdf?'PDF vector':'Redrawn'};
  }
  function gallerySource(path,original){
    const source=new Image(),rec={path,original,choice:null};
    try{rec.choice=resolveChoice(rec);}catch{ /* fall back to the packaged image */ }
    records.set(source,rec);
    return source;
  }
  function update(img,rec,syncViewer=false){
    const version=++rec.version;
    function restore(){
      if(rec.version!==version)return;
      rec.choice=null;
      if(img.src!==rec.original)img.src=rec.original;
      if(syncViewer)window.QbookImageViewer?.sync(img);
    }
    try{
      const next=resolveChoice(rec);
      if(!next)return restore();
      const probe=new Image();
      probe.onload=()=>{
        if(rec.version!==version||!probe.naturalWidth)return;
        rec.choice=next;
        img.src=next.url;
        if(syncViewer)window.QbookImageViewer?.sync(img);
      };
      probe.onerror=restore;probe.src=next.url;
    }catch{restore();}
  }
  function prepare(img,path){
    const rec={original:img.src,path,version:0,choice:null};
    records.set(img,rec);
    img.addEventListener('error',evt=>{
      if(!rec.choice)return;
      evt.stopImmediatePropagation();rec.choice=null;img.src=rec.original;
    },true);
    // Finish mounting the reading page before consulting the local store.
    requestAnimationFrame(()=>{if(img.isConnected)update(img,rec);});
  }
  function refresh(){
    window.QbookImageViewer?.refresh?.();
    document.querySelectorAll('#content img,#question-feed img').forEach(img=>{
      const rec=records.get(img);if(rec)update(img,rec,true);
    });
  }
  function issue(scene){
    try{draw(scene);return null;}
    catch(e){return e.rule?[e.rule,e.message]:['RENDER_ERROR','Could not construct an image in the offline renderer.'];}
  }
  function valid(scene){return issue(scene)===null;}
  // Used by the isolated, offline verifier. Only the local drawing is
  // rasterized. No pixel capture of the book, reader or tablet display.
  async function proof(scene,inspectLabels=false,checkOnly=false){
    const img=new Image();
    img.src=draw(scene,inspectLabels && scene.v===1);
    await img.decode();
    const canvas=document.createElement('canvas');
    canvas.width=scene.w;canvas.height=scene.h;
    const ctx=canvas.getContext('2d',{willReadFrequently:true});
    ctx.fillStyle='#fbfaf6';ctx.fillRect(0,0,canvas.width,canvas.height);
    ctx.drawImage(img,0,0,canvas.width,canvas.height);
    const pixels=ctx.getImageData(0,0,canvas.width,canvas.height).data;
    let varied=0;
    for(let i=4;i<pixels.length;i+=4){
      if(Math.abs(pixels[i]-pixels[0])+Math.abs(pixels[i+1]-pixels[1])+Math.abs(pixels[i+2]-pixels[2])>54)++varied;
    }
    if(varied<Math.max(12,canvas.width*canvas.height*.00008))return '';
    // Routine checks return only a boolean. Diagnostics can still display pixels.
    if(checkOnly)return true;
    return canvas.toDataURL('image/jpeg',.94).split(',')[1];
  }
  function preview(img,path,scene){
    const rec=records.get(img);
    if(!rec||rec.path!==path)return null;
    return {original:rec.original,url:draw(scene),kind:'Preview'};
  }
  window.QbookFigures={prepare,refresh,valid,issue,proof,preview,gallerySource,path:img=>records.get(img)?.path,choice:img=>records.get(img)?.choice};
})();
