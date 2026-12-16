// Purely local layout. Work on one detached reading unit before KaTeX and image
// loading. Keep the actual img, caption and study nodes for zoom and long-press.
(() => {
  const panel = /^(?:\(([a-f])\)|\[([a-f])\]|([a-f])[.)])$/i;
  const number = /^(?:fig(?:ure)?|abb|illustration|plate|diagram|graph|sch[eé]ma)\.?\s*(?:no\.?\s*)?([a-z]?\d+(?:[.-]\d+)*|[a-z]\.\d+)(?:([a-f])\b|\s*\(([a-f])\))?(?=$|[\s:.,)–—-])/i;
  const vertical = /\b(?:top|upper|above|haut)\b.*\b(?:bottom|lower|below|bas)\b/i;
  const horizontal = /\b(?:left|gauche)\b.*\b(?:right|droite)\b/i;
  const letters = 'abcdef';
  const compact = s => s.replace(/\s+/g,' ').trim();
  const letter = s => panel.exec(s)?.slice(1).find(Boolean)?.toLowerCase();
  const prose=/^(?:fig(?:ure)?|graph)\.?\s*\S+\s+(?:shows?|presents?|illustrates?|depicts?|demonstrates?|is|was|gives?|provides?|compares?|reports?|displays?)\b/i;
  function title(s){
    const m=number.exec(s);
    return m && {id:m[1].toLowerCase(),part:(m[2]||m[3]||'').toLowerCase()};
  }

  function token(node,images){
    if(node.nodeType!==1)return null;
    const direct=node.tagName==='IMG';
    if(!direct && !node.matches('div,p,figcaption,.qb-caption'))return null;
    const img=direct?node:node.querySelector('img');
    const text=direct?'':compact(node.textContent);
    if(img){
      if(text || (!direct && (img.parentNode!==node || node.children.length!==1)))return null;
      const path=(img.getAttribute('src')||img.dataset.captionSrc||'').replace(/^\.\//,'');
      const [w,h,box]=images[path]||[];
      if(!(w>=100 && h>=60) || /^(?:icon|logo|ornament|bullet)\b/i.test(img.alt))return null;
      const page=/^assets\/(\d+)-/.exec(path)?.[1];
      const alt=compact(img.title||img.alt);
      return {node,img,w,h,page,box,alt,ref:title(alt)};
    }
    if(!text || text.length>1400 || node.querySelector('table,pre,code,hr,section,h1,h2,h3,h4,figure'))return null;
    const part=letter(text);
    if(part)return {node,part};
    const ref=title(text);
    if(!ref && !node.matches('figcaption,.qb-caption'))return null;
    // A reference in prose must not be used as the caption of the next image.
    if(ref && prose.test(text))return null;
    return {node,ref,text};
  }

  function row(boxes){
    const overlap=Math.min(...boxes.map(b=>b[3]))-Math.max(...boxes.map(b=>b[1]));
    return overlap>=.55*Math.min(...boxes.map(b=>b[3]-b[1])) &&
      boxes.every((b,i)=>!i || boxes[i-1][2]<=b[0]+8);
  }
  function geometry(pics){
    const boxes=pics.map(p=>p.box);
    if(!boxes.every(b=>Array.isArray(b) && b.length===4 && b.every(Number.isFinite) &&
        b[0]>=0 && b[1]>=0 && b[0]<b[2] && b[1]<b[3] && b[2]<=1000 && b[3]<=1000))return 0;
    if(pics.length<=3 && row(boxes))return pics.length;
    if(pics.length===4 && row(boxes.slice(0,2)) && row(boxes.slice(2)) &&
       Math.max(boxes[0][3],boxes[1][3])<=Math.min(boxes[2][1],boxes[3][1])+8 &&
       Math.abs(boxes[0][0]-boxes[2][0])<65 && Math.abs(boxes[1][0]-boxes[3][0])<65)return 2;
    return -1;
  }

  // Match a shared caption, sequential standalone panel markers, or numbered
  // per-panel titles. Page geometry can corroborate an otherwise plain caption.
  function columns(pics,caption,marked){
    const n=pics.length;
    if(n<2 || n>4 || new Set(pics.map(p=>p.page)).size>1)return 1;
    const refs=[...pics.map(p=>p.ref),caption?.ref].filter(Boolean);
    if(new Set(refs.map(r=>r.id)).size>1)return 1;
    const parts=pics.map(p=>p.ref?.part || letter(p.alt) || '');
    const fromTitles=parts.join('')===letters.slice(0,n);
    if(parts.some(Boolean) && !fromTitles)return 1;
    const text=caption?.text||'';
    const direction=text+' '+pics.map(p=>p.alt).join(' ');
    if(vertical.test(direction))return 1;
    const across=n===2 && horizontal.test(direction);
    const markers=[...direction.matchAll(/(?:\(([a-f])\)|\[([a-f])\]|\b([a-f])\))/gi)]
      .map(m=>(m[1]||m[2]||m[3]).toLowerCase()).join('');
    if(markers && !markers.startsWith(letters.slice(0,n)) && !marked && !fromTitles)return 1;
    const described=markers===letters.slice(0,n) ||
      (n===2 && /\ba\s+[A-Z].*\bb\s+[A-Z]/.test(text));
    const grid=geometry(pics);
    if(grid>0 && (caption || marked || fromTitles || described || across))return grid;
    if(!(marked || fromTitles || described || across))return 1;
    // Preserve a stacked source for ambiguous panels and wide paired graphs.
    if(grid<0 && !across)return 1;
    if(!across && pics.some(p=>p.w/p.h>2.1))return 1;
    return n===4?2:n;
  }

  function size(pic,captioned){
    const {w,h,img}=pic;
    const ratio=w/h;
    // Upscale moderately when a printed percentage would waste the column.
    // Use a width constraint, not a height clamp, to retain the intrinsic ratio.
    const maxWidth=Math.round(w*(captioned?1.45:1.12));
    img.style.setProperty('--figure-width',maxWidth+'px');
    img.style.setProperty('--figure-height-limit','max('+Math.round(390*ratio)+'px,'+Math.round(78*ratio)+'vh)');
    img.classList.add('qb-illustration');
  }

  function emphasize(caption){
    if(!caption?.ref)return;
    const node=caption.node;
    const text=node.firstChild;
    if(text?.nodeType!==3)return;
    const m=number.exec(text.data);
    if(!m)return;
    const span=document.createElement('span');
    span.className='qb-figure-number';
    text.splitText(m[0].length);
    text.before(span);
    span.append(text);
  }

  function display(pairs,caption,cols,before){
    const group=document.createElement('figure');
    group.className='qb-figure';
    const grid=document.createElement('div');
    grid.className='qb-panel-grid';
    grid.dataset.columns=String(cols);
    if(cols>1 && pairs.some(({pic})=>pic.w/pic.h>1.85))grid.classList.add('qb-wide-panels');
    const first=pairs[0];
    const start=before && caption?caption.node:first.leading?first.label.node:first.pic.node;
    start.before(group);
    if(caption){
      const cap=document.createElement('figcaption');
      emphasize(caption);
      cap.append(caption.node);
      if(before)group.append(cap);
      group.append(grid);
      if(!before)group.append(cap);
    }else group.append(grid);
    for(const {pic,label,leading} of pairs){
      const cell=document.createElement('div');
      cell.className='qb-panel';
      size(pic,!!(caption || label || cols>1 || pic.ref));
      if(label){
        emphasize(label);
        label.node.classList.add(label.text?'qb-panel-title':'qb-panel-letter');
        if(leading)cell.append(label.node);
      }
      cell.append(pic.node);
      if(label && !leading)cell.append(label.node);
      grid.append(cell);
    }
  }

  function layoutRun(run){
    if(!run.some(x=>x.img))return;
    // A clipped excerpt or an intervening label can leave the preceding
    // picture's caption at the start. In caption/image/caption runs, pair
    // each image with its trailing title. Keep complete leading pairs intact.
    const before=!!run[0].text && !run[run.length-1].text;
    const blocks=[];
    let members=[],caption;
    function finish(){
      if(members.length)blocks.push({members,caption});
      members=[];caption=null;
    }
    for(const item of run){
      if(!item.text)members.push(item);
      else if(before){finish();caption=item;}
      else {caption=item;finish();}
    }
    finish();
    for(let i=0;i<blocks.length;i++){
      const {members,caption}=blocks[i];
      const pics=members.filter(x=>x.img);
      if(!pics.length)continue;
      if(new Set(pics.map(pic=>pic.page)).size>1){
        pics.forEach(pic=>size(pic,false));
        continue;
      }
      // Fig. 2a and Fig. 2b are two captions for the same numbered figure.
      if(members.length===1 && caption?.ref?.part==='a'){
        const siblings=[];
        for(let j=i;j<blocks.length && j<i+4;j++){
          const b=blocks[j], ref=b.caption?.ref;
          if(b.members.length!==1 || !b.members[0].img || ref?.id!==caption.ref.id || ref.part!==letters[j-i])break;
          siblings.push({pic:b.members[0],label:b.caption,leading:before});
        }
        const cols=columns(siblings.map(s=>s.pic),null,true);
        if(cols>1 && !vertical.test(siblings.map(s=>s.label.text).join(' '))){
          display(siblings,null,cols,before);
          i+=siblings.length-1;
          continue;
        }
      }
      const labels=members.filter(x=>x.part);
      const leading=!!members[0].part;
      const marked=labels.length===pics.length && labels.every((label,k)=>
        members[2*k+(leading?0:1)]===label && label.part===letters[k]);
      if(labels.length && !marked){
        pics.forEach(pic=>size(pic,!!caption));
        continue;
      }
      const cols=columns(pics,caption,marked);
      const pairs=pics.map((pic,i)=>({pic,label:labels[i],leading}));
      if(pics.length>1 && cols===1 && !marked){
        // Ambiguous runs are independent. In particular a title on page N
        // must never claim an orphaned image on the next PDF page.
        pics.forEach(pic=>size(pic,!!caption));
        continue;
      }
      display(pairs,caption,cols,before);
    }
  }

  function layout(parent,images){
    // Marked can place multiple images and their letters in one paragraph.
    // Keep every original image. Never break apart prose or an interactive box.
    for(const p of parent.querySelectorAll(':scope > p,:scope > div')){
      if(p.attributes.length || !p.querySelector('img') || ![...p.children].every(c=>c.matches('img,br')))continue;
      const nodes=[...p.childNodes].filter(n=>n.nodeName==='IMG' || n.textContent.trim());
      if(nodes.length<2 || !nodes.every(n=>n.nodeName==='IMG' ||
          (n.nodeType===3 && letter(compact(n.data)))))continue;
      const labels=nodes.filter(n=>n.nodeType===3);
      if(labels.length && (labels.length*2!==nodes.length ||
         labels.some((n,k)=>n!==nodes[k*2+(nodes[0].nodeType===3?0:1)])))continue;
      for(const label of labels){
        const el=document.createElement('div');
        el.textContent=label.data;
        nodes[nodes.indexOf(label)]=el;
      }
      p.replaceWith(...nodes);
    }
    let run=[];
    for(const node of [...parent.childNodes]){
      if(node.nodeType===3 && !node.textContent.trim())continue;
      const part=token(node,images);
      if(part)run.push(part);
      else {layoutRun(run);run=[];}
    }
    layoutRun(run);
  }
  // Mounted captions already contain KaTeX and its accessibility tree. Read
  // the source expression once and never copy live book markup into the dialog.
  function captionText(node){
    if(!node)return '';
    if(node.nodeType===3)return node.data;
    if(node.nodeType!==1 || node.matches('script,style,svg,img'))return '';
    if(node.classList.contains('katex')){
      const tex=node.querySelector('annotation[encoding="application/x-tex"]')?.textContent;
      if(tex)return '\\('+tex+'\\)';
    }
    return [...node.childNodes].map(captionText).join('')+(node.matches('p,br,div')?' ':'');
  }
  function readCaption(img){
    const cell=img.closest('.qb-panel');
    const label=compact(captionText(cell?.querySelector('.qb-panel-title,.qb-panel-letter')));
    const group=img.closest('figure');
    const cap=group?.querySelector(':scope > figcaption,:scope > .qb-caption') ||
      group?.parentElement?.closest('figure')?.querySelector(':scope > figcaption');
    let text=compact(captionText(cap));
    if(!text && !label){
      // Some legacy books and very small pictures bypass panel layout.
      const wrapper=img.parentElement;
      const isolated=wrapper?.matches('p,div,a') && wrapper.children.length===1 && !wrapper.textContent.trim();
      const block=group || (isolated?wrapper:img);
      for(const node of [block.nextElementSibling,block.previousElementSibling]){
        if(!node || !node.matches('figcaption,.qb-caption,.caption,.figure-caption,p,div') ||
           node.querySelector('img,table,pre,figure,section,h1,h2,h3'))continue;
        const candidate=compact(captionText(node));
        if(candidate.length>4096 || !candidate)continue;
        if(node.matches('figcaption,.qb-caption,.caption,.figure-caption') ||
           (title(candidate) && !prose.test(candidate))){
          // A preceding caption may belong to a different picture.
          const previous=node.previousElementSibling;
          if(node===block.previousElementSibling && (previous?.matches('img,figure') || previous?.querySelector('img')))continue;
          text=candidate;break;
        }
      }
    }
    if(label && text && label!==text)return label+'  '+text;
    const alt=compact(img.title||img.alt||'');
    if(text && letter(alt))return alt+'  '+text;
    return text||label||alt;
  }
  window.QbookFigureLayout={readCaption,number,apply(body,images){
    if(!body.querySelector('img'))return;
    const units=body.querySelectorAll(':scope > .unit > div:not(.unit-label)');
    for(const unit of units.length?units:[body]){
      if(!unit.querySelector('img'))continue;
      for(const figure of unit.querySelectorAll(':scope > figure')){
        layout(figure,images);
        if(figure.querySelector(':scope > .qb-figure'))figure.style.margin='0';
      }
      layout(unit,images);
    }
  }};
})();
