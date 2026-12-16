/* Only this bundled script may communicate reading position to the native shell. */
(() => {
  const data = window.BOOK_DATA, content = document.getElementById('content');
  let ready = false, timer;
  function applyStyle(style) {
  const previousTheme=document.documentElement.dataset.theme;
  const themes = {Paper:['#fbfaf6','#272f2a','#345d50','#72776f','#d9ddd3'],Sepia:['#f0e5d0','#443a2c','#795737','#817362','#d7c8ae'],Night:['#1c2522','#e4e8df','#b5d3a9','#a3b1a6','#3a4840']};
  const colors = themes[style.theme] || themes.Paper;
  ['paper','ink','accent','muted','rule'].forEach((key,i)=>document.documentElement.style.setProperty('--'+key,colors[i]));
  document.documentElement.style.colorScheme = style.theme === 'Night' ? 'dark' : 'light';
  document.documentElement.dataset.theme = style.theme;
  if(previousTheme && previousTheme!==style.theme)window.QbookFigures?.refresh();
  document.documentElement.style.setProperty('--size',style.fontSize+'px');
  document.documentElement.style.setProperty('--leading',style.lineHeight);
  document.documentElement.style.setProperty('--margin',style.margin+'px');
  document.documentElement.style.setProperty('--font',style.serif?'Georgia, "Noto Serif", serif':'system-ui, sans-serif');
  }
  applyStyle(data.style);
  function clean(html) {
    return DOMPurify.sanitize(html,{USE_PROFILES:{html:true,mathMl:true},FORBID_TAGS:['style','form','input','button','textarea','iframe','audio','video','object','embed','link','meta','base'],FORBID_ATTR:['style','srcset','background'],ALLOW_DATA_ATTR:false});
  }
  // Only saved or proposed reading pages opt into these semantic blocks.
  // Marked handles ordinary code fences first. Body content still goes through
  // the existing math protection, renderer and DOMPurify before reaching the DOM.
  const design=new marked.Marked({extensions:[{
    name:'qbookPassage',level:'block',
    start(src){return src.indexOf('\n:::');},
    tokenizer(src){
      const m=/^::: ?(theorem|lemma|proposition|corollary|definition|assumption|key|proof|solution|example|exercise|algorithm|warning|remark|caption|footnote)[ \t]*\n([\s\S]*?)\n:::[ \t]*(?:\n+|$)/i.exec(src);
      if(!m)return;
      return {type:'qbookPassage',raw:m[0],kind:m[1].toLowerCase(),tokens:this.lexer.blockTokens(m[2].trim(),[])};
    },
    renderer(token){
      return '<section class="qb-passage qb-'+token.kind+'">'+this.parser.parse(token.tokens)+'</section>\n';
    }
  }]});
  function markdown(text,enhanced=false) {
    // Keep literal currency separate from TeX delimiters through both render passes.
    text=text.replace(/\\\$/g,'QBOOKCURRENCYTOKEN');
    // Shield TeX from Markdown's underscore/emphasis and backslash processing.
    const math=[];
    const delimiters=data.scienceImages
      ? /\$\$[\s\S]*?\$\$|\\\[[\s\S]*?\\\]|\\\([\s\S]*?\\\)|\$[^$\n]+\$/g
      : /\$\$[\s\S]*?\$\$|\\\[[\s\S]*?\\\]|\\\([\s\S]*?\\\)|\$(?!\s)(?:\\.|[^$\n])+?\$/g;
    const protectedText=text.replace(delimiters, value=>{
      const key='QBOOKMATHTOKEN'+math.length+'END';math.push(value);return key;
    });
    // Code must retain literal TeX, dollar signs, and backslashes for selection/copying.
    const restoreCode=value=>{
      math.forEach((expression,i)=>{value=value.split('QBOOKMATHTOKEN'+i+'END').join(expression);});
      return value.replace(/QBOOKCURRENCYTOKEN/g,'\\$');
    };
    const renderer=new marked.Renderer(),code=renderer.code.bind(renderer),codespan=renderer.codespan.bind(renderer);
    renderer.code=token=>code({...token,text:restoreCode(token.text)});
    renderer.codespan=token=>codespan({...token,text:restoreCode(token.text)});
    let html=(enhanced===true?design:marked).parse(protectedText,{gfm:true,breaks:false,renderer});
    // A literal dollar inside TeX belongs to the formula. Turning it into a
    // currency span would split the math text node before KaTeX can render it.
    html=html.replace(/QBOOKMATHTOKEN(\d+)END/g,(token,i)=>{
      if(math[i]===undefined)return token;
      const value=math[i].replace(/QBOOKCURRENCYTOKEN/g,'\\$');
      return value.replace(data.scienceImages?/&(?!(?:amp|lt|gt|apos|#x27);)/gi:/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');
    });
    return clean(html.replace(/QBOOKCURRENCYTOKEN/g,'<span class="currency">$</span>'));
  }
  window.qbookCaption=payload=>QbookImageViewer.caption(payload,markdown);
  function tables(scope) {
    scope.querySelectorAll('table').forEach(table=>{
      const headers=Array.from(table.querySelectorAll('thead th')).map(th=>th.textContent.trim());
      const definitions=headers.includes('Variable name') && headers.includes('Description');
      if(definitions){
        table.classList.add('definition-table');
        let previous=null;
        Array.from(table.querySelectorAll('tbody tr')).forEach(row=>{
          const cells=Array.from(row.cells);
          // Printed continuation rows belong to the preceding variable.
          if(previous && cells.slice(0,-1).every(cell=>!cell.textContent.trim())){
            const target=previous.cells[previous.cells.length-1];
            target.append(document.createElement('br'));
            while(cells[cells.length-1].firstChild)target.append(cells[cells.length-1].firstChild);
            row.remove();return;
          }
          cells.forEach((cell,i)=>{cell.dataset.label=headers[i]||'';if(!cell.textContent.trim())cell.classList.add('empty-cell');});
          previous=row;
        });
      }
      const frame=document.createElement('div');frame.className='table-frame';
      if(definitions)frame.classList.add('definition-frame');
      const viewport=document.createElement('div');viewport.className='table-scroll';viewport.tabIndex=0;
      viewport.setAttribute('role','region');viewport.setAttribute('aria-label','Scrollable table');
      table.before(frame);frame.append(viewport);viewport.append(table);
      const hint=document.createElement('div');hint.className='table-scroll-hint';hint.textContent='Swipe across the table to see more columns';frame.prepend(hint);
      const update=()=>{const wide=viewport.scrollWidth>viewport.clientWidth+2;hint.hidden=!wide;viewport.classList.toggle('has-overflow',wide);};
      new ResizeObserver(update).observe(viewport);
    });
  }
  if(data.feed?.length){window.startQuestionFeed(data,{markdown,imageReady,tables,style:applyStyle,code:QbookCode.highlight});return;}
  const eyebrow=document.createElement('div');eyebrow.className='eyebrow';eyebrow.textContent=data.bookTitle;content.append(eyebrow);
  if(data.heading){const h=document.createElement('h1');h.textContent=data.heading;content.append(h);}
  for(const block of data.blocks){
    const section=document.createElement('section');section.className='unit'+(block.kind==='answer'?' answer':'');section.id=block.id;section.dataset.unit=block.id;section.dataset.kind=block.kind;
    if(block.label){const label=document.createElement('div');label.className='unit-label';label.textContent=block.label;section.append(label);}
    const body=document.createElement('div');body.innerHTML=block.html!==undefined?clean(block.html):markdown(block.markdown||'');section.append(body);content.append(section);
  }
  if(data.notes.length){const notes=document.createElement('aside');notes.className='notes';notes.innerHTML='<h2>Notes</h2>'+data.notes.map(markdown).join('');content.append(notes);}
  if(data.unavailable){const p=document.createElement('p');p.className='empty-answer';p.textContent='This book does not include an answer for this question.';content.append(p);}
  renderMathInElement(content,{delimiters:[{left:'$$',right:'$$',display:true},{left:'\\[',right:'\\]',display:true},{left:'\\(',right:'\\)',display:false},{left:'$',right:'$',display:false}],throwOnError:false,trust:false,strict:'ignore'});
  tables(content);
  QbookEquations.layout(content);
  QbookCode.highlight(content);
  content.addEventListener('click',e=>{
    if(e.target.tagName==='IMG'){e.preventDefault();QbookImageViewer.open(e.target);return;}
    if(e.target.closest('a')||window.getSelection().toString())return;
    window.ReaderBridge?.toggleChrome();
  });
  function report(){
    if(!ready||QbookImageViewer.busy)return;
    const max=Math.max(0,document.documentElement.scrollHeight-innerHeight);
    const fraction=max?Math.min(1,Math.max(0,scrollY/max)):1;
    let unit=data.blocks[0]?.id||'';
    for(const el of content.querySelectorAll('[data-unit]')){if(el.getBoundingClientRect().top<=innerHeight*.4)unit=el.dataset.unit;else break;}
    window.ReaderBridge?.position(fraction,unit,controls.version());
  }
  window.addEventListener('scroll',()=>{clearTimeout(timer);timer=setTimeout(report,120);},{passive:true});
  window.qbookReport=report;
  window.qbookFind = text => window.find(text,false,false,true,false,false,false);
  function imageReady(img) {
    QbookImageViewer.prepare(img);
    const failed=()=>{const p=document.createElement('p');p.className='empty-answer';p.textContent=img.alt||'Illustration unavailable';img.replaceWith(p);};
    if(img.complete){if(!img.naturalWidth)failed();return Promise.resolve();}
    return new Promise(r=>{img.onload=r;img.onerror=()=>{failed();r();};});
  }
  function restore(place) {
    if(QbookImageViewer.reveal(content,place.anchor))return;
    let anchor=place.anchor?document.getElementById(place.anchor):null;
    if(place.anchor?.startsWith('search:')) {
      content.querySelectorAll('mark.search-result').forEach(mark=>mark.replaceWith(document.createTextNode(mark.textContent)));
      const term=place.anchor.slice(7).toLocaleLowerCase(),walker=document.createTreeWalker(content,NodeFilter.SHOW_TEXT);
      let node;
      while((node=walker.nextNode())) {
        const at=node.textContent.toLocaleLowerCase().indexOf(term);
        if(at>=0){const range=document.createRange();range.setStart(node,at);range.setEnd(node,at+term.length);const mark=document.createElement('mark');mark.className='search-result';range.surroundContents(mark);anchor=mark;break;}
      }
    }
    if(anchor){anchor.scrollIntoView();QbookEquations.highlight(anchor);}else scrollTo(0,place.fraction*Math.max(0,document.documentElement.scrollHeight-innerHeight));
  }
  const controls=QbookControls(data,{ready:value=>{ready=value;},report,style:applyStyle,
    capture:()=>({fraction:scrollY/Math.max(1,document.documentElement.scrollHeight-innerHeight)}),navigate:()=>{},restore});
  Promise.all([document.fonts.ready,...Array.from(content.querySelectorAll('img')).map(imageReady)]).then(()=>{
    requestAnimationFrame(()=>requestAnimationFrame(()=>{
      restore(data);controls.loaded();
    }));
  });
})();
