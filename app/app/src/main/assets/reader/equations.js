/* Keep equation numbers outside horizontally scrolling formulas. */
(()=>{
  function layout(scope){
    scope.querySelectorAll('.katex-display').forEach(display=>{
      if(display.parentElement.classList.contains('equation-block'))return;
      const tag=display.querySelector('.katex-tag, .tag');
      if(!tag)return;
      const block=document.createElement('div');block.className='equation-block';
      display.before(block);block.append(display);
      const label=document.createElement('div');label.className='equation-number';
      // The accessible MathML retains the number; this is its visual label.
      label.setAttribute('aria-hidden','true');label.textContent=tag.textContent;
      tag.remove();block.append(label);
    });
    scope.querySelectorAll('.equation-anchor').forEach(anchor=>{
      const next=anchor.nextElementSibling;
      const target=next?.matches('.equation-block')?next:next?.querySelector('.equation-block');
      if(target){target.id=anchor.id;anchor.remove();}
    });
    // A numbered prose statement has the same navigation behavior as a formula.
    scope.querySelectorAll('.equation-prose-anchor').forEach(anchor=>{
      const target=document.createElement('div');target.id=anchor.id;target.className='equation-statement';
      anchor.before(target);
      while(anchor.nextSibling&&!anchor.nextSibling.classList?.contains('equation-prose-end'))target.append(anchor.nextSibling);
      if(anchor.nextSibling)anchor.nextSibling.remove();anchor.remove();
    });
  }
  function highlight(target){
    if(!target?.id.startsWith('eq-'))return;
    target.classList.add('equation-destination');target.tabIndex=-1;
    target.focus({preventScroll:true});
  }
  document.addEventListener('click',event=>{
    const link=event.target.closest('a.equation-reference');
    if(!link)return;
    const id=link.getAttribute('href')?.slice(1);
    if(!id?.startsWith('eq-'))return;
    event.preventDefault();event.stopPropagation();
    window.qbookReport?.();
    if(window.ReaderBridge?.equationReference)window.ReaderBridge.equationReference(id);
    else {const target=document.getElementById(id);target?.scrollIntoView({block:'start'});highlight(target);}
  },true);
  window.QbookEquations={layout,highlight};
})();
