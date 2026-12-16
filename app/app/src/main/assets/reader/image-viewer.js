/* Shared by chapter, section, and question readers. Zoom is relative to screen fit. */
(()=>{
  const dialog=document.getElementById('imageDialog'),stage=document.getElementById('imageStage');
  const img=document.getElementById('largeImage'),level=document.getElementById('imageZoom');
  const zoomIn=document.getElementById('zoomIn'),zoomOut=document.getElementById('zoomOut');
  const reset=document.getElementById('resetImage'),error=document.getElementById('imageError');
  const compare=document.getElementById('compareFigure'),kind=document.getElementById('imageKind');
  let choice=null,original=false;
  function displayChoice(){
    if(!choice)return;
    kind.textContent=original?'Original':choice.kind;
    compare.textContent=original?choice.kind:'Original';
    img.src=original?choice.original:choice.url;
  }
  compare.onclick=()=>{original=!original;displayChoice();};
  const pointers=new Map(),prepared=new WeakSet(),maxZoom=8;
  let zoom=1,x=0,y=0,width=0,height=0,gesture=null,tap=null,lastTap=null;
  let origin=null,savedScroll=null,restoring=false,restoreTimer=0;
  const prev=document.getElementById('prevImage'),next=document.getElementById('nextImage');
  const goToPage=document.getElementById('goToImagePage');
  const captionBox=document.getElementById('imageCaption');
  let jump=null;
  const position=document.getElementById('imagePosition'),hint=document.getElementById('imageHint');
  const defaultHint=hint.textContent;
  // This array belongs to one WebView document. Never consult another book
  // or navigate the underlying page. Only the displayed image gets decoded.
  let list=null,index=-1,current=null,currentURL='',swipe=null,dragX=0,redrawing=false;
  function bookImages(){
    const data=window.BOOK_DATA||{},paths=data.imagePaths,book=data.bookId;
    if(!Array.isArray(paths)||!book)return [];
    const root=new URL('/books/'+encodeURIComponent(book)+'/','https://qbook.local');
    const base=new URL(document.baseURI);
    if(base.origin!==root.origin||!base.pathname.startsWith(root.pathname))return [];
    const result=[];
    for(const path of paths){
      if(typeof path!=='string'||path.includes('\\')||path.includes('\0'))continue;
      if(data.scienceImages&&!Object.hasOwn(data.scienceImages,path))continue;
      const parts=path.split('/');
      if(parts.some(s=>!s||s==='.'||s==='..'))continue;
      try{
        const url=new URL(parts.map(encodeURIComponent).join('/'),root);
        if(url.origin===root.origin&&url.pathname.startsWith(root.pathname)){
          result.push({path,url:url.href,science:!!data.scienceImages});
        }
      }catch{ /* Ignore malformed local references. */ }
    }
    return result;
  }
  function localURL(source){
    try{
      const url=new URL(source.currentSrc||source.src);
      url.hash='';url.search='';
      return url.href;
    }catch{return '';}
  }
  function locate(source){
    list??=bookImages();
    const path=window.QbookFigures?.path(source);
    if(path)return list.findIndex(entry=>entry.path===path);
    const url=localURL(source);
    return list.findIndex(entry=>entry.url===url);
  }
  function mountedImage(scope,item){
    return Array.from(scope.querySelectorAll('img')).find(el=>item.science?
      window.QbookFigures?.path(el)===item.path:localURL(el)===item.url);
  }
  function showCaption(raw){
    captionBox.replaceChildren();
    captionBox.hidden=true;
    const text=raw?.trim();
    if(!text)return;
    const prefix=window.QbookFigureLayout.number.exec(text);
    if(!prefix && (/^(?:book )?(?:image|picture|photo|illustration|figure|fig\.?|diagram|graph|plot|logo|icon)(?:\s*#?\d+)?$/i.test(text)
        || /^(?:.*\/)?[^/\s]+\.(?:avif|png|jpe?g|gif|webp|svg)$/i.test(text)))return;
    if(prefix){
      const strong=document.createElement('strong');
      strong.textContent=prefix[0];
      captionBox.append(strong,text.slice(prefix[0].length));
    }else captionBox.textContent=text;
    captionBox.hidden=false;
    captionBox.scrollTop=captionBox.scrollLeft=0;
    try{
      renderMathInElement(captionBox,{delimiters:[{left:'$$',right:'$$',display:true},
        {left:'\\[',right:'\\]',display:true},{left:'\\(',right:'\\)',display:false},
        {left:'$',right:'$',display:false}],throwOnError:false,trust:false,strict:'ignore',maxExpand:500,maxSize:12});
    }catch{captionBox.textContent=text;}
  }
  function startCaption(source){
    const item=list[index];
    const local=source || (item && mountedImage(document.querySelector('main'),item));
    showCaption(local?window.QbookFigureLayout.readCaption(local):'');
  }
  // Only process a result for the visible selection. Keep the mounted
  // caption when available, including a repeated image with a different label.
  function caption({path,text,plain},markdown){
    const item=list?.[index];
    if(!dialog.open || !item || path!==item.path || !captionBox.hidden || !text)return;
    if(plain){showCaption(text);return;}
    // Parse in a template, never the reader DOM. Remove image URLs before
    // layout so swiping doesn't decode other illustrations in this excerpt.
    const template=document.createElement('template');
    template.innerHTML=markdown(text,true);
    const body=template.content.ownerDocument.createElement('div');
    body.append(template.content);
    let target=null;
    for(const el of body.querySelectorAll('img')){
      const src=el.getAttribute('src')||'';
      el.dataset.captionSrc=src;
      el.removeAttribute('src');
      try{
        const url=new URL(src,document.baseURI);
        url.hash='';url.search='';
        if(url.href===item.url && !target)target=el;
      }catch{ /* Ignore invalid references in the surrounding text. */ }
    }
    if(!target)return;
    if(item.science)window.QbookFigureLayout.apply(body,window.BOOK_DATA.scienceImages);
    showCaption(window.QbookFigureLayout.readCaption(target));
  }
  // Resolve only within the newly mounted destination, using the packaged
  // asset identity even when a PDF or SVG has replaced the displayed src.
  function reveal(scope,anchor){
    if(!anchor?.startsWith('image:'))return false;
    list??=bookImages();
    const item=list.find(entry=>entry.path===anchor.slice(6));
    if(!item)return false;
    const target=mountedImage(scope,item);
    if(!target)return false;
    for(let n=target.parentElement;n&&n!==scope;n=n.parentElement)if(n.tagName==='DETAILS')n.open=true;
    const feed=scope.classList.contains('question-scroll');
    const scroller=feed?scope:document.scrollingElement;
    const top=feed?scope.getBoundingClientRect().top:0;
    const height=scroller.clientHeight;
    const group=target.closest('.qb-figure')?.getBoundingClientRect();
    const rect=group && group.height+24<=height?group:target.getBoundingClientRect();
    scroller.scrollTop+=rect.top-top-Math.max(12,(height-rect.height)/2);
    if(!matchMedia('(prefers-reduced-motion: reduce)').matches){
      target.animate?.([{outline:'3px solid var(--accent)',outlineOffset:'3px'},
        {outline:'3px solid transparent',outlineOffset:'3px'}],{duration:1600,easing:'ease-out'});
    }
    return true;
  }
  function canMove(step){
    return dialog.open && index>=0 && index+step>=0 && index+step<list.length && !redrawing && choice?.kind!=='Preview';
  }
  function controls(){
    const many=index>=0 && list.length>1;
    prev.hidden=next.hidden=position.hidden=!many;
    prev.disabled=!canMove(-1);next.disabled=!canMove(1);
    goToPage.hidden=index<0 || !window.BOOK_DATA?.imageNavigation || typeof window.ReaderBridge?.imagePage!=='function';
    goToPage.disabled=redrawing || choice?.kind==='Preview';
    position.textContent=many?(index+1)+' / '+list.length:'';
    hint.textContent=!many?defaultHint:redrawing?'Browsing resumes once this redraw finishes.':
      choice?.kind==='Preview'?'Save or discard this preview to browse other images.':
      zoom>1?'Drag to move · Fit to swipe between images':'Swipe for other images · Pinch or double-tap to zoom';
  }
  function setRedrawing(value){
    redrawing=!!value;
    if(dialog.open)controls();
  }
  function showSelected(){
    choice=window.QbookFigures?.choice(current);original=false;
    compare.hidden=!choice?.original;
    if(choice)displayChoice();
    else {kind.textContent='Image';img.src=currentURL;}
    controls();
  }
  function selectEntry(){
    const item=list[index];
    currentURL=item.url;
    current=item.science?window.QbookFigures?.gallerySource(item.path,item.url):null;
    showSelected();
  }
  function move(step){
    if(!canMove(step))return false;
    index+=step;
    pointers.clear();gesture=tap=lastTap=swipe=null;
    dragX=x=y=width=height=0;zoom=1;
    img.hidden=true;error.hidden=true;
    img.alt='Book illustration '+(index+1);
    selectEntry();
    startCaption();
    window.ReaderBridge?.imageViewer(true,list[index].path);
    paint();
    if(img.complete&&img.naturalWidth)layout();
    return true;
  }
  prev.onclick=()=>move(-1);
  next.onclick=()=>move(1);
  goToPage.onclick=()=>{
    if(!dialog.open || goToPage.hidden || goToPage.disabled || index<0)return;
    jump=list[index].path;
    close();
  };
  const clamp=(value,min,max)=>Math.min(max,Math.max(min,value));
  const busy=()=>dialog.open||restoring;
  function paint(){
    x=clamp(x,-Math.max(0,(width*zoom-stage.clientWidth)/2),Math.max(0,(width*zoom-stage.clientWidth)/2));
    y=clamp(y,-Math.max(0,(height*zoom-stage.clientHeight)/2),Math.max(0,(height*zoom-stage.clientHeight)/2));
    img.style.transform=`translate(-50%,-50%) translate(${x+dragX}px,${y}px) scale(${zoom})`;
    if((Number(dialog.dataset.scale)>1)!==(zoom>1))controls();
    level.textContent=Math.round(zoom*100)+'%';dialog.dataset.scale=String(zoom);
    zoomOut.disabled=!width||zoom<=1;zoomIn.disabled=!width||zoom>=maxZoom;reset.disabled=!width;
  }
  function layout(){
    if(!dialog.open||!img.naturalWidth)return;
    img.hidden=false;error.hidden=true;
    const fit=Math.min(stage.clientWidth/img.naturalWidth,stage.clientHeight/img.naturalHeight);
    width=img.naturalWidth*fit;height=img.naturalHeight*fit;
    img.style.width=width+'px';img.style.height=height+'px';paint();rebase();
  }
  function zoomAt(value,cx=0,cy=0){
    const next=clamp(value,1,maxZoom),ratio=next/zoom;
    x=cx-(cx-x)*ratio;y=cy-(cy-y)*ratio;zoom=next;paint();
  }
  function fit(){swipe=null;dragX=0;zoom=1;x=y=0;paint();}
  function point(e){const r=stage.getBoundingClientRect();return {x:e.clientX-r.left-r.width/2,y:e.clientY-r.top-r.height/2};}
  function metrics(){
    const [a,b]=Array.from(pointers.values());
    return b?{x:(a.x+b.x)/2,y:(a.y+b.y)/2,d:Math.hypot(a.x-b.x,a.y-b.y)}:{...a,d:0};
  }
  function rebase(){gesture=pointers.size?{...metrics(),zoom,offsetX:x,offsetY:y}:null;}
  stage.addEventListener('pointerdown',e=>{
    if(e.button!==0||(!width&&!canMove(-1)&&!canMove(1)))return;
    e.preventDefault();stage.setPointerCapture(e.pointerId);pointers.set(e.pointerId,point(e));
    tap=pointers.size===1?{...point(e),time:performance.now()}:null;
    swipe=pointers.size===1&&zoom===1&&(canMove(-1)||canMove(1))?{...tap,axis:null}:null;
    if(pointers.size>1){lastTap=null;dragX=0;paint();}
    rebase();
  });
  stage.addEventListener('pointermove',e=>{
    if(!pointers.has(e.pointerId))return;
    const p=point(e);pointers.set(e.pointerId,p);
    if(tap&&Math.hypot(p.x-tap.x,p.y-tap.y)>8)tap=null;
    if(swipe){
      const dx=p.x-swipe.x,dy=p.y-swipe.y;
      if(!swipe.axis && Math.max(Math.abs(dx),Math.abs(dy))>10)swipe.axis=Math.abs(dx)>Math.abs(dy)?'x':'y';
      if(swipe.axis==='x')dragX=dx*(canMove(dx<0?1:-1) ? .38 : .08);
    }
    const m=metrics(),next=gesture.d>0?clamp(gesture.zoom*m.d/gesture.d,1,maxZoom):gesture.zoom;
    x=m.x-(gesture.x-gesture.offsetX)*next/gesture.zoom;
    y=m.y-(gesture.y-gesture.offsetY)*next/gesture.zoom;
    zoom=next;paint();
  });
  function endPointer(e){
    if(!pointers.has(e.pointerId))return;
    const candidate=swipe;
    swipe=null;dragX=0;
    if(e.type==='pointerup' && candidate && candidate.axis!=='y' && pointers.size===1 && zoom===1){
      const p=point(e),dx=p.x-candidate.x,dy=p.y-candidate.y;
      const elapsed=Math.max(1,performance.now()-candidate.time);
      const far=Math.abs(dx)>=clamp(stage.clientWidth*.14,48,105);
      const flick=Math.abs(dx)>=32 && Math.abs(dx)/elapsed>.5;
      if(Math.abs(dx)>Math.abs(dy)*1.35 && (far||flick)){
        tap=lastTap=null;
        if(move(dx<0?1:-1))return;
      }
    }
    paint();
    if(e.type==='pointerup'&&pointers.size===1&&tap&&width&&performance.now()-tap.time<300){
      const now=performance.now(),p=point(e);
      if(lastTap&&now-lastTap.time<350&&Math.hypot(p.x-lastTap.x,p.y-lastTap.y)<32){zoomAt(zoom>1.05?1:2.5,p.x,p.y);lastTap=null;}
      else lastTap={...p,time:now};
    }else lastTap=null;
    pointers.delete(e.pointerId);tap=null;rebase();
  }
  for(const type of ['pointerup','pointercancel','lostpointercapture'])stage.addEventListener(type,endPointer);
  stage.addEventListener('dblclick',e=>e.preventDefault());
  stage.addEventListener('wheel',e=>{e.preventDefault();swipe=null;dragX=0;const p=point(e);zoomAt(zoom*Math.exp(-e.deltaY*.002),p.x,p.y);},{passive:false});
  zoomIn.onclick=()=>zoomAt(zoom*1.5);zoomOut.onclick=()=>zoomAt(zoom/1.5);reset.onclick=fit;
  function restoreScroll(){if(savedScroll){savedScroll.el.scrollTop=savedScroll.top;savedScroll.el.scrollLeft=savedScroll.left;}}
  function settle(){
    if(!restoring)return;
    restoreScroll();clearTimeout(restoreTimer);
    // Native reader bars reappear asynchronously. Keep the old position until
    // their resize has settled, including near the end of a chapter.
    restoreTimer=setTimeout(()=>{
      restoreScroll();restoring=false;savedScroll=null;window.qbookReport?.();
      // Capture the original position before starting navigation. A later
      // resize must never restore the old scroll on top of the selected image.
      if(jump){jump=null;window.ReaderBridge?.imagePage?.();}
    },250);
  }
  function close(){
    if(!dialog.open)return;
    // The browser queues the close event. Keep reporting suspended until
    // that event restores the reader position and the native bars settle.
    restoring=true;
    dialog.close();
  }
  dialog.addEventListener('close',()=>{
    pointers.clear();gesture=tap=lastTap=swipe=null;restoring=true;
    current=null;currentURL='';index=-1;dragX=0;redrawing=false;
    document.documentElement.classList.remove('image-viewer-open');
    window.ReaderBridge?.imageViewer(false,jump||'');
    showCaption('');
    choice=null;img.removeAttribute('src');
    origin?.focus({preventScroll:true});origin=null;settle();
    requestAnimationFrame(()=>{if(restoring)settle();});
  });
  document.getElementById('closeImage').onclick=close;
  dialog.addEventListener('cancel',e=>{e.preventDefault();close();});
  // A control can lose focus when it becomes disabled at an endpoint or
  // the comparison button disappears. Keep arrows inside the open viewer.
  document.addEventListener('keydown',e=>{
    if(!dialog.open)return;
    const actions={Escape:close,'+':()=>zoomAt(zoom*1.5),'=':()=>zoomAt(zoom*1.5),'-':()=>zoomAt(zoom/1.5),'0':fit,
      ArrowLeft:()=>{if(zoom===1)move(-1);else{x+=40;paint();}},ArrowRight:()=>{if(zoom===1)move(1);else{x-=40;paint();}},ArrowUp:()=>{y+=40;paint();},ArrowDown:()=>{y-=40;paint();}};
    if(Object.hasOwn(actions,e.key)){e.preventDefault();actions[e.key]();e.stopPropagation();}
  },true);
  img.onload=()=>{error.hidden=true;layout();};
  img.onerror=()=>{
    if(!dialog.open)return;
    if(choice?.original&&!original){original=true;displayChoice();return;}
    width=height=0;img.hidden=true;error.hidden=false;paint();
  };
  new ResizeObserver(()=>{if(dialog.open)layout();else if(restoring)settle();}).observe(stage);
  window.addEventListener('resize',()=>{if(restoring)requestAnimationFrame(settle);});
  function open(source){
    if(dialog.open)return;
    clearTimeout(restoreTimer);restoring=false;jump=null;origin=source;
    const scroll=source.closest('.question-scroll')||document.scrollingElement;
    savedScroll={el:scroll,top:scroll.scrollTop,left:scroll.scrollLeft};
    pointers.clear();gesture=tap=lastTap=null;width=height=0;zoom=1;x=y=0;
    error.hidden=true;img.hidden=false;img.alt=source.alt||'Book illustration';
    current=source;currentURL=source.currentSrc||source.src;index=locate(source);
    document.documentElement.classList.add('image-viewer-open');dialog.showModal();
    showSelected();paint();
    startCaption(source);
    window.ReaderBridge?.imageViewer(true,list[index]?.path||window.QbookFigures?.path(source)||'');
    if(img.complete&&img.naturalWidth)layout();
  }
  function prepare(source){
    if(prepared.has(source))return;prepared.add(source);
    source.tabIndex=0;source.setAttribute('role','button');source.setAttribute('aria-haspopup','dialog');
    source.setAttribute('aria-label',(source.alt||'Book illustration')+'. Open image viewer');
    source.addEventListener('keydown',e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();e.stopPropagation();open(source);}});
  }
  // The reader reloads its own asset after a native save or restore. Keep
  // the current zoom and pan while switching to the new default.
  function sync(source){
    if(!dialog.open || source!==current)return;
    if(source===origin)currentURL=source.src;
    showSelected();
  }
  function refresh(){
    if(dialog.open && index>=0 && current!==origin && list[index].science)selectEntry();
  }
  // Until a native save, changing the preview affects only this viewer.
  function preview(path,scene){
    if(!dialog.open || !current || window.QbookFigures?.path(current)!==path)return false;
    try{
      if(scene===null){sync(current);return true;}
      const next=window.QbookFigures?.preview(current,path,scene);
      if(!next)return false;
      choice=next;original=false;compare.hidden=false;displayChoice();controls();
      return true;
    }catch{return false;}
  }
  window.QbookImageViewer={open,close,prepare,preview,sync,refresh,setRedrawing,reveal,caption,get busy(){return busy();}};
})();
