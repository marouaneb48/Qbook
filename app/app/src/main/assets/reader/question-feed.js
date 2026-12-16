/* One horizontally paged question, with its answer and notes in a vertical reading flow. */
window.startQuestionFeed=(data,render)=>{
  const content=document.getElementById('content'),questions=data.feed;
  document.documentElement.classList.add('feed-mode');
  content.id='question-feed';content.tabIndex=0;content.setAttribute('aria-label',data.pageLabel||'Questions');
  let active=Math.max(0,questions.findIndex(q=>q.id===data.initialQuestion)),ready=false,timer,wheelUntil=0,transitionFrame=0,transitionTarget=null,suppressClickUntil=0;
  const mounted=new Map(),positions=new Map([[active,data.fraction||0]]);
  // Only verified passages of a saved page participate in the hold gesture.
  const studyTargets=new WeakMap();
  const holdMs=600, slop=10;
  let hold=null;
  function bindStudy(text,block){
    if(!data.studyEnabled || !block.study?.length || !window.ReaderBridge?.studyBox)return;
    const boxes=Array.from(text.querySelectorAll('section.qb-passage'));
    if(boxes.length!==block.study.length ||
       boxes.some((el,i)=>!el.classList.contains('qb-'+block.study[i].kind)))return;
    boxes.forEach((box,i)=>{
      const {key,kind,action}=block.study[i];
      box.classList.add('qb-interactive');
      box.tabIndex=0;
      box.setAttribute('aria-label',kind+' · Hold to '+action.toLowerCase()+' in ChatGPT, Instant Temporary Chat');
      studyTargets.set(box,{unit:block.id,key});
    });
  }
  function cancelHold(){
    if(!hold)return;
    clearTimeout(hold.timer);
    hold.box.classList.remove('qb-holding');
    hold=null;
  }
  function studyBoxAt(el){
    if(!el || el.closest('a,button,summary,img,input,textarea,select,[contenteditable="true"]'))return null;
    const box=el.closest('.qb-passage');
    return box && box!==el && studyTargets.has(box)?box:null;
  }
  function canStudy(box){
    return ready && transitionTarget===null && !document.hidden && document.hasFocus() &&
      !QbookImageViewer.busy && !window.getSelection().toString() && mounted.get(active)?.contains(box);
  }
  function startHold(box,pointer,x,y){
    cancelHold();
    if(!box || !canStudy(box))return;
    const page=questions[active].id;
    const pending={box,pointer,x,y};
    hold=pending;
    box.classList.add('qb-holding');
    pending.timer=setTimeout(()=>{
      if(hold!==pending)return;
      cancelHold();
      if(!canStudy(box) || questions[active].id!==page)return;
      if(pointer===null ? document.activeElement!==box : studyBoxAt(document.elementFromPoint(x,y))!==box)return;
      suppressClickUntil=performance.now()+900;
      const {unit,key}=studyTargets.get(box);
      report();
      window.ReaderBridge?.studyBox(page,unit,key);
    },holdMs);
  }
  if(data.studyEnabled){
    // Keep scrolling native. Cancel immediately on movement, a second finger,
    // a page turn, interruption, or a release before the timer expires.
    document.addEventListener('pointerdown',e=>{
      if(!e.isTrusted)return;
      cancelHold();
      if(e.isPrimary && e.button===0)startHold(studyBoxAt(e.target),e.pointerId,e.clientX,e.clientY);
    },true);
    document.addEventListener('pointermove',e=>{
      if(hold && e.pointerId===hold.pointer && Math.hypot(e.clientX-hold.x,e.clientY-hold.y)>slop)cancelHold();
    },true);
    for(const type of ['pointerup','pointercancel','scroll','visibilitychange','dragstart']){
      document.addEventListener(type,cancelHold,true);
    }
    window.addEventListener('blur',cancelHold);
    content.addEventListener('contextmenu',e=>{if(studyBoxAt(e.target))e.preventDefault();});
    content.addEventListener('keydown',e=>{
      if(!e.isTrusted || !studyTargets.has(e.target) || !['Enter',' '].includes(e.key))return;
      e.preventDefault();
      if(!e.repeat)startHold(e.target,null);
    });
    content.addEventListener('keyup',cancelHold);
    content.addEventListener('focusout',()=>{if(hold?.pointer===null)cancelHold();});
  }
  const initialPages=new Map((data.pages||[]).map(page=>[page.id,page]));data.pages=[];
  // Later questions sit to the right so a leftward drag reveals the next question.
  const pages=questions.map(q=>{const p=document.createElement('article');p.className='feed-page';p.dataset.question=q.id;p.setAttribute('aria-label',q.label);content.append(p);return p;});
  const math=node=>renderMathInElement(node,{delimiters:[{left:'$$',right:'$$',display:true},{left:'\\[',right:'\\]',display:true},{left:'\\(',right:'\\)',display:false},{left:'$',right:'$',display:false}],throwOnError:false,trust:false,strict:'ignore'});
  const ratio=el=>{const max=el.scrollHeight-el.clientHeight;return max>1?Math.min(1,Math.max(0,el.scrollTop/max)):0;};
  function report(){if(!ready||QbookImageViewer.busy)return;const s=mounted.get(active);if(!s)return;positions.set(active,ratio(s));content.dataset.activeQuestion=questions[active].id;window.ReaderBridge?.position(positions.get(active),questions[active].id,controls.version());}
  function notes(values){if(!values?.length)return null;const el=document.createElement('section');el.className='notes feed-notes';const title=document.createElement('h2');title.textContent='Notes';el.append(title);const body=document.createElement('div');body.innerHTML=values.map(render.markdown).join('');el.append(body);return el;}
  function mount(i){
    if(mounted.has(i)||!pages[i])return;
    const id=questions[i].id,q=initialPages.get(id)||JSON.parse(window.ReaderBridge.page(id,data.feedMode));initialPages.delete(id);
    if(!q)return;
    const page=pages[i],scroll=document.createElement('div');scroll.className='question-scroll';scroll.tabIndex=0;
    const question=document.createElement('section');question.className='question-body';
    if(q.pdfRange){
      const source=document.createElement('div');source.className='eyebrow';source.textContent=q.pdfRange;question.append(source);
    }
    if(q.sectionContext){
      const owner=document.createElement('div');owner.className='section-context';owner.textContent=q.sectionContext;question.append(owner);
    }
    const normalizeLabel=s=>s.replace(/^[#*\s→]+/,'').replace(/[*`]/g,'').replace(/[‘’]/g,"'").replace(/[–—]/g,'-').trim().toLocaleLowerCase();
    const headingPresent=(markdown,label)=>markdown.split('\n').some(line=>/^#+\s/.test(line)&&normalizeLabel(line)===normalizeLabel(label));
    const printedLabel=(markdown,label)=>normalizeLabel(markdown.split('\n').find(line=>line.trim())||'').startsWith(normalizeLabel(label));
    // A section's first unit can supply the same title, even when that title
    // was removed from its Markdown (as with EPI's numbered problems).
    const firstBlockLabel=q.blocks?.[0]?.label;
    const firstBlockHasTitle=firstBlockLabel&&normalizeLabel(firstBlockLabel)===normalizeLabel(q.label);
    if(!firstBlockHasTitle && !(q.blocks&&q.blocks.some(block=>headingPresent(block.markdown,q.label))) && !(q.markdown&&printedLabel(q.markdown,q.label))){const label=document.createElement('div');label.className='unit-label';label.textContent=q.label;question.append(label);}
    const body=document.createElement('div');body.className='question-text';
    if(q.blocks){
      for(const block of q.blocks){
        const unit=document.createElement('section');unit.id=block.id;unit.className='unit';
        if(block.label&&!printedLabel(block.markdown,block.label)){const label=document.createElement('div');label.className='unit-label';label.textContent=block.label;unit.append(label);}
        const text=document.createElement('div');
        if(q.enhanced)text.classList.add('qb-designed');
        text.innerHTML=render.markdown(block.markdown,q.enhanced);
        if(q.enhanced)bindStudy(text,block);
        unit.append(text);body.append(unit);
      }
    }else body.innerHTML=render.markdown(q.markdown);
    question.append(body);
    if(q.context?.length){
      const reference=document.createElement('details');reference.className='question-context';
      const summary=document.createElement('summary');summary.textContent='Reference material';reference.append(summary);
      for(const block of q.context){
        const section=document.createElement('section');
        if(block.label&&!printedLabel(block.markdown,block.label)){const label=document.createElement('div');label.className='unit-label';label.textContent=block.label;section.append(label);}
        const text=document.createElement('div');text.innerHTML=render.markdown(block.markdown);section.append(text);reference.append(section);
      }
      reference.addEventListener('toggle',()=>{QbookEquations.layout(reference);report();});question.append(reference);
    }
    const qnotes=notes(q.notes);if(qnotes)question.append(qnotes);scroll.append(question);
    if(q.answer){const answer=document.createElement('section');answer.className='answer';const title=document.createElement('h2');title.textContent='Answer';answer.append(title);const text=document.createElement('div');text.innerHTML=render.markdown(q.answer.markdown);answer.append(text);const anotes=notes(q.answer.notes);if(anotes)answer.append(anotes);scroll.append(answer);}
    if(data.scienceImages){
      for(const img of scroll.querySelectorAll('img')){
        const path=(img.getAttribute('src')||'').replace(/^\.\//,'');
        if(!Object.hasOwn(data.scienceImages,path)){img.replaceWith(document.createTextNode(img.alt||''));continue;}
        const [width,height]=data.scienceImages[path];
        img.decoding='async';img.style.aspectRatio=width+'/'+height;
        if(!img.hasAttribute('width'))img.width=width;
        window.QbookFigures?.prepare(img,path);
      }
      window.QbookFigureLayout?.apply(body,data.scienceImages);
    }
    page.append(scroll);mounted.set(i,scroll);render.tables(scroll);render.code(scroll);math(scroll);QbookEquations.layout(scroll);
    scroll.querySelectorAll('img').forEach(render.imageReady);
    scroll.addEventListener('scroll',()=>{if(i===active){clearTimeout(timer);timer=setTimeout(report,150);}},{passive:true});
    let touch=null;
    scroll.addEventListener('touchstart',e=>{
      if(transitionTarget!==null||e.touches.length!==1)return;
      // Wide data tables pan independently instead of turning the whole page.
      const overflow=e.target.closest('.table-scroll,pre,.katex-display');
      const table=overflow && overflow.scrollWidth>overflow.clientWidth+1 ? overflow : null;
      const t=e.touches[0];touch={x:t.clientX,y:t.clientY,dx:0,axis:null,start:table?table.scrollLeft:content.scrollLeft,table,time:performance.now()};
    },{passive:true});
    scroll.addEventListener('touchmove',e=>{
      if(!touch)return;
      if(e.touches.length!==1){endDrag(true);return;}
      const t=e.touches[0],dx=t.clientX-touch.x,dy=t.clientY-touch.y;
      if(!touch.axis&&Math.max(Math.abs(dx),Math.abs(dy))>10)touch.axis=Math.abs(dx)>Math.abs(dy)?'x':'y';
      if(touch.axis)cancelHold();
      if(touch.axis==='x'&&!window.getSelection().toString()){
        if(touch.table){e.preventDefault();touch.table.scrollLeft=touch.start-dx;suppressClickUntil=performance.now()+500;return;}
        e.preventDefault();touch.dx=dx;content.dataset.dragging='true';suppressClickUntil=performance.now()+500;
        const min=pages[Math.max(0,active-1)].offsetLeft;
        const max=pages[Math.min(questions.length-1,active+1)].offsetLeft;
        content.scrollLeft=Math.max(min,Math.min(max,touch.start-dx));
      }
    },{passive:false});
    function endDrag(cancelled){
      if(touch?.axis==='x'&&!touch.table){
        const dx=touch.dx,elapsed=Math.max(1,performance.now()-touch.time);
        const advance=!cancelled&&(Math.abs(dx)>content.clientWidth*.22||(Math.abs(dx)>24&&Math.abs(dx)/elapsed>.5));
        content.dataset.dragging='false';suppressClickUntil=performance.now()+500;
        go(active+(advance?(dx<0?1:-1):0));
      }
      touch=null;
    }
    scroll.addEventListener('touchend',()=>endDrag(false));
    scroll.addEventListener('touchcancel',()=>endDrag(true));
    scroll.addEventListener('wheel',e=>{if(Math.abs(e.deltaX)>Math.abs(e.deltaY)){e.preventDefault();const pane=e.target.closest('pre,.table-scroll,.katex-display');if(pane&&pane.scrollWidth>pane.clientWidth+1){pane.scrollLeft+=e.deltaX;return;}if(Date.now()>wheelUntil){wheelUntil=Date.now()+500;go(active+(e.deltaX>0?1:-1));}}},{passive:false});
    scroll.addEventListener('click',e=>{
      if(performance.now()<suppressClickUntil){e.preventDefault();return;}
      if(e.target.tagName==='IMG'){e.preventDefault();QbookImageViewer.open(e.target);return;}
      if(e.defaultPrevented || e.target.closest('a,button,summary') || window.getSelection().toString())return;
      window.ReaderBridge?.toggleChrome();
    });
    scroll.scrollTop=(positions.get(i)||0)*Math.max(0,scroll.scrollHeight-scroll.clientHeight);
  }
  function renderRange(){for(let i=Math.max(0,active-1);i<=Math.min(questions.length-1,active+1);i++)mount(i);for(const [i,s] of mounted)if(Math.abs(i-active)>1){positions.set(i,ratio(s));pages[i].replaceChildren();mounted.delete(i);}}
  // Use measured page offsets: rounded viewport widths drift across hundreds of pages.
  function finishTransition(){
    cancelAnimationFrame(transitionFrame);
    if(transitionTarget!==null){active=transitionTarget;transitionTarget=null;renderRange();}
    content.scrollLeft=pages[active].offsetLeft;
    content.dataset.transitioning='false';report();
  }
  function go(index){
    cancelHold();
    if(transitionTarget!==null)return;
    const target=Math.max(0,Math.min(questions.length-1,index));if(target===active&&Math.abs(content.scrollLeft-pages[active].offsetLeft)<1)return;
    report();mount(target);transitionTarget=target;content.dataset.transitioning='true';
    if(matchMedia('(prefers-reduced-motion: reduce)').matches){finishTransition();return;}
    const start=content.scrollLeft,distance=pages[target].offsetLeft-start,began=performance.now();
    function animate(now){
      const progress=Math.min(1,(now-began)/280),ease=1-Math.pow(1-progress,3);
      content.scrollLeft=start+distance*ease;
      if(progress<1)transitionFrame=requestAnimationFrame(animate);else finishTransition();
    }
    transitionFrame=requestAnimationFrame(animate);
  }
  content.addEventListener('keydown',e=>{if(e.target.closest('input,textarea,button,a'))return;if(e.key==='ArrowRight'){e.preventDefault();go(active+1);}if(e.key==='ArrowLeft'){e.preventDefault();go(active-1);}});
  // Several printed headings can live in the same OCR reading page. Prefer
  // the actual heading over a guessed scroll position, including after repair.
  function contentsTarget(scroll,title,fraction){
    const key=t=>t.normalize('NFKC').toLowerCase().replace(/^chapter\s+/,'').replace(/[^\p{L}\p{N}]/gu,'');
    const expected=key(title);
    if(!expected)return null;
    const choices=Array.from(scroll.querySelectorAll('.unit h1,.unit h2,.unit h3,.unit h4,.unit h5,.unit h6,.unit p,.unit strong'))
      .filter(el=>el.textContent.length<512 && key(el.textContent)===expected);
    const headings=choices.filter(el=>/^H[1-6]$/.test(el.tagName));
    const top=scroll.getBoundingClientRect().top;
    const distance=el=>Math.abs(el.getBoundingClientRect().top-top+scroll.scrollTop-fraction*scroll.scrollHeight);
    return (headings.length?headings:choices).sort((a,b)=>distance(a)-distance(b))[0];
  }
  function repairedTarget(scroll,match,fraction){
    const unit=scroll.querySelectorAll('.question-text > .unit')[Number(match[1])];
    const headings=unit?.querySelectorAll('h1,h2,h3,h4,h5,h6');
    const target=headings?.[Number(match[2])];
    // Ordinals disambiguate repeated titles. A setext heading, for example,
    // can shift Markdown heading counts. Prefer an exact name in that case.
    const key=t=>t.normalize('NFKC').toLowerCase().replace(/[^\p{L}\p{N}]/gu,'');
    if(target && key(target.textContent)===key(match[3]))return target;
    return Array.from(headings||[]).find(el=>key(el.textContent)===key(match[3])) ||
      contentsTarget(scroll,match[3],fraction) || target;
  }
  function restore(place) {
    const s=mounted.get(active),repaired=/^head:(\d+):(\d+):(.+)$/.exec(place.anchor||'');
    if(QbookImageViewer.reveal(s,place.anchor)){
      content.scrollLeft=pages[active].offsetLeft;
      return;
    }
    const toc=repaired||place.anchor?.startsWith('toc:');
    const target=repaired?repairedTarget(s,repaired,place.fraction||0):
      toc?contentsTarget(s,place.anchor.slice(4),place.fraction||0):place.anchor?document.getElementById(place.anchor):null;
    if(target&&s.contains(target)){s.scrollTop+=target.getBoundingClientRect().top-s.getBoundingClientRect().top-12;if(!toc)QbookEquations.highlight(target);}
    else s.scrollTop=(place.fraction||0)*Math.max(0,s.scrollHeight-s.clientHeight);
    content.scrollLeft=pages[active].offsetLeft;
  }
  const controls=QbookControls(data,{ready:value=>{ready=value;},report,style:render.style,
    capture:()=>({fraction:ratio(mounted.get(active))}),restore,
    navigate(place){
      cancelAnimationFrame(transitionFrame);transitionTarget=null;
      positions.set(active,ratio(mounted.get(active)));
      const target=questions.findIndex(q=>q.id===place.id);if(target>=0)active=target;
      positions.set(active,place.fraction||0);renderRange();
      content.dataset.transitioning='false';content.scrollLeft=pages[active].offsetLeft;
      return Promise.all(Array.from(mounted.get(active).querySelectorAll('img')).map(render.imageReady));
    }});
  const size=()=>{content.style.height=Math.max(1,innerHeight)+'px';finishTransition();};size();window.addEventListener('resize',size);
  new ResizeObserver(()=>{finishTransition();}).observe(content);
  window.qbookReport=report;
  renderRange();content.scrollLeft=pages[active].offsetLeft;
  Promise.all([document.fonts.ready,...Array.from(mounted.get(active).querySelectorAll('img')).map(render.imageReady)]).then(()=>requestAnimationFrame(()=>requestAnimationFrame(()=>{
    restore(data);controls.loaded();
  })));
};
